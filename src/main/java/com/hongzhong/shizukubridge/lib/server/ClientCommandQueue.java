package com.hongzhong.shizukubridge.lib.server;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 服务端待 Android 客户端执行的内存命令队列。
 *
 * <p>ShizukuBridgeLib 运行在 Minecraft 进程中，无法直接访问 Android 硬件；游戏内测试指令
 * 与 HTTPS 接口产生的设备动作先入队，由 ShizukuBridge Android 客户端通过
 * {@code POST /api/commands/poll} 拉取执行，再通过 {@code POST /api/commands/result}
 * 回传结果。队列只保存在内存中，不写入任何客户端或服务端持久化数据。</p>
 */
public final class ClientCommandQueue {
    public static final String ACTION_VIBRATE = "vibrate";
    public static final String ACTION_PLAY_SYSTEM_SOUND = "playSystemSound";
    public static final String ACTION_TTS = "tts";
    public static final String ACTION_NOTIFY = "notify";
    public static final String ACTION_SHELL = "shell";

    public static final int MAX_PENDING_COMMANDS = 64;
    public static final int MAX_COMMANDS_PER_POLL = 16;

    /** 单条 TTS 文本上限（超出截断），避免滥用长文本与超大 JSON 负载。 */
    public static final int MAX_TTS_TEXT_CHARS = 500;
    /** 通知标题/正文上限（超出截断）。 */
    public static final int MAX_NOTIFY_TITLE_CHARS = 100;
    public static final int MAX_NOTIFY_TEXT_CHARS = 500;
    /** 作者模式任意命令长度上限。 */
    public static final int MAX_SHELL_COMMAND_CHARS = 4096;
    /** 回传 stdout/stderr 的长度上限。 */
    public static final int MAX_STDOUT_CHARS = 8192;
    public static final int MAX_STDERR_CHARS = 8192;

    private static final long COMMAND_TTL_MILLIS = 60_000L;
    private static final long DELIVERY_LEASE_MILLIS = 15_000L;
    private static final int MAX_RECENT_RESULTS = 32;
    private static final int MAX_DETAIL_CHARS = 256;

    /**
     * 下发给客户端的命令。
     */
    public record Command(
            String id,
            String action,
            Map<String, Object> payload,
            long createdAtMillis
    ) {
        public Command {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("command id must not be blank");
            }
            if (action == null || action.isBlank()) {
                throw new IllegalArgumentException("command action must not be blank");
            }
            payload = payload == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(payload));
        }

        /**
         * 转换为 HTTPS JSON 响应中的命令对象。
         */
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", id);
            // action 为任务类型（vibrate/playSystemSound/tts/notify/shell）；
            // taskType 作为同一语义的显式别名字段，便于客户端按类型分发。
            map.put("action", action);
            map.put("taskType", action);
            map.put("payload", payload);
            map.put("createdAtMillis", createdAtMillis);
            return map;
        }
    }

    /**
     * 客户端回传的命令执行结果。
     */
    public record CommandResult(
            String id,
            String action,
            boolean ok,
            int status,
            String detail,
            long durationMs,
            long completedAtMillis,
            String stdout,
            String stderr,
            Integer exitCode
    ) {
        public CommandResult {
            detail = normalizeDetail(detail);
            stdout = normalizeOutput(stdout, MAX_STDOUT_CHARS);
            stderr = normalizeOutput(stderr, MAX_STDERR_CHARS);
            durationMs = Math.max(0L, durationMs);
        }

        /** 向后兼容的旧构造器（无结构化 stdout/stderr/exitCode）。 */
        public CommandResult(
                String id,
                String action,
                boolean ok,
                int status,
                String detail,
                long durationMs,
                long completedAtMillis
        ) {
            this(id, action, ok, status, detail, durationMs, completedAtMillis,
                    "", "", null);
        }
    }

    private static final class QueuedCommand {
        private final Command command;
        private long deliveredAtMillis;
        private int attempts;

        private QueuedCommand(Command command) {
            this.command = command;
        }
    }

    private final Object lock = new Object();
    private final LinkedHashMap<String, QueuedCommand> pending = new LinkedHashMap<>();
    private final LinkedHashMap<String, QueuedCommand> inFlight = new LinkedHashMap<>();
    private final LinkedHashMap<String, CommandResult> recentResults = new LinkedHashMap<>();
    private long sequence;

    /**
     * 把一条设备命令加入队列。
     *
     * @return 入队成功的命令；队列已满时返回 {@code null}
     */
    public Command enqueue(String action, Map<String, Object> payload) {
        if (action == null || action.isBlank()) {
            throw new IllegalArgumentException("command action must not be blank");
        }
        long now = System.currentTimeMillis();
        synchronized (lock) {
            pruneLocked(now);
            if (pending.size() + inFlight.size() >= MAX_PENDING_COMMANDS) {
                return null;
            }
            String id = "cmd-" + (++sequence);
            Command command = new Command(id, action.trim(), payload, now);
            pending.put(id, new QueuedCommand(command));
            return command;
        }
    }

    /**
     * 下发震动命令，由 ShizukuBridge Android 客户端执行。
     */
    public Command enqueueVibrate(long milliseconds) {
        if (milliseconds < 0L || milliseconds > 60_000L) {
            throw new IllegalArgumentException("milliseconds must be between 0 and 60000");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("milliseconds", milliseconds);
        return enqueue(ACTION_VIBRATE, payload);
    }

    /**
     * 下发系统提示音命令，由 ShizukuBridge Android 客户端执行。
     */
    public Command enqueuePlaySystemSound(String soundId) {
        if (soundId == null || soundId.isBlank()) {
            throw new IllegalArgumentException("soundId must not be blank");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("soundId", soundId.trim());
        return enqueue(ACTION_PLAY_SYSTEM_SOUND, payload);
    }

    /**
     * 下发 TTS 文本转语音命令（基础互动能力，不受 Shell 白名单限制）。
     * 文本在服务端先截断到 {@link #MAX_TTS_TEXT_CHARS}，客户端还会再做一次防御性截断。
     */
    public Command enqueueTts(String text, double rate, double pitch, double volume) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("tts text must not be blank");
        }
        if (!Double.isFinite(rate) || rate < 0.1 || rate > 4.0) {
            throw new IllegalArgumentException("rate must be between 0.1 and 4.0");
        }
        if (!Double.isFinite(pitch) || pitch < 0.1 || pitch > 4.0) {
            throw new IllegalArgumentException("pitch must be between 0.1 and 4.0");
        }
        if (!Double.isFinite(volume) || volume < 0.0 || volume > 1.0) {
            throw new IllegalArgumentException("volume must be between 0.0 and 1.0");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("text", truncate(text.trim(), MAX_TTS_TEXT_CHARS));
        payload.put("rate", rate);
        payload.put("pitch", pitch);
        payload.put("volume", volume);
        return enqueue(ACTION_TTS, payload);
    }

    /**
     * 下发自定义系统通知命令（基础互动能力，不受 Shell 白名单限制）。
     *
     * @param priority low / default / high（high 对应 Android IMPORTANCE_HIGH 高优先级通知）
     * @param sound    自定义提示音：空/default/notification/alarm/ringtone/none 或 content:// URI
     */
    public Command enqueueNotify(
            String title,
            String text,
            String channel,
            String priority,
            String sound
    ) {
        String safeTitle = truncate(
                title == null || title.isBlank() ? "ShizukuBridge" : title.trim(),
                MAX_NOTIFY_TITLE_CHARS
        );
        if (text == null) {
            throw new IllegalArgumentException("notify text must not be null");
        }
        String safeText = truncate(text, MAX_NOTIFY_TEXT_CHARS);
        String safeChannel = truncate(
                channel == null || channel.isBlank() ? "bridge" : channel.trim(),
                64
        );
        String safePriority = priority == null || priority.isBlank()
                ? "default"
                : priority.trim().toLowerCase(java.util.Locale.ROOT);
        if (!"low".equals(safePriority)
                && !"default".equals(safePriority)
                && !"high".equals(safePriority)) {
            throw new IllegalArgumentException("priority must be low/default/high");
        }
        String safeSound = truncate(sound == null ? "" : sound.trim(), 512);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", safeTitle);
        payload.put("text", safeText);
        payload.put("channel", safeChannel);
        payload.put("priority", safePriority);
        payload.put("sound", safeSound);
        return enqueue(ACTION_NOTIFY, payload);
    }

    /**
     * 下发 Shell 任务。
     *
     * <p>普通模式：负载由服务端校验后的结构化字段组成（binary/fixedArgs/userArgs），
     * 客户端机械映射绝对路径并插入 {@code --}，不自行判断命令是否合法。</p>
     * <p>作者模式：仅携带原始 command 与 devMode=true，由服务端在入队前完成全服红色警告。</p>
     */
    public Command enqueueShell(String rawCommand, ShellPlanPayload plan, boolean devMode) {
        if (rawCommand == null || rawCommand.isBlank()) {
            throw new IllegalArgumentException("shell command must not be blank");
        }
        String safeCommand = rawCommand.trim();
        if (safeCommand.length() > MAX_SHELL_COMMAND_CHARS) {
            throw new IllegalArgumentException("shell command too long");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("command", safeCommand);
        payload.put("devMode", devMode);
        if (!devMode) {
            if (plan == null) {
                throw new IllegalArgumentException("normal shell command requires validated plan");
            }
            payload.put("binary", plan.binary());
            payload.put("fixedArgs", plan.fixedArgs());
            payload.put("userArgs", plan.userArgs());
        }
        return enqueue(ACTION_SHELL, payload);
    }

    /**
     * 结构化普通命令计划（避免 server 包直接依赖 security 包类型）。
     */
    public record ShellPlanPayload(
            String binary,
            List<String> fixedArgs,
            List<String> userArgs
    ) {
        public ShellPlanPayload {
            fixedArgs = List.copyOf(fixedArgs == null ? List.of() : fixedArgs);
            userArgs = List.copyOf(userArgs == null ? List.of() : userArgs);
        }
    }

    /**
     * 客户端轮询：取出待执行命令并进入租约期。
     *
     * <p>如果在租约期内未收到结果，命令会重新变为待执行；超过 TTL 的命令会被丢弃。</p>
     */
    public List<Command> poll(int maxCommands) {
        return poll(maxCommands, true);
    }

    /**
     * 客户端轮询（携带当前服务端作者模式状态）。
     *
     * <p>当服务端 devMode 已被手动锁定/失效时，仍在队列中的作者模式 Shell 命令会被
     * 直接丢弃而不下发，确保 {@code /sbl dev lock} 后不会残留高危命令被执行。</p>
     */
    public List<Command> poll(int maxCommands, boolean devMode) {
        int limit = Math.max(1, Math.min(maxCommands, MAX_PENDING_COMMANDS));
        long now = System.currentTimeMillis();
        synchronized (lock) {
            pruneLocked(now);
            List<Command> commands = new ArrayList<>(Math.min(limit, pending.size()));
            Iterator<Map.Entry<String, QueuedCommand>> iterator = pending.entrySet().iterator();
            while (iterator.hasNext() && commands.size() < limit) {
                QueuedCommand queued = iterator.next().getValue();
                if (!devMode
                        && ACTION_SHELL.equals(queued.command.action())
                        && Boolean.TRUE.equals(queued.command.payload().get("devMode"))) {
                    // 作者模式已关闭：拒绝下发残留的作者模式命令。
                    iterator.remove();
                    continue;
                }
                iterator.remove();
                queued.deliveredAtMillis = now;
                queued.attempts++;
                inFlight.put(queued.command.id(), queued);
                commands.add(queued.command);
            }
            return commands;
        }
    }

    /**
     * 记录客户端回传的执行结果。
     *
     * <p>相同命令 ID 的重复回传按幂等处理，返回第一次记录的结果。</p>
     *
     * @return 已记录的结果；未知命令 ID 返回 {@code null}
     */
    public CommandResult complete(
            String id,
            boolean ok,
            int status,
            String detail,
            long durationMs
    ) {
        return complete(id, ok, status, detail, durationMs, null, null, null);
    }

    /**
     * 记录客户端回传的执行结果（支持结构化 stdout/stderr/exitCode）。
     */
    public CommandResult complete(
            String id,
            boolean ok,
            int status,
            String detail,
            long durationMs,
            String stdout,
            String stderr,
            Integer exitCode
    ) {
        if (id == null || id.isBlank()) {
            return null;
        }
        long now = System.currentTimeMillis();
        synchronized (lock) {
            pruneLocked(now);
            QueuedCommand queued = inFlight.remove(id);
            if (queued == null) {
                return recentResults.get(id);
            }
            CommandResult result = new CommandResult(
                    queued.command.id(),
                    queued.command.action(),
                    ok,
                    status,
                    detail,
                    durationMs,
                    now,
                    stdout,
                    stderr,
                    exitCode
            );
            recentResults.put(id, result);
            while (recentResults.size() > MAX_RECENT_RESULTS) {
                Iterator<String> iterator = recentResults.keySet().iterator();
                if (!iterator.hasNext()) {
                    break;
                }
                iterator.next();
                iterator.remove();
            }
            return result;
        }
    }

    public int pendingCount() {
        long now = System.currentTimeMillis();
        synchronized (lock) {
            pruneLocked(now);
            return pending.size();
        }
    }

    public int inFlightCount() {
        long now = System.currentTimeMillis();
        synchronized (lock) {
            pruneLocked(now);
            return inFlight.size();
        }
    }

    private void pruneLocked(long now) {
        Iterator<Map.Entry<String, QueuedCommand>> inFlightIterator = inFlight.entrySet().iterator();
        while (inFlightIterator.hasNext()) {
            Map.Entry<String, QueuedCommand> entry = inFlightIterator.next();
            QueuedCommand queued = entry.getValue();
            if (now - queued.deliveredAtMillis < DELIVERY_LEASE_MILLIS) {
                continue;
            }
            inFlightIterator.remove();
            if (now - queued.command.createdAtMillis() <= COMMAND_TTL_MILLIS) {
                queued.deliveredAtMillis = 0L;
                pending.put(entry.getKey(), queued);
            }
        }

        Iterator<Map.Entry<String, QueuedCommand>> pendingIterator = pending.entrySet().iterator();
        while (pendingIterator.hasNext()) {
            QueuedCommand queued = pendingIterator.next().getValue();
            if (now - queued.command.createdAtMillis() > COMMAND_TTL_MILLIS) {
                pendingIterator.remove();
            }
        }
    }

    private static String normalizeDetail(String detail) {
        return normalizeOutput(detail, MAX_DETAIL_CHARS);
    }

    private static String normalizeOutput(String value, int maxChars) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder safe = new StringBuilder(Math.min(value.length(), maxChars));
        int limit = Math.min(value.length(), maxChars);
        for (int i = 0; i < limit; i++) {
            char c = value.charAt(i);
            if (c == '\n' || c == '\t') {
                safe.append(c);
            } else if (c < 0x20 || c == 0x7f) {
                safe.append(' ');
            } else {
                safe.append(c);
            }
        }
        return safe.toString();
    }

    /** 按 Unicode 代码点安全截断，避免截断代理对导致 JSON 乱码。 */
    public static String truncate(String value, int maxChars) {
        if (value == null) {
            return "";
        }
        if (value.length() <= maxChars) {
            return value;
        }
        int end = maxChars;
        if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(0, end);
    }

    @Override
    public String toString() {
        synchronized (lock) {
            return "ClientCommandQueue{pending=" + pending.size()
                    + ", inFlight=" + inFlight.size()
                    + ", recentResults=" + recentResults.size() + '}';
        }
    }

    /**
     * 仅供内部检查使用：返回当前待执行命令快照（不改变队列状态）。
     */
    List<Command> snapshotPending() {
        synchronized (lock) {
            List<Command> copy = new ArrayList<>(pending.size());
            for (QueuedCommand queued : pending.values()) {
                copy.add(queued.command);
            }
            return Collections.unmodifiableList(copy);
        }
    }

    /**
     * 仅供内部检查使用：返回最近一次命令结果快照。
     */
    CommandResult snapshotLastResult() {
        synchronized (lock) {
            CommandResult last = null;
            for (CommandResult result : recentResults.values()) {
                last = result;
            }
            return last;
        }
    }

    static {
        Objects.requireNonNull(ACTION_VIBRATE);
        Objects.requireNonNull(ACTION_PLAY_SYSTEM_SOUND);
        Objects.requireNonNull(ACTION_TTS);
        Objects.requireNonNull(ACTION_NOTIFY);
        Objects.requireNonNull(ACTION_SHELL);
    }
}
