package io.github.ningmeng123.playerbagbackup;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import java.util.regex.Pattern;

record BackupConfig(int minutes) {
    static final BackupConfig DEFAULT = new BackupConfig(30);
    private static final Pattern INTERVAL_LINE = Pattern.compile("(?m)^\\h*backuptime(?=[=:]|\\h|$).*");

    BackupConfig {
        if (minutes < 0) throw new IllegalArgumentException("backuptime 不能小于 0。");
    }

    static BackupConfig load(Path path) throws IOException {
        if (!Files.exists(path)) {
            DEFAULT.save(path);
            return DEFAULT;
        }
        return read(path);
    }

    private static BackupConfig read(Path path) throws IOException {
        var props = new Properties();
        try (var input = Files.newBufferedReader(path)) {
            props.load(input);
        }
        int minutes;
        try {
            minutes = Integer.parseInt(props.getProperty("backuptime", "").strip());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("backuptime 必须是非负整数。");
        }
        return new BackupConfig(minutes);
    }

    void save(Path path) throws IOException {
        Path dir = Files.createDirectories(path.toAbsolutePath().getParent());
        String content = Files.exists(path) ? Files.readString(path) : """
                # 每隔多少分钟备份一次所有在线玩家。0 表示关掉定时备份。
                # 每名玩家的备份均无限期保留，只有管理员手动删除才会移除。
                """;
        String setting = "backuptime=" + minutes;
        var match = INTERVAL_LINE.matcher(content);
        if (match.find()) content = match.replaceAll(setting);
        else content += (content.isEmpty() || content.endsWith("\n") ? "" : "\n") + setting + "\n";

        // Keep comments and unrelated settings. Publish only a file that will reload correctly.
        Path temp = Files.createTempFile(dir, "playerbagbackup-", ".tmp");
        try {
            Files.writeString(temp, content);
            if (!equals(read(temp))) throw new IOException("无法确认配置中的备份间隔。");
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    long intervalTicks() {
        return minutes * 1200L;
    }
}
