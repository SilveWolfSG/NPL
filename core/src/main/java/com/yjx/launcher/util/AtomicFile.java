package com.yjx.launcher.util;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * 原子写文件：同目录临时文件 → fsync → 原子改名覆盖目标。
 *
 * <p>启动器的配置 / 版本 JSON 一旦写到一半断电或进程被杀，目标文件会变成半截内容
 * 甚至 0 字节（用户最痛的就是「设置怎么没了」）。这里保证：要么保留旧内容，
 * 要么得到完整新内容，不会出现第三种状态。</p>
 *
 * <p>注意：临时文件必须和目标文件在<b>同一目录/同一分区</b>，{@code ATOMIC_MOVE} 才成立；
 * 不支持原子改名时退化为普通移动（仍然比直接写目标安全）。</p>
 */
public final class AtomicFile {

    private AtomicFile() {
    }

    /** 原子写 UTF-8 文本。 */
    public static void writeString(Path target, String content) throws IOException {
        write(target, content == null ? new byte[0] : content.getBytes(StandardCharsets.UTF_8));
    }

    /** 原子写字节。 */
    public static void write(Path target, byte[] bytes) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = Files.createTempFile(parent, target.getFileName().toString(), ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(tmp, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes == null ? new byte[0] : bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                // fsync：确保数据真正落盘，否则断电时会留下「文件存在但内容是空的」
                channel.force(true);
            }
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                // 少数文件系统不支持原子改名：退化为普通替换
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            // 成功时 tmp 已被 move 走；失败时清掉残留
            Files.deleteIfExists(tmp);
        }
    }
}
