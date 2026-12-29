package wy.diary.server.restore;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.*;
import java.io.*;
import java.util.*;
import static wy.diary.server.restore.Archive.*;

@Service
public class RestoreService {
    public record Row(String key, String day, String summary, String kind, int photos, int missing) {
        public boolean recommended() { return kind.equals("NEW") || kind.equals("REPAIR"); }
    }
    public record Result(String taskId, int restored, int photos, int missing, String finishedAt) {}
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Path root;

    public RestoreService(JdbcTemplate db, TransactionTemplate tx, @Value("${image.storage.path}") String path) {
        this.db = db;
        this.tx = tx;
        this.root = Path.of(path).toAbsolutePath().normalize();
    }
    private Path destination(String owner, String name) {
        Path user = root.resolve(owner);
        Path year = user.resolve(name.substring(0,4));
        Path file = year.resolve(name);
        require(!Files.isSymbolicLink(user) && !Files.isSymbolicLink(year) && !Files.isSymbolicLink(file));
        return file;
    }
    private static String duplicateKey(Entry e) { return e.createTime() + "\0" + e.editorContent(); }
    private static String copyId(String key) { return "copy-" + key.substring(0,48); }

    public List<Row> preview(Archive a, boolean lock) {
        require(!a.entries.isEmpty());
        Map<String,Entry> active = new HashMap<>();
        Set<String> deleted = new HashSet<>(), fingerprints = new HashSet<>(), ids = new HashSet<>();
        db.query("SELECT * FROM diary WHERE open_id=?" + (lock ? " FOR UPDATE" : ""), rs -> {
            String id = rs.getString("diary_id").toLowerCase(Locale.ROOT);
            if (rs.getBoolean("deleted")) { deleted.add(id); return; }
            try {
                List<String> photos = new ArrayList<>();
                for (var node : JSON.readTree(Objects.toString(rs.getString("image_urls"),"[]")))
                    photos.add(Path.of(node.asText()).getFileName().toString());
                var entry = new Entry(rs.getString("diary_id"), rs.getString("editor_content"),
                        rs.getString("create_time"), rs.getString("log_time"),
                        Objects.toString(rs.getString("log_week"),""), Objects.toString(rs.getString("log_lunar"),""),
                        Objects.toString(rs.getString("address"),""), photos);
                active.put(id, entry);
                fingerprints.add(duplicateKey(entry));
            } catch (IOException e) { throw new UncheckedIOException(e); }
        }, a.owner);
        List<Row> rows = new ArrayList<>();
        for (var pair : a.entries.entrySet()) {
            String key = pair.getKey();
            Entry e = pair.getValue();
            String id = e.diaryId().toLowerCase(Locale.ROOT);
            Entry old = active.get(id);
            int photos = 0, missing = 0;
            boolean collision = false;
            for (String name : new LinkedHashSet<>(e.imageUrls())) {
                Path file = destination(a.owner, name);
                Path source = a.images.get(name);
                if (!Files.exists(file)) {
                    if (source == null) missing++;
                    else photos++;
                } else if (source != null) {
                    try { collision |= Files.mismatch(source, file) != -1; }
                    catch (IOException ex) { throw new UncheckedIOException(ex); }
                }
            }
            String kind;
            if (active.containsKey(copyId(key)) || deleted.contains(copyId(key))) kind = "EXISTS";
            else if (deleted.contains(id)) kind = "DELETED";
            else if (old != null) kind = !old.equals(e) ? "CONFLICT" : photos > 0 ? "REPAIR" : "EXISTS";
            else if (!ids.add(id)) kind = "CONFLICT";
            else if (!fingerprints.add(duplicateKey(e))) kind = "DUPLICATE";
            else kind = "NEW";
            if (collision) kind = "IMAGE_CONFLICT";
            rows.add(new Row(key, e.logTime(), e.editorContent().substring(0, Math.min(45,e.editorContent().length())),
                    kind, photos, missing));
        }
        return rows;
    }

    public List<Result> history(String owner) {
        return db.query("SELECT * FROM diary_restore_log WHERE open_id=? ORDER BY finished_at DESC LIMIT 50",
                (rs,i) -> new Result(rs.getString("task_id"),rs.getInt("restored"),rs.getInt("photos"),
                        rs.getInt("missing"),rs.getString("finished_at")),owner);
    }

    public Result confirm(String task, Archive a, List<Row> original, Set<String> keys) {
        require(keys != null && !keys.isEmpty());
        return tx.execute(status -> {
            var rows = preview(a, true);
            if (!original.equals(rows)) throw new IllegalStateException("数据已变化，请重新预览");
            int inserted = 0, copied = 0, missing = 0, matched = 0;
            for (var row : rows) {
                if (!keys.contains(row.key())) continue;
                matched++;
                require(row.recommended() || Set.of("DELETED","CONFLICT").contains(row.kind()));
                Entry e = a.entries.get(row.key());
                String id = row.recommended() ? e.diaryId() : copyId(row.key());
                var urls = new ArrayList<String>();
                try {
                    for (String name : e.imageUrls()) {
                        Path target = destination(a.owner,name);
                        Path part = a.images.get(name);
                        if (!Files.exists(target) && part != null) {
                            Files.createDirectories(target.getParent());
                            // 与目标同一文件系统，完整写入后再发布，绝不覆盖同名文件。
                            Path tmp = Files.createTempFile(target.getParent(), ".restore-", ".tmp");
                            try {
                                Files.copy(part,tmp,StandardCopyOption.REPLACE_EXISTING);
                                Files.move(tmp,target);
                                copied++;
                            } finally { Files.deleteIfExists(tmp); }
                        }
                        if (!Files.isRegularFile(target)) missing++;
                        urls.add(target.toString());
                    }
                    if (row.kind().equals("REPAIR")) continue;
                    db.update("""
                        INSERT INTO diary (open_id,diary_id,editor_content,create_time,log_time,log_week,log_lunar,address,image_urls)
                        VALUES (?,?,?,?,?,?,?,?,?)
                        """,a.owner,id,e.editorContent(),e.createTime(),e.logTime(),e.logWeek(),e.logLunar(),
                            e.address(),JSON.writeValueAsString(urls));
                    inserted++;
                } catch (IOException ex) { throw new UncheckedIOException(ex); }
            }
            require(matched == keys.size());
            db.update("INSERT INTO diary_restore_log(task_id,open_id,restored,photos,missing) VALUES(?,?,?,?,?)",
                    task,a.owner,inserted,copied,missing);
            return history(a.owner).stream().filter(r -> r.taskId().equals(task)).findFirst().orElseThrow();
        });
    }
}
