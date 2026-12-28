# ShizukuBridge Lib

面向 Minecraft Java 版 **Fabric 1.21.1 / Java 21** 的前置库 Mod：在本地启动一个需要 Token 鉴权的 **HTTPS 桥接服务器**，为其他模组提供平台无关的系统桥接 API，并作为 `ShizukuBridge` Android 客户端连接的服务端。

## 工作方式

```text
ShizukuBridge Android 客户端（HTTPS 客户端，不监听端口）
        │  POST https://127.0.0.1:47110/api/...
        │  X-Bridge-Token: <ShizukuBridge 应用提供的 Token>
        ▼
ShizukuBridgeLib 本地 HTTPS 服务器（默认 127.0.0.1:47110）
        │
        ├─▶ /api/vibrate、/api/playSystemSound、/api/tts、/api/notify、/api/shell、/api/commands/*：
        │     震动/提示音/TTS/通知/Shell 等设备任务进入服务端内存队列，
        │     由 Android 客户端轮询并在设备上执行，随后回传结构化结果
        └─▶ /api/readFile、/api/writeFile 等：调用 ISystemBridge 执行文件读写
```

- 默认端口：`47110`（与旧版 ShizukuBridge 应用监听端口一致；`ShizukuBridge` 客户端固定连接 `https://127.0.0.1:47110`）。
- 服务只绑定回环地址 `127.0.0.1`，使用随库打包的自签名证书提供 HTTPS。
- **所有接口（包括 `/api/hello`）都必须携带 `X-Bridge-Token` 请求头**，Token 由 ShizukuBridge 应用生成和展示，本库不会自行生成 Token。
- 未配置 Token 时服务不会启动，并在日志中提示配置文件位置。

## 环境

- Minecraft `1.21.1`
- Fabric Loader `0.20.1`（声明兼容 `>=0.16.0`）
- Fabric API `0.116.18+1.21.1`（用于注册游戏内测试指令）
- Java `21`
- Gradle Wrapper `9.8.2`、Fabric Loom `1.17.21`（支持 JDK 21）

## 配置 Token 与端口

1. 安装并打开 **ShizukuBridge** 应用，点击「复制 Token」。
2. 启动 Minecraft 并进入世界后，通过以下任一方式设置 Token（**不会**把明文 Token 写入 `shizukubridge-lib.properties`）：
   - 游戏内指令（推荐，需要 OP 权限等级 2，保存后自动重启服务）：`/shizukubridge token set <token>`，别名 `/sbl token set <token>`
   - 同时安装 **ModMenu** + **Cloth Config API** 时：在 ModMenu 中打开本模组配置界面填写 Token 与端口
   - JVM 系统属性 `-Dshizukubridge.token=<token>` 或环境变量 `SHIZUKUBRIDGE_TOKEN`（临时/启动器配置用）
   - 旧版兼容：旧版 `shizukubridge-lib.properties` 中的 `token=` 或 `config/shizukubridge-token.txt` 仅会在首次启动时自动迁移并删除明文，不再作为推荐配置方式

Token 会保存为配置目录下的特殊格式文件 `config/.sbltoken`（权限尽量限制为 `rw-------`）：

```text
# ShizukuBridge Lib token credential (salted PBKDF2 hash, NOT plaintext token)
SBLTOKEN1$PBKDF2WithHmacSHA256$210000$<随机盐 Base64>$<慢哈希 Base64>
```

- 使用随机 16 字节盐 + PBKDF2-HMAC-SHA256（210000 次迭代）慢哈希，校验时使用恒定时间比较。
- 配置文件中只保留 `port=47110`；首次迁移时会自动删除属性文件里的 `token=` 以及旧的 `shizukubridge-token.txt`。
- 系统属性优先级高于 `.sbltoken`，环境变量 `SHIZUKUBRIDGE_PORT` / `-Dshizukubridge.port` 可覆盖端口。
- 仅存哈希时，为保护 Token，游戏内本地 HTTPS 测试指令需要本次会话通过 `/shizukubridge token set <token>`（别名 `/sbl token set <token>`）输入过 Token，或使用 `/shizukubridge selftest <token>` 临时提供。

> 当前版 ShizukuBridge 已使用 Android Keystore AES-256-GCM 加密保存 Token（并删除迁移后的旧明文 `token.txt`），请通过应用界面「复制 Token」后在游戏内执行 `/shizukubridge token set <token>`（或 `/sbl token set <token>`）或使用配置界面设置。

> **可选模组支持**：未安装 ModMenu 或 Cloth Config API 时，不提供游戏内配置界面，模组功能不受影响；两者同时安装时，ModMenu 的模组列表中会出现配置按钮。两者均为 `modCompileOnly` 可选集成，不会被打包进本模组 JAR，也不作为必需依赖。

> 文件读写使用 `java.nio.file`。HTTP 接口 `/api/playSystemSound`、`/api/vibrate` 以及游戏内 `/sbl sound`、`/sbl vibrate` 测试命令不再直接在 Minecraft/服务端 JVM 调用震动或提示音，而是把命令写入服务端内存队列 `ClientCommandQueue`，由 `ShizukuBridge` Android 客户端通过 `/api/commands/poll` 拉取、在设备本机执行并通过 `/api/commands/result` 回传结果；客户端日志会记录 `/api/commands/vibrate`、`/api/commands/playSystemSound` 等执行条目。
> 直接调用 `ShizukuBridgeLib.getBridge()` 的 `ISystemBridge` 接口仍保留原有本地实现：Android 端 `AndroidSystemBridge` 优先反射 `VibratorManager` / `Vibrator` 与 `RingtoneManager`，独立 JVM 回退 `cmd vibrator*` 命令；PC 端震动仅记录日志。

## Termux 构建

JDK 21 已安装在 Termux 的 `$PREFIX/lib/jvm/java-21-openjdk`：

```bash
export JAVA_HOME="$PREFIX/lib/jvm/java-21-openjdk"
export PATH="$JAVA_HOME/bin:$PATH"

cd /data/data/com.termux/files/home/mc_mods_src/ShizukuBridgeLib
./gradlew build
```

产物：

- `build/libs/shizukubridge-lib-1.3.2.jar`：可放入 `mods/` 的 Remapped 构建产物
- `build/libs/shizukubridge-lib-1.3.2-sources.jar`：源码包

## HTTPS API

- 请求方式：仅 `POST`
- 路径前缀：`/api/`
- 鉴权请求头：`X-Bridge-Token: <token>`（请求头名称大小写不敏感）
- 请求体与响应均为 JSON；统一格式：

```json
{ "ok": true, "data": { } }
{ "ok": false, "error": "错误标识" }
```

| 接口 | 请求体 | 响应 `data` |
| --- | --- | --- |
| `POST /api/hello` | 可空或 `{}` | `version`、`service`、`port`、`android`、`windows`、`pendingCommands`、`inFlightCommands`、`devMode` |
| `POST /api/readFile` | `{"path":"..."}` | `content`：Base64 字符串；读取失败为 `null` |
| `POST /api/writeFile` | `{"path":"...","data":"<Base64>"}` | `written`：布尔值（自动创建父目录、覆盖写入） |
| `POST /api/playSystemSound` | `{"soundId":"..."}` | `queued`：`true`、`commandId`、`soundId`（交给 Android 客户端执行） |
| `POST /api/vibrate` | `{"milliseconds":200}` | `queued`：`true`、`commandId`、`milliseconds`（0~60000 ms，交给 Android 客户端执行） |
| `POST /api/tts` | `{"text":"你好","rate":1.0,"pitch":1.0,"volume":1.0}` | `queued`：`true`、`commandId`（文本上限 500 字符，rate/pitch 0.1~4.0，volume 0~1） |
| `POST /api/notify` | `{"title":"标题","text":"正文","channel":"bridge","priority":"high","sound":"alarm"}` | `queued`：`true`、`commandId`（priority 为 low/default/high；sound 支持 default/notification/alarm/ringtone/none 或 content:// URI） |
| `POST /api/shell` | `{"command":"getprop ro.build.version.release"}` | `queued`：`true`、`commandId`、`devMode`（普通模式仅白名单命令可入队，否则 403；作者模式跳过白名单并全服广播红色警告） |
| `POST /api/commands/poll` | 可空或 `{"max":16}` | `commands`：待执行命令数组，每项含 `id`、`action`、`taskType`、`payload`、`createdAtMillis`；顶层包含 `devMode` |
| `POST /api/commands/result` | `{"id":"cmd-1","ok":true,"status":200,"detail":"...","durationMs":12,"stdout":"...","stderr":"...","exitCode":0}` | `recorded`：`true`、`id`、`action`、`ok`、`status` |
| `POST /api/shutdown` | `{}` | `bye`：`true`，随后停止本地 HTTPS 服务 |

通用状态码：`400 invalid_json` / 参数错误、`401 unauthorized`、`404 not_found` / `unknown_command`、`405 method_not_allowed`、`413 payload_too_large`、`500 internal_error`、`503 command_queue_full`。

### 服务端到客户端命令队列

- `ClientCommandQueue` 为纯内存有界队列：最多保留 64 条待执行/派发中命令，单次最多派发 16 条，命令有效期 60 秒；派发后租约 15 秒，超时未回传结果会自动重新入队。
- `ShizukuBridge` 客户端每轮健康检查在 `/api/hello` 成功后调用 `/api/commands/poll`，按任务类型 `action`/`taskType` 分发执行：`vibrate`（`VibrationEffect`）、`playSystemSound`（`RingtoneManager`，失败回退 `ToneGenerator`）、`tts`（Android `TextToSpeech`，支持 rate/pitch/volume）、`notify`（`NotificationManager`，支持高优先级与自定义提示音）、`shell`（普通模式按服务端结构化字段强制绝对路径执行，作者模式使用 `/system/bin/sh -c`），随后把结果（含 shell 的 `stdout`/`stderr`/`exitCode`）POST 到 `/api/commands/result`。
- 客户端是**不受信任的哑终端**：不包含任何 Shell 白名单/黑名单安全判断，全部安全校验在 Minecraft 服务端完成；普通模式下客户端只用 `ProcessBuilder` 字符串数组直接执行服务端校验后的 `binary`/`fixedArgs`/`userArgs`，强制把二进制名映射为 `/system/bin/...` 绝对路径并在固定选项与用户参数间插入 `--`，绝不使用 `sh -c`。
- 服务端严格白名单仅允许只读/低危命令：`dumpsys -l` 与选定的只读 `dumpsys` 服务、`settings get <namespace> <key>`、`getprop [property]`、`pm list packages [-3|-s|-f] [filter]`、`screencap -p [path]`；包含管道、重定向、命令替换等元字符或非白名单命令会在服务端直接拒绝，绝不入队。
- 作者模式（`devMode`）通过硬编码随机盐 + PBKDF2-HMAC-SHA256（210000 次迭代）校验密码，恒定时间比较，状态仅保存在服务端内存中；MC 服务端启动/停止自动复位，重启后失效。解锁后跳过白名单，每次执行前向所有在线玩家广播红色警告 `警告 作者模式 正在执行高危命令 <命令>`；`/api/commands/poll` 响应包含 `devMode`，客户端仅按服务端下发字段选择执行模式。
- Shell 任务结果（状态、`exitCode`、`stdout`、`stderr`）会以结构化字段回传并打印到 Minecraft 聊天栏。
- 客户端会检查本地能力开关（震动 `cap_vibrate`、TTS `cap_tts`、通知 `cap_notify`、Shell `cap_shizuku_exec`）；执行结果会记录在客户端内存日志中（如 `/api/commands/vibrate`），应用界面可直接看到记录。
- 所有命令接口与其他接口一样必须携带 `X-Bridge-Token`；队列不写入磁盘，服务停止或模组重启后自动清空。

示例：

```bash
curl --cacert /path/to/localhost.cer -X POST https://127.0.0.1:47110/api/hello \
  -H "X-Bridge-Token: $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{}'
```

## 游戏内测试指令

模组提供 `/shizukubridge`（别名 `/sbl`）测试指令。客户端在单人/多人游戏中可直接使用（无需开启作弊），服务端指令需要 OP 权限等级 2。

| 指令 | 说明 |
| --- | --- |
| `/shizukubridge status` | 查看模组版本、桥接实现、平台信息、Token 配置状态、HTTPS 服务状态与命令队列数量 |
| `/shizukubridge version` | 显示当前模组版本 |
| `/shizukubridge hello` | 向本地 HTTPS 服务发起 `POST /api/hello` 并显示响应 |
| `/shizukubridge request <path> [body]` | 向本地 HTTPS 服务发送自定义 POST 请求（body 省略时使用 `{}`） |
| `/shizukubridge read <path>` | 通过 `ISystemBridge.readFile` 读取文件并显示大小与内容预览 |
| `/shizukubridge write <path> <content>` | 通过 `ISystemBridge.writeFile` 写入 UTF-8 文本（自动创建父目录） |
| `/shizukubridge sound <soundId>` | 把提示音命令加入队列，由 ShizukuBridge Android 客户端拉取播放 |
| `/shizukubridge vibrate [milliseconds]` | 把震动命令加入队列，由 ShizukuBridge Android 客户端拉取执行（0~60000 ms，省略时默认 200 ms） |
| `/sbl tts <text>` / `/sbl tts options <rate> <pitch> <volume> <text>` | 把 TTS 文本转语音任务加入队列（rate/pitch 0.1~4.0，volume 0~1，文本上限 500 字符），不受 Shell 白名单限制 |
| `/sbl notify <title> [content]` / `/sbl notify options <priority> <sound> <title> [content]` | 把自定义通知任务加入队列（priority 为 low/default/high，sound 为 default/alarm/ringtone/none 或 content:// URI；省略 content 时默认使用 title；含中文或空格的标题/正文需用双引号包裹），不受 Shell 白名单限制 |
| `/sbl shell <command>` | 服务端前置校验后下发 Shell 任务：普通模式仅允许严格白名单内的只读/低危命令，越界命令直接拒绝且绝不入队；作者模式跳过白名单并广播红色全服警告，结果（exitCode/stdout/stderr）打印到聊天栏 |
| `/sbl dev unlock <password>` | 使用 PBKDF2-HMAC-SHA256（210000 次迭代，硬编码随机盐）恒定时间校验作者密码，成功后仅在内存开启 `devMode`，绝不持久化 |
| `/sbl dev status` | 查看当前 `devMode` 内存状态（MC 重启后自动失效） |
| `/sbl dev lock` | 立即锁定并关闭 `devMode`（队列中残留的作者模式命令也不会再下发） |
| `/shizukubridge start` / `stop` / `restart` | 启动、停止或重启本地 HTTPS 服务（重启会重新加载配置） |
| `/shizukubridge token [status]` | 查看 Token 哈希文件与当前会话 Token 状态 |
| `/shizukubridge token set <token>` | 将 Token 以带盐 PBKDF2 慢哈希写入 `.sbltoken`，清理旧明文并重启服务 |
| `/shizukubridge token clear` | 删除 `.sbltoken` 并停止服务 |
| `/shizukubridge selftest [token]` | 运行完整自测：Token/服务状态、文件读写往返、命令队列接口、全部 HTTPS 接口与鉴权/参数错误校验；仅存哈希时可临时附带 Token 参数 |

示例：

```text
/sbl status
/sbl selftest
/sbl request /api/hello {}
/sbl write config/shizukubridge-test.txt hello
/sbl read config/shizukubridge-test.txt
```

## 在模组中直接调用

把 `shizukubridge-lib-1.3.2.jar` 放到你的模组项目的 `libs/` 目录并声明依赖：

```groovy
dependencies {
    modImplementation files("libs/shizukubridge-lib-1.3.2.jar")
}
```

```java
import com.hongzhong.shizukubridge.lib.ShizukuBridgeLib;
import com.hongzhong.shizukubridge.lib.api.ISystemBridge;

public class Example {
    public void demo() {
        ISystemBridge bridge = ShizukuBridgeLib.getBridge();
        byte[] content = bridge.readFile("/path/to/file.txt"); // 失败返回 null
        boolean written = bridge.writeFile("/path/to/output.bin", new byte[]{1, 2, 3});
        bridge.playSystemSound("block.note_block.bell");
        bridge.vibrate(200L);
    }
}
```

`getBridge()` 在 Fabric 调用 `onInitialize()` 之前会抛出 `IllegalStateException`。

## 类与文件

| 类 | 路径 | 说明 |
| --- | --- | --- |
| `ShizukuBridgeLib` | `src/main/java/com/hongzhong/shizukubridge/lib/ShizukuBridgeLib.java` | Fabric 主入口：选择桥接实现、加载 Token 配置并启动本地 HTTPS 服务 |
| `PlatformUtil` | `src/main/java/com/hongzhong/shizukubridge/lib/util/PlatformUtil.java` | 综合 `os.name`、JVM 名称、Android 环境变量与系统目录的 `isAndroid()` / `isWindows()` |
| `ISystemBridge` | `src/main/java/com/hongzhong/shizukubridge/lib/api/ISystemBridge.java` | 核心接口：`readFile` / `writeFile` / `playSystemSound` / `vibrate` |
| `PcSystemBridge` | `src/main/java/com/hongzhong/shizukubridge/lib/impl/PcSystemBridge.java` | PC 实现：`java.nio.file` 文件读写；振动仅记录日志；提示音优先使用客户端声音播放器 |
| `AndroidSystemBridge` | `src/main/java/com/hongzhong/shizukubridge/lib/impl/AndroidSystemBridge.java` | Android 实现：复用文件读写；提示音按 Minecraft 声音→RingtoneManager→原版声音兜底，震动按 Android 框架→异步 cmd 命令分层生效，失败降级日志 |
| `ClientSoundPlayer` | `src/main/java/com/hongzhong/shizukubridge/lib/client/ClientSoundPlayer.java` | 解析 Minecraft 声音 ID 与常见系统提示音别名，校验注册表后通过客户端声音系统播放 |
| `BridgeServerConfig` | `src/main/java/com/hongzhong/shizukubridge/lib/server/BridgeServerConfig.java` | 加载 `.sbltoken` 哈希凭据与端口配置，迁移/清理旧版明文 Token |
| `TokenCredential` | `src/main/java/com/hongzhong/shizukubridge/lib/server/TokenCredential.java` | 带盐 PBKDF2-SHA256 慢哈希生成、序列化与恒定时间校验 |
| `TokenFile` | `src/main/java/com/hongzhong/shizukubridge/lib/server/TokenFile.java` | `.sbltoken` 特殊格式文件读写与权限限制 |
| `ModMenuIntegration` | `src/main/java/com/hongzhong/shizukubridge/lib/client/ModMenuIntegration.java` | ModMenu 可选入口；仅在 ModMenu 与 Cloth Config 同时安装时提供配置界面 |
| `ClothConfigScreenFactory` | `src/main/java/com/hongzhong/shizukubridge/lib/client/ClothConfigScreenFactory.java` | Cloth Config 可选配置界面：端口与 Token（Token 只写入慢哈希文件） |
| `LocalHttpsBridgeServer` | `src/main/java/com/hongzhong/shizukubridge/lib/server/LocalHttpsBridgeServer.java` | `com.sun.net.httpserver.HttpsServer` 实现：TLS、Token 常量时间校验、路由、命令队列接口与 JSON 响应 |
| `ClientCommandQueue` | `src/main/java/com/hongzhong/shizukubridge/lib/server/ClientCommandQueue.java` | 服务端到 Android 客户端的内存命令队列：入队、轮询派发、租约重排、TTL 清理与结果记录 |
| `DevModeManager` | `src/main/java/com/hongzhong/shizukubridge/lib/security/DevModeManager.java` | 作者模式：硬编码随机盐 + PBKDF2-HMAC-SHA256 210000 次迭代哈希、恒定时间比较、仅内存状态并在服务端生命周期复位 |
| `ShellCommandPolicy` | `src/main/java/com/hongzhong/shizukubridge/lib/security/ShellCommandPolicy.java` | 普通模式严格白名单与命令解析，生成结构化 `binary`/`fixedArgs`/`userArgs` 计划，拒绝 Shell 元字符与越界参数 |
| `JsonUtil` | `src/main/java/com/hongzhong/shizukubridge/lib/util/JsonUtil.java` | 无额外依赖的轻量 JSON 编解码 |

## 平台检测与文件行为

- `PlatformUtil.isAndroid()`：`os.name` / JVM 名称包含 Android 或 Dalvik、存在 `ANDROID_ROOT` / `ANDROID_DATA` 等环境变量，或存在 `/system/build.prop`、`/system/framework`、`/apex/com.android.art` 时即判定为 Android；移动端启动器默认 `os.name=Linux` 时也可自动识别。
- `PlatformUtil.isWindows()`：`os.name` 小写后以 `"windows"` 开头。
- `readFile(path)`：失败返回 `null`；`writeFile(path, data)`：自动创建父目录并覆盖写入，失败返回 `false`；不向游戏抛异常。

## 持续集成（GitHub Actions）

`.github/workflows/ci.yml` 会在 `push` 与 `pull_request` 时自动执行：

- 使用 Temurin JDK 21 与 Gradle Wrapper 缓存；
- 运行 `./gradlew build --no-daemon` 编译并打包；
- 上传 `build/libs/*.jar` 构建产物。

## 许可证

Apache License 2.0，见 [LICENSE](LICENSE)。
