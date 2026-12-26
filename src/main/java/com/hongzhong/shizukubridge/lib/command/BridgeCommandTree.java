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
     * 仅注册客户端可用的安全基础指令；tts/notify/shell/dev 等涉及设备命令与作者模式的
     * 指令只在服务端指令树中注册（单人游戏由集成服务端指令树提供），防止客户端指令树
     * 绕过 Minecraft 服务端的白名单与作者模式校验。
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
            rootBuilder
                    .then(LiteralArgumentBuilder.<S>literal("tts")
                            .then(LiteralArgumentBuilder.<S>literal("options")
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
                                                                    ))))))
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
                                            )))))
                    .then(LiteralArgumentBuilder.<S>literal("notify")
                            .then(LiteralArgumentBuilder.<S>literal("options")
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
                                                                    ))))))
                            .then(RequiredArgumentBuilder.<S, String>argument(
                                            "title",
                                            StringArgumentType.string()
                                    )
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
                                            ))))))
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
        }

        LiteralCommandNode<S> root = dispatcher.register(rootBuilder);

        dispatcher.register(
                LiteralArgumentBuilder.<S>literal(ROOT_ALIAS)
                        .requires(adapter::canUse)
                        .redirect(root)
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
