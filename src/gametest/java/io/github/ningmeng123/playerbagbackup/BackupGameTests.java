package io.github.ningmeng123.playerbagbackup;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.Tag;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

@GameTestHolder(PlayerBagBackUp.ID)
@PrefixGameTestTemplate(false)
public final class BackupGameTests {
    private BackupGameTests() {}

    @GameTest(template = "empty")
    public static void intervalCommandUpdatesTimerAndPersistsMinutes(GameTestHelper h) throws Exception {
        try (var session = new Session(h, "Interval")) {
            var player = session.player;
            var admin = player.createCommandSourceStack().withPermission(2).withSuppressedOutput();
            var config = Files.createTempDirectory("playerbagbackup").resolve("config.properties");
            try {
                try (var service = new BackupService(player.server, config)) {
                    var dispatcher = new CommandDispatcher<CommandSourceStack>();
                    new BackupCommands(() -> service).register(dispatcher);
                    boolean denied = false;
                    try { dispatcher.execute("bbu interval 5", admin.withPermission(0)); }
                    catch (CommandSyntaxException ex) { denied = true; }
                    h.assertTrue(denied && service.intervalMinutes() == 30, "Permission level 2 required");
                    for (String input : List.of("-1", "1.5", "abc")) {
                        boolean rejected = false;
                        try { dispatcher.execute("bbu interval " + input, admin); }
                        catch (CommandSyntaxException ex) { rejected = true; }
                        h.assertTrue(rejected && service.intervalMinutes() == 30, "Reject invalid input " + input);
                    }
                    for (int i = 0; i < 600; i++) service.tick();
                    h.assertValueEqual(dispatcher.execute("bbu interval 1", admin), 1, "Set a one-minute interval");
                    h.assertTrue(service.intervalMinutes() == 1 && BackupConfig.load(config).minutes() == 1, "Live and saved value");
                    for (int i = 0; i < 1199; i++) service.tick();
                    var owner = BackupService.owner(player);
                    h.assertTrue(service.page(owner, 1, 10).join().ids().isEmpty(), "New deadline starts at the change");
                    h.assertValueEqual(dispatcher.execute("bbu interval", admin), 1, "Read interval without resetting countdown");
                    service.tick();
                    waitFor(player, () -> session.chat.size() == 1, "One minute triggers one backup");
                    dispatcher.execute("bbu interval 0", admin);
                    for (int i = 0; i < 2400; i++) service.tick();
                    h.assertValueEqual(service.page(owner, 1, 10).join().ids().size(), 1, "Disabled timer");
                    dispatcher.execute("bbu interval 15", admin);
                    h.assertValueEqual(service.intervalMinutes(), 15, "Re-enable timer");
                }
                try (var restarted = new BackupService(player.server, config)) {
                    h.assertValueEqual(restarted.intervalMinutes(), 15, "Service restart keeps minutes");
                }
            } finally {
                Files.deleteIfExists(config);
                Files.deleteIfExists(config.getParent());
            }
        }
        h.succeed();
    }

    @GameTest(template = "empty")
    public static void autoBackupSendsPrivateChatOnlyAfterSaving(GameTestHelper h) throws IOException {
        try (var session = new Session(h, "BagAuto")) {
            var player = session.player;
            var config = Files.createTempDirectory("playerbagbackup").resolve("config.properties");
            try (var service = new BackupService(player.server, config)) {
                for (int i = 1; i < 30 * 60 * 20; i++) service.tick();
                h.assertTrue(session.chat.isEmpty(), "Do not notify before the deadline");
                service.tick();
                waitFor(player, () -> !session.chat.isEmpty(), "Waiting for automatic backup message");
                var files = new BackupFiles(player.server.getWorldPath(LevelResource.ROOT).resolve(PlayerBagBackUp.ID));
                var owner = BackupService.owner(player);
                String id = files.page(owner, 1, 10).ids().getFirst();
                h.assertTrue(id.endsWith("_auto") && PlayerSnapshot.read(files.read(owner, id)).getUUID("Owner").equals(player.getUUID()),
                        "File exists and is readable by the time chat arrives");
                h.assertValueEqual(session.chat, List.of("[背包备份] 自动备份成功  " + BackupFiles.timestamp(id)), "One timestamp in chat");
                Files.writeString(config, "backuptime=0\n");
                service.reload();
                for (int i = 0; i < 2 * 30 * 60 * 20; ++i) service.tick();
                h.assertValueEqual(service.page(owner, 1, 10).join().ids(), List.of(id), "Zero disables automatic backups");
            } finally {
                Files.deleteIfExists(config);
                Files.deleteIfExists(config.getParent());
            }
        }
        h.succeed();
    }

    @GameTest(template = "empty")
    public static void roundTripSlotsStatsAndInvalidData(GameTestHelper h) throws IOException {
        String mode = System.getProperty("playerbagbackup.testMods");
        h.assertTrue(PlayerSnapshot.MITE == !"standalone".equals(mode) && PlayerSnapshot.ITE == "ite".equals(mode), "Wrong mod set");
        try (var session = new Session(h, "BagData")) {
            var player = session.player;
            var registry = player.registryAccess();
            var inv = player.getInventory();
            inv.clearContent();
            for (int i = 0; i < 36; ++i) inv.setItem(i, new ItemStack(Items.STONE, i + 1));
            inv.setItem(36, new ItemStack(Items.LEATHER_BOOTS));
            inv.setItem(37, new ItemStack(Items.LEATHER_LEGGINGS));
            inv.setItem(38, new ItemStack(Items.LEATHER_CHESTPLATE));
            inv.setItem(39, new ItemStack(Items.LEATHER_HELMET));
            inv.setItem(40, new ItemStack(Items.APPLE, 7));
            inv.getItem(40).set(DataComponents.CUSTOM_NAME, Component.literal("自定义副手"));
            inv.selected = 6;
            player.giveExperiencePoints(121);
            int level = player.experienceLevel;
            float progress = player.experienceProgress;
            player.setScore(342);
            player.setHealth(4);
            player.getFoodData().setFoodLevel(3);
            player.addEffect(new MobEffectInstance(MobEffects.NIGHT_VISION, 500, 1));
            var data = PlayerSnapshot.capture(player);
            var file = Files.createTempFile("playerbagbackup", ".nbt");
            try {
                PlayerSnapshot.write(file, data);
                inv.clearContent();
                inv.selected = 2;
                player.experienceLevel = player.totalExperience = 0;
                player.removeAllEffects();
                player.setHealth(1);
                player.getFoodData().setFoodLevel(0);
                var snapshot = PlayerSnapshot.decode(registry, player.getUUID(), PlayerSnapshot.read(file));
                snapshot.apply(player);
                for (int i = 0; i < 36; ++i) h.assertValueEqual(inv.getItem(i).getCount(), i + 1, "Inventory slot " + i);
                h.assertTrue(inv.getItem(36).is(Items.LEATHER_BOOTS) && inv.getItem(39).is(Items.LEATHER_HELMET), "Armor");
                h.assertTrue(inv.getItem(40).getHoverName().getString().equals("自定义副手") && inv.selected == 6, "Offhand and hotbar");
                h.assertTrue(player.totalExperience == 121 && player.experienceLevel == level
                        && player.experienceProgress == progress && player.getScore() == 342, "Experience");
                h.assertTrue(player.hasEffect(MobEffects.NIGHT_VISION) && player.getHealth() == 4
                        && player.getFoodData().getFoodLevel() == 3, "Health, effects and food");

                var invalid = data.copy();
                invalid.getList("Items", Tag.TAG_COMPOUND).getCompound(40).putString("id", "missing:removed_item");
                boolean rejected = false;
                try { PlayerSnapshot.decode(registry, player.getUUID(), invalid); }
                catch (RuntimeException ex) { rejected = true; }
                h.assertTrue(rejected && inv.getItem(40).is(Items.APPLE), "Reject an unknown item before mutating inventory");
                var bytes = Files.readAllBytes(file);
                bytes[bytes.length - 8] ^= 1;
                Files.write(file, bytes);
                rejected = false;
                try { PlayerSnapshot.read(file); }
                catch (IOException ex) { rejected = true; }
                h.assertTrue(rejected, "Reject invalid gzip checksum");
            } finally { Files.deleteIfExists(file); }
            if (PlayerSnapshot.MITE) MiteChecks.run(h, player);
            if (PlayerSnapshot.ITE) IteChecks.run(h, player);
        }
        h.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void editorCreatesNewCopyAndConfirmationRestoresSelf(GameTestHelper h) throws Exception {
        try (var session = new Session(h, "BagEditor")) {
            var player = session.player;
            var admin = player.createCommandSourceStack().withPermission(2).withSuppressedOutput();
            var server = player.server;
            var dispatcher = server.getCommands().getDispatcher();
            var owner = BackupService.owner(player);
            var files = new BackupFiles(server.getWorldPath(LevelResource.ROOT).resolve(PlayerBagBackUp.ID));
            player.getInventory().clearContent();
            player.getInventory().setItem(0, new ItemStack(Items.APPLE, 3));
            player.getInventory().setItem(9, new ItemStack(Items.BREAD, 5));
            dispatcher.execute("bbu all", admin);
            dispatcher.execute("bbui", admin);
            waitFor(player, () -> player.containerMenu instanceof BackupMenu, "Opening own list");
            var menu = player.containerMenu;
            menu.clicked(0, 0, ClickType.PICKUP, player);
            waitFor(player, () -> player.containerMenu != menu, "Opening own preview");
            player.containerMenu.clicked(50, 0, ClickType.PICKUP, player);
            player.containerMenu.clicked(54, 0, ClickType.PICKUP, player);
            player.containerMenu.clicked(0, 0, ClickType.PICKUP, player);
            player.containerMenu.clicked(9, 1, ClickType.PICKUP, player);
            player.containerMenu.clicked(53, 0, ClickType.PICKUP, player);
            h.assertTrue(player.getInventory().getItem(0).is(Items.APPLE) && player.getInventory().getItem(9).is(Items.BREAD),
                    "Editing a copy does not touch the live inventory");
            dispatcher.execute("bbui", admin);
            waitFor(player, () -> player.containerMenu instanceof BackupMenu, "Reopening list");
            var ids = files.page(owner, 1, 45).ids();
            h.assertTrue(ids.size() == 2 && ids.getFirst().endsWith("_edit"), "Original and edit both retained");
            var original = PlayerSnapshot.decode(server.registryAccess(), owner.uuid(), PlayerSnapshot.read(files.read(owner, ids.getLast())));
            h.assertTrue(original.items().getFirst().is(Items.APPLE), "Original snapshot unchanged");
            var list = player.containerMenu;
            list.clicked(0, 0, ClickType.PICKUP, player);
            waitFor(player, () -> player.containerMenu != list, "Preview edited copy");
            player.containerMenu.clicked(48, 0, ClickType.PICKUP, player);
            h.assertTrue(player.getInventory().getItem(0).is(Items.APPLE), "Confirm before overwriting");
            player.containerMenu.clicked(21, 0, ClickType.PICKUP, player);
            waitFor(player, () -> player.getInventory().getItem(0).is(Items.BREAD), "Apply edited copy");
            h.assertTrue(player.getInventory().getItem(9).isEmpty() && files.page(owner, 1, 45).ids().size() == 3,
                    "Empty slots applied, original and safety backups retained");
        }
        h.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 300)
    public static void namesPermissionsMenuAndCrossPlayerRestore(GameTestHelper h) throws Exception {
        try (var first = new Session(h, "BagSource"); var second = new Session(h, "BagTarget")) {
            var player = first.player;
            var target = second.player;
            var server = player.server;
            var dispatcher = server.getCommands().getDispatcher();
            var admin = player.createCommandSourceStack().withPermission(2).withSuppressedOutput();
            var files = new BackupFiles(server.getWorldPath(LevelResource.ROOT).resolve(PlayerBagBackUp.ID));
            var owner = BackupService.owner(player);
            var recipient = BackupService.owner(target);
            String name = owner.name();
            boolean denied = false;
            try { dispatcher.execute("bbu all", admin.withPermission(0)); }
            catch (CommandSyntaxException ex) { denied = true; }
            h.assertTrue(denied, "Non-operators cannot run backup commands");
            h.assertTrue(dispatcher.execute("bbu " + owner.uuid(), admin) == 0, "UUID is not a player name");
            player.getInventory().clearContent();
            player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 17));
            target.getInventory().setItem(0, new ItemStack(Items.GOLD_INGOT, 8));
            player.giveExperiencePoints(430);
            h.assertValueEqual(dispatcher.execute("bbu " + name, admin), 1, "Accept a player name");
            h.assertValueEqual(dispatcher.execute("bbui " + name, admin), 1, "Open the backup list");
            waitFor(player, () -> player.containerMenu instanceof BackupMenu, "Opening list");
            String id = files.page(owner, 1, 10).ids().getFirst();
            var list = player.containerMenu;
            list.clicked(0, 0, ClickType.PICKUP, player);
            waitFor(player, () -> player.containerMenu != list, "Opening preview");
            var menu = player.containerMenu;
            h.assertTrue(menu.getSlot(0).getItem().is(Items.DIAMOND), "Show the saved inventory");
            for (var type : ClickType.values()) menu.clicked(0, 0, type, player);
            h.assertTrue(menu.getCarried().isEmpty() && menu.getSlot(0).getItem().getCount() == 17
                    && player.getInventory().countItem(Items.DIAMOND) == 17, "Preview cannot grant items");
            player.closeContainer();
            player.getInventory().clearContent();
            h.assertValueEqual(dispatcher.execute("bbu " + name + " " + id + " " + recipient.name(), admin), 1, "Cross-player restore");
            waitFor(player, () -> target.getInventory().getItem(0).is(Items.DIAMOND), "Applying restore");
            h.assertTrue(target.totalExperience == 430 && player.getInventory().isEmpty(), "Copy XP and items without touching the source");
            var before = files.page(recipient, 1, 10).ids().getFirst();
            h.assertTrue(before.endsWith("_before"), "Backup before restore");
            var original = PlayerSnapshot.decode(server.registryAccess(), recipient.uuid(), PlayerSnapshot.read(files.read(recipient, before)));
            h.assertTrue(original.items().getFirst().is(Items.GOLD_INGOT), "Safety copy contains target's old items");
            dispatcher.execute("bbu delete " + name + " " + id, admin);
            h.assertTrue(!files.page(owner, 1, 10).ids().isEmpty(), "Unconfirmed deletion does nothing");
            var savedFile = files.read(owner, id);
            dispatcher.execute("bbu delete " + name + " " + id + " confirm", admin);
            waitFor(player, () -> !Files.exists(savedFile), "Confirmed deletion");
            h.assertTrue(Files.isRegularFile(files.read(recipient, before)), "Manual deletion affects exactly one file");
        }
        h.succeed();
    }

    private static void waitFor(ServerPlayer player, BooleanSupplier condition, String action) {
        long deadline = System.nanoTime() + 8_000_000_000L;
        player.server.managedBlock(() -> condition.getAsBoolean() || System.nanoTime() > deadline);
        if (!condition.getAsBoolean()) throw new IllegalStateException(action + " timed out");
    }

    private static final class Session implements AutoCloseable {
        final ServerPlayer player;
        final EmbeddedChannel channel;
        final List<String> chat = new ArrayList<>();
        Session(GameTestHelper helper, String prefix) {
            UUID uuid = UUID.randomUUID();
            var cookie = CommonListenerCookie.createInitial(new GameProfile(uuid, prefix + uuid.toString().substring(0, 6)), false);
            var level = helper.getLevel();
            player = new ServerPlayer(level.getServer(), level, cookie.gameProfile(), cookie.clientInformation()) {
                @Override public boolean hasPermissions(int level) { return level <= 2; }
                @Override public void sendSystemMessage(Component message) {
                    if (message.getString().startsWith("[背包备份]")) chat.add(message.getString());
                    super.sendSystemMessage(message);
                }
            };
            var connection = new Connection(PacketFlow.SERVERBOUND);
            channel = new EmbeddedChannel(connection);
            NetworkRegistry.configureMockConnection(connection);
            player.server.getPlayerList().placeNewPlayer(connection, player, cookie);
            player.setNoGravity(true);
        }

        @Override public void close() {
            if (player.containerMenu != player.inventoryMenu) player.closeContainer();
            player.server.getPlayerList().remove(player);
            channel.finishAndReleaseAll();
        }
    }
}
