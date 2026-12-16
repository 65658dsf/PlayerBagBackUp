package io.github.ningmeng123.playerbagbackup;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.game.ClientboundSetCarriedItemPacket;
import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.ModList;

/** Player and registry access stays on the server thread. Only detached NBT crosses to the worker. */
record PlayerSnapshot(CompoundTag data, List<ItemStack> items, List<MobEffectInstance> effects,
                      Consumer<ServerPlayer> modState) {
    static final int SLOTS = 41;
    private static final int FORMAT = 1;
    static final boolean MITE = ModList.get().isLoaded("mite");
    static final boolean ITE = ModList.get().isLoaded("modern_ite");

    static CompoundTag capture(ServerPlayer player) {
        if (!player.isAlive()) throw new IllegalArgumentException("玩家需要先重生。");
        CompoundTag tag = new CompoundTag();
        tag.putInt("Format", FORMAT);
        tag.putUUID("Owner", player.getUUID());
        tag.putString("Name", player.getGameProfile().getName());
        tag.putInt("Selected", player.getInventory().selected);
        ListTag items = new ListTag();
        for (int i = 0; i < SLOTS; i++) {
            items.add(encodeItem(player.registryAccess(), player.getInventory().getItem(i)));
        }
        tag.put("Items", items);
        tag.putInt("XpLevel", player.experienceLevel);
        tag.putInt("XpTotal", player.totalExperience);
        tag.putFloat("XpP", player.experienceProgress);
        tag.putInt("Score", player.getScore());
        tag.putFloat("Health", player.getHealth());
        tag.putFloat("Absorption", player.getAbsorptionAmount());
        ListTag effects = new ListTag();
        for (var effect : player.getActiveEffects()) effects.add(effect.save());
        tag.put("Effects", effects);
        CompoundTag food = new CompoundTag();
        player.getFoodData().addAdditionalSaveData(food);
        tag.put("Food", food);
        if (MITE) tag.put("Mite", MiteCompat.capture(player));
        if (ITE) tag.put("Ite", IteCompat.capture(player));
        return tag.copy();
    }

    static Tag encodeItem(HolderLookup.Provider registries, ItemStack item) {
        if (item.isEmpty()) return new CompoundTag();
        // Preserve stacks beyond vanilla's codec count range without silently turning them into one.
        var tag = (CompoundTag) (item.getCount() > 99 ? item.copyWithCount(1) : item).save(registries);
        tag.putInt("StackSize", item.getCount());
        return tag;
    }

    static void write(Path file, CompoundTag tag) throws IOException {
        try (var stream = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(file))))) {
            NbtIo.writeUnnamedTag(tag, stream);
        }
        if (!tag.equals(read(file))) throw new IOException("Backup verification failed");
    }

    static CompoundTag read(Path file) throws IOException {
        try (var stream = new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(file))))) {
            CompoundTag tag = NbtIo.read(stream, NbtAccounter.create(64L * 1024 * 1024));
            // Finish the gzip stream to verify the trailer and checksum before using any data.
            if (stream.read() != -1) throw new IOException("Unexpected trailing data");
            return tag;
        }
    }

    /** Validate every slot, effect and optional integration before touching a live inventory. */
    static PlayerSnapshot decode(HolderLookup.Provider registries, UUID owner, CompoundTag tag) {
        require(tag.getInt("Format") == FORMAT && tag.hasUUID("Owner") && tag.getUUID("Owner").equals(owner));
        require(tag.contains("Selected", Tag.TAG_INT) && tag.getInt("Selected") >= 0 && tag.getInt("Selected") < 9);
        require(tag.contains("XpLevel", Tag.TAG_INT) && tag.contains("XpTotal", Tag.TAG_INT) && tag.contains("Score", Tag.TAG_INT));
        require(tag.contains("XpP", Tag.TAG_FLOAT) && tag.getFloat("XpP") >= 0 && tag.getFloat("XpP") <= 1);
        require(tag.getFloat("Health") > 0 && Float.isFinite(tag.getFloat("Health")));
        require(tag.contains("Absorption", Tag.TAG_FLOAT) && Float.isFinite(tag.getFloat("Absorption")) && tag.getFloat("Absorption") >= 0);
        CompoundTag food = tag.getCompound("Food");
        require(food.contains("foodLevel", Tag.TAG_INT) && food.getInt("foodLevel") >= 0 && food.contains("foodTickTimer", Tag.TAG_INT));
        for (String field : List.of("foodSaturationLevel", "foodExhaustionLevel")) {
            require(food.contains(field, Tag.TAG_FLOAT) && Float.isFinite(food.getFloat(field)));
        }
        if (tag.contains("Mite") && !MITE) throw new IllegalArgumentException("该备份需要加载 MITE: Modern。");
        if (tag.contains("Ite") && !ITE) throw new IllegalArgumentException("该备份需要加载 MITE: Modern ITE。");
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        ListTag slots = tag.getList("Items", Tag.TAG_COMPOUND);
        require(slots.size() == SLOTS);
        List<ItemStack> items = new ArrayList<>(SLOTS);
        for (int i = 0; i < SLOTS; i++) {
            CompoundTag saved = slots.getCompound(i);
            if (saved.isEmpty()) {
                items.add(ItemStack.EMPTY);
                continue;
            }
            require(saved.getInt("StackSize") > 0);
            ItemStack item = ItemStack.CODEC.parse(ops, saved).getOrThrow();
            item.setCount(saved.getInt("StackSize"));
            items.add(item);
        }
        var effects = MobEffectInstance.CODEC.listOf().parse(ops, tag.get("Effects")).getOrThrow();
        Consumer<ServerPlayer> restore = player -> {};
        if (MITE) restore = MiteCompat.decode(tag);
        if (tag.contains("Ite")) restore = restore.andThen(IteCompat.decode(tag.getCompound("Ite"), owner));
        return new PlayerSnapshot(tag, List.copyOf(items), effects, restore);
    }

    static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("备份不完整或格式不兼容。");
    }

    void apply(ServerPlayer player) {
        player.stopUsingItem();
        var inventory = player.getInventory();
        for (int i = 0; i < SLOTS; i++) inventory.setItem(i, items.get(i).copy());
        inventory.selected = data.getInt("Selected");
        inventory.setChanged();
        player.experienceLevel = data.getInt("XpLevel");
        player.totalExperience = data.getInt("XpTotal");
        player.experienceProgress = data.getFloat("XpP");
        player.setScore(data.getInt("Score"));
        player.getFoodData().readAdditionalSaveData(data.getCompound("Food"));
        player.removeAllEffects();
        for (var effect : effects) player.forceAddEffect(effect, null);
        modState.accept(player);
        player.setHealth(Math.min(player.getMaxHealth(), data.getFloat("Health")));
        player.setAbsorptionAmount(data.getFloat("Absorption"));
        player.inventoryMenu.broadcastFullState();
        player.connection.send(new ClientboundSetCarriedItemPacket(inventory.selected));
        player.connection.send(new ClientboundSetExperiencePacket(player.experienceProgress, player.totalExperience, player.experienceLevel));
        player.connection.send(new ClientboundSetHealthPacket(player.getHealth(), player.getFoodData().getFoodLevel(),
                player.getFoodData().getSaturationLevel()));
    }
}
