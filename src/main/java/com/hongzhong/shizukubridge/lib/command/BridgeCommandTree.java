package com.hongzhong.shizukubridge.lib.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;

/**
 * 平台无关的指令树注册工具，客户端与服务端共用同一套子指令。
 */
public final class BridgeCommandTree {
    public static final String ROOT_COMMAND = "shizukubridge";
    public static final String ROOT_ALIAS = "sbl";

    private BridgeCommandTree() {
        throw new AssertionError("No instances");
    }

    public interface SourceAdapter<S> {
        void info(S source, String message);

        void success(S source, String message);

        void error(S source, String message);

        boolean canUse(S source);
    }

    /**
     * 注册客户端基础指令；tts/notify/shell/dev 等涉及设备命令与作者模式的指令只在
     * 服务端指令树中真正注册执行器，客户端树只放无执行器的转发占位节点。
     *
     * <p>Fabric 客户端命令系统会在发送到服务端前先用客户端命令树解析指令。
     * 如果客户端树只有根指令 /shizukubridge 与 /sbl、却没有这些子节点，输入
     * /sbl tts ... 时客户端解析会在根指令末尾抛出 dispatcherUnknownArgument，
     * 该异常不会被 Fabric 忽略，导致指令根本不会转发到服务端。占位节点只负责让
     * 语法解析完整通过且没有本地 executor，Brigadier 随后抛出
     * dispatcherUnknownCommand，Fabric 会忽略它并把原命令发送给 Minecraft 服务端，
     * 由服务端指令树完成真正的权限、白名单与作者模式校验，因此不会绕过服务端。</p>
     */
    public static <S> void register(CommandDispatcher<S> dispatcher, SourceAdapter<S> adapter) {
        register(dispatcher, adapter, false);
    }

    public static <S> void register(
            CommandDispatcher<S> dispatcher,
            SourceAdapter<S> adapter,
            boolean includeServerOperations
    ) {
        LiteralArgumentBuilder<S> rootBuilder = LiteralArgumentBuilder.<S>literal(ROOT_COMMAND)
                        .requires(adapter::canUse)
                        .then(LiteralArgumentBuilder.<S>literal("status")
                                .executes(ctx -> BridgeTestActions.status(feedback(ctx.getSource(), adapter))))
                        .then(LiteralArgumentBuilder.<S>literal("version")
                                .executes(ctx -> BridgeTestActions.version(feedback(ctx.getSource(), adapter))))
                        .then(LiteralArgumentBuilder.<S>literal("hello")
                                .executes(ctx -> BridgeTestActions.hello(feedback(ctx.getSource(), adapter))))
                        .then(LiteralArgumentBuilder.<S>literal("request")
                                .then(RequiredArgumentBuilder.<S, String>argument("path", StringArgumentType.string())
                                        .executes(ctx -> BridgeTestActions.request(
                                                feedback(ctx.getSource(), adapter),
                                                StringArgumentType.getString(ctx, "path"),
                                                "{}"
                                        ))
                                        .then(RequiredArgumentBuilder.<S, String>argument(
                                                        "body",
                                                        StringArgumentType.greedyString()
                                                )
                                                .executes(ctx -> BridgeTestActions.request(
                                                        feedback(ctx.getSource(), adapter),
                                                        StringArgumentType.getString(ctx, "path"),
                                                        StringArgumentType.getString(ctx, "body")
                                                )))))
                        .then(LiteralArgumentBuilder.<S>literal("read")
                                .then(RequiredArgumentBuilder.<S, String>argument("path", StringArgumentType.string())
                                        .executes(ctx -> BridgeTestActions.readFile(
                                                feedback(ctx.getSource(), adapter),
                                                StringArgumentType.getString(ctx, "path")
                                        ))))
                        .then(LiteralArgumentBuilder.<S>literal("write")
                                .then(RequiredArgumentBuilder.<S, String>argument("path", StringArgumentType.string())
                                        .then(RequiredArgumentBuilder.<S, String>argument(
                                                        "content",
                                                        StringArgumentType.greedyString()
                                                )
                                                .executes(ctx -> BridgeTestActions.writeFile(
                                                        feedback(ctx.getSource(), adapter),
                                                        StringArgumentType.getString(ctx, "path"),
                                                        StringArgumentType.getString(ctx, "content")
                                                )))))
                        .then(LiteralArgumentBuilder.<S>literal("sound")
                                .then(RequiredArgumentBuilder.<S, String>argument(
                                                "soundId",
                                                StringArgumentType.string()
                                        )
                                        .executes(ctx -> BridgeTestActions.playSound(
                                                feedback(ctx.getSource(), adapter),
                                                StringArgumentType.getString(ctx, "soundId")
                                        ))))
                        .then(LiteralArgumentBuilder.<S>literal("vibrate")
                                .executes(ctx -> BridgeTestActions.vibrate(
                                        feedback(ctx.getSource(), adapter),
                                        200
                                ))
                                .then(RequiredArgumentBuilder.<S, Integer>argument(
                                                "milliseconds",
                                                IntegerArgumentType.integer(0, 60_000)
                                        )
                                        .executes(ctx -> BridgeTestActions.vibrate(
                                                feedback(ctx.getSource(), adapter),
                                                IntegerArgumentType.getInteger(ctx, "milliseconds")
                                        ))))
                        .then(LiteralArgumentBuilder.<S>literal("start")
                                .executes(ctx -> BridgeTestActions.start(feedback(ctx.getSource(), adapter))))
                        .then(LiteralArgumentBuilder.<S>literal("stop")
                                .executes(ctx -> BridgeTestActions.stop(feedback(ctx.getSource(), adapter))))
                        .then(LiteralArgumentBuilder.<S>literal("restart")
                                .executes(ctx -> BridgeTestActions.restart(feedback(ctx.getSource(), adapter))))
                        .then(LiteralArgumentBuilder.<S>literal("token")
                                .executes(ctx -> BridgeTestActions.tokenStatus(feedback(ctx.getSource(), adapter)))
                                .then(LiteralArgumentBuilder.<S>literal("status")
                                        .executes(ctx -> BridgeTestActions.tokenStatus(
                                                feedback(ctx.getSource(), adapter)
                                        )))
                                .then(LiteralArgumentBuilder.<S>literal("set")
                                        .then(RequiredArgumentBuilder.<S, String>argument(
                                                        "token",
                                                        StringArgumentType.string()
                                                )
                                                .executes(ctx -> BridgeTestActions.tokenSet(
                                                        feedback(ctx.getSource(), adapter),
                                                        StringArgumentType.getString(ctx, "token")
                                                ))))
                                .then(LiteralArgumentBuilder.<S>literal("clear")
                                        .executes(ctx -> BridgeTestActions.tokenClear(
                                                feedback(ctx.getSource(), adapter)
                                        ))))
                        .then(LiteralArgumentBuilder.<S>literal("selftest")
                                .executes(ctx -> BridgeTestActions.selfTest(
                                        feedback(ctx.getSource(), adapter),
                                        null
                                ))
                                .then(RequiredArgumentBuilder.<S, String>argument(
                                                "token",
                                                StringArgumentType.string()
                                        )
                                        .executes(ctx -> BridgeTestActions.selfTest(
                                                feedback(ctx.getSource(), adapter),
                                                StringArgumentType.getString(ctx, "token")
                                        ))));

        if (includeServerOperations) {
            // 以下指令仅在服务端指令树注册，所有安全判定（Shell 白名单/作者模式）均在服务端完成。
            // 注意：options 分支与直接参数分支必须分别 then 到 tts/notify 节点上，
            // 不能把直接参数分支误挂到 options 字面量节点下。
            LiteralArgumentBuilder<S> ttsOptions = LiteralArgumentBuilder.<S>literal("options")
                    .then(RequiredArgumentBuilder.<S, Double>argument(
                                    "rate",
                                    DoubleArgumentType.doubleArg(0.1, 4.0)
                            )
                            .then(RequiredArgumentBuilder.<S, Double>argument(
                                            "pitch",
                                            DoubleArgumentType.doubleArg(0.1, 4.0)
                                    )
                                    .then(RequiredArgumentBuilder.<S, Double>argument(
                                                    "volume",
                                                    DoubleArgumentType.doubleArg(0.0, 1.0)
                                            )
                                            .then(RequiredArgumentBuilder.<S, String>argument(
                                                            "text",
                                                            StringArgumentType.greedyString()
                                                    )
                                                    .executes(ctx -> BridgeTestActions.tts(
                                                            feedback(ctx.getSource(), adapter),
                                                            StringArgumentType.getString(ctx, "text"),
                                                            DoubleArgumentType.getDouble(ctx, "rate"),
                                                            DoubleArgumentType.getDouble(ctx, "pitch"),
                                                            DoubleArgumentType.getDouble(ctx, "volume")
                                                    ))))));

            // 省略正文时默认用标题作为正文，支持 /sbl notify "标题"
            LiteralArgumentBuilder<S> notifyOptions = LiteralArgumentBuilder.<S>literal("options")
                    .then(RequiredArgumentBuilder.<S, String>argument(
                                    "priority",
                                    StringArgumentType.word()
                            )
                            .then(RequiredArgumentBuilder.<S, String>argument(
                                            "sound",
                                            StringArgumentType.string()
                                    )
                                    .then(RequiredArgumentBuilder.<S, String>argument(
                                                    "title",
                                                    StringArgumentType.string()
                                            )
                                            .executes(ctx -> BridgeTestActions.notify(
                                                    feedback(ctx.getSource(), adapter),
                                                    StringArgumentType.getString(ctx, "title"),
                                                    StringArgumentType.getString(ctx, "title"),
                                                    StringArgumentType.getString(ctx, "priority"),
                                                    StringArgumentType.getString(ctx, "sound")
                                            ))
                                            .then(RequiredArgumentBuilder.<S, String>argument(
                                                            "content",
                                                            StringArgumentType.greedyString()
                                                    )
                                                    .executes(ctx -> BridgeTestActions.notify(
                                                            feedback(ctx.getSource(), adapter),
                                                            StringArgumentType.getString(ctx, "title"),
                                                            StringArgumentType.getString(ctx, "content"),
                                                            StringArgumentType.getString(ctx, "priority"),
                                                            StringArgumentType.getString(ctx, "sound")
                                                    ))))));

            rootBuilder
                    .then(LiteralArgumentBuilder.<S>literal("tts")
                            .then(ttsOptions)
                            .then(RequiredArgumentBuilder.<S, String>argument(
                                            "text",
                                            StringArgumentType.greedyString()
                                    )
                                    .executes(ctx -> BridgeTestActions.tts(
                                            feedback(ctx.getSource(), adapter),
                                            StringArgumentType.getString(ctx, "text"),
                                            1.0,
                                            1.0,
                                            1.0
                                    ))))
                    .then(LiteralArgumentBuilder.<S>literal("notify")
                            .then(notifyOptions)
                            .then(RequiredArgumentBuilder.<S, String>argument(
                                            "title",
                                            StringArgumentType.string()
                                    )
                                    // 省略正文时默认用标题作为正文，支持 /sbl notify "标题"
                                    .executes(ctx -> BridgeTestActions.notify(
                                            feedback(ctx.getSource(), adapter),
                                            StringArgumentType.getString(ctx, "title"),
                                            StringArgumentType.getString(ctx, "title"),
                                            "default",
                                            ""
                                    ))
                                    .then(RequiredArgumentBuilder.<S, String>argument(
                                                    "content",
                                                    StringArgumentType.greedyString()
                                            )
                                            .executes(ctx -> BridgeTestActions.notify(
                                                    feedback(ctx.getSource(), adapter),
                                                    StringArgumentType.getString(ctx, "title"),
                                                    StringArgumentType.getString(ctx, "content"),
                                                    "default",
                                                    ""
                                            )))))
                    .then(LiteralArgumentBuilder.<S>literal("shell")
                            .then(RequiredArgumentBuilder.<S, String>argument(
                                            "command",
                                            StringArgumentType.greedyString()
                                    )
                                    .executes(ctx -> BridgeTestActions.shell(
                                            feedback(ctx.getSource(), adapter),
                                            StringArgumentType.getString(ctx, "command")
                                    ))))
                    .then(LiteralArgumentBuilder.<S>literal("dev")
                            .then(LiteralArgumentBuilder.<S>literal("unlock")
                                    .then(RequiredArgumentBuilder.<S, String>argument(
                                                    "password",
                                                    StringArgumentType.string()
                                            )
                                            .executes(ctx -> BridgeTestActions.devUnlock(
                                                    feedback(ctx.getSource(), adapter),
                                                    StringArgumentType.getString(ctx, "password")
                                            ))))
                            .then(LiteralArgumentBuilder.<S>literal("status")
                                    .executes(ctx -> BridgeTestActions.devStatus(
                                            feedback(ctx.getSource(), adapter)
                                    )))
                            .then(LiteralArgumentBuilder.<S>literal("lock")
                                    .executes(ctx -> BridgeTestActions.devLock(
                                            feedback(ctx.getSource(), adapter)
                                    ))));
        } else {
            // 客户端树转发占位节点：只提供与服务端匹配的语法结构且不挂任何 executes。
            // 参数名复用服务端顶层参数名，使 Fabric 合并补全树时按名称合并且不会产生
            // 多余的参数提示；执行时 Brigadier 因无 executor 抛出 dispatcherUnknownCommand，
            // Fabric 会忽略并把命令原样转发给 Minecraft 服务端。
            addGreedyForwardingPlaceholder(rootBuilder, "tts", "text");
            addGreedyForwardingPlaceholder(rootBuilder, "notify", "title");
            addGreedyForwardingPlaceholder(rootBuilder, "shell", "command");
            rootBuilder.then(LiteralArgumentBuilder.<S>literal("dev")
                    .then(LiteralArgumentBuilder.<S>literal("unlock")
                            .then(RequiredArgumentBuilder.<S, String>argument(
                                    "password",
                                    StringArgumentType.string()
                            )))
                    .then(LiteralArgumentBuilder.<S>literal("status"))
                    .then(LiteralArgumentBuilder.<S>literal("lock")));
        }

        LiteralCommandNode<S> root = dispatcher.register(rootBuilder);

        dispatcher.register(
                LiteralArgumentBuilder.<S>literal(ROOT_ALIAS)
                        .requires(adapter::canUse)
                        .redirect(root)
        );
    }

    private static <S> void addGreedyForwardingPlaceholder(
            LiteralArgumentBuilder<S> rootBuilder,
            String literalName,
            String argumentName
    ) {
        // 故意不调用 .executes(...) / .redirect(...)：客户端仅解析不执行，
        // 命令最终交回服务端指令树，由服务端完成 100% 权限与安全校验。
        rootBuilder.then(
                LiteralArgumentBuilder.<S>literal(literalName)
                        .then(RequiredArgumentBuilder.<S, String>argument(
                                argumentName,
                                StringArgumentType.greedyString()
                        ))
        );
    }

    private static <S> BridgeTestActions.Feedback feedback(S source, SourceAdapter<S> adapter) {
        return new BridgeTestActions.Feedback() {
            @Override
            public void info(String message) {
                adapter.info(source, message);
            }

            @Override
            public void success(String message) {
                adapter.success(source, message);
            }

            @Override
            public void error(String message) {
                adapter.error(source, message);
            }
        };
    }
}
