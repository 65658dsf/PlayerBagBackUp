package io.github.ningmeng123.playerbagbackup;

import com.mojang.logging.LogUtils;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;

@Mod(PlayerBagBackUp.ID)
public final class PlayerBagBackUp {
    static final String ID = "playerbagbackup";
    static final Logger LOG = LogUtils.getLogger();
    private BackupService backups;

    public PlayerBagBackUp() {
        NeoForge.EVENT_BUS.register(this);
    }

    @SubscribeEvent
    public void register(RegisterCommandsEvent event) {
        new BackupCommands(() -> backups).register(event.getDispatcher());
    }

    @SubscribeEvent
    public void start(ServerStartingEvent event) {
        backups = new BackupService(event.getServer(), FMLPaths.CONFIGDIR.get().resolve(ID + ".properties"));
    }

    @SubscribeEvent
    public void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (backups != null && event.getEntity() instanceof ServerPlayer player) backups.renamed(player);
    }

    @SubscribeEvent
    public void tick(ServerTickEvent.Post event) {
        if (backups != null) backups.tick();
    }

    @SubscribeEvent
    public void stop(ServerStoppingEvent event) {
        if (backups != null) backups.close();
        backups = null;
    }
}
