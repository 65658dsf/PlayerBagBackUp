package io.github.ningmeng123.playerbagbackup;

import static org.junit.jupiter.api.Assertions.*;

import io.github.ningmeng123.playerbagbackup.BackupFiles.Owner;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BackupFilesTest {
    @TempDir Path root;
    private final Owner alex = new Owner(UUID.randomUUID(), "Alex");
    private final LocalDateTime time = LocalDateTime.of(2026, 12, 1, 0, 0, 0);

    @Test void retainsEverySnapshotAcrossMonthsPagesRestartsAndClockCollisions() throws IOException {
        var store = new BackupFiles(root);
        var ids = new ArrayList<String>();
        for (int i = 0; i < 104; i++) {
            int n = i;
            ids.add(store.save(alex, time.plusSeconds(i - 48), i % 2 == 0 ? "manual" : "auto",
                    file -> Files.writeString(file, "data" + n)));
        }
        ids.add(store.save(alex, time.plusSeconds(55), "auto", file -> Files.writeString(file, "later")));
        var reopened = new BackupFiles(root);
        var all = new ArrayList<String>();
        for (int page = 1; page <= 3; ++page) {
            var slice = reopened.page(alex, page, 45);
            assertEquals(page < 3, slice.hasNext());
            all.addAll(slice.ids());
        }
        assertEquals(ids.reversed(), all);
        assertEquals("data0", Files.readString(reopened.read(alex, ids.getFirst())));
        assertEquals("data55", Files.readString(reopened.read(alex, "2026-12-01-00:00:07")));
        assertThrows(IllegalArgumentException.class, () -> reopened.read(alex, "2026-12-01-00:00:55"));
        assertEquals("2026-12-01 00:00:55.001 · 定时", BackupFiles.display(ids.getLast()));
        assertTrue(reopened.page(alex, Integer.MAX_VALUE, 45).ids().isEmpty());
        reopened.delete(alex, ids.remove(45));
        assertEquals(ids.reversed(), reopened.page(alex, 1, 150).ids());
    }

    @Test void failedWriteCannotPublishPartialFileOrDestroyPreviousVersion() throws IOException {
        var store = new BackupFiles(root);
        String id = store.save(alex, time, "manual", path -> Files.writeString(path, "good"));
        assertThrows(IOException.class, () -> store.save(alex, time, "manual", path -> {
            Files.writeString(path, "partial");
            throw new IOException("disk full");
        }));
        assertEquals(List.of(id), store.page(alex, 1, 45).ids());
        assertEquals("good", Files.readString(store.read(alex, id)));
        assertThrows(IllegalArgumentException.class, () -> store.delete(alex, "../name.txt"));
        assertThrows(IllegalArgumentException.class, () -> store.read(alex, "2026-12-../bad"));
        assertThrows(IllegalArgumentException.class, () -> store.read(new Owner(UUID.randomUUID(), "Alex"), id));
    }

    @Test void accountRenameKeepsFilesAndAmbiguousOfflineNamesAreRejected() throws IOException {
        var store = new BackupFiles(root);
        String id = store.save(alex, time, "manual", path -> Files.writeString(path, "saved"));
        Owner renamed = new Owner(alex.uuid(), "Alice");
        store.rememberIfPresent(renamed);
        assertEquals(renamed, store.find("ALICE"));
        assertThrows(IllegalArgumentException.class, () -> store.find("Alex"));
        assertEquals("saved", Files.readString(store.read(renamed, id)));
        store.save(new Owner(UUID.randomUUID(), "Alice"), time, "manual", path -> Files.writeString(path, "other"));
        assertThrows(IllegalArgumentException.class, () -> store.find("Alice"));
    }

    @Test void savedIntervalSurvivesRestartWithoutDiscardingOtherSettings() throws IOException {
        Path config = root.resolve("config/playerbagbackup.properties");
        new BackupConfig(15).save(config);
        assertEquals(15, BackupConfig.load(config).minutes());
        Files.writeString(config, "# backuptime=60\r\nother=保留\r\n  backuptime : 15\r\n");
        new BackupConfig(7).save(config);
        assertEquals("# backuptime=60\r\nother=保留\r\nbackuptime=7\r\n", Files.readString(config));
        assertEquals(8400L, BackupConfig.load(config).intervalTicks());
        new BackupConfig(0).save(config);
        assertEquals(0, BackupConfig.load(config).minutes());
        assertThrows(IllegalArgumentException.class, () -> new BackupConfig(-1));
    }

    @Test void invalidPropertiesCannotBeReplacedByAnUnreadableConfig() throws IOException {
        Path config = root.resolve("playerbagbackup.properties");
        String original = "backuptime=10\nother=\\uZZZZ\n";
        Files.writeString(config, original);
        assertThrows(IllegalArgumentException.class, () -> new BackupConfig(20).save(config));
        assertEquals(original, Files.readString(config));
        try (var files = Files.list(root)) {
            assertEquals(List.of(config), files.toList());
        }
    }

    @Test void intervalReloadDisablesTimerAndNeverIntroducesRetention() throws IOException {
        Path config = root.resolve("config/playerbagbackup.properties");
        assertEquals(36000L, BackupConfig.load(config).intervalTicks());
        Files.writeString(config, "backuptime=0\nmaxbackup=1\n");
        assertEquals(0L, BackupConfig.load(config).intervalTicks());
        Files.writeString(config, "backuptime=-1\n");
        assertThrows(IllegalArgumentException.class, () -> BackupConfig.load(config));
        Files.writeString(config, "backuptime=oops\n");
        assertThrows(IllegalArgumentException.class, () -> BackupConfig.load(config));
    }
}
