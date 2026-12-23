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

    public static final int MAX_PENDING_COMMANDS = 64;
    public static final int MAX_COMMANDS_PER_POLL = 16;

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
            map.put("action", action);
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
            long completedAtMillis
    ) {
        public CommandResult {
            detail = normalizeDetail(detail);
            durationMs = Math.max(0L, durationMs);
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
     * 客户端轮询：取出待执行命令并进入租约期。
     *
     * <p>如果在租约期内未收到结果，命令会重新变为待执行；超过 TTL 的命令会被丢弃。</p>
     */
    public List<Command> poll(int maxCommands) {
        int limit = Math.max(1, Math.min(maxCommands, MAX_PENDING_COMMANDS));
        long now = System.currentTimeMillis();
        synchronized (lock) {
            pruneLocked(now);
            List<Command> commands = new ArrayList<>(Math.min(limit, pending.size()));
            Iterator<Map.Entry<String, QueuedCommand>> iterator = pending.entrySet().iterator();
            while (iterator.hasNext() && commands.size() < limit) {
                QueuedCommand queued = iterator.next().getValue();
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
                    now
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
        if (detail == null || detail.isEmpty()) {
            return "";
        }
        StringBuilder safe = new StringBuilder(Math.min(detail.length(), MAX_DETAIL_CHARS));
        int limit = Math.min(detail.length(), MAX_DETAIL_CHARS);
        for (int i = 0; i < limit; i++) {
            char c = detail.charAt(i);
            safe.append(c < 0x20 || c == 0x7f ? ' ' : c);
        }
        return safe.toString();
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
    }
}
