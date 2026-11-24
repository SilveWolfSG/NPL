package com.yjx.launcher.util;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** 旧版本 natives jar 解压（排除 META-INF 与签名文件）。 */
public final class ZipExtractor {

    private ZipExtractor() {
    }

    public static int extract(Path zip, Path targetDir, List<String> excludePrefixes) throws IOException {
        Files.createDirectories(targetDir);
        List<String> excludes = excludePrefixes == null ? List.of() : excludePrefixes;
        int count = 0;
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            var entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                if (e.isDirectory()) {
                    continue;
                }
                String name = e.getName();
                if (isExcluded(name, excludes)) {
                    continue;
                }
                // 防 Zip Slip
                Path out = targetDir.resolve(name).normalize();
                if (!out.startsWith(targetDir)) {
                    continue;
                }
                Files.createDirectories(out.getParent());
                try (InputStream in = zf.getInputStream(e); OutputStream os = Files.newOutputStream(out)) {
                    in.transferTo(os);
                }
                count++;
            }
        }
        return count;
    }

    private static boolean isExcluded(String name, List<String> excludes) {
        for (String ex : excludes) {
            if (name.startsWith(ex)) {
                return true;
            }
        }
        return name.endsWith(".RSA") || name.endsWith(".DSA") || name.endsWith(".SF");
    }
}
