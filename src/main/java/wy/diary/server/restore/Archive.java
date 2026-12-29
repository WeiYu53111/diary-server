package wy.diary.server.restore;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.zip.*;

/** 只读取明确支持的条目。ZIP 的路径不会用作临时文件名。 */
public final class Archive implements AutoCloseable {
    static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    static final long MB = 1024L * 1024;
    final Path dir;
    final String owner;
    final Map<String, Entry> entries = new LinkedHashMap<>();
    final Map<String, Path> images = new HashMap<>();
    private long size;
    private long jsonSize;
    private int files;

    record Entry(String diaryId, String editorContent, String createTime, String logTime,
                 String logWeek, String logLunar, String address, List<String> imageUrls) {}
    public Archive(String owner) throws IOException {
        require(owner != null && owner.matches("[a-zA-Z0-9_-]{1,64}"));
        this.owner = owner;
        dir = Files.createTempDirectory("diary-import-");
    }
    static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("备份格式、大小、账号或校验信息不正确");
    }
    static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    static String hash(byte[] data) { return HexFormat.of().formatHex(digest().digest(data)); }

    private Path copy(InputStream in, long max) throws IOException {
        require(++files <= 10000);
        Path tmp = Files.createTempFile(dir, "part", ".tmp");
        try (var out = Files.newOutputStream(tmp)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) {
                require((max -= n) >= 0 && (size += n) <= 1024 * MB);
                out.write(buf, 0, n);
            }
        }
        return tmp;
    }

    public void read(String file, InputStream input, boolean admin) throws IOException {
        if (file.endsWith(".json")) {
            require(yearFile(file));
            parse(copy(input, 16 * MB));
            return;
        }
        require(file.toLowerCase(Locale.ROOT).endsWith(".zip"));
        Map<String,String> checks = new TreeMap<>();
        JsonNode manifest = null;
        boolean full = false;
        boolean matched = false;
        // ZipFile 校验中央目录，避免把截断的 ZIP 作为完整备份处理。
        Path archive = copy(input, 512 * MB);
        try (var zip = new ZipFile(archive.toFile())) {
            require(zip.size() <= 10000);
            var it = zip.entries();
            while (it.hasMoreElements()) {
                var item = it.nextElement();
                String name = item.getName();
                require(!name.startsWith("/") && !name.contains("\\") && !name.contains(":")
                        && !name.contains("..") && !name.contains("//"));
                if (item.isDirectory()) continue;
                Path part;
                var crc = new CRC32();
                MessageDigest md = digest();
                try (var in = new CheckedInputStream(new DigestInputStream(zip.getInputStream(item), md), crc)) {
                    part = copy(in, name.endsWith(".json") ? 16 * MB : 50 * MB);
                }
                require(crc.getValue() == item.getCrc());
                if (name.equals("manifest.json")) {
                    require(manifest == null);
                    manifest = JSON.readTree(part.toFile());
                    continue;
                }
                require(checks.put(name, HexFormat.of().formatHex(md.digest())) == null);
                if (name.endsWith("/.DS_Store") || name.equals(".DS_Store")) continue;
                if (name.startsWith("diary/") && name.endsWith(".json")) {
                    if (yearFile(name.substring(6))) { parse(part); matched = true; }
                    else require(admin);
                    continue;
                }
                String prefix = owner + "/images/";
                if (name.startsWith("images/")) {
                    full = true;
                    require(admin);
                    prefix = "images/" + owner + "/";
                    if (!name.startsWith(prefix)) continue;
                }
                require(name.startsWith(prefix));
                String base = imageName(name);
                require(name.equals(prefix + base.substring(0,4) + "/" + base));
                Path old = images.putIfAbsent(base, part);
                require(old == null || Files.mismatch(old, part) == -1);
            }
        }
        if (manifest != null) {
            require(manifest.path("version").asInt() == 2 && (admin || "personal".equals(manifest.path("scope").asText()))
                    && manifest.path("sha256").equals(JSON.valueToTree(checks)));
        }
        require(admin || (!full && matched));
        Files.delete(archive);
    }

    private boolean yearFile(String name) {
        return name.startsWith(owner + "-") && name.substring(owner.length()+1).matches("\\d{4}\\.json");
    }
    static String imageName(String raw) {
        String name = raw.substring(raw.lastIndexOf('/')+1);
        require(name.matches("(?i)\\d{4}[a-z0-9_-]{1,190}\\.(jpg|jpeg|png|webp|gif|heic|heif|avif|bmp)"));
        return name;
    }
    private void parse(Path file) throws IOException {
        require((jsonSize += Files.size(file)) <= 32 * MB);
        var root = JSON.readTree(file.toFile());
        require(root.isObject());
        for (var row : root) {
            require(row.isObject() && row.path("diaryId").asText().matches("[a-zA-Z0-9_-]{1,64}")
                    && row.path("editorContent").isTextual() && row.path("createTime").isTextual()
                    && (!row.has("imageUrls") || row.path("imageUrls").isArray()));
            var names = new ArrayList<String>();
            for (var image : row.path("imageUrls")) names.add(imageName(image.asText()));
            String day = row.path("logTime").asText();
            LocalDate.parse(day);
            var entry = new Entry(row.get("diaryId").asText(), row.get("editorContent").asText(),
                    row.get("createTime").asText(), day, row.path("logWeek").asText(""),
                    row.path("logLunar").asText(""), row.path("address").asText(""), names);
            require(entries.size() < 20000);
            String key = hash(JSON.writeValueAsBytes(entry));
            entries.putIfAbsent(key, entry);
        }
    }
    public void close() throws IOException {
        try (var files = Files.list(dir)) {
            for (Path p : files.toList()) Files.deleteIfExists(p);
        }
        Files.deleteIfExists(dir);
    }
}
