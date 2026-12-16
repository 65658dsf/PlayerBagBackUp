package io.github.ningmeng123.playerbagbackup;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/** All calls run in order on the server's single backup I/O worker. */
final class BackupFiles {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd-HH-mm-ss.SSS", Locale.ROOT);
    private static final Pattern MONTH = Pattern.compile("[0-9]{4}-[0-9]{2}");
    private static final Pattern ID = Pattern.compile("[0-9]{4}(?:-[0-9]{2}){5}\\.[0-9]{3}_(auto|manual|before|edit)");
    private static final Pattern SECOND = Pattern.compile("[0-9]{4}(?:-[0-9]{2}){5}");
    private final Path root;
    private List<Owner> cachedOwners;

    BackupFiles(Path root) {
        this.root = root;
    }

    record Owner(UUID uuid, String name) {}
    record Page(List<String> ids, boolean hasNext) {}
    @FunctionalInterface interface Writer { void write(Path temp) throws IOException; }

    /** Only UUIDs and validated snapshot identifiers ever become path components. */
    private Path directory(Owner owner) {
        return root.resolve(owner.uuid().toString());
    }

    private Path path(Owner owner, String id) {
        if (!ID.matcher(id).matches()) throw new IllegalArgumentException("无效的备份时间，请从列表或 Tab 补全中选择。");
        return directory(owner).resolve(id.substring(0, 7)).resolve(id + ".nbt");
    }

    List<Owner> owners() throws IOException {
        if (cachedOwners != null) return cachedOwners;
        if (!Files.isDirectory(root)) return List.of();
        List<Owner> owners = new ArrayList<>();
        try (var folders = Files.newDirectoryStream(root)) {
            for (Path folder : folders) {
                Path label = folder.resolve("name.txt");
                if (!Files.isRegularFile(label)) continue;
                UUID uuid;
                try {
                    uuid = UUID.fromString(folder.getFileName().toString());
                } catch (IllegalArgumentException ignored) {
                    continue;
                }
                owners.add(new Owner(uuid, Files.readString(label).strip()));
            }
        }
        cachedOwners = List.copyOf(owners);
        return cachedOwners;
    }

    Owner find(String name) throws IOException {
        Owner match = null;
        for (Owner owner : owners()) {
            if (!name.equalsIgnoreCase(owner.name())) continue;
            if (match != null) throw new IllegalArgumentException("有多位同名玩家，请等该玩家上线后再操作。");
            match = owner;
        }
        if (match == null) throw new IllegalArgumentException("没有找到 " + name + " 的备份。");
        return match;
    }

    void rememberIfPresent(Owner owner) throws IOException {
        if (Files.isDirectory(directory(owner))) remember(owner);
    }

    private void remember(Owner owner) throws IOException {
        Path folder = Files.createDirectories(directory(owner));
        Path label = folder.resolve("name.txt");
        if (Files.exists(label) && Files.readString(label).equals(owner.name())) return;
        Path temp = Files.createTempFile(folder, "name-", ".tmp");
        try {
            Files.writeString(temp, owner.name());
            Files.move(temp, label, StandardCopyOption.REPLACE_EXISTING);
            cachedOwners = null;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    String save(Owner owner, LocalDateTime time, String reason, Writer writer) throws IOException {
        // An editor may still have a preview open under the name used before a rename.
        if (!reason.equals("edit") || !Files.isRegularFile(directory(owner).resolve("name.txt"))) remember(owner);
        String id = TIME.format(time) + "_" + reason;
        // A burst of commands or a local clock rollback must never replace an earlier file.
        while (Files.exists(path(owner, id))) {
            time = time.plusNanos(1_000_000L);
            id = TIME.format(time) + "_" + reason;
        }
        Path file = path(owner, id);
        Path folder = Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(folder, ".saving-", ".tmp");
        try {
            writer.write(temp);
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, file);
            }
            return id;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private List<String> month(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) return List.of();
        try (var files = Files.list(folder)) {
            return files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".nbt"))
                    .map(n -> n.substring(0, n.length() - 4)).filter(ID.asMatchPredicate())
                    .sorted(Comparator.reverseOrder()).toList();
        }
    }

    // Skip whole months without opening any individual NBT files.
    Page page(Owner owner, int page, int size) throws IOException {
        if (page < 1 || size < 1) throw new IllegalArgumentException("页码或每页条数无效。");
        Path folder = directory(owner);
        if (!Files.isDirectory(folder)) return new Page(List.of(), false);
        List<String> months;
        try (var stream = Files.list(folder)) {
            months = stream.map(p -> p.getFileName().toString()).filter(MONTH.asMatchPredicate())
                    .sorted(Comparator.reverseOrder()).toList();
        }
        long skip = ((long) page - 1) * size;
        var result = new ArrayList<String>();
        for (String month : months) {
            List<String> files = month(folder.resolve(month));
            if (skip >= files.size()) {
                skip -= files.size();
                continue;
            }
            for (int i = (int) skip; i < files.size(); i++) {
                if (result.size() == size) return new Page(List.copyOf(result), true);
                result.add(files.get(i));
            }
            skip = 0;
        }
        return new Page(List.copyOf(result), false);
    }

    Path read(Owner owner, String input) throws IOException {
        String id = input.replace(':', '-');
        if (SECOND.matcher(id).matches()) {
            String prefix = id + ".";
            var matches = month(directory(owner).resolve(id.substring(0, 7))).stream()
                    .filter(n -> n.startsWith(prefix)).limit(2).toList();
            if (matches.isEmpty()) throw new IllegalArgumentException("该时间没有备份。");
            if (matches.size() > 1) throw new IllegalArgumentException("同一秒有多份备份，请从列表选择完整的备份时间。");
            id = matches.getFirst();
        }
        Path file = path(owner, id);
        if (!Files.isRegularFile(file)) throw new IllegalArgumentException("这份备份不存在或已被删除。");
        return file;
    }

    void delete(Owner owner, String id) throws IOException {
        if (!Files.deleteIfExists(path(owner, id))) throw new IllegalArgumentException("这份备份已经不存在。");
    }

    static String timestamp(String id) {
        return id.substring(0, 10) + " " + id.substring(11, 19).replace('-', ':');
    }

    static String display(String id) {
        String reason = switch (id.substring(24)) {
            case "auto" -> "定时";
            case "before" -> "恢复前";
            case "edit" -> "编辑";
            default -> "手动";
        };
        return timestamp(id) + id.substring(19, 23) + " · " + reason;
    }
}
