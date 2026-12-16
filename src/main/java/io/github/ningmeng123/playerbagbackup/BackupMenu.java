package io.github.ningmeng123.playerbagbackup;

import io.github.ningmeng123.playerbagbackup.BackupFiles.Owner;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;

/** One private, virtual vanilla chest per viewer. No click ever transfers a preview stack. */
final class BackupMenu extends ChestMenu {
    private static final int PAGE_SIZE = 45;
    private final ServerPlayer viewer;
    private final Action action;

    @FunctionalInterface
    private interface Action { void click(BackupMenu menu, int slot, int button); }

    private BackupMenu(int id, ServerPlayer viewer, SimpleContainer contents, Action action) {
        super(MenuType.GENERIC_9x6, id, viewer.getInventory(), contents, 6);
        this.viewer = viewer;
        this.action = action;
    }

    @Override public boolean stillValid(Player player) {
        return player == viewer && viewer.isAlive() && !viewer.hasDisconnected()
                && player.hasPermissions(BackupCommands.PERMISSION);
    }

    @Override public ItemStack quickMoveStack(Player player, int slot) { return ItemStack.EMPTY; }

    @Override public void clicked(int slot, int button, ClickType type, Player player) {
        if (type != ClickType.PICKUP || slot < 0 || slot >= slots.size() || (button != 0 && button != 1)
                || !stillValid(player) || viewer.containerMenu != this) return;
        try {
            action.click(this, slot, button);
        } catch (RuntimeException | LinkageError ex) {
            BackupCommands.report(viewer.createCommandSourceStack(), CompletableFuture.failedFuture(ex));
        }
    }

    static CompletableFuture<String> browse(BackupService backups, ServerPlayer viewer, Owner owner, int page) {
        var previous = viewer.containerMenu;
        return backups.page(owner, page, PAGE_SIZE).thenApplyAsync(result -> {
            if (viewer.containerMenu != previous || viewer.hasDisconnected() || !viewer.isAlive()
                    || !viewer.hasPermissions(BackupCommands.PERMISSION)) return null;
            if (result.ids().isEmpty()) throw new IllegalArgumentException("这一页还没有备份。");
            var contents = new SimpleContainer(54);
            var screen = new Browser(backups, viewer, owner, page);
            for (int i = 0; i < result.ids().size(); i++) {
                String id = result.ids().get(i);
                contents.setItem(i, icon(Items.CLOCK, BackupFiles.display(id), ChatFormatting.AQUA, "左键查看物品和玩家状态", id));
            }
            if (page > 1) contents.setItem(45, icon(Items.ARROW, "上一页", ChatFormatting.GOLD));
            contents.setItem(49, icon(Items.BOOK, owner.name() + " · 第 " + page + " 页", ChatFormatting.GOLD,
                    "最新备份排在最前", "只在手动删除时移除备份"));
            if (result.hasNext()) contents.setItem(53, icon(Items.ARROW, "下一页", ChatFormatting.GOLD));
            screen.show("备份 · " + owner.name() + " · " + page, contents, (menu, slot, button) -> {
                if (button != 0) return;
                if (slot < result.ids().size()) screen.preview(result.ids().get(slot));
                else if (slot == 45 && page > 1) screen.list(page - 1);
                else if (slot == 53 && result.hasNext()) screen.list(page + 1);
            });
            return null;
        }, backups.server);
    }

    private static ItemStack icon(Item item, String title, ChatFormatting color, String... lines) {
        var stack = new ItemStack(item);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(title).withStyle(s -> s.withColor(color).withItalic(false)));
        List<Component> lore = new ArrayList<>();
        for (String line : lines) lore.add(Component.literal(line).withStyle(s -> s.withColor(ChatFormatting.GRAY).withItalic(false)));
        if (!lore.isEmpty()) stack.set(DataComponents.LORE, new ItemLore(lore));
        return stack;
    }

    private static ItemStack details(PlayerSnapshot snapshot) {
        var tag = snapshot.data();
        var food = tag.getCompound("Food");
        var lines = new ArrayList<String>();
        lines.add("等级 " + tag.getInt("XpLevel") + "  ·  总经验 " + tag.getInt("XpTotal"));
        lines.add("生命 " + tag.getFloat("Health") + "  ·  饥饿 " + food.getInt("foodLevel"));
        lines.add("饱和度 " + food.getFloat("foodSaturationLevel") + "  ·  效果 " + snapshot.effects().size() + " 项");
        if (tag.contains("Mite")) {
            var mite = tag.getCompound("Mite");
            var nutrition = mite.getCompound("Nutrition");
            lines.add("MITE 营养 " + food.getInt("mite_nutrition") + "/" + mite.getInt("Capacity"));
            lines.add("蛋白质 " + nutrition.getInt("protein") + "  ·  脂肪 " + nutrition.getInt("fat"));
            lines.add("植物营养 " + nutrition.getInt("plants") + "  ·  胰岛素抵抗 " + nutrition.getInt("resistance"));
            if (!mite.getCompound("Curse").isEmpty()) lines.add("女巫诅咒 " + mite.getCompound("Curse").getInt("Type"));
        }
        if (tag.contains("Ite")) {
            var ite = tag.getCompound("Ite");
            lines.add("ITE 宝石飞升 " + (ite.getBoolean("GemAscension") ? "已解锁" : "未解锁"));
            if (!ite.getCompound("Curse").isEmpty()) lines.add("矮人诅咒");
        }
        return icon(Items.EXPERIENCE_BOTTLE, "玩家状态", ChatFormatting.AQUA, lines.toArray(String[]::new));
    }

    private record Browser(BackupService backups, ServerPlayer viewer, Owner owner, int page) {
        void show(String title, SimpleContainer contents, Action action) {
            viewer.openMenu(new SimpleMenuProvider((id, inv, p) -> new BackupMenu(id, viewer, contents, action),
                    Component.literal(title)));
        }

        void report(CompletableFuture<String> job) {
            BackupCommands.report(viewer.createCommandSourceStack(), job);
        }

        void list(int number) {
            report(browse(backups, viewer, owner, number));
        }

        void preview(String id) {
            var previous = viewer.containerMenu;
            report(backups.load(owner, id).thenApplyAsync(snapshot -> {
                if (viewer.containerMenu != previous || !previous.stillValid(viewer)) return null;
                var contents = inventory(snapshot);
                contents.setItem(44, details(snapshot));
                contents.setItem(45, icon(Items.ARROW, "返回列表", ChatFormatting.GOLD));
                contents.setItem(48, icon(Items.LIME_DYE, "恢复到 " + owner.name(), ChatFormatting.GREEN, "同时恢复经验和生存状态"));
                contents.setItem(50, icon(Items.WRITABLE_BOOK, "编辑副本", ChatFormatting.AQUA, "保留原备份，手动另存为新备份"));
                contents.setItem(53, icon(Items.RED_DYE, "删除备份", ChatFormatting.RED, "需要再次确认"));
                show("预览 · " + owner.name(), contents, (menu, slot, button) -> {
                    if (button != 0) return;
                    switch (slot) {
                        case 45 -> list(page);
                        case 48 -> confirm(id, false);
                        case 50 -> edit(id, snapshot);
                        case 53 -> confirm(id, true);
                    }
                });
                return null;
            }, backups.server));
        }

        private SimpleContainer inventory(PlayerSnapshot snapshot) {
            var contents = new SimpleContainer(54);
            for (int i = 0; i < PlayerSnapshot.SLOTS; i++) contents.setItem(i, snapshot.items().get(i).copy());
            return contents;
        }

        private void confirm(String id, boolean delete) {
            var contents = new SimpleContainer(54);
            contents.setItem(21, icon(delete ? Items.RED_CONCRETE : Items.LIME_CONCRETE,
                    delete ? "确认永久删除" : "确认恢复到 " + owner.name(), delete ? ChatFormatting.RED : ChatFormatting.GREEN,
                    owner.name(), BackupFiles.display(id), delete ? "此操作无法撤销" : "恢复前将保存目标玩家当前状态"));
            contents.setItem(23, icon(Items.ARROW, "取消", ChatFormatting.GOLD));
            show(delete ? "确认删除备份" : "确认恢复备份", contents, (menu, slot, button) -> {
                if (button != 0) return;
                if (slot == 23) preview(id);
                if (slot != 21) return;
                viewer.closeContainer();
                var operator = viewer.getGameProfile().getName();
                if (delete) report(backups.delete(owner, id, operator));
                else {
                    var target = backups.server.getPlayerList().getPlayer(owner.uuid());
                    if (target == null) viewer.sendSystemMessage(Component.literal("目标玩家需要在线才能恢复。"));
                    else report(backups.restore(owner, id, target, operator));
                }
            });
        }

        private void edit(String id, PlayerSnapshot snapshot) {
            var contents = inventory(snapshot);
            contents.setItem(45, icon(Items.ARROW, "放弃编辑", ChatFormatting.GOLD));
            contents.setItem(48, icon(Items.PAPER, "编辑说明", ChatFormatting.AQUA,
                    "点击下方背包物品选取样本", "左键填入备份格，右键清空", "不会移动你背包中的物品"));
            contents.setItem(53, icon(Items.LIME_DYE, "另存为新备份", ChatFormatting.GREEN));
            var edited = snapshot.data().copy();
            ListTag slots = edited.getList("Items", Tag.TAG_COMPOUND);
            show("编辑副本 · " + owner.name(), contents, (menu, slot, button) -> {
                if (slot >= 54) {
                    contents.setItem(49, menu.getSlot(slot).getItem().copy());
                } else if (slot < PlayerSnapshot.SLOTS) {
                    var sample = button == 1 ? ItemStack.EMPTY : contents.getItem(49).copy();
                    if (button == 0 && sample.isEmpty()) return;
                    slots.set(slot, PlayerSnapshot.encodeItem(viewer.registryAccess(), sample));
                    contents.setItem(slot, sample);
                } else if (slot == 45 && button == 0) {
                    preview(id);
                } else if (slot == 53 && button == 0) {
                    viewer.closeContainer();
                    report(backups.save(owner, edited, "edit").thenApply(saved -> "已另存为 " + saved));
                }
            });
        }
    }
}
