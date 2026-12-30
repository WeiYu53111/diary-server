package wy.diary.server.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import wy.diary.server.model.ApiResponse;
import wy.diary.server.service.DiaryDatabaseService;

import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api/db/diary")
public class DiarySyncController {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Path root;
    private final DiaryDatabaseService diaries;

    public DiarySyncController(JdbcTemplate db, ObjectMapper json, DiaryDatabaseService diaries, @Value("${image.storage.path}") String root) {
        this.db = db;
        this.diaries = diaries;
        this.json = json;
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    public record Body(String diaryId, String editorContent, String createTime, String logTime,
                       String logWeek, String logLunar, String address, List<String> imageUrls) {}
    public record Change(long seq, boolean deleted, Body body) {}
    public record Write(long base, UUID operation, Body body) {}
    public record Page(String epoch, List<Change> changes, boolean more) {}

    @GetMapping("/changes")
    @Transactional(readOnly = true)
    public Map<String,Object> changes(@RequestAttribute("openid") String owner,
                                      @RequestParam(defaultValue="0") long after,
                                      @RequestParam(defaultValue="") String epoch) {
        String current = db.queryForObject("SELECT epoch FROM diary_sync_clock WHERE singleton=1", String.class);
        long cursor = epoch.equals(current) ? Math.max(after,0) : 0;
        var rows = rows(owner, "sync_seq>? ORDER BY sync_seq LIMIT 51", cursor);
        return ApiResponse.success(new Page(current,rows.subList(0,Math.min(50,rows.size())),rows.size()>50));
    }

    @GetMapping("/sync/{id}")
    public Map<String,Object> current(@RequestAttribute("openid") String owner, @PathVariable String id) {
        var matches = rows(owner, "diary_id=?", id);
        check(!matches.isEmpty(), HttpStatus.NOT_FOUND);
        return ApiResponse.success(matches.get(0));
    }

    private List<Change> rows(String owner, String condition, Object value) {
        return db.query("""
            SELECT sync_seq,deleted,diary_id,editor_content,create_time,log_time,log_week,log_lunar,address,image_urls
            FROM diary WHERE open_id=? AND
            """ + condition,(rs,i) -> {
            boolean deleted = rs.getBoolean("deleted");
            List<String> names = new ArrayList<>();
            if (!deleted) {
                try {
                    for (var path : json.readTree(Objects.toString(rs.getString("image_urls"),"[]")))
                        names.add(Path.of(path.asText()).getFileName().toString());
                } catch (IOException e) { throw new IllegalStateException("图片记录格式错误",e); }
            }
            String id = rs.getString("diary_id");
            Body body = deleted ? new Body(id,"","","","","","",names) :
                    new Body(id,rs.getString("editor_content"),rs.getString("create_time"),rs.getString("log_time"),
                            rs.getString("log_week"),rs.getString("log_lunar"),rs.getString("address"),names);
            return new Change(rs.getLong("sync_seq"),deleted,body);
        },owner,value);
    }

    private static void check(boolean ok, HttpStatus status) {
        if (!ok) throw new ResponseStatusException(status);
    }

    private Path photo(String owner,String name) {
        check(owner.matches("[a-zA-Z0-9_-]{1,64}") &&
                name.matches("(?i)[0-9]{4}[0-9a-z_-]{1,190}\\.(jpg|jpeg|png|webp|gif|bmp|heic|heif|avif)"),HttpStatus.BAD_REQUEST);
        Path user = root.resolve(owner);
        Path year = user.resolve(name.substring(0,4));
        Path file = year.resolve(name);
        check(!Files.isSymbolicLink(user) && !Files.isSymbolicLink(year) && !Files.isSymbolicLink(file),HttpStatus.FORBIDDEN);
        return file;
    }

    @GetMapping("/photo")
    public ResponseEntity<FileSystemResource> download(@RequestAttribute("openid") String owner,
                                                        @RequestParam String name) {
        Path p = photo(owner,name);
        check(Files.isRegularFile(p),HttpStatus.NOT_FOUND);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).body(new FileSystemResource(p));
    }

    @PostMapping("/photo")
    public Map<String,Object> upload(@RequestAttribute("openid") String owner, @RequestParam UUID diaryId,
                                     @RequestParam String name, @RequestParam MultipartFile file) throws IOException {
        Path target = photo(owner,name);
        check(name.startsWith(name.substring(0,4)+"_"+diaryId+"_") &&
                !file.isEmpty() && file.getSize() <= 50L*1024*1024,HttpStatus.BAD_REQUEST);
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(),".upload-",".tmp");
        try {
            try (var input = file.getInputStream()) { Files.copy(input,temp,StandardCopyOption.REPLACE_EXISTING); }
            try { Files.createLink(target,temp); }
            catch (FileAlreadyExistsException ex) {
                check(Files.mismatch(target,temp)==-1,HttpStatus.CONFLICT);
            }
            return ApiResponse.success(name);
        } finally { Files.deleteIfExists(temp); }
    }

    @DeleteMapping("/sync/{id}")
    @Transactional
    public Map<String,Object> delete(@RequestAttribute("openid") String owner,@PathVariable String id,
                                     @RequestParam long base) {
        var versions=db.queryForList(
                "SELECT sync_seq FROM diary WHERE open_id=? AND diary_id=? AND deleted=0 FOR UPDATE",
                Long.class,owner,id);
        if (versions.isEmpty()) return ApiResponse.success(true);
        check(versions.get(0)==base,HttpStatus.CONFLICT);
        check(diaries.deleteDiary(owner,id),HttpStatus.CONFLICT);
        return ApiResponse.success(true);
    }

    @PutMapping("/sync/{id}")
    @Transactional
    public Map<String,Object> put(@RequestAttribute("openid") String owner, @PathVariable UUID id,
                                  @RequestBody Write request) throws IOException {
        Body body = request.body();
        check(body != null && request.operation()!=null && id.toString().equals(body.diaryId()) &&
                body.imageUrls()!=null && body.editorContent()!=null && body.logTime()!=null &&
                body.createTime()!=null && (!body.editorContent().isBlank() || !body.imageUrls().isEmpty()),
                HttpStatus.BAD_REQUEST);
        try { LocalDate.parse(body.logTime()); }
        catch (java.time.format.DateTimeParseException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST); }
        var old = db.queryForList("SELECT * FROM diary WHERE open_id=? AND diary_id=? FOR UPDATE",owner,id.toString());
        if (!old.isEmpty()) {
            Object deleted = old.get(0).get("deleted");
            check(Boolean.FALSE.equals(deleted) || "0".equals(String.valueOf(deleted)),HttpStatus.CONFLICT);
        }
        List<String> paths = new ArrayList<>();
        for (String name : body.imageUrls()) {
            Path path = photo(owner,name);
            check(name.startsWith(name.substring(0,4)+"_"+id+"_"),HttpStatus.BAD_REQUEST);
            check(Files.isRegularFile(path),HttpStatus.UNPROCESSABLE_ENTITY);
            paths.add(path.toString());
        }
        String images = json.writeValueAsString(paths);
        if (old.isEmpty()) {
            check(request.base()==0,HttpStatus.CONFLICT);
            db.update("""
                INSERT INTO diary(open_id,diary_id,editor_content,create_time,log_time,log_week,log_lunar,address,image_urls,sync_operation)
                VALUES(?,?,?,?,?,?,?,?,?,?)
                """,owner,id.toString(),body.editorContent(),body.createTime(),body.logTime(),body.logWeek(),
                    body.logLunar(),body.address(),images,request.operation().toString());
        } else {
            var row = old.get(0);
            long version = ((Number)row.get("sync_seq")).longValue();
            if (request.operation().toString().equals(row.get("sync_operation"))) {
                check(Objects.equals(body.editorContent(),row.get("editor_content")) &&
                        Objects.equals(body.address(),row.get("address")) && Objects.equals(images,row.get("image_urls")) &&
                        Objects.equals(body.createTime(),row.get("create_time")) && Objects.equals(body.logTime(),row.get("log_time")) &&
                        Objects.equals(body.logWeek(),row.get("log_week")) && Objects.equals(body.logLunar(),row.get("log_lunar")),
                        HttpStatus.CONFLICT);
                return ApiResponse.success(version);
            }
            check(version==request.base(),HttpStatus.CONFLICT);
            db.update("""
                UPDATE diary SET editor_content=?,create_time=?,log_time=?,log_week=?,log_lunar=?,address=?,image_urls=?,sync_operation=?
                WHERE open_id=? AND diary_id=? AND deleted=0
                """,body.editorContent(),body.createTime(),body.logTime(),body.logWeek(),body.logLunar(),
                    body.address(),images,request.operation().toString(),owner,id.toString());
        }
        return ApiResponse.success(db.queryForObject("SELECT sync_seq FROM diary WHERE open_id=? AND diary_id=?",
                Long.class,owner,id.toString()));
    }
}
