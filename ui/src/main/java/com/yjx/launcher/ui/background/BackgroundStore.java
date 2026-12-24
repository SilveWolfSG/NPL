package com.yjx.launcher.ui.background;

import javafx.scene.image.Image;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 背景图读取与持久化。
 *
 * <p>配置写在 {@code ~/.ylauncher/background.properties}（UTF-8 明文 key=value，
 * 不走 java.util.Properties 的 ISO-8859-1 转义）。背景不切图，只存「原图 + 焦点 + 缩放」：</p>
 * <pre>
 * background.custom=&lt;原图绝对路径&gt;
 * background.focusX=0.5      # 焦点在图片上的归一化坐标 0..1
 * background.focusY=0.42
 * background.zoom=1.0        # 用户额外缩放倍数，&gt;= 1
 * </pre>
 *
 * <p>所有 IO/解码失败都返回 null，由调用方回退内置背景，不向上抛异常。</p>
 */
public final class BackgroundStore {

    /** 内置默认背景（classpath 资源，1920x1080）。 */
    static final String DEFAULT_RESOURCE = "/backgrounds/default.jpg";

    private static final String CONFIG_FILE = "background.properties";
    private static final String BACKGROUND_DIR = "backgrounds";
    private static final String KEY_CUSTOM = "background.custom";
    private static final String KEY_FOCUS_X = "background.focusX";
    private static final String KEY_FOCUS_Y = "background.focusY";
    private static final String KEY_ZOOM = "background.zoom";
    /** 旧版本键，读的时候兼容一下。 */
    private static final String KEY_CUSTOM_LEGACY = "custom.background";

    /** JavaFX Image 原生支持的解码格式；webp 等不受支持，提前挡掉避免无谓的解码告警。 */
    private static final Set<String> SUPPORTED_EXTENSIONS = Set.of("jpg", "jpeg", "png", "gif", "bmp");

    private BackgroundStore() {
    }

    /** 背景显示参数：原图路径 + 焦点归一化坐标 + 额外缩放（>=1）。 */
    public record FocusSettings(Path imagePath, double focusX, double focusY, double zoom) {

        public static FocusSettings centered(Path imagePath) {
            return new FocusSettings(imagePath, 0.5, 0.5, 1.0);
        }
    }

    public static Path configPath() {
        return com.yjx.launcher.AppPaths.configDir().resolve(CONFIG_FILE);
    }

    /** 旧版裁剪文件目录；现在不再生成，但恢复默认时顺手清掉历史残留。 */
    public static Path customBackgroundDir() {
        return com.yjx.launcher.AppPaths.configDir().resolve(BACKGROUND_DIR);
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

    /**
     * 内置默认背景的异步版本：解码在 JavaFX 后台加载线程里做，不占 JavaFX 线程。
     * 结果（失败为 null）在 JavaFX 线程回调；须在 JavaFX 线程调用。
     */
    public static void defaultImageAsync(Consumer<Image> onResult) {
        if (onResult == null) {
            return;
        }
        try {
            java.net.URL resource = BackgroundStore.class.getResource(DEFAULT_RESOURCE);
            if (resource == null) {
                onResult.accept(null);
                return;
            }
            awaitLoaded(new Image(resource.toExternalForm(), true), onResult);
        } catch (RuntimeException e) {
            onResult.accept(null);
        }
    }

    /** 读取背景参数；没有配置或路径为空时返回 null。 */
    public static FocusSettings loadSettings() {
        Map<String, String> values = readAll();
        String raw = values.get(KEY_CUSTOM);
        if (raw == null || raw.isBlank()) {
            raw = values.get(KEY_CUSTOM_LEGACY);
        }
        if (raw == null || raw.isBlank()) {
            return null;
        }
        Path path;
        try {
            path = Paths.get(raw);
        } catch (RuntimeException e) {
            return null;
        }
        double focusX = parseDouble(values.get(KEY_FOCUS_X), 0.5);
        double focusY = parseDouble(values.get(KEY_FOCUS_Y), 0.5);
        double zoom = parseDouble(values.get(KEY_ZOOM), 1.0);
        return new FocusSettings(path, clamp01(focusX), clamp01(focusY), Math.max(1.0, zoom));
    }

    /** 写入「原图 + 焦点 + 缩放」四个键；写入失败只影响下次启动。 */
    public static void saveSettings(Path image, double focusX, double focusY, double zoom) {
        if (image == null) {
            return;
        }
        Map<String, String> values = new LinkedHashMap<>();
        values.put(KEY_CUSTOM, image.toAbsolutePath().toString());
        values.put(KEY_FOCUS_X, format(clamp01(focusX)));
        values.put(KEY_FOCUS_Y, format(clamp01(focusY)));
        values.put(KEY_ZOOM, format(Math.max(1.0, zoom)));

        List<String> lines = new ArrayList<>();
        lines.add("# NullPointer 背景配置（UTF-8）");
        for (Map.Entry<String, String> entry : values.entrySet()) {
            lines.add(entry.getKey() + "=" + entry.getValue());
        }
        Path config = configPath();
        try {
            com.yjx.launcher.util.AtomicFile.writeString(config, String.join("\n", lines) + "\n");
        } catch (IOException | RuntimeException ignored) {
            // 配置写不进去时只影响下次启动，界面继续用当前背景
        }
    }

    /** 恢复默认：删掉 4 个键，并清掉旧版可能残留的裁剪文件。 */
    public static void clearCustom() {
        removeCustomKeys();
        deleteLegacyCroppedFiles();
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

    /**
     * 异步加载本地图片：先做与 {@link #loadFile} 相同的路径/格式校验，解码交给 JavaFX 后台加载线程
     * （用户壁纸可能是几千万像素的原图，同步解码会卡住 JavaFX 线程）。
     * 结果（校验或解码失败为 null）保证在 JavaFX 线程回调；须在 JavaFX 线程调用。
     */
    public static void loadFileAsync(Path file, Consumer<Image> onResult) {
        if (onResult == null) {
            return;
        }
        if (file == null || !Files.isRegularFile(file) || !Files.isReadable(file)
                || !SUPPORTED_EXTENSIONS.contains(extensionOf(file))) {
            onResult.accept(null);
            return;
        }
        try {
            awaitLoaded(new Image(file.toUri().toString(), true), onResult);
        } catch (RuntimeException e) {
            onResult.accept(null);
        }
    }

    /** 等后台加载的 Image 出结果（加载完成或失败），只回调一次。Image 的属性变更在 JavaFX 线程触发。 */
    private static void awaitLoaded(Image image, Consumer<Image> onResult) {
        boolean[] done = {false};
        Runnable check = () -> {
            if (done[0]) {
                return;
            }
            if (image.isError()) {
                done[0] = true;
                onResult.accept(null);
                return;
            }
            if (image.getProgress() >= 1.0 && image.getWidth() > 0 && image.getHeight() > 0) {
                done[0] = true;
                onResult.accept(image);
            }
        };
        image.progressProperty().addListener((obs, oldValue, value) -> check.run());
        image.errorProperty().addListener((obs, oldValue, value) -> check.run());
        image.widthProperty().addListener((obs, oldValue, value) -> check.run());
        check.run();
    }

    // ===== 内部 =====

    private static Map<String, String> readAll() {
        Map<String, String> values = new LinkedHashMap<>();
        Path config = configPath();
        if (!Files.isRegularFile(config)) {
            return values;
        }
        try {
            for (String raw : readLines(config)) {
                String line = raw.strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                values.put(line.substring(0, eq).strip(), line.substring(eq + 1).strip());
            }
        } catch (IOException | RuntimeException ignored) {
            // 读不出来当作空配置
        }
        return values;
    }

    /** 读配置行：顺手去掉首行可能存在的 UTF-8 BOM（部分编辑器存盘会加）。 */
    private static List<String> readLines(Path config) throws IOException {
        List<String> lines = Files.readAllLines(config, StandardCharsets.UTF_8);
        if (!lines.isEmpty() && lines.get(0).startsWith("\uFEFF")) {
            lines.set(0, lines.get(0).substring(1));
        }
        return lines;
    }

    private static void removeCustomKeys() {
        Path config = configPath();
        if (!Files.isRegularFile(config)) {
            return;
        }
        Set<String> ours = Set.of(KEY_CUSTOM, KEY_FOCUS_X, KEY_FOCUS_Y, KEY_ZOOM, KEY_CUSTOM_LEGACY);
        try {
            List<String> kept = new ArrayList<>();
            for (String raw : readLines(config)) {
                String line = raw.strip();
                int eq = line.indexOf('=');
                if (eq > 0 && ours.contains(line.substring(0, eq).strip())) {
                    continue;
                }
                kept.add(raw);
            }
            boolean onlyNoise = kept.stream()
                    .allMatch(line -> line.isBlank() || line.strip().startsWith("#"));
            if (onlyNoise) {
                Files.deleteIfExists(config);
                return;
            }
            com.yjx.launcher.util.AtomicFile.writeString(config, String.join("\n", kept) + "\n");
        } catch (IOException | RuntimeException ignored) {
            // 删不掉就留着，不影响本次会话
        }
    }

    /** 只删除旧版生成的 custom.* 文件（用户原图绝不动）。 */
    private static void deleteLegacyCroppedFiles() {
        Path dir = customBackgroundDir();
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (var stream = Files.list(dir)) {
            stream.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).startsWith("custom."))
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                            // 删不掉也不影响使用
                        }
                    });
        } catch (IOException | RuntimeException ignored) {
            // 同上
        }
    }

    private static double parseDouble(String value, double fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            double parsed = Double.parseDouble(value.strip());
            return Double.isFinite(parsed) ? parsed : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static double clamp01(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }

    private static String format(double value) {
        return String.format(Locale.ROOT, "%.4f", value);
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
