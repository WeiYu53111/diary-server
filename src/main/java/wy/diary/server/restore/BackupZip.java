package wy.diary.server.restore;

import java.io.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.zip.*;

/** 流式生成文件清单，避免创建第二份图片副本。 */
public final class BackupZip extends ZipOutputStream {
    private final Map<String,String> checks = new TreeMap<>();
    private final String scope;
    private final MessageDigest md = Archive.digest();
    private int photos;
    private int diaries;
    private String name;

    public BackupZip(OutputStream out,String scope) { super(out); this.scope = scope; }
    public void count(int count) { diaries += count; }

    @Override public void putNextEntry(ZipEntry entry) throws IOException {
        super.putNextEntry(entry);
        name = entry.getName();
        md.reset();
    }
    @Override public void write(byte[] bytes, int off, int len) throws IOException {
        super.write(bytes,off,len);
        md.update(bytes,off,len);
    }
    @Override public void closeEntry() throws IOException {
        super.closeEntry();
        if (name != null) {
            checks.put(name,HexFormat.of().formatHex(md.digest()));
            if (!name.endsWith(".json") && !name.endsWith(".DS_Store")) photos++;
            name = null;
        }
    }
    public void manifest() throws IOException {
        byte[] data = Archive.JSON.writeValueAsBytes(Map.of("version",2,"scope",scope,
                "createdAt",Instant.now().toString(),"diaries",diaries,"photos",photos,"sha256",checks));
        putNextEntry(new ZipEntry("manifest.json"));
        write(data);
        closeEntry();
    }
}
