package wy.diary.server.restore;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import wy.diary.server.model.ApiResponse;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequestMapping("/api/restore")
public class RestoreController {
    private final RestoreService service;
    private final Path temp;
    private final Map<String,Task> tasks = new ConcurrentHashMap<>();
    private static class Task {
        final Archive archive;
        final long expires = System.currentTimeMillis() + 30 * 60_000;
        final List<RestoreService.Row> rows;
        volatile RestoreService.Result result;
        Task(Archive archive, List<RestoreService.Row> rows) { this.archive = archive; this.rows = rows; }
        Map<String,Object> view(String id) {
            return result == null ? Map.of("taskId",id,"rows",rows) : Map.of("taskId",id,"rows",List.of(),"result",result);
        }
    }
    public RestoreController(RestoreService service, @Value("${backup.temp.directory}") String temp) {
        this.service = service;
        this.temp = Path.of(temp);
    }

    @Scheduled(fixedDelay=60000)
    public void cleanup() throws IOException {
        for (var entry : tasks.entrySet()) {
            var task = entry.getValue();
            synchronized (task) {
                if (task.expires < System.currentTimeMillis() && tasks.remove(entry.getKey(),task))
                    task.archive.close();
            }
        }
    }

    @PostMapping("/preview")
    public synchronized Map<String,Object> preview(@RequestAttribute("openid") String owner,
            @RequestParam(required=false) MultipartFile[] files,
            @RequestParam(defaultValue="false") boolean server) throws IOException {
        cleanup();
        if (tasks.size() >= 12 || tasks.values().stream().filter(t -> t.archive.owner.equals(owner) && t.result == null).count() >= 5) return ApiResponse.error("恢复任务繁忙，请稍后再试");
        Archive a = new Archive(owner);
        try {
            if (server) {
                // 只读当前账号最近生成的个人包，文件名不由客户端提供。
                String prefix = "fish-diary-" + owner + "-";
                try (var paths = Files.list(temp)) {
                    Path latest = paths.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                            .filter(p -> p.getFileName().toString().matches(java.util.regex.Pattern.quote(prefix)+"\\d{8}-\\d{2}\\.zip"))
                            .max(Comparator.naturalOrder()).orElseThrow(() -> new IllegalStateException("服务器暂无可用的个人备份，请选择本地备份"));
                    try (var in = Files.newInputStream(latest)) { a.read("personal.zip",in,false); }
                }
            } else {
                Archive.require(files != null && files.length > 0 && files.length <= 10);
                for (var file : files) try (var in = file.getInputStream()) {
                    a.read(Objects.requireNonNull(file.getOriginalFilename()),in,false);
                }
            }
            String id = UUID.randomUUID().toString();
            Task task = new Task(a,service.preview(a,false));
            tasks.put(id,task);
            return ApiResponse.success(task.view(id));
        } catch (Exception e) {
            a.close();
            throw e;
        }
    }

    private Task owned(String id, String owner) {
        Task t = tasks.get(id);
        if (t == null || !owner.equals(t.archive.owner) || t.expires < System.currentTimeMillis())
            throw new IllegalStateException("预览已过期，请重新选择备份");
        return t;
    }

    @DeleteMapping("/{id}")
    public Map<String,Object> discard(@RequestAttribute("openid") String owner, @PathVariable String id) throws IOException {
        Task t = owned(id,owner);
        synchronized (t) {
            if (tasks.remove(id,t)) t.archive.close();
        }
        return ApiResponse.success(true);
    }

    @GetMapping("/{id}")
    public Map<String,Object> status(@RequestAttribute("openid") String owner,@PathVariable String id) {
        return ApiResponse.success(owned(id,owner).view(id));
    }

    @PostMapping("/{id}/confirm")
    public Map<String,Object> confirm(@RequestAttribute("openid") String owner,@PathVariable String id,
                                       @RequestBody Set<String> keys) {
        Task task = owned(id,owner);
        synchronized (task) {
            owned(id,owner);
            if (task.result == null) {
                task.result = service.confirm(id,task.archive,task.rows,keys);
            }
            return ApiResponse.success(task.result);
        }
    }

    @GetMapping("/history")
    public Map<String,Object> history(@RequestAttribute("openid") String owner) {
        return ApiResponse.success(service.history(owner));
    }

    @ExceptionHandler(Exception.class)
    public Map<String,Object> failed(Exception e) {
        if (e.getClass() == IllegalStateException.class && e.getMessage() != null &&
                Set.of("数据已变化，请重新预览","预览已过期，请重新选择备份","服务器暂无可用的个人备份，请选择本地备份").contains(e.getMessage()))
            return ApiResponse.error(e.getMessage());
        return ApiResponse.error("恢复失败，请检查备份完整性、大小和所属账号。全量备份请用本机工具恢复");
    }
}
