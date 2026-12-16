package io.github.ningmeng123.playerbagbackup;

import io.github.ningmeng123.modernite.content.DwarfCurse;
import io.github.ningmeng123.modernite.content.DwarfCurseData;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

final class IteCompat {
    private static final List<String> SURVIVAL = List.of("modern_ite:source_survival", "modern_ite:underworld_penalty",
            "modern_ite:resurrection_weakness_ticks", "modern_ite:netherrack_contacts", "modern_ite:starting_torch_v1");
    private static final List<String> ANCHOR = List.of("modern_ite:resurrection");

    @SuppressWarnings("unchecked")
    private static AttachmentType<Boolean> ascension() {
        return (AttachmentType<Boolean>) Objects.requireNonNull(NeoForgeRegistries.ATTACHMENT_TYPES.get(
                ResourceLocation.fromNamespaceAndPath("modern_ite", "gem_ascension")), "Missing ITE gem attachment");
    }

    static CompoundTag capture(ServerPlayer player) {
        var state = new CompoundTag();
        state.put("Persistent", MiteCompat.captureKeys(player, SURVIVAL));
        state.put("Anchor", MiteCompat.captureKeys(player, ANCHOR));
        Boolean ascended = player.getExistingDataOrNull(ascension());
        // Absent, hinted and unlocked are distinct states in ITE.
        if (ascended != null) state.putBoolean("GemAscension", ascended);
        var entry = DwarfCurseData.get(player.serverLevel()).entry(player.getUUID());
        state.put("Curse", entry == null ? new CompoundTag()
                : MiteCompat.captureCurse(player, entry.witch(), entry.realizationTime(), entry.realized()));
        return state;
    }

    static Consumer<ServerPlayer> decode(CompoundTag state, UUID owner) {
        PlayerSnapshot.require(state.contains("Persistent", Tag.TAG_COMPOUND) && state.contains("Anchor", Tag.TAG_COMPOUND));
        var curse = MiteCompat.checkedCurse(state);
        var gem = ascension();
        return player -> {
            MiteCompat.restoreKeys(player, state.getCompound("Persistent"), SURVIVAL);
            // A resurrection block is bound to the original player in the world.
            if (owner.equals(player.getUUID())) MiteCompat.restoreKeys(player, state.getCompound("Anchor"), ANCHOR);
            if (state.contains("GemAscension")) player.setData(gem, state.getBoolean("GemAscension"));
            else player.removeData(gem);
            var ledger = DwarfCurseData.get(player.serverLevel());
            ledger.remove(player.getUUID());
            if (!curse.isEmpty()) {
                ledger.add(new DwarfCurseData.Entry(player.getUUID(), curse.getUUID("Witch"),
                        MiteCompat.realizationTime(player, curse), curse.getBoolean("Realized")));
            }
            DwarfCurse.reconcile(player);
        };
    }
}
