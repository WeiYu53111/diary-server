package wy.diary.server.restore;

import org.junit.jupiter.api.Test;
import java.io.*;
import java.nio.file.*;
import java.util.zip.*;
import static org.junit.jupiter.api.Assertions.*;

class ArchiveTest {
    private static final String ROW = """
        {"2025062201":{"diaryId":"one","editorContent":"测试","createTime":"2025-06-22 05:00:00",
         "logTime":"2025-06-22","imageUrls":["/old/20250622_test.jpg"]}}
        """;
    private byte[] archive(String owner, String image, boolean manifest) throws Exception {
        var out = new ByteArrayOutputStream();
        try(var zip = new BackupZip(out,"personal")) {
            zip.putNextEntry(new ZipEntry("diary/"+owner+"-2025.json"));
            zip.write(ROW.getBytes());
            zip.closeEntry();
            zip.count(1);
            zip.putNextEntry(new ZipEntry(image));
            zip.write(new byte[]{-1,-40,-1,0});
            zip.closeEntry();
            if (manifest) zip.manifest();
        }
        return out.toByteArray();
    }
    @Test void combinesVersionsAndRemovesTemporaryCopies() throws Exception {
        Path tmp;
        try (var a = new Archive("abc")) {
            tmp = a.dir;
            a.read("abc-2025.json",new ByteArrayInputStream(ROW.getBytes()),false);
            for (boolean v2 : new boolean[]{true,false}) {
                a.read("test.zip",new ByteArrayInputStream(archive("abc","abc/images/2025/20250622_test.jpg",v2)),false);
            }
            assertEquals(1,a.entries.size());
            assertEquals(1,a.images.size());
        }
        assertFalse(Files.exists(tmp));
    }
    @Test void rejectsWrongOwnerTraversalFullAndCorruption() throws Exception {
        for (String path : new String[]{"../20250622_test.jpg","images/abc/2025/20250622_test.jpg",
                "other/images/2025/20250622_test.jpg"}) {
            try(var a = new Archive("abc")) {
                assertThrows(IllegalArgumentException.class,()->a.read("test.zip",
                        new ByteArrayInputStream(archive("abc",path,false)),false));
            }
        }
        try(var a = new Archive("abc")) {
            assertThrows(IllegalArgumentException.class,()->a.read("other-2025.json",new ByteArrayInputStream(ROW.getBytes()),false));
            assertThrows(IOException.class,()->a.read("test.zip",new ByteArrayInputStream(new byte[10]),false));
        }
    }
    @Test void rejectsInvalidManifest() throws Exception {
        var out = new ByteArrayOutputStream();
        try(var zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("diary/abc-2025.json"));
            zip.write(ROW.getBytes());
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write("{\"version\":2,\"scope\":\"personal\",\"sha256\":{}}".getBytes());
            zip.closeEntry();
        }
        try(var a = new Archive("abc")) {
            assertThrows(IllegalArgumentException.class,()->a.read("test.zip",new ByteArrayInputStream(out.toByteArray()),false));
        }
    }
}
