====================================================================
ShizukuBridgeLib —— 当前代码功能总结
====================================================================
说明：本文件仅作为项目文档，位于项目根目录，不参与 Gradle 编译，
      也不会被打包进模组 JAR（打包内容来自 src/main 与依赖，以及
      jar 任务附加的 LICENSE 文件）。
整理时间：2026-12-26

--------------------------------------------------------------------
一、项目基础信息
--------------------------------------------------------------------
- 类型：Minecraft Java 版 Fabric 1.21.1 前置库 Mod / 本地 HTTPS
  桥接服务端（配合 ShizukuBridge Android 客户端使用）
- 模组名：ShizukuBridge Lib
- 模组 ID：shizukubridge_lib
- 包名：com.hongzhong.shizukubridge.lib
- Maven group：com.hongzhong.shizukubridge.lib
- 版本：mod_version 1.3.2
- 产物名：archives_base_name = shizukubridge-lib
- Minecraft / Fabric / Java：
  * Minecraft 1.21.1
  * Yarn mappings 1.21.1+build.3（v2）
  * Fabric Loader 0.20.1（fabric.mod.json 声明兼容 >=0.16.0）
  * Java 21（sourceCompatibility / targetCompatibility / release 均为 21）
  * environment: "*"（客户端与服务端环境均可加载）
- 语言与 API：纯 Java（无 Kotlin）；无 Mixin；无额外第三方运行时依赖
- 网络与 JSON：
  * 服务端使用 JDK 内置 com.sun.net.httpserver.HttpsServer；
  * 文件读写使用 java.nio.file；
  * JSON 使用自研轻量 JsonUtil（仅依赖 JDK），未引入 Gson / Jackson 等；
  * 日志使用 SLF4J（org.slf4j.LoggerFactory，由 Fabric 环境提供）。
- 构建配置：
  * Gradle Wrapper 9.8.2；
  * Fabric Loom 插件 1.17.21（net.fabricmc.fabric-loom-remap）；
  * gradle.properties 按指定配置：-Xmx1536m、MaxMetaspaceSize=512m、
    UseParallelGC、org.gradle.parallel=true、configureondemand=true、
    caching=true；
  * processResources 会展开 fabric.mod.json 中的 ${version}；
  * JavaCompile 设置 options.release = 21 与 UTF-8 编码；
  * java { withSourcesJar() } 生成源码包；
  * jar 任务从根目录附加 LICENSE，重命名为
    LICENSE_shizukubridge-lib。
- 构建命令：./gradlew build
- 产物：
  * build/libs/shizukubridge-lib-1.3.2.jar（Remapped 构建产物）
  * build/libs/shizukubridge-lib-1.3.2-sources.jar（源码包）
- 入口：com.hongzhong.shizukubridge.lib.ShizukuBridgeLib
  （实现 net.fabricmc.api.ModInitializer，声明于 fabric.mod.json 的
  entrypoints.main）；客户端入口
  com.hongzhong.shizukubridge.lib.client.ShizukuBridgeClient
  （实现 ClientModInitializer，声明于 entrypoints.client）
- 公开静态成员：
  * MOD_ID = "shizukubridge_lib"
  * VERSION = "1.3.2"
  * LOGGER（SLF4J Logger）
  * getBridge()：获取当前 ISystemBridge 实例
  * getHttpsServer()：获取 LocalHttpsBridgeServer 实例，未启动时为 null
  * startHttpsServer() / stopHttpsServer()：启动/停止本地 HTTPS 服务
  * getVersion()：读取 Fabric 模组元数据版本（回退到 VERSION）

--------------------------------------------------------------------
二、整体架构与运行流程
--------------------------------------------------------------------
- 定位：Minecraft Java 版模组运行在独立 JVM 中，无法直接调用 Android
  系统能力；ShizukuBridgeLib 作为前置库在 Minecraft 进程内启动本地
  HTTPS 服务端，向其他模组提供平台无关的 ISystemBridge API，并接受
  ShizukuBridge Android 客户端发来的 HTTPS 请求。
- 服务端角色：
  * 默认监听 127.0.0.1:47110，只绑定回环地址；
  * 使用随库打包的自签名证书提供 HTTPS（TLSv1.2 / TLSv1.3）；
  * 所有接口（包括 /api/hello）都必须携带 X-Bridge-Token 请求头；
  * Token 由 ShizukuBridge Android 应用生成并提供，本库不会自行
    生成或保存 Token；
  * 未配置 Token 时服务器不启动，只在日志中输出错误与配置文件路径。
- 调用链路：
  Fabric Loader 调用 ShizukuBridgeLib.onInitialize()
    → selectBridge() 按平台选择 ISystemBridge 实现（Android 用
      AndroidSystemBridge，PC 用 PcSystemBridge）
    → 保存到静态 bridge，供其他模组通过 getBridge() 获取
    → 记录平台信息（PlatformUtil.isAndroid/isWindows）与实现类名
    → startHttpsServer(selectedBridge)
       → BridgeServerConfig.load() 读取 Token 与端口
       → 无 Token：记录日志并返回，不启动服务
       → 有 Token：创建 LocalHttpsBridgeServer 并 start()
       → 注册 JVM ShutdownHook，在进程退出时停止 HTTPS 服务
  Android 客户端请求链路：
  ShizukuBridge（HttpsURLConnection + 证书固定）
    → POST https://127.0.0.1:47110/api/...
    → LocalHttpsBridgeServer（2 线程 daemon 线程池）
    → 方法校验 → 读取请求体（上限 1MiB）→ Token 校验 → 路径检查
    → JSON 解析 → 路由
    → 内置响应 / 命令队列 ClientCommandQueue / ISystemBridge
      （文件读写；HTTP 震动与提示音改为写入命令队列）
    → 统一 JSON 响应。
  命令队列链路（ShizukuBridgeLib → ShizukuBridge）：
    /sbl vibrate、/sbl sound、/sbl tts、/sbl notify、/sbl shell、
    /api/vibrate、/api/playSystemSound、/api/tts、/api/notify、/api/shell
      → 服务端前置校验（Shell 普通模式严格白名单；作者模式跳过白名单并全服广播红色警告）
      → ClientCommandQueue.enqueue(...)（纯内存有界队列，不落盘）
      → ShizukuBridge 客户端每轮 POST /api/commands/poll（响应含 taskType/action 与 devMode）
      → Android 客户端按任务类型执行（TTS/通知/震动/提示音/Shell 哑终端）
      → 结构化结果（含 stdout/stderr/exitCode）POST /api/commands/result
      → 服务端把 Shell 结果（状态、exitCode、stdout/stderr）打印到 Minecraft 聊天栏
- 服务端启停由 mod 生命周期控制：正常运行的服务器不会空闲自动退出，
  只在调用 /api/shutdown、JVM 关闭或启动失败清理时停止。

--------------------------------------------------------------------
三、初始化与服务生命周期
--------------------------------------------------------------------
1. ShizukuBridgeLib.onInitialize()
   - 调用 selectBridge() 获取 ISystemBridge：PlatformUtil.isAndroid()
     为 true 时返回 AndroidSystemBridge，否则返回 PcSystemBridge；
   - 将实现保存到 volatile 静态字段 bridge；
   - 输出日志：初始化完成、android/windows 平台判断、实现类名；
   - 调用 startHttpsServer(selected) 尝试启动本地 HTTPS 服务；
   - 即使服务未启动（如缺少 Token），bridge 仍已可用，其他模组
     依然可以调用 getBridge() 使用文件桥接 API。
2. getBridge()
   - 返回 volatile bridge 实例；
   - 若在 onInitialize() 之前调用，抛出 IllegalStateException，
     提示需等待模组初始化完成。
3. getHttpsServer()
   - 返回当前 LocalHttpsBridgeServer 实例；
   - 未启动或启动失败时为 null。
4. 服务启动（startHttpsServer）
   - 静态 synchronized，若已有运行中的服务则直接返回；
   - 调用 BridgeServerConfig.load() 读取配置；
   - config.hasToken() 为 false 时记录 error 日志（包含配置文件路径
     与配置方式提示），不创建服务；
   - 创建 LocalHttpsBridgeServer(selectedBridge, config) 并 start()；
   - 成功后保存到 httpsServer，并注册名为
     shizukubridge-https-shutdown-hook 的 JVM ShutdownHook，在 JVM
     退出时调用 stop()；
   - 成功后输出监听地址 https://127.0.0.1:<port> 日志；
   - 启动过程中任意 Throwable 都会被捕获、记录 error 日志（包含端口、
     配置路径与异常堆栈），并调用 server.stop() 清理，不影响游戏继续运行。
5. 停止
   - LocalHttpsBridgeServer.stop() 为 synchronized；
   - 调用 HttpsServer.stop(0) 停止监听，调用 executor.shutdownNow()
     释放请求线程池，清空 server/executor 引用并设置 stopped=true；
   - 触发方式：/api/shutdown 延迟 300ms 调用、JVM ShutdownHook、
     启动失败时的清理。
6. 启动幂等与状态查询
   - LocalHttpsBridgeServer.start() 内部若 server != null 直接返回；
   - ShizukuBridgeLib.startHttpsServer 在已有 isRunning() 服务时跳过；
   - isRunning() 返回 server != null && !stopped；
   - getPort() 返回配置端口。

--------------------------------------------------------------------
四、配置加载（BridgeServerConfig）
--------------------------------------------------------------------
- 类：com.hongzhong.shizukubridge.lib.server.BridgeServerConfig
- 常量：DEFAULT_PORT = 47110
- 配置文件解析：
  * 若设置了系统属性 -Dshizukubridge.config=<path>：
    - 路径为目录时解析为其下的 shizukubridge-lib.properties；
    - 否则直接使用该路径作为配置文件；
  * 未设置时通过反射调用 FabricLoader.getInstance().getConfigDir()
    获取 Fabric 配置目录，并解析 shizukubridge-lib.properties；
  * 反射失败（非 Fabric 环境）时回退到当前工作目录下的 config
    （Path.of("config").toAbsolutePath()）；
  * 配置文件为普通文件时使用 Properties.load 读取，读取失败
    （IOException）忽略并继续尝试其他 Token 来源。
- Token 存储与读取：
  * 持久化位置为配置目录下的特殊格式文件 .sbltoken（权限尽量设为
    rw-------），只保存带随机盐的 PBKDF2-HMAC-SHA256 慢哈希：
    SBLTOKEN1$PBKDF2WithHmacSHA256$210000$<saltBase64>$<hashBase64>
  * 使用 16 字节安全随机盐、210000 次迭代、256 位输出与 SHA-256 混合，
    校验使用 MessageDigest.isEqual 恒定时间比较；
  * 配置文件 shizukubridge-lib.properties 不再保存明文 token；
  * 游戏内 /shizukubridge token set <token> 或 ModMenu+Cloth Config
    配置界面写入 .sbltoken，并在内存中保留本次会话明文用于本地测试；
  * 系统属性 -Dshizukubridge.token=... / 环境变量 SHIZUKUBRIDGE_TOKEN
    为最高优先级运行时覆盖；
  * 旧版来源（属性文件 token=、同目录 shizukubridge-token.txt、应用私有
    /data/data/com.hongzhong.shizukubridge/files/token.txt）在缺少
    .sbltoken 时自动迁移为慢哈希，随后删除属性文件 token 字段与配置目录
    旧 token txt（不修改应用私有文件）；
  * 仅存哈希且无运行时明文时 getToken() 返回空字符串，
    hasRuntimeToken() 为 false；HTTPS 服务仍可通过哈希校验 Token。
- 端口读取优先级（从高到低）：
  1. JVM 系统属性 -Dshizukubridge.port=...
  2. 环境变量 SHIZUKUBRIDGE_PORT
  3. 配置文件中的 port=...
  - 解析为 int，仅接受 1~65535；非法、越界或空白继续尝试下一来源；
  - 全部不可用时回退默认端口 47110。
- 配置示例（仅端口，不再出现 token）：
  port=47110

--------------------------------------------------------------------
五、本地 HTTPS 服务端与统一协议
--------------------------------------------------------------------
- 实现类：com.hongzhong.shizukubridge.lib.server.LocalHttpsBridgeServer
- 监听地址：HOST = "127.0.0.1"（InetAddress.getByName 绑定回环）
- 默认端口：47110（由 BridgeServerConfig 决定，客户端固定连接 47110）
- 服务端：JDK com.sun.net.httpserver.HttpsServer，上下文路径 "/"
- TLS 配置：
  * 从 classpath 资源 /shizukubridge-lib/localhost.p12 加载 PKCS12
    keystore（密码为源码内固定常量，别名 shizukubridge 必须存在）；
  * 通过 KeyManagerFactory 初始化 SSLContext("TLS")；
  * HttpsConfigurator 使用默认 SSLParameters，并启用协议
    TLSv1.3、TLSv1.2；
  * 如果内置 keystore 缺失、加载失败或缺少别名，start() 抛出异常，
    由 ShizukuBridgeLib 捕获并记录错误。
- 线程模型：
  * 固定 2 线程的 ThreadPoolExecutor（Executors.newFixedThreadPool(2)）；
  * 线程名 shizukubridge-https-<N>，N 为全局 AtomicInteger 递增计数；
  * 全部为 daemon 线程；
  * stop() 时 shutdownNow() 释放。
- 请求处理顺序（route）：
  1. 方法校验：仅接受 POST（忽略大小写），其他方法返回
     405 {"ok":false,"error":"method_not_allowed"}；
  2. 先读取完整请求体再鉴权：上限 MAX_BODY_BYTES = 1MiB；
     超出上限返回 413 payload_too_large；该顺序用于避免回环连接因
     未读完请求体就响应而被 RST 导致客户端丢包；
  3. Token 校验：读取请求头 X-Bridge-Token（头名称忽略大小写，
     取第一个值）；使用 MessageDigest.isEqual 对 UTF-8 字节做常量
     时间比较；缺失或不匹配返回 401 unauthorized；
  4. 路径检查：从 URI 获取 path（为 null 时按 "/" 处理）；
     必须以 /api/ 开头，否则返回 404 not_found；
  5. JSON 解析：
     - 仅 /api/hello 在请求体为空白时视为空对象 {}；
     - 其他情况使用 JsonUtil.parseObject 解析，要求顶层为 JSON 对象；
     - 解析失败或顶层非对象返回 400 invalid_json；
  6. 路由分发：匹配 11 个已知接口（hello/readFile/writeFile/
     playSystemSound/vibrate/tts/notify/shell/commands/poll/
     commands/result/shutdown），未匹配返回 404 not_found；
  7. 响应输出：UTF-8 JSON 字节，设置
     Content-Type: application/json; charset=utf-8 与
     Cache-Control: no-store，调用 sendResponseHeaders(status, length)；
  8. finally 中 exchange.close() 并输出 debug 日志（路径、状态码、耗时）。
- 异常处理：
  * handleExchange 捕获所有 Throwable，记录 warn 日志（含路径与异常），
    尝试返回 500 {"ok":false,"error":"internal_error"}；
  * 连接可能已断开导致发送失败时忽略异常。
- 统一响应格式：
  * 成功：{"ok":true,"data":{...}}
  * 失败：{"ok":false,"error":"..."}
- 通用状态码：
  * 400：invalid_json / missing_path / missing_data / invalid_data /
    missing_sound_id / invalid_milliseconds / empty_text / text_too_long /
    missing_text / invalid_notify / empty_command / command_too_long /
    invalid_stdout / invalid_stderr / invalid_exit_code / invalid_max /
    missing_id / invalid_ok / invalid_status / invalid_duration / invalid_detail
  * 401：unauthorized
  * 404：not_found / unknown_command
  * 405：method_not_allowed
  * 413：payload_too_large
  * 500：internal_error
  * 503：command_queue_full
- 已实现 TTS、自定义通知与受控 Shell 任务：所有 Shell 白名单/作者模式
  安全判定均在服务端完成，客户端仅作为哑终端执行；不通过白名单的命令
  直接拒绝且绝不入队。仍未实现限流与剪贴板 HTTP 接口。
  提示音/震动/TTS/通知/Shell HTTP 接口与游戏内指令只负责校验并入队，
  实际设备动作由 ShizukuBridge Android 客户端轮询后执行并回传结果。

--------------------------------------------------------------------
六、HTTPS API 接口明细
--------------------------------------------------------------------
所有接口都要求 POST 且携带 X-Bridge-Token。

1. POST /api/hello
   - 请求体可空或 {}（非空时必须是 JSON 对象）；
   - 返回 data：
     * version：ShizukuBridgeLib.getVersion()（当前为 "1.3.2"）
     * service："shizukubridge-lib"
     * port：配置的实际监听端口（整数）
     * android：PlatformUtil.isAndroid()（布尔）
     * windows：PlatformUtil.isWindows()（布尔）
     * pendingCommands：当前待客户端拉取的命令数量
     * inFlightCommands：已派发等待客户端回传结果的命令数量
     * devMode：服务端内存作者模式状态（只读）
   - 示例响应：
     {"ok":true,"data":{"version":"1.3.2","service":"shizukubridge-lib",
     "port":47110,"android":false,"windows":false,
     "pendingCommands":0,"inFlightCommands":0,"devMode":false}}
   - 客户端 ShizukuBridge 每 10 秒调用一次该接口做健康检查，成功后
     继续调用 /api/commands/poll 拉取待执行命令。

2. POST /api/readFile
   - 请求参数：path（string，必填非空）；
   - path 缺失、不是字符串或为空字符串返回 400 missing_path；
   - 调用 bridge.readFile(path)；
   - 返回 data.content：
     * 读取成功：标准 Base64 编码字符串（空文件为 ""）；
     * 读取失败：JSON null（PcSystemBridge 返回 null）。
   - 读取异常不会导致 HTTPS 500，而是按 null 返回。

3. POST /api/writeFile
   - 请求参数：
     * path（string，必填非空）；
     * data（string，必填，标准 Base64 编码字节）；
   - path 缺失/为空返回 400 missing_path；
   - data 缺失或不是字符串返回 400 missing_data；
   - Base64 解码失败返回 400 invalid_data；
   - 调用 bridge.writeFile(path, bytes)；
   - 返回 data.written：布尔值（成功 true，失败 false）；
   - PcSystemBridge 会自动创建父目录并覆盖已有文件内容。

4. POST /api/playSystemSound
   - 请求参数：soundId（string，必填非空）；
   - soundId 缺失、不是字符串或为空白返回 400 missing_sound_id；
   - 调用 commandQueue.enqueuePlaySystemSound(soundId)；
   - 命令队列满（64 条）返回 503 command_queue_full；
   - 返回 data：queued=true、commandId、soundId；
   - 不再在服务端 JVM 直接播放，由 ShizukuBridge 客户端轮询后执行
     本地提示音并回传结果。

5. POST /api/vibrate
   - 请求参数：milliseconds（数字，必填，范围 0~60000，含边界）；
   - JsonUtil.getLong 支持整数 Long 与可精确转为整数的 Double；
     null、非数字、小数、NaN/Infinity 或超出范围均返回
     400 invalid_milliseconds；
   - 调用 commandQueue.enqueueVibrate(milliseconds)；
   - 命令队列满（64 条）返回 503 command_queue_full；
   - 返回 data：queued=true、commandId、milliseconds；
   - 不再在服务端 JVM 直接震动，由 ShizukuBridge 客户端轮询后通过
     CapabilityExecutor / VibrationEffect 在本机执行并回传结果。

6. POST /api/tts
   - 参数 text 必填非空且上限 500 字符（否则 empty_text / text_too_long）；
   - 可选 rate/pitch（0.1~4.0，默认 1.0）、volume（0~1，默认 1.0）；
   - 不经过 Shell 白名单；入队 action=tts，客户端调用 Android TextToSpeech。

7. POST /api/notify
   - 参数 text（正文）必填；title 缺省 ShizukuBridge；可选 channel、
     priority（low/default/high，默认 default）、sound（default/notification/
     alarm/ringtone/none 或 content:// / android.resource:// URI）；
   - 不经过 Shell 白名单；入队 action=notify，客户端调用 NotificationManager
     并按 priority 映射 IMPORTANCE_LOW/DEFAULT/HIGH，按 sound 设置通道提示音。

8. POST /api/shell
   - 参数 command 必填非空且上限 4096 字符；
   - devMode=false：由 ShellCommandPolicy 在服务端严格校验，仅允许只读/低危
     白名单（dumpsys -l 与选定只读服务、settings get、getprop、pm list
     packages、screencap -p 等）；拒绝 Shell 元字符、选项注入与非白名单命令，
     返回 403 对应错误标识且绝不入队；通过后 payload 仅含结构化
     binary/fixedArgs/userArgs（devMode=false）；
   - devMode=true：跳过白名单，先向所有在线玩家广播红色警告
     “警告 作者模式 正在执行高危命令 <command>”，再入队原始 command
     （payload.devMode=true）；
   - 返回 data：queued=true、commandId、devMode。

9. POST /api/commands/poll
   - 请求参数可省略；可选 max（整数 1~16），缺失默认 16，
     非法返回 400 invalid_max；
   - 调用 commandQueue.poll(max, devMode) 取出待执行命令并进入 15 秒租约；
     当 devMode 已关闭时会丢弃队列中残留的作者模式 Shell 命令而不下发；
   - 返回 data.commands：数组，每项包含 id、action、taskType
     （vibrate / playSystemSound / tts / notify / shell）、payload、
     createdAtMillis；顶层返回 data.devMode；
   - 无待执行命令时返回空数组；命令 TTL 60 秒，租约到期未收到结果
     会自动回到待执行队列。

10. POST /api/commands/result
   - 请求参数：id（非空 string）、ok（boolean）、可选 status
     （100~599，默认 ok?200:500）、可选 durationMs（>=0）、
     可选 detail（string）、可选 stdout/stderr（string，上限 8192 字符）、
     可选 exitCode（整数 -1~65535）；
   - 校验失败分别返回 400 missing_id / invalid_ok / invalid_status /
     invalid_duration / invalid_detail / invalid_stdout / invalid_stderr /
     invalid_exit_code；
   - 调用 commandQueue.complete(...) 记录结构化结果；相同 id 重复回传
     幂等返回已记录结果；未知 id 返回 404 unknown_command；
   - 若 action=shell，将状态、exitCode、stdout、stderr 打印/广播到
     Minecraft 聊天栏（使用格式：默认红色标题行 + 灰色 stdout + 黄色 stderr）；
   - 返回 data：recorded=true、id、action、ok、status。

11. POST /api/shutdown
   - 不要求业务参数（请求体仍需合法 JSON 对象，可传 {}）；
   - 立即返回 data.bye：true；
   - 同时启动名为 shizukubridge-https-shutdown 的 daemon 线程，
     sleep 300ms 后调用 LocalHttpsBridgeServer.stop()；
   - 用于确保响应先发送给客户端，再关闭监听与线程池。

--------------------------------------------------------------------
七、平台检测与系统桥接实现
--------------------------------------------------------------------
1. PlatformUtil
   - 不直接引用 Android / Windows 专属类，同一份字节码可在 PC 与
     Android JVM 加载；
   - 读取属性为 null 时按空字符串处理，并转小写（Locale.ROOT）；
   - isAndroid()：满足任一条件即返回 true：
     * os.name 包含 "android"；
     * java.vm.name / java.runtime.name 包含 android 或 dalvik；
     * 存在 ANDROID_ROOT / ANDROID_DATA / ANDROID_ART_ROOT /
       ANDROID_STORAGE 环境变量；
     * 存在 /system/build.prop、/system/framework 或
       /apex/com.android.art 路径；
     因此移动端启动器默认 os.name=Linux 时也能自动识别；
   - isWindows()：os.name 以 "windows" 开头。
2. ISystemBridge
   - 位于 com.hongzhong.shizukubridge.lib.api；
   - 方法：
     * byte[] readFile(String path)：读取全部字节，失败返回 null；
     * boolean writeFile(String path, byte[] data)：覆盖写入，
       失败返回 false；
     * void playSystemSound(String soundId)：播放提示音；
     * void vibrate(long milliseconds)：触发震动；
   - 桥接实现方法不向游戏抛异常；其他模组应通过
     ShizukuBridgeLib.getBridge() 获取实例，不自行实例化实现类。
3. PcSystemBridge（PC 实现）
   - 位于 com.hongzhong.shizukubridge.lib.impl；
   - readFile：
     * path 为 null 或空字符串：记录 warn 日志并返回 null；
     * 调用 Files.readAllBytes(Path.of(path))；
     * 捕获 IOException、InvalidPathException、SecurityException，
       记录 warn 日志并返回 null。
   - writeFile：
     * path 为 null/空或 data 为 null：记录 warn 日志并返回 false；
     * 使用 Path.of(path)，取 toAbsolutePath().getParent()，非 null 时
       Files.createDirectories 自动创建父目录；
     * Files.write 使用 CREATE、TRUNCATE_EXISTING、WRITE 覆盖写入；
     * 捕获 IOException、InvalidPathException、SecurityException，
       记录 warn 日志并返回 false。
   - playSystemSound：优先调用客户端注册的 Minecraft 声音播放器
     （ClientSoundPlayer），无播放器或 soundId 非法时输出 info 日志；
   - vibrate：仅输出 info 日志
     “[PC] vibrate is not implemented yet (milliseconds=...)”；
4. AndroidSystemBridge（Android 实现）
   - 位于 com.hongzhong.shizukubridge.lib.impl；
   - 文件 readFile / writeFile 委托 PcSystemBridge；
   - playSystemSound：
     * 校验 soundId 非空；
     * 优先 Minecraft 客户端声音播放器（ClientSoundPlayer 支持
       namespace:path、省略 minecraft: 前缀，以及 notification/alarm/
       ringtone 等系统提示音别名，并用 Registries.SOUND_EVENT 校验）；
     * 其次反射 RingtoneManager（按 soundId 选择通知/铃声/闹钟类型，
       播放前停止上一个 Ringtone）；
     * 仍失败时按类型映射到原版声音事件兜底；都不可用才记录 warn；
   - vibrate：
     * milliseconds <= 0 跳过；超过 60000ms 截断到 60000ms；
     * 通过 ActivityThread/AppGlobals 获取 Application，按 API 级别
       选择 VibratorManager.getDefaultVibrator() 或 vibrator 服务，
       检查 hasVibrator()/canVibrate()，优先 VibrationEffect.createOneShot
       (ms, -1)，回退 createWaveform({0, ms}, -1) / vibrate(long)；
     * 独立 JVM（FCL/Pojav）无法访问 Android 框架时，在单线程 daemon
       执行器中异步运行 cmd vibrator_manager synced oneshot <ms>，失败再
       试 cmd vibrator vibrate <ms>；带 3 秒超时、输出流转发与退出码/
       错误文本检查，避免阻塞渲染线程；
     * 仍失败记录日志；
   - 所有反射与命令调用失败均不影响游戏与 HTTPS 服务。

--------------------------------------------------------------------
八、Token、TLS 证书与安全机制
--------------------------------------------------------------------
1. Token 鉴权
   - Token 由 ShizukuBridge 应用生成（SecureRandom 32 字节、Base64
     URL-safe 无填充），当前版应用还会校验随机性并使用 Android Keystore
     AES-256-GCM 加密保存，本库只读取配置或 Token 文件，不生成 Token；
   - 所有接口（包括 /api/hello）强制校验 X-Bridge-Token；
   - 请求头名称忽略大小写，取第一个值；
   - 使用 MessageDigest.isEqual 对 UTF-8 字节常量时间比较；
   - 缺失或错误统一返回 401 unauthorized；
   - 无 Token 时服务不启动，避免出现无鉴权的本地接口；
   - 本库不在日志中打印 Token。
2. 传输安全
   - 仅提供 HTTPS，不提供明文 HTTP；
   - 只绑定回环地址 127.0.0.1，不接受局域网/外部网卡连接；
   - 使用随库打包的自签名证书：
     src/main/resources/shizukubridge-lib/localhost.p12 与 localhost.cer；
   - 证书 SHA-256 指纹：
     E846F84183605E595227E098C7384E35557C28208014E9DEBBEA812FCCBC630E；
   - 客户端 ShizukuBridge 在 APK 内置同一证书
     assets/shizukubridge_cert.der 做固定信任校验；
   - TLS 协议限制为 TLSv1.2 / TLSv1.3。
3. 请求面控制
   - 仅接受 POST，其他方法 405；
   - 请求体上限 1MiB，超出 413；
   - 非 /api/ 路径 404；
   - 请求体必须为合法 JSON 对象（/api/hello 空体除外），否则 400；
   - 未知接口 404；
   - 异常捕获后返回 500 internal_error，不向响应泄露堆栈。
4. 输入与参数校验
   - /api/readFile、/api/writeFile 校验 path 非空字符串；
   - /api/writeFile 校验 data 存在且为合法 Base64；
   - /api/playSystemSound 校验 soundId 为非空字符串；
   - /api/vibrate 校验 milliseconds 为 0~60000 的整数毫秒；
   - /api/tts 校验 text 非空且 ≤500 字符，rate/pitch 0.1~4.0，volume 0~1；
   - /api/notify 校验 text 存在、priority 为 low/default/high，文本/标题/声音截断；
   - /api/shell 普通模式必须先通过 ShellCommandPolicy 严格白名单，否则 403 且不入队；
     作者模式必须先广播全服红色警告再入队；
   - /api/commands/poll 校验 max 为 1~16 的整数；
   - /api/commands/result 校验 id/ok/status/durationMs/detail/stdout/stderr/exitCode 类型与范围。

5. Shell 安全模型（服务端 100% 校验 + 客户端哑终端）
   - 普通模式命令必须以严格字符白名单匹配（拒绝 ; | & > < $ ` 引号 通配符 换行等），
     并按固定白名单解析为 ShellPlan(binary, fixedArgs, userArgs)；
     dumpsys 仅允许 -l 或选定只读服务；settings 仅 get；getprop 限单属性；
     pm 仅 list packages（可选 -3/-s/-f 与单包过滤）；screencap 仅 -p（可选安全路径）；
     所有用户参数拒绝以 - 开头，防止选项注入；
   - 客户端不包含任何白名单/黑名单安全判断：普通模式绝不使用 sh -c，只用
     ProcessBuilder 字符串数组；二进制名经固定表（dumpsys/settings/getprop/pm/screencap）
     强制映射为 /system/bin/<name> 绝对路径，防 PATH/符号链接/重命名劫持；
     固定选项与用户参数间自动插入 -- 结束选项解析；
   - devMode 由 DevModeManager 管理：硬编码随机 16 字节盐 + PBKDF2-HMAC-SHA256
     210000 次迭代派生 256 位哈希，使用 MessageDigest.isEqual 恒定时间比较；
     仅内存 AtomicBoolean 保存，不写配置/磁盘，SERVER_STARTING/STOPPING/STOPPED
     生命周期回调 force reset，Minecraft 重启或重开世界后自动失效；
   - 仅服务端指令树注册 /sbl tts、/sbl notify、/sbl shell、/sbl dev * 的执行器；
     客户端指令树只放同名、无执行器的转发占位节点，使 Fabric 客户端解析以
     dispatcherUnknownCommand 结束并将命令转发给服务端，真正执行与权限/
     白名单/作者模式校验全部由服务端指令树完成；服务端指令要求 OP 权限等级 2；
   - 作者模式每次执行 Shell 前广播红色警告文案“警告 作者模式 正在执行高危命令 <command>”。
6. 日志与隐私
   - 仅记录服务启动/停止、初始化信息、请求异常与 debug 级别路径/状态/
     耗时；不记录请求体、响应体或 Token；
   - 没有额外请求日志文件或内存环形日志。
7. 安全注意
   - readFile / writeFile 未做目录沙箱限制，可读写当前 Minecraft JVM
     进程有权限访问的任意路径；请妥善保管 Token，不要暴露给不可信应用；
   - 本库未实现限流与能力开关，所有获得 Token 且能访问本机回环端口的
     调用方都可使用全部已实现接口；
   - 自签名证书对应的 keystore 随库公开分发，TLS 主要用于防误连与
     回环传输保护，真正访问控制依赖 Token。

--------------------------------------------------------------------
九、内存与资源管理
--------------------------------------------------------------------
- HTTPS 请求处理使用固定 2 线程的 daemon 线程池（shizukubridge-https-N），
  不阻塞或占用 Minecraft 主线程执行请求处理；
- 服务停止时 HttpsServer.stop(0) 并 shutdownNow() 释放线程池；
- /api/shutdown 内部只创建一个短生命周期 daemon 线程（300ms 延迟）；
- JVM 退出时由 ShutdownHook 兜底停止服务；
- 请求体整体读入内存，但限制最大 1MiB，超过立即拒绝；
- JsonUtil 使用局部 StringBuilder / Parser，不维护全局缓存；
- 无 TTS、Bitmap、剪贴板或其他大对象缓存；
- gradle.properties 限制构建 JVM 堆与元空间，并启用并行与构建缓存：
  * org.gradle.jvmargs=-Xmx1536m -XX:MaxMetaspaceSize=512m
    -XX:+UseParallelGC -Dfile.encoding=UTF-8
  * org.gradle.parallel=true
  * org.gradle.configureondemand=true
  * org.gradle.caching=true

--------------------------------------------------------------------
十、fabric.mod.json 与打包内容
--------------------------------------------------------------------
- schemaVersion：1
- id：shizukubridge_lib
- version："${version}"（构建时由 processResources 展开为 1.2.3）
- name：ShizukuBridge Lib
- description：Fabric library mod providing a platform-aware system
  bridge API for ShizukuBridge.
- authors：["redz-hong"]
- license：Apache-2.0
- environment："*"
- entrypoints.main：
  com.hongzhong.shizukubridge.lib.ShizukuBridgeLib
- entrypoints.client：
  com.hongzhong.shizukubridge.lib.client.ShizukuBridgeClient
- entrypoints.modmenu：
  com.hongzhong.shizukubridge.lib.client.ModMenuIntegration
- depends：
  * fabricloader：">=0.16.0"
  * fabric-api："*"
  * minecraft："1.21.1"
  * java：">=21"
- suggests（可选，不强制安装）：
  * modmenu："*"
  * cloth-config："*"
- 可选集成：ModMenu 与 Cloth Config API 同时安装时提供游戏内配置界面
  （端口与 Token，Token 只写入 .sbltoken 慢哈希）；未安装时不提供界面、
  不影响核心功能；两者使用 modCompileOnly，不打包进本模组 JAR。
- 无 mixins、无 accessWidener。
- 构建 JAR 内容：
  * 编译后的全部类（含内部类）；
  * fabric.mod.json；
  * assets/shizukubridge_lib/icon.png；
  * shizukubridge-lib/localhost.p12 与 localhost.cer；
  * LICENSE_shizukubridge-lib；
  * META-INF/MANIFEST.MF。

--------------------------------------------------------------------
十一、主要文件与职责
--------------------------------------------------------------------
根目录：
- settings.gradle                pluginManagement 仓库（Fabric、
                                 mavenCentral、Gradle Plugin Portal）与
                                 rootProject.name = 'shizukubridge-lib'
- build.gradle                   Loom 插件、依赖、资源展开、Java 21、
                                 源码包与 LICENSE 打包配置
- gradle.properties             构建内存/并行/缓存配置、Fabric 与
                                 Fabric API 版本、mod 版本与归档名
- gradlew / gradlew.bat          Gradle Wrapper 启动脚本
- gradle/wrapper/*               Gradle Wrapper 9.8.2 配置与 jar
- .gitignore                    构建产物忽略规则
- LICENSE                       Apache License 2.0
- README.md                     项目说明、配置、构建、API 与指令文档
- FEATURES.md                   本文件：功能与验收要点
- .github/workflows/ci.yml      GitHub Actions CI：JDK 21 构建与产物上传

src/main/：
- resources/fabric.mod.json     模组元数据、入口点、图标与依赖约束
- resources/assets/shizukubridge_lib/icon.png
                                模组列表图标（修复 broken icon 警告）
- resources/shizukubridge-lib/localhost.p12
                                服务端 TLS 私钥与自签名证书（PKCS12）
- resources/shizukubridge-lib/localhost.cer
                                服务端自签名证书（供客户端校验）
- java/com/hongzhong/shizukubridge/lib/：
  * ShizukuBridgeLib.java        Fabric 主入口：选择桥接实现、加载配置、
                                 注册服务端指令、启动/清理 HTTPS 服务、
                                 提供 getBridge 与 getHttpsServer
  * api/ISystemBridge.java      系统桥接接口：readFile / writeFile /
                                 playSystemSound / vibrate
  * impl/PcSystemBridge.java    PC 实现：NIO 文件读写；提示音走客户端播放器
                                 （回退日志）；震动仅日志
  * impl/AndroidSystemBridge.java
                                 Android 实现：复用文件读写；提示音按
                                 Minecraft 声音→RingtoneManager→原版声音
                                 兜底，震动按 Android 框架→异步 cmd 命令
                                 分层生效，失败降级日志
  * server/BridgeServerConfig.java
                                 配置路径、端口加载；.sbltoken 慢哈希凭据
                                 加载、旧明文迁移与清理、saveToken/savePort
  * server/TokenCredential.java  PBKDF2-HMAC-SHA256 带盐慢哈希生成、解析与
                                 恒定时间校验
  * server/TokenFile.java        .sbltoken 特殊格式文件原子读写与权限限制
  * server/LocalHttpsBridgeServer.java
                                 HttpsServer 实现：TLS、2 线程池、请求读取、
                                 Token 常量时间校验、路由（含 tts/notify/shell）、
                                 命令队列接口、统一 JSON 响应、清理与关停
  * server/ClientCommandQueue.java
                                 服务端到 Android 客户端的内存命令队列：
                                 入队、轮询派发、15 秒租约重排、60 秒 TTL、
                                 64 条上限与最近结果缓存
  * server/LocalBridgeHttpClient.java
                                 测试指令用本地 HTTPS 客户端：校验证书、
                                 复用 Token、返回状态码与响应体
  * security/DevModeManager.java 作者模式：硬编码盐 + PBKDF2-HMAC-SHA256 210000 次迭代、
                                 恒定时间比较、仅内存状态与重启复位
  * security/ShellCommandPolicy.java 普通模式严格白名单与结构化 ShellPlan 解析
  * command/BridgeCommandTree.java
                                 /shizukubridge (/sbl) 指令树；服务端额外注册
                                 tts/notify/shell/dev（客户端树仅放无执行器转发占位）
  * command/BridgeTestActions.java
                                 测试指令动作（含 TTS/通知/Shell/作者模式）与自测流程
  * command/ShizukuBridgeServerCommands.java
                                 服务端指令注册（OP 权限等级 2，includeServerOperations=true）
  * client/ShizukuBridgeClient.java
                                 客户端入口：注册声音播放器与客户端指令
  * client/ClientSoundPlayer.java
                                 通过 Minecraft SoundManager 播放 soundId；
                                 支持系统提示音别名并校验 Registries.SOUND_EVENT
  * client/ModMenuIntegration.java
                                 ModMenu 可选入口（检查 cloth-config 后提供界面）
  * client/ClothConfigScreenFactory.java
                                 Cloth Config 配置界面：端口与 Token（仅存哈希）
  * util/JsonUtil.java          轻量 JSON 解析与序列化（对象/数组/字符串/
                                 数字/布尔/null），无第三方依赖
  * util/PlatformUtil.java      多信号 Android 检测与 Windows 检测（isAndroid/isWindows）

--------------------------------------------------------------------
十二、当前验收要点与自测
--------------------------------------------------------------------
已完成的构建与测试：
- ./gradlew build 通过（BUILD SUCCESSFUL）；
- 生成 build/libs/shizukubridge-lib-1.3.2.jar 与
  build/libs/shizukubridge-lib-1.3.2-sources.jar（v1.3.2 更新作者模式密码的
  硬编码盐与 PBKDF2-HMAC-SHA256 哈希，并包含客户端指令树转发修复）；
- HTTPS 冒烟测试全部通过，覆盖：
  * Token 正确时 /api/hello 返回 200 与 data 字段；
  * Token 缺失/错误返回 401 unauthorized；
  * GET 等其他方法返回 405 method_not_allowed；
  * 未知路径返回 404 not_found；
  * 非法 JSON 返回 400 invalid_json；
  * Base64 非法数据返回 400 invalid_data；
  * 文件写入、自动创建父目录、覆盖截断与读取往返；
  * 读取不存在文件返回 content=null；
  * 提示音接口参数校验与 queued=true / commandId；
  * 震动接口参数校验（范围/类型）与 queued=true / commandId；
  * /api/commands/poll 校验 max、/api/commands/result 校验未知命令 404；
  * /api/shutdown 返回 bye=true 后停止服务；
- 服务端证书 localhost.cer 的 SHA-256 与 Android 客户端
  assets/shizukubridge_cert.der 一致：
  E846F84183605E595227E098C7384E35557C28208014E9DEBBEA812FCCBC630E。

当前架构验收要点：
- 构建产物为 mod 可加载的 Fabric 1.21.1 / Java 21 JAR，入口点为
  com.hongzhong.shizukubridge.lib.ShizukuBridgeLib；
- 未配置 Token 时启动不监听端口，日志提示配置文件路径与配置方式；
- 配置 Token 后只监听 127.0.0.1:47110（或配置端口），可通过 HTTPS
  访问且 TLS 证书与客户端固定证书匹配；
- 所有接口（包括 /api/hello）未携带或携带错误 X-Bridge-Token 均返回
  401 unauthorized；
- /api/hello 返回 version、service、port、android、windows、
  pendingCommands、inFlightCommands；
- /api/readFile 与 /api/writeFile 遵循 Base64 协议与参数错误码；
- /api/playSystemSound 与 /api/vibrate 参数合法时返回 queued=true 与
  commandId，不再在服务端 JVM 直接执行设备动作；
- ShizukuBridge 客户端轮询 /api/commands/poll 执行命令后回传
  /api/commands/result，客户端日志出现 /api/commands/vibrate 等记录；
- /api/shutdown 返回 bye=true 后端口释放、线程池关闭；
- 其他模组在 onInitialize 之后可通过 ShizukuBridgeLib.getBridge()
  调用 ISystemBridge；初始化前调用抛出 IllegalStateException；
- PcSystemBridge 文件读写不向游戏抛异常，readFile 失败返回 null，
  writeFile 失败返回 false；
- 客户端提示音由 Minecraft 声音系统播放（合法声音 ID 与系统提示音别名），
  Android 端提示音按 Minecraft 声音 → RingtoneManager → 原版声音兜底，
  震动按 Android 框架 → cmd 命令分层生效，全部不可用时安全降级为日志；
  PC 端震动仅记录日志。


--------------------------------------------------------------------
十三、游戏内测试指令与 CI
--------------------------------------------------------------------
- 指令根：/shizukubridge（别名 /sbl）；客户端在单人/多人游戏可直接执行，
  服务端指令需要 OP 权限等级 2。
- 子指令：
  * status：显示版本、桥接实现、平台、Token 配置与服务状态；
  * version：显示模组版本；
  * hello：向本地 HTTPS 服务发起 POST /api/hello；
  * request <path> [body]：自定义 POST 请求测试；
  * read <path>：通过 ISystemBridge.readFile 读取并预览；
  * write <path> <content>：通过 ISystemBridge.writeFile 写入 UTF-8 文本；
  * sound <soundId>：把提示音命令写入队列，由 Android 客户端执行；
  * vibrate [milliseconds]：把震动命令写入队列，由 Android 客户端执行
    （0~60000 ms，省略时默认 200 ms）；
  * start / stop / restart：启动、停止或重启本地 HTTPS 服务；
  * token / token status / token set <token> / token clear：查看 Token
    哈希文件状态、以慢哈希写入 Token、删除 Token 文件；
  * tts <text> / tts options <rate> <pitch> <volume> <text>：TTS 任务入队；
  * notify <title> [content] / notify options <priority> <sound> <title> [content]：
    自定义通知入队（priority low/default/high，sound 支持内置提示音名或 URI；
    省略 content 时默认使用 title，含中文或空格的参数需用双引号包裹）；
  * shell <command>：普通模式仅白名单命令可入队，作者模式跳过白名单并广播红色警告；
  * dev unlock <password>：PBKDF2-SHA256 210000 次迭代校验作者密码并仅内存开启 devMode；
  * dev status / dev lock：查看或立即锁定 devMode；
  * selftest [token]：完整自测（Token、服务、文件往返、HTTPS 鉴权/参数错误、
    writeFile/readFile/vibrate/playSystemSound 入队接口与命令队列接口）；仅存
    哈希时可临时传 Token 参数完成需要鉴权的接口测试。
- GitHub Actions：.github/workflows/ci.yml 在 push/pull_request 时使用
  Temurin JDK 21 运行 ./gradlew build --no-daemon，并上传 build/libs/*.jar。
