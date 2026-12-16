package io.github.ningmeng123.playerbagbackup;

import io.github.ningmeng123.mite.api.MiteExtensions;
import io.github.ningmeng123.mite.curse.PlayerCurses;
import io.github.ningmeng123.mite.curse.R196Curse;
import io.github.ningmeng123.mite.curse.WitchCurseData;
import io.github.ningmeng123.mite.progression.GearProgress;
import io.github.ningmeng123.mite.progression.GearProgression;
import io.github.ningmeng123.mite.registry.MiteAttachments;
import io.github.ningmeng123.mite.survival.DualFoodData;
import io.github.ningmeng123.mite.survival.NutritionState;
import io.github.ningmeng123.mite.survival.PlayerExperience;
import java.util.Map;
import java.util.UUID;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;

final class MiteChecks {
    static void run(GameTestHelper h, ServerPlayer player) {
        var food = (DualFoodData) player.getFoodData();
        var growth = new GearProgress(UUID.randomUUID(), 4, 89123L, Map.of(ResourceLocation.parse("mite:durability"), 2), 1);
        player.getInventory().getItem(38).set(GearProgression.PROGRESS.get(), growth);
        PlayerExperience.setTotal(player, -37);
        food.mite$setNutrition(2);
        var nutrients = new NutritionState(1, 101, 202, 303, 95000, 1);
        NutritionState.set(player, nutrients);
        player.getPersistentData().putInt("mite_books_read", 42);
        player.setData(MiteAttachments.VANILLA_COMBAT, true);
        var ledger = WitchCurseData.get(h.getLevel());
        var curse = new WitchCurseData.Entry(player.getUUID(), player.getGameProfile().getName(), UUID.randomUUID(),
                R196Curse.EQUIPMENT_DECAY, 0, true, true);
        ledger.replace(curse);
        PlayerCurses.reconcile(player);
        var saved = PlayerSnapshot.capture(player);
        player.getInventory().setItem(38, ItemStack.EMPTY);
        PlayerExperience.setTotal(player, 450000);
        NutritionState.set(player, NutritionState.INITIAL);
        food.mite$setNutrition(0);
        player.removeData(MiteAttachments.VANILLA_COMBAT);
        player.getPersistentData().remove("mite_books_read");
        player.getPersistentData().putInt("other:keep", 6);
        PlayerCurses.cure(player);
        PlayerSnapshot.decode(player.registryAccess(), player.getUUID(), saved).apply(player);
        PlayerCurses.reconcile(player);
        h.assertTrue(player.totalExperience == -37 && player.experienceLevel == -2 && player.experienceProgress == .15F, "Signed MITE XP");
        h.assertValueEqual(NutritionState.get(player), nutrients, "Micronutrients and insulin resistance");
        h.assertValueEqual(GearProgression.state(player.getInventory().getItem(38)), growth, "Equipment identity, level, XP and affixes");
        h.assertTrue(food.mite$getNutrition() == 2 && player.getData(MiteAttachments.VANILLA_COMBAT), "Reserve and combat setting");
        h.assertTrue(player.getPersistentData().getInt("mite_books_read") == 42 && player.getPersistentData().getInt("other:keep") == 6,
                "Preserve unrelated data");
        h.assertTrue(ledger.entry(player.getUUID()).witch().equals(curse.witch())
                && PlayerCurses.has(player, curse.type()) && PlayerCurses.state(player).known(), "World ledger reconciliation");
        h.assertTrue(player.getAttribute(Attributes.MAX_HEALTH).getBaseValue() == MiteExtensions.maximumHealth(player), "Health from XP and gems");
        PlayerCurses.cure(player);
        PlayerExperience.setTotal(player, 500000);
        var high = PlayerSnapshot.capture(player);
        int level = player.experienceLevel;
        PlayerExperience.setTotal(player, 0);
        PlayerSnapshot.decode(player.registryAccess(), player.getUUID(), high).apply(player);
        h.assertTrue(level > 200 && player.experienceLevel == level && player.totalExperience == 500000, "Uncapped MITE level");
    }
}
