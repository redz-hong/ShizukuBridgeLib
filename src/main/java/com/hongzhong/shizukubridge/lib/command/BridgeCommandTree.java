package com.hongzhong.shizukubridge.lib.command;

import com.mojang.brigadier.CommandDispatcher;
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

    public static <S> void register(CommandDispatcher<S> dispatcher, SourceAdapter<S> adapter) {
        LiteralCommandNode<S> root = dispatcher.register(
                LiteralArgumentBuilder.<S>literal(ROOT_COMMAND)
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
                                        ))))
        );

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
