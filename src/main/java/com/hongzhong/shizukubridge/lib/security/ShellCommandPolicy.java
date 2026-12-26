package com.hongzhong.shizukubridge.lib.security;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 服务端绝对白名单与最小权限策略。
 *
 * <h2>安全说明（服务端 100% 前置校验）</h2>
 * <ul>
 *   <li>普通模式（devMode=false）下，所有命令必须先在 Minecraft 服务端完成解析与
 *       白名单校验；不在白名单内的命令、带管道/重定向/命令替换等 Shell 元字符的
 *       命令、以及越界的参数都会在这里被直接拒绝，<b>绝不会进入客户端命令队列</b>。</li>
 *   <li>只允许只读或低危能力：{@code dumpsys} 的少量安全服务/`-l`、
 *       {@code settings get}、{@code getprop}、{@code pm list packages}、
 *       {@code screencap -p} 等。</li>
 *   <li>校验通过后，服务端下发的是结构化字段：规范二进制名（如 {@code dumpsys}）、
 *       固定选项列表（fixedArgs）与用户参数列表（userArgs）。客户端只按固定表把
 *       二进制名机械映射为 {@code /system/bin/<name>} 绝对路径，并在固定选项与用户
 *       参数之间插入 {@code --}，不做任何安全策略判断——因为策略已经在服务端完成。</li>
 *   <li>参数白名单使用严格字符集且拒绝以 {@code -} 开头的用户参数，防止把参数当成
 *       新选项注入（例如伪造 {@code --help} / {@code -x} 等），与客户端的 {@code --}
 *       分隔符形成双重防护。</li>
 *   <li>作者模式（devMode=true）跳过本白名单，但由调用方在入队前向所有在线玩家广播
 *       红色警告；客户端仅在服务端明确标记 devMode=true 时才使用 {@code /system/bin/sh -c}。</li>
 * </ul>
 */
public final class ShellCommandPolicy {
    public static final int MAX_COMMAND_CHARS = 4096;
    public static final int MAX_NORMAL_COMMAND_CHARS = 512;
    private static final int MAX_ARG_CHARS = 128;
    private static final int MAX_PATH_CHARS = 200;

    /** 普通模式只允许出现的安全字符：字母数字与少量路径/参数符号，禁止一切 Shell 元字符。 */
    private static final Pattern SAFE_NORMAL_COMMAND = Pattern.compile("[A-Za-z0-9_./:@+=\\- ]+");
    private static final Pattern SAFE_KEY = Pattern.compile("[A-Za-z0-9_.\\-]{1," + MAX_ARG_CHARS + "}");
    private static final Pattern SAFE_PATH = Pattern.compile("[A-Za-z0-9_./\\-]{1," + MAX_PATH_CHARS + "}");
    private static final Pattern SAFE_PACKAGE_FILTER =
            Pattern.compile("[A-Za-z0-9_.\\-]{1," + MAX_ARG_CHARS + "}");

    /** dumpsys 仅允许查询这些只读系统服务（不含任何会触发状态变更的子命令）。 */
    private static final Set<String> DUMPSYS_SERVICES = Set.of(
            "battery",
            "batteryproperties",
            "power",
            "display",
            "wifi",
            "audio",
            "bluetooth_manager",
            "location",
            "connectivity",
            "telephony.registry",
            "meminfo",
            "cpuinfo",
            "diskstats",
            "sensorservice",
            "usagestats",
            "activity",
            "window"
    );

    private static final Set<String> SETTINGS_NAMESPACES = Set.of("system", "secure", "global");
    private static final Set<String> PM_LIST_PACKAGES_FLAGS = Set.of("-3", "-s", "-f");

    private ShellCommandPolicy() {
        throw new AssertionError("No instances");
    }

    /**
     * 服务端校验通过后的结构化执行计划。
     *
     * @param binary    规范二进制名（客户端必须通过固定表映射到系统绝对路径）
     * @param fixedArgs 服务端确认的固定子命令/选项（不可由用户自由拼接）
     * @param userArgs  经过服务端字符集与范围校验的用户参数
     * @param command   原始展示命令（用于日志/反馈，不用于客户端普通模式执行）
     */
    public record ShellPlan(
            String binary,
            List<String> fixedArgs,
            List<String> userArgs,
            String command
    ) {
        public ShellPlan {
            if (binary == null || binary.isBlank()) {
                throw new IllegalArgumentException("binary must not be blank");
            }
            fixedArgs = List.copyOf(fixedArgs == null ? List.of() : fixedArgs);
            userArgs = List.copyOf(userArgs == null ? List.of() : userArgs);
            command = command == null ? "" : command;
        }
    }

    /**
     * 白名单校验结果。
     */
    public record Evaluation(boolean allowed, ShellPlan plan, String error) {
        public static Evaluation allow(ShellPlan plan) {
            return new Evaluation(true, plan, null);
        }

        public static Evaluation reject(String error) {
            return new Evaluation(false, null, error);
        }
    }

    /**
     * 校验普通模式（devMode=false）命令；不通过时调用方必须直接拒绝，绝不可入队。
     */
    public static Evaluation evaluateNormal(String rawCommand) {
        if (rawCommand == null || rawCommand.isBlank()) {
            return Evaluation.reject("empty_command");
        }
        String command = rawCommand.trim();
        if (command.length() > MAX_NORMAL_COMMAND_CHARS) {
            return Evaluation.reject("command_too_long");
        }
        // 整条命令先经过严格字符白名单：分号、管道、重定向、$()、反引号、引号、通配符、
        // 换行等全部直接拒绝，从源头上杜绝 Shell 语法与参数注入进入普通模式通道。
        if (!SAFE_NORMAL_COMMAND.matcher(command).matches()) {
            return Evaluation.reject("shell_metacharacter_not_allowed");
        }

        String[] tokens = command.split(" +");
        if (tokens.length == 0 || tokens[0].isEmpty()) {
            return Evaluation.reject("empty_command");
        }
        String bin = tokens[0].toLowerCase(Locale.ROOT);
        return switch (bin) {
            case "dumpsys" -> evaluateDumpsys(tokens, command);
            case "settings" -> evaluateSettings(tokens, command);
            case "getprop" -> evaluateGetprop(tokens, command);
            case "pm" -> evaluatePm(tokens, command);
            case "screencap" -> evaluateScreencap(tokens, command);
            default -> Evaluation.reject("command_not_allowed");
        };
    }

    private static Evaluation evaluateDumpsys(String[] tokens, String command) {
        // 仅允许 dumpsys -l 或 dumpsys <白名单只读服务>，不允许任何额外自由参数。
        if (tokens.length != 2) {
            return Evaluation.reject("dumpsys_arguments_not_allowed");
        }
        String service = tokens[1];
        if ("-l".equals(service)) {
            return Evaluation.allow(new ShellPlan("dumpsys", List.of("-l"), List.of(), command));
        }
        if (!DUMPSYS_SERVICES.contains(service)) {
            return Evaluation.reject("dumpsys_service_not_allowed");
        }
        return Evaluation.allow(new ShellPlan("dumpsys", List.of(service), List.of(), command));
    }

    private static Evaluation evaluateSettings(String[] tokens, String command) {
        // 只允许 settings get <namespace> <key>，禁止 put/delete/reset 等写操作。
        if (tokens.length != 4 || !"get".equals(tokens[1])) {
            return Evaluation.reject("settings_command_not_allowed");
        }
        String namespace = tokens[2];
        String key = tokens[3];
        if (!SETTINGS_NAMESPACES.contains(namespace)) {
            return Evaluation.reject("settings_namespace_not_allowed");
        }
        if (!isSafeUserArg(key)) {
            return Evaluation.reject("settings_key_not_allowed");
        }
        // Android 的 /system/bin/settings 命令解析器不接受 "--"（会把 -- 当成 namespace），
        // 因此这里把服务端已校验的 "get <namespace> <key>" 放入 userArgs，fixedArgs 留空；
        // 客户端不会在中间插入 "--"，而所有字段仍是服务端白名单校验后的结构化令牌。
        return Evaluation.allow(new ShellPlan(
                "settings",
                List.of(),
                List.of("get", namespace, key),
                command
        ));
    }

    private static Evaluation evaluateGetprop(String[] tokens, String command) {
        // getprop 无参数表示读取全部属性；带参数时只允许读取单个合法属性名。
        if (tokens.length == 1) {
            return Evaluation.allow(new ShellPlan("getprop", List.of(), List.of(), command));
        }
        if (tokens.length != 2) {
            return Evaluation.reject("getprop_arguments_not_allowed");
        }
        String property = tokens[1];
        if (!isSafeUserArg(property)) {
            return Evaluation.reject("getprop_property_not_allowed");
        }
        return Evaluation.allow(new ShellPlan("getprop", List.of(), List.of(property), command));
    }

    private static Evaluation evaluatePm(String[] tokens, String command) {
        // 只允许 pm list packages（可选 -3/-s/-f 只读过滤与单个包名过滤参数）。
        if (tokens.length < 3 || !"list".equals(tokens[1]) || !"packages".equals(tokens[2])) {
            return Evaluation.reject("pm_command_not_allowed");
        }
        List<String> fixed = new ArrayList<>();
        fixed.add("list");
        fixed.add("packages");
        List<String> user = new ArrayList<>();
        if (tokens.length == 4) {
            if (PM_LIST_PACKAGES_FLAGS.contains(tokens[3])) {
                fixed.add(tokens[3]);
            } else if (isSafePackageFilter(tokens[3])) {
                user.add(tokens[3]);
            } else {
                return Evaluation.reject("pm_arguments_not_allowed");
            }
        } else if (tokens.length == 5) {
            if (!PM_LIST_PACKAGES_FLAGS.contains(tokens[3]) || !isSafePackageFilter(tokens[4])) {
                return Evaluation.reject("pm_arguments_not_allowed");
            }
            fixed.add(tokens[3]);
            user.add(tokens[4]);
        } else if (tokens.length != 3) {
            return Evaluation.reject("pm_arguments_not_allowed");
        }
        return Evaluation.allow(new ShellPlan("pm", fixed, user, command));
    }

    private static Evaluation evaluateScreencap(String[] tokens, String command) {
        // 只允许 screencap -p（输出 PNG），可选一个受限路径参数；拒绝其他参数。
        if (tokens.length < 2 || tokens.length > 3 || !"-p".equals(tokens[1])) {
            return Evaluation.reject("screencap_arguments_not_allowed");
        }
        List<String> fixed = List.of("-p");
        if (tokens.length == 2) {
            return Evaluation.allow(new ShellPlan("screencap", fixed, List.of(), command));
        }
        String path = tokens[2];
        if (!SAFE_PATH.matcher(path).matches()
                || path.startsWith("-")
                || path.contains("..")) {
            return Evaluation.reject("screencap_path_not_allowed");
        }
        return Evaluation.allow(new ShellPlan("screencap", fixed, List.of(path), command));
    }

    private static boolean isSafeUserArg(String value) {
        return value != null
                && !value.isEmpty()
                && !value.startsWith("-")
                && SAFE_KEY.matcher(value).matches();
    }

    private static boolean isSafePackageFilter(String value) {
        return value != null
                && !value.isEmpty()
                && !value.startsWith("-")
                && SAFE_PACKAGE_FILTER.matcher(value).matches();
    }

    /**
     * 把结构化计划转换为 JSON 负载字段（普通模式）。
     */
    public static java.util.Map<String, Object> toPayload(ShellPlan plan, boolean devMode) {
        java.util.Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("command", plan.command());
        payload.put("devMode", devMode);
        payload.put("binary", plan.binary());
        payload.put("fixedArgs", plan.fixedArgs());
        payload.put("userArgs", plan.userArgs());
        return Collections.unmodifiableMap(payload);
    }
}
