package com.yjx.launcher.ui.background;

import javafx.scene.image.Image;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 背景图读取与持久化。
 * 配置写在 {@code ~/.ylauncher/background.properties}，只记录自定义图片的绝对路径。
 * 刻意用 UTF-8 明文 key=value（不走 java.util.Properties 的 ISO-8859-1 转义），
 * 这样含中文的路径也不会乱码。
 * 所有 IO/解码失败都返回 null，由调用方回退内置背景，不向上抛异常。
 */
public final class BackgroundStore {

    /** 内置默认背景（classpath 资源，1920x1080）。 */
    static final String DEFAULT_RESOURCE = "/backgrounds/default.jpg";

    private static final String CONFIG_DIR = ".ylauncher";
    private static final String CONFIG_FILE = "background.properties";
    private static final String KEY_CUSTOM = "custom.background";

    /** JavaFX Image 原生支持的解码格式；webp 等不受支持，提前挡掉避免无谓的解码告警。 */
    private static final Set<String> SUPPORTED_EXTENSIONS = Set.of("jpg", "jpeg", "png", "gif", "bmp");

    private BackgroundStore() {
    }

    public static Path configPath() {
        return Paths.get(System.getProperty("user.home"), CONFIG_DIR, CONFIG_FILE);
    }

    /** 内置默认背景；资源缺失时返回 null。 */
    public static Image defaultImage() {
        try {
            java.net.URL resource = BackgroundStore.class.getResource(DEFAULT_RESOURCE);
            if (resource == null) {
                return null;
            }
            Image image = new Image(resource.toExternalForm());
            return isValid(image) ? image : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 配置里记录的自定义图片路径；无配置时返回 null。 */
    public static Path savedCustomPath() {
        Path config = configPath();
        if (!Files.isRegularFile(config)) {
            return null;
        }
        try {
            List<String> lines = Files.readAllLines(config, StandardCharsets.UTF_8);
            for (String raw : lines) {
                String line = raw.strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int eq = line.indexOf('=');
                if (eq <= 0 || !KEY_CUSTOM.equals(line.substring(0, eq).strip())) {
                    continue;
                }
                String value = line.substring(eq + 1).strip();
                if (value.isEmpty()) {
                    return null;
                }
                try {
                    return Paths.get(value);
                } catch (RuntimeException e) {
                    return null;
                }
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
        return null;
    }

    /** 记录自定义背景路径；写入失败也不影响界面。 */
    public static void saveCustomPath(Path file) {
        Path config = configPath();
        String content = "# YLauncher 背景配置（UTF-8）\n"
                + KEY_CUSTOM + "=" + file.toAbsolutePath() + "\n";
        try {
            Files.createDirectories(config.getParent());
            Files.writeString(config, content, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        } catch (IOException | RuntimeException ignored) {
            // 配置写不进去时只影响下次启动，界面继续用当前图片
        }
    }

    public static void clearCustomPath() {
        try {
            Files.deleteIfExists(configPath());
        } catch (IOException | RuntimeException ignored) {
            // 删除失败同上：不影响本次会话
        }
    }

    /** 加载本地图片；路径不可读、格式不支持、解码失败一律返回 null。 */
    public static Image loadFile(Path file) {
        if (file == null || !Files.isRegularFile(file) || !Files.isReadable(file)) {
            return null;
        }
        if (!SUPPORTED_EXTENSIONS.contains(extensionOf(file))) {
            return null;
        }
        try {
            URI uri = file.toUri();
            Image image = new Image(uri.toString());
            return isValid(image) ? image : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean isValid(Image image) {
        return image != null && !image.isError() && image.getWidth() > 0 && image.getHeight() > 0;
    }

    private static String extensionOf(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
