package io.github.ningmeng123.playerbagbackup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

record BackupConfig(int minutes) {
    static BackupConfig load(Path path) throws IOException {
        if (!Files.exists(path)) {
            Files.createDirectories(path.getParent());
            Files.writeString(path, """
                    # 每隔多少分钟备份一次所有在线玩家。0 表示关掉定时备份。
                    # 每名玩家的备份均无限期保留，只有管理员手动删除才会移除。
                    backuptime=30
                    """);
        }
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
        if (minutes < 0) throw new IllegalArgumentException("backuptime 不能小于 0。");
        return new BackupConfig(minutes);
    }

    long intervalTicks() {
        return minutes * 1200L;
    }
}
