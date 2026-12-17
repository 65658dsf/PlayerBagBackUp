package io.github.ningmeng123.playerbagbackup;

import static io.github.ningmeng123.playerbagbackup.PlayerBagBackUp.LOG;

import io.github.ningmeng123.playerbagbackup.BackupFiles.Owner;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;

final class BackupService implements AutoCloseable {
    final MinecraftServer server;
    private final BackupFiles files;
    private final Path configPath;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofPlatform().name("PlayerBagBackUp I/O").factory());
    private final Set<UUID> restoring = new HashSet<>();
    private BackupConfig config = BackupConfig.DEFAULT;
    private long remaining;

    BackupService(MinecraftServer server, Path configPath) {
        this.server = server;
        this.configPath = configPath;
        files = new BackupFiles(server.getWorldPath(LevelResource.ROOT).resolve(PlayerBagBackUp.ID));
        try {
            reload();
        } catch (IOException | IllegalArgumentException e) {
            remaining = config.intervalTicks();
            LOG.error("配置读取失败，暂用 {} 分钟间隔。请修正 {} 后运行 /bbu reload", config.minutes(), configPath, e);
        }
        LOG.info("PlayerBagBackUp 已启动，定时间隔 {} 分钟，MITE={}，ITE={}",
                config.minutes(), PlayerSnapshot.MITE, PlayerSnapshot.ITE);
    }

    int intervalMinutes() {
        return config.minutes();
    }

    void reload() throws IOException {
        applyConfig(BackupConfig.load(configPath));
    }

    void setInterval(int minutes) throws IOException {
        var next = new BackupConfig(minutes);
        next.save(configPath);
        applyConfig(next);
    }

    private void applyConfig(BackupConfig next) {
        config = next;
        remaining = next.intervalTicks();
    }

    void tick() {
        if (config.minutes() > 0 && --remaining <= 0) {
            remaining = config.intervalTicks();
            for (var player : server.getPlayerList().getPlayers()) {
                if (!player.isAlive()) continue;
                backup(player, "auto").whenCompleteAsync((id, error) -> {
                    if (server.getPlayerList().getPlayer(player.getUUID()) != player) return;
                    var message = Component.literal("[背包备份] ").withStyle(ChatFormatting.GOLD);
                    if (error == null) {
                        message.append(Component.literal("自动备份成功  ").withStyle(ChatFormatting.GREEN))
                                .append(Component.literal(BackupFiles.timestamp(id)).withStyle(ChatFormatting.AQUA));
                    } else {
                        message.append(Component.literal("自动备份失败，请联系管理员。").withStyle(ChatFormatting.RED));
                    }
                    player.sendSystemMessage(message);
                }, server);
            }
        }
    }

    private interface FileOperation<T> { T run() throws IOException; }

    private <T> CompletableFuture<T> io(FileOperation<T> operation) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return operation.run();
            } catch (IOException ex) {
                throw new CompletionException(ex);
            }
        }, worker);
    }

    static Owner owner(ServerPlayer player) {
        return new Owner(player.getUUID(), player.getGameProfile().getName());
    }

    void renamed(ServerPlayer player) {
        Owner owner = owner(player);
        io(() -> {
            files.rememberIfPresent(owner);
            return null;
        }).exceptionally(ex -> {
            LOG.warn("未能更新 {} 的玩家名", owner.name(), ex);
            return null;
        });
    }

    CompletableFuture<Owner> resolve(String name) {
        ServerPlayer player = server.getPlayerList().getPlayerByName(name);
        if (player != null) return CompletableFuture.completedFuture(owner(player));
        return io(() -> files.find(name));
    }

    CompletableFuture<List<String>> knownNames() {
        return io(() -> files.owners().stream().map(Owner::name).toList());
    }

    CompletableFuture<BackupFiles.Page> page(Owner owner, int page, int size) {
        return io(() -> files.page(owner, page, size));
    }

    CompletableFuture<String> backup(ServerPlayer player, String reason) {
        try {
            return save(owner(player), PlayerSnapshot.capture(player), reason);
        } catch (RuntimeException | LinkageError ex) {
            LOG.error("无法备份玩家 {}", player.getGameProfile().getName(), ex);
            return CompletableFuture.failedFuture(ex);
        }
    }

    CompletableFuture<String> save(Owner owner, CompoundTag tag, String reason) {
        LocalDateTime now = LocalDateTime.now();
        return io(() -> files.save(owner, now, reason, temp -> PlayerSnapshot.write(temp, tag)))
                .whenComplete((id, error) -> {
                    if (error != null) LOG.error("无法写入 {} 的备份", owner.name(), error);
                });
    }

    CompletableFuture<PlayerSnapshot> load(Owner owner, String time) {
        return io(() -> PlayerSnapshot.read(files.read(owner, time)))
                .thenApplyAsync(tag -> PlayerSnapshot.decode(server.registryAccess(), owner.uuid(), tag), server);
    }

    CompletableFuture<String> delete(Owner owner, String time, String operator) {
        return io(() -> {
            files.delete(owner, time);
            LOG.info("{} 删除了 {} 的备份 {}", operator, owner.name(), time);
            return "已删除 " + owner.name() + " 的备份 " + time;
        });
    }

    private void ready(ServerPlayer player) {
        if (server.getPlayerList().getPlayer(player.getUUID()) != player || !player.isAlive()) {
            throw new IllegalArgumentException("目标玩家已下线或需要重生，请稍后重试。");
        }
        if (player.containerMenu != player.inventoryMenu || !player.inventoryMenu.getCarried().isEmpty()
                || !player.inventoryMenu.getCraftSlots().isEmpty()) {
            throw new IllegalArgumentException("请让目标玩家收起光标和合成栏物品并关闭容器，再恢复。");
        }
    }

    CompletableFuture<String> restore(Owner source, String time, ServerPlayer target, String operator) {
        if (!restoring.add(target.getUUID())) return CompletableFuture.failedFuture(
                new IllegalArgumentException("目标玩家正在恢复，请稍后重试。"));
        return load(source, time).thenComposeAsync(snapshot -> {
            ready(target);
            Owner recipient = owner(target);
            var before = PlayerSnapshot.decode(server.registryAccess(), recipient.uuid(), PlayerSnapshot.capture(target));
            return save(recipient, before.data(), "before").thenApplyAsync(safetyId -> {
                ready(target);
                // A disk write can span multiple ticks. Do not discard items gained in the meantime.
                for (int i = 0; i < PlayerSnapshot.SLOTS; i++) {
                    if (!ItemStack.matches(before.items().get(i), target.getInventory().getItem(i))) {
                        throw new IllegalArgumentException("恢复期间背包发生变化，已取消操作。请保持背包不变后重试。");
                    }
                }
                if (target.totalExperience != before.data().getInt("XpTotal")
                        || target.experienceLevel != before.data().getInt("XpLevel")
                        || target.experienceProgress != before.data().getFloat("XpP")) {
                    throw new IllegalArgumentException("恢复期间目标玩家经验发生变化，已取消操作，请重试。");
                }
                try {
                    snapshot.apply(target);
                } catch (RuntimeException | LinkageError e) {
                    LOG.error("恢复失败，尝试回滚 {}，恢复前备份 {}", recipient.name(), safetyId, e);
                    before.apply(target);
                    throw e;
                }
                LOG.info("{} 将 {} 的 {} 恢复至 {}，恢复前备份 {}", operator, source.name(), time, recipient.name(), safetyId);
                return "已将 " + source.name() + " 的备份恢复到 " + recipient.name() + "。恢复前备份为 " + safetyId;
            }, server);
        }, server).whenCompleteAsync((result, e) -> restoring.remove(target.getUUID()), server);
    }

    @Override public void close() {
        worker.close();
    }
}
