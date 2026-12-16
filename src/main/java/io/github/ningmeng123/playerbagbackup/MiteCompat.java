package io.github.ningmeng123.playerbagbackup;

import io.github.ningmeng123.mite.api.MiteExtensions;
import io.github.ningmeng123.mite.curse.PlayerCurses;
import io.github.ningmeng123.mite.curse.R196Curse;
import io.github.ningmeng123.mite.curse.WitchCurseData;
import io.github.ningmeng123.mite.registry.MiteAttachments;
import io.github.ningmeng123.mite.rules.ExperienceRules;
import io.github.ningmeng123.mite.survival.LeveledFoodData;
import io.github.ningmeng123.mite.survival.NutritionState;
import io.github.ningmeng123.mite.survival.PlayerExperience;
import io.github.ningmeng123.mite.survival.PlayerFoodEvents;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attributes;

/** Loaded only when MITE is present. Its world ledger, not the client mirror, owns curses. */
final class MiteCompat {
    private static final List<String> KEYS = List.of("mite_books_read", "mite_sleep_consciousness",
            "mite_vision_dimming_031", "mite_vision_pending_031", "mite:phantom_blade_state",
            "mite:structure_unlock_notices", "mite:lunar_announcement");

    static CompoundTag capture(ServerPlayer player) {
        CompoundTag state = new CompoundTag();
        state.put("Nutrition", NutritionState.CODEC.encodeStart(NbtOps.INSTANCE, NutritionState.get(player)).getOrThrow());
        state.putBoolean("VanillaCombat", Boolean.TRUE.equals(player.getExistingDataOrNull(MiteAttachments.VANILLA_COMBAT)));
        state.putInt("Capacity", MiteExtensions.foodCapacity(player));
        state.putDouble("BaseHealth", MiteExtensions.maximumHealth(player));
        state.put("Persistent", captureKeys(player, KEYS));
        var entry = WitchCurseData.get(player.serverLevel()).entry(player.getUUID());
        CompoundTag curse = new CompoundTag();
        if (entry != null) {
            curse = captureCurse(player, entry.witch(), entry.realizationTime(), entry.realized());
            curse.putInt("Type", entry.type().id());
            curse.putBoolean("Known", entry.known());
        }
        state.put("Curse", curse);
        return state;
    }

    static Consumer<ServerPlayer> decode(CompoundTag root) {
        if (!root.contains("Mite")) {
            return player -> {
                PlayerExperience.normalizeLoaded(player, root);
                updateLimits(player);
            };
        }
        var state = root.getCompound("Mite");
        var food = root.getCompound("Food");
        PlayerSnapshot.require(food.contains("mite_nutrition", Tag.TAG_INT)
                && state.contains("Persistent", Tag.TAG_COMPOUND) && state.contains("VanillaCombat", Tag.TAG_BYTE));
        for (String field : List.of("mite_nutrition_hunger", "mite_heal_progress", "mite_starve_progress")) {
            PlayerSnapshot.require(food.contains(field, Tag.TAG_FLOAT) && Float.isFinite(food.getFloat(field)));
        }
        int total = root.getInt("XpTotal");
        PlayerSnapshot.require(total >= ExperienceRules.MIN_TOTAL_EXPERIENCE);
        var nutrition = NutritionState.CODEC.parse(NbtOps.INSTANCE, state.get("Nutrition")).getOrThrow();
        var curse = checkedCurse(state);
        var type = R196Curse.fromId(curse.getInt("Type"));
        PlayerSnapshot.require(curse.isEmpty() || (type != null && curse.contains("Known", Tag.TAG_BYTE)));
        return player -> {
            PlayerExperience.setTotal(player, total);
            NutritionState.set(player, nutrition);
            if (state.getBoolean("VanillaCombat")) player.setData(MiteAttachments.VANILLA_COMBAT, true);
            else player.removeData(MiteAttachments.VANILLA_COMBAT);
            restoreKeys(player, state.getCompound("Persistent"), KEYS);
            var ledger = WitchCurseData.get(player.serverLevel());
            if (curse.isEmpty()) ledger.remove(player.getUUID());
            else ledger.replace(new WitchCurseData.Entry(player.getUUID(), player.getGameProfile().getName(),
                    curse.getUUID("Witch"), type, realizationTime(player, curse),
                    curse.getBoolean("Realized"), curse.getBoolean("Known")));
            PlayerCurses.reconcile(player);
            updateLimits(player);
        };
    }

    private static void updateLimits(ServerPlayer player) {
        // The ITE extension reads equipped gems, so run this after replacing the armor and XP.
        player.getAttribute(Attributes.MAX_HEALTH).setBaseValue(MiteExtensions.maximumHealth(player));
        var food = (LeveledFoodData) player.getFoodData();
        food.mite$bindPlayer(player);
        food.mite$clampToLimit();
        PlayerFoodEvents.sync(player, true);
    }

    static CompoundTag captureKeys(ServerPlayer player, List<String> keys) {
        var data = player.getPersistentData();
        var tag = new CompoundTag();
        for (String key : keys) if (data.contains(key)) tag.put(key, data.get(key).copy());
        return tag;
    }

    static void restoreKeys(ServerPlayer player, CompoundTag tag, List<String> keys) {
        var data = player.getPersistentData();
        for (String key : keys) {
            if (tag.contains(key)) data.put(key, tag.get(key).copy());
            else data.remove(key);
        }
    }

    static CompoundTag captureCurse(ServerPlayer player, UUID witch, long time, boolean realized) {
        var curse = new CompoundTag();
        curse.putUUID("Witch", witch);
        curse.putLong("Remaining", Math.max(0L, time - player.server.overworld().getGameTime()));
        curse.putBoolean("Realized", realized);
        return curse;
    }

    static CompoundTag checkedCurse(CompoundTag state) {
        PlayerSnapshot.require(state.contains("Curse", Tag.TAG_COMPOUND));
        var curse = state.getCompound("Curse");
        PlayerSnapshot.require(curse.isEmpty() || (curse.hasUUID("Witch") && curse.contains("Realized", Tag.TAG_BYTE)
                && curse.contains("Remaining", Tag.TAG_LONG) && curse.getLong("Remaining") >= 0));
        return curse;
    }

    static long realizationTime(ServerPlayer player, CompoundTag curse) {
        return player.server.overworld().getGameTime() + curse.getLong("Remaining");
    }
}
