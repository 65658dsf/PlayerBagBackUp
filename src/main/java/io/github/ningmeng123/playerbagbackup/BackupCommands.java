package io.github.ningmeng123.playerbagbackup;

import static io.github.ningmeng123.playerbagbackup.PlayerBagBackUp.LOG;
import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

final class BackupCommands {
    static final int PERMISSION = 2;
    private final Supplier<BackupService> service;

    BackupCommands(Supplier<BackupService> service) {
        this.service = service;
    }

    void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var root = literal("bbu").requires(s -> s.hasPermission(PERMISSION)).executes(this::help)
                .then(literal("help").executes(this::help))
                .then(literal("reload").executes(c -> changeInterval(c, true)))
                .then(literal("interval").executes(this::showInterval)
                        .then(argument("minutes", IntegerArgumentType.integer(0))
                                .executes(c -> changeInterval(c, false))))
                .then(literal("all").executes(this::all))
                .then(literal("list").then(names().executes(c -> list(c, 1))
                        .then(pageArgument().executes(c -> list(c, IntegerArgumentType.getInteger(c, "page"))))))
                .then(literal("delete").then(names().then(argument("time", StringArgumentType.word())
                        .suggests(this::times).executes(this::warnDelete)
                        .then(literal("confirm").executes(this::delete)))))
                .then(literal("player").then(actions()))
                .then(actions());
        dispatcher.register(root);
        dispatcher.register(literal("bbui").requires(s -> s.hasPermission(PERMISSION))
                .executes(c -> open(c, c.getSource().getPlayerOrException().getGameProfile().getName(), 1))
                .then(names().executes(c -> open(c, name(c), 1))
                        .then(pageArgument().executes(c -> open(c, name(c), IntegerArgumentType.getInteger(c, "page"))))));
    }

    private RequiredArgumentBuilder<CommandSourceStack, Integer> pageArgument() {
        return argument("page", IntegerArgumentType.integer(1));
    }

    private RequiredArgumentBuilder<CommandSourceStack, String> actions() {
        // The original yyyy-MM-dd-HH:mm:ss syntax includes ':' which Brigadier's word() rejects.
        return names().executes(this::backup).then(argument("timeAndTarget", StringArgumentType.greedyString())
                .suggests(this::times).executes(this::restore));
    }

    private RequiredArgumentBuilder<CommandSourceStack, String> names() {
        return argument("username", StringArgumentType.word()).suggests((c, b) -> {
            var names = new ArrayList<>(c.getSource().getOnlinePlayerNames());
            return service.get().knownNames().exceptionally(e -> java.util.List.of()).thenCompose(known -> {
                names.addAll(known);
                return SharedSuggestionProvider.suggest(names.stream().distinct(), b);
            });
        });
    }

    private CompletableFuture<Suggestions> times(CommandContext<CommandSourceStack> c, SuggestionsBuilder b) {
        int blank = b.getRemaining().indexOf(' ');
        if (blank >= 0) return SharedSuggestionProvider.suggest(c.getSource().getOnlinePlayerNames(),
                b.createOffset(b.getStart() + blank + 1));
        var backups = service.get();
        return backups.resolve(name(c)).thenCompose(owner -> backups.page(owner, 1, 45))
                .thenCompose(page -> SharedSuggestionProvider.suggest(page.ids(), b)).exceptionally(ex -> b.build());
    }

    private static String name(CommandContext<CommandSourceStack> c) {
        return StringArgumentType.getString(c, "username");
    }

    private int help(CommandContext<CommandSourceStack> c) {
        c.getSource().sendSuccess(() -> Component.literal("""
                PlayerBagBackUp  ·  管理员命令
                /bbu <玩家名>  立即备份
                /bbu all  备份所有在线玩家
                /bbui <玩家名> [页]  浏览、编辑、恢复或删除
                /bbu list <玩家名> [页]  列出备份时间
                /bbu <玩家名> <时间> [目标玩家名]  恢复背包、经验和生存状态
                /bbu delete <玩家名> <时间> confirm  手动删除
                /bbu interval [分钟]  查看或设置自动备份间隔，0 表示关闭
                /bbu reload  重载定时间隔
                玩家名与子命令重名时，使用 /bbu player <玩家名>"""), false);
        return 1;
    }

    private int showInterval(CommandContext<CommandSourceStack> c) {
        int minutes = service.get().intervalMinutes();
        c.getSource().sendSuccess(() -> Component.literal(minutes == 0 ? "自动备份已关闭。" :
                "当前每 " + minutes + " 分钟自动备份一次。"), false);
        return 1;
    }

    private int changeInterval(CommandContext<CommandSourceStack> c, boolean reload) {
        var backups = service.get();
        try {
            if (reload) backups.reload();
            else backups.setInterval(IntegerArgumentType.getInteger(c, "minutes"));
            int minutes = backups.intervalMinutes();
            c.getSource().sendSuccess(() -> Component.literal(minutes == 0 ? "已关闭自动备份。" :
                    "已设置为每 " + minutes + " 分钟自动备份一次，从现在开始计时。"), false);
            return 1;
        } catch (IOException | IllegalArgumentException ex) {
            LOG.error("更新自动备份间隔失败", ex);
            c.getSource().sendFailure(Component.literal("更新失败，原备份间隔和倒计时保持不变。请检查配置文件和服务端日志。"));
            return 0;
        }
    }

    private int backup(CommandContext<CommandSourceStack> c) {
        var source = c.getSource();
        ServerPlayer player = source.getServer().getPlayerList().getPlayerByName(name(c));
        if (player == null) return offline(source, name(c));
        String username = player.getGameProfile().getName();
        return report(source, service.get().backup(player, "manual").thenApply(id -> "已备份 " + username + "，时间 " + id));
    }

    private int all(CommandContext<CommandSourceStack> c) {
        var jobs = c.getSource().getServer().getPlayerList().getPlayers().stream()
                .map(p -> service.get().backup(p, "manual").handle((id, e) -> e == null)).toList();
        return report(c.getSource(), CompletableFuture.allOf(jobs.toArray(CompletableFuture[]::new)).thenApply(v -> {
            long success = jobs.stream().filter(CompletableFuture::join).count();
            return "已备份 " + success + "/" + jobs.size() + " 名在线玩家。" + (success == jobs.size() ? "" : "失败原因请查看服务端日志。");
        }));
    }

    private int restore(CommandContext<CommandSourceStack> c) {
        var source = c.getSource();
        String[] args = StringArgumentType.getString(c, "timeAndTarget").strip().split(" +");
        if (args.length > 2) {
            source.sendFailure(Component.literal("用法 /bbu <玩家名> <时间> [目标玩家名]"));
            return 0;
        }
        String targetName = args.length == 2 ? args[1] : name(c);
        var target = source.getServer().getPlayerList().getPlayerByName(targetName);
        if (target == null) return offline(source, targetName);
        var backups = service.get();
        return report(source, backups.resolve(name(c)).thenComposeAsync(owner ->
                backups.restore(owner, args[0], target, source.getTextName()), backups.server));
    }

    private int offline(CommandSourceStack source, String name) {
        source.sendFailure(Component.literal("找不到在线玩家 " + name + "，请使用完整玩家名。"));
        return 0;
    }

    private int list(CommandContext<CommandSourceStack> c, int page) {
        var backups = service.get();
        var source = c.getSource();
        return report(source, backups.resolve(name(c)).thenCompose(owner -> backups.page(owner, page, 10))
                .thenApplyAsync(result -> {
                    if (result.ids().isEmpty()) throw new IllegalArgumentException("这一页没有备份。");
                    var text = Component.literal(name(c) + " 的备份 · 第 " + page + " 页").withStyle(ChatFormatting.GOLD);
                    for (String id : result.ids()) {
                        text.append(Component.literal("\n" + id).withStyle(s -> s.withColor(ChatFormatting.AQUA)
                                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/bbu player " + name(c) + " " + id))));
                    }
                    if (result.hasNext()) text.append(Component.literal("\n[下一页]").withStyle(s -> s.withClickEvent(
                            new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/bbu list " + name(c) + " " + (page + 1)))));
                    source.sendSuccess(() -> text, false);
                    return null;
                }, backups.server));
    }

    private int warnDelete(CommandContext<CommandSourceStack> c) {
        c.getSource().sendFailure(Component.literal("删除无法撤销。请核对玩家名和时间，再在命令末尾添加 confirm。"));
        return 0;
    }

    private int delete(CommandContext<CommandSourceStack> c) {
        var backups = service.get();
        return report(c.getSource(), backups.resolve(name(c)).thenCompose(owner ->
                backups.delete(owner, StringArgumentType.getString(c, "time"), c.getSource().getTextName())));
    }

    private int open(CommandContext<CommandSourceStack> c, String playerName, int page) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        var viewer = c.getSource().getPlayerOrException();
        var backups = service.get();
        var menu = viewer.containerMenu;
        return report(c.getSource(), backups.resolve(playerName).thenComposeAsync(owner -> {
            if (viewer.containerMenu == menu) return BackupMenu.browse(backups, viewer, owner, page);
            return CompletableFuture.completedFuture(null);
        }, backups.server));
    }

    static int report(CommandSourceStack source, CompletableFuture<String> task) {
        task.whenCompleteAsync((text, error) -> {
            if (error == null) {
                if (text != null) source.sendSuccess(() -> Component.literal(text).withStyle(ChatFormatting.GREEN), false);
                return;
            }
            while (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
            if (error instanceof IllegalArgumentException && error.getMessage() != null) {
                source.sendFailure(Component.literal(error.getMessage()));
            } else {
                LOG.error("玩家备份操作失败", error);
                source.sendFailure(Component.literal("操作失败，请检查磁盘、备份文件与模组版本，详情见服务端日志。"));
            }
        }, source.getServer());
        return 1;
    }
}
