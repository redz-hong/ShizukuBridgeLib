# ShizukuBridge Lib

面向 Minecraft Java 版 **Fabric 1.21.1 / Java 21** 的前置库 Mod：在本地启动一个需要 Token 鉴权的 **HTTPS 桥接服务器**，为其他模组提供平台无关的系统桥接 API，并作为 `ShizukuBridge` Android 客户端连接的服务端。

## 工作方式

```text
ShizukuBridge Android 客户端（HTTPS 客户端）
        │  POST https://127.0.0.1:47110/api/...
        │  X-Bridge-Token: <ShizukuBridge 应用提供的 Token>
        ▼
ShizukuBridgeLib 本地 HTTPS 服务器（默认 127.0.0.1:47110）
        ▼
ISystemBridge / AndroidSystemBridge（Android） / PcSystemBridge（PC）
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
2. 将 Token 写入 Fabric 配置目录下的 `config/shizukubridge-lib.properties`：

```properties
port=47110
token=从 ShizukuBridge 应用复制的 Token
```

也支持以下方式（优先级从高到低）：

- JVM 系统属性：`-Dshizukubridge.token=<token>`、`-Dshizukubridge.port=47110`
- 环境变量：`SHIZUKUBRIDGE_TOKEN`、`SHIZUKUBRIDGE_PORT`
- 纯文本 Token 文件：`config/shizukubridge-token.txt`（只写一行 Token）
- 旧版 ShizukuBridge 应用私有明文 Token 文件（仅当当前进程有权限访问时，用于兼容旧版应用）：`/data/data/com.hongzhong.shizukubridge/files/token.txt`

> 当前版 ShizukuBridge 已使用 Android Keystore AES-256-GCM 加密保存 Token（并删除迁移后的旧明文 `token.txt`），请通过应用界面「复制 Token」后写入配置或 Token 文件。

> 文件读写使用 `java.nio.file`。客户端下 `playSystemSound` 优先通过 Minecraft 声音系统播放合法声音 ID；
> Android 端 `AndroidSystemBridge` 会尝试通过反射调用系统 `Vibrator` / `RingtoneManager`，若当前运行时无法访问 Android 框架则降级为日志输出；
> PC 端震动仍仅记录日志。

## Termux 构建

JDK 21 已安装在 Termux 的 `$PREFIX/lib/jvm/java-21-openjdk`：

```bash
export JAVA_HOME="$PREFIX/lib/jvm/java-21-openjdk"
export PATH="$JAVA_HOME/bin:$PATH"

cd /data/data/com.termux/files/home/mc_mods_src/ShizukuBridgeLib
./gradlew build
```

产物：

- `build/libs/shizukubridge-lib-1.1.1.jar`：可放入 `mods/` 的 Remapped 构建产物
- `build/libs/shizukubridge-lib-1.1.1-sources.jar`：源码包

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
| `POST /api/hello` | 可空或 `{}` | `version`、`service`、`port`、`android`、`windows` |
| `POST /api/readFile` | `{"path":"..."}` | `content`：Base64 字符串；读取失败为 `null` |
| `POST /api/writeFile` | `{"path":"...","data":"<Base64>"}` | `written`：布尔值（自动创建父目录、覆盖写入） |
| `POST /api/playSystemSound` | `{"soundId":"..."}` | `played`：`true` |
| `POST /api/vibrate` | `{"milliseconds":200}` | `vibrated`：`true`（0~60000 ms） |
| `POST /api/shutdown` | `{}` | `bye`：`true`，随后停止本地 HTTPS 服务 |

通用状态码：`400 invalid_json` / 参数错误、`401 unauthorized`、`404 not_found`、`405 method_not_allowed`、`413 payload_too_large`、`500 internal_error`。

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
| `/shizukubridge status` | 查看模组版本、桥接实现、平台信息、Token 配置状态与 HTTPS 服务状态 |
| `/shizukubridge version` | 显示当前模组版本 |
| `/shizukubridge hello` | 向本地 HTTPS 服务发起 `POST /api/hello` 并显示响应 |
| `/shizukubridge request <path> [body]` | 向本地 HTTPS 服务发送自定义 POST 请求（body 省略时使用 `{}`） |
| `/shizukubridge read <path>` | 通过 `ISystemBridge.readFile` 读取文件并显示大小与内容预览 |
| `/shizukubridge write <path> <content>` | 通过 `ISystemBridge.writeFile` 写入 UTF-8 文本（自动创建父目录） |
| `/shizukubridge sound <soundId>` | 调用 `ISystemBridge.playSystemSound` |
| `/shizukubridge vibrate [milliseconds]` | 调用 `ISystemBridge.vibrate`（0~60000 ms，省略时默认 200 ms） |
| `/shizukubridge start` / `stop` / `restart` | 启动、停止或重启本地 HTTPS 服务（重启会重新加载配置） |
| `/shizukubridge selftest` | 运行完整自测：Token/服务状态、文件读写往返、全部 HTTPS 接口与鉴权/参数错误校验 |

示例：

```text
/sbl status
/sbl selftest
/sbl request /api/hello {}
/sbl write config/shizukubridge-test.txt hello
/sbl read config/shizukubridge-test.txt
```

## 在模组中直接调用

把 `shizukubridge-lib-1.1.1.jar` 放到你的模组项目的 `libs/` 目录并声明依赖：

```groovy
dependencies {
    modImplementation files("libs/shizukubridge-lib-1.1.1.jar")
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
| `AndroidSystemBridge` | `src/main/java/com/hongzhong/shizukubridge/lib/impl/AndroidSystemBridge.java` | Android 实现：复用文件读写；反射调用系统提示音与震动，失败时降级日志 |
| `BridgeServerConfig` | `src/main/java/com/hongzhong/shizukubridge/lib/server/BridgeServerConfig.java` | 读取 Token 与端口配置 |
| `LocalHttpsBridgeServer` | `src/main/java/com/hongzhong/shizukubridge/lib/server/LocalHttpsBridgeServer.java` | `com.sun.net.httpserver.HttpsServer` 实现：TLS、Token 常量时间校验、路由与 JSON 响应 |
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
