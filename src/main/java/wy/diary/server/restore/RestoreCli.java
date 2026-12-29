package wy.diary.server.restore;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;

/** 本机管理员入口。仅处理指定账号，默认只读，输出不含日记正文。 */
public final class RestoreCli {
    public static void main(String[] args) throws Exception {
        var env = System.getenv();
        var ds = new DriverManagerDataSource(env.get("DB_URL"),env.get("DB_USERNAME"),env.get("DB_PASSWORD"));
        var service = new RestoreService(new JdbcTemplate(ds),
                new TransactionTemplate(new DataSourceTransactionManager(ds)), env.get("IMAGE_STORAGE_PATH"));
        try (var archive = new Archive(env.getOrDefault("RESTORE_OWNER",env.get("ANDROID_APPID")));
             var files = Files.list(Path.of(args[0]))) {
            for (var path : files.sorted().toList()) {
                try (var in = Files.newInputStream(path)) { archive.read(path.getFileName().toString(), in, true); }
            }
            var rows = service.preview(archive,false);
            var selected = rows.stream().filter(RestoreService.Row::recommended).toList();
            var digest = Archive.hash(Archive.JSON.writeValueAsBytes(rows));
            System.out.println("RESTORE preview " + rows.stream().collect(Collectors.groupingBy(
                    RestoreService.Row::kind,Collectors.counting())) + " photos=" +
                    selected.stream().mapToInt(RestoreService.Row::photos).sum() + " missing=" +
                    selected.stream().mapToInt(RestoreService.Row::missing).sum() + " digest=" + digest);
            if (args.length == 2 && !selected.isEmpty()) {
                Archive.require(digest.equals(args[1]));
                var keys = selected.stream().map(RestoreService.Row::key).collect(Collectors.toSet());
                System.out.println("RESTORE " + service.confirm(UUID.randomUUID().toString(),archive,rows,keys));
            }
        }
    }
}
