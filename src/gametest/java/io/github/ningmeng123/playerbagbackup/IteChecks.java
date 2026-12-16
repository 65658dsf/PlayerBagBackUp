package io.github.ningmeng123.playerbagbackup;

import io.github.ningmeng123.modernite.content.DwarfCurse;
import io.github.ningmeng123.modernite.content.DwarfCurseData;
import io.github.ningmeng123.modernite.gear.ExtremeGear;
import io.github.ningmeng123.modernite.gear.GemAscension;
import io.github.ningmeng123.modernite.gear.GemSockets;
import io.github.ningmeng123.modernite.gear.GemType;
import java.util.UUID;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

final class IteChecks {
    @SuppressWarnings("unchecked")
    static void run(GameTestHelper h, ServerPlayer player) {
        var gem = (AttachmentType<Boolean>) NeoForgeRegistries.ATTACHMENT_TYPES.get(ResourceLocation.parse("modern_ite:gem_ascension"));
        var initial = PlayerSnapshot.capture(player);
        var armor = player.getInventory().getItem(38);
        var sockets = GemSockets.EMPTY.with(0, GemType.NUTRITION.ordinal() * 6 + 3);
        armor.set(ExtremeGear.SOCKETS.get(), sockets);
        armor.set(ExtremeGear.FORGE_GRADE.get(), 2);
        player.setData(gem, true);
        var saved = new CompoundTag();
        saved.putInt("elapsed", 8500);
        player.getPersistentData().put("modern_ite:underworld_penalty", saved);
        player.getPersistentData().putInt("modern_ite:resurrection_weakness_ticks", 90);
        var ledger = DwarfCurseData.get(player.serverLevel());
        ledger.add(new DwarfCurseData.Entry(player.getUUID(), UUID.randomUUID(), 0, true));
        DwarfCurse.reconcile(player);
        float max = player.getMaxHealth();
        var snapshot = PlayerSnapshot.capture(player);
        armor.remove(ExtremeGear.SOCKETS.get());
        armor.remove(ExtremeGear.FORGE_GRADE.get());
        player.removeData(gem);
        saved.putInt("elapsed", 10);
        player.getPersistentData().remove("modern_ite:resurrection_weakness_ticks");
        DwarfCurse.cure(player);
        PlayerSnapshot.decode(player.registryAccess(), player.getUUID(), snapshot).apply(player);
        h.assertTrue(GemAscension.unlocked(player), "ITE ascension");
        var restored = player.getInventory().getItem(38);
        h.assertTrue(ExtremeGear.sockets(restored).equals(sockets) && ExtremeGear.grade(restored) == 2, "ITE gems and forging grade");
        h.assertTrue(player.getPersistentData().getCompound("modern_ite:underworld_penalty").getInt("elapsed") == 8500
                && player.getPersistentData().getInt("modern_ite:resurrection_weakness_ticks") == 90, "ITE fatigue and weakness");
        h.assertTrue(DwarfCurse.pendingOrActive(player) && player.getMaxHealth() == max, "ITE dwarf curse restored once");
        PlayerSnapshot.decode(player.registryAccess(), player.getUUID(), initial).apply(player);
        h.assertTrue(!player.hasData(gem) && !DwarfCurse.pendingOrActive(player)
                && !player.getPersistentData().contains("modern_ite:underworld_penalty"), "Restore absent ITE state");
    }
}
