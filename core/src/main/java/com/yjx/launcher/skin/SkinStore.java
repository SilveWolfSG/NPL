package com.yjx.launcher.skin;

import com.yjx.launcher.AppPaths;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 皮肤文件库：{@code ~/.nullpointer/skins/<名字>.png}。
 *
 * <p>只管「文件」这一层：校验、列出、导入、删除、读路径。怎么用（1.19.2 以前的资源包、
 * 1.19.3+ 的 CustomSkinLoader）交给 {@link SkinApplier}。</p>
 *
 * <p>校验规则（PCL 同款）：必须是能解码的 PNG，且尺寸只能是
 * <b>64×64</b>（1.8+ 现代皮肤）或 <b>64×32</b>（1.7 及以前旧版皮肤）。
 * 其它尺寸游戏不吃，直接拒绝并说清当前尺寸，免得用户以为是启动器坏了。</p>
 */
public final class SkinStore {

    /** 现代皮肤宽高。 */
    public static final int MODERN_SIZE = 64;
    /** 旧版皮肤高度（宽度同样是 64）。 */
    public static final int LEGACY_HEIGHT = 32;

    /** PNG 文件头：89 50 4E 47 0D 0A 1A 0A。 */
    private static final byte[] PNG_MAGIC = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

    private final Path dir;

    /** 默认库：{@code <配置目录>/skins}。 */
    public SkinStore() {
        this(AppPaths.configDir().resolve("skins"));
    }

    /** 指定库目录（测试 / CLI 用）。 */
    public SkinStore(Path dir) {
        this.dir = dir.toAbsolutePath().normalize();
    }

    public Path dir() {
        return dir;
    }

    /** 目录不存在就建出来；建不出来返回 false（导入时会再报一次带原因的错）。 */
    public boolean ensureDir() {
        try {
            Files.createDirectories(dir);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * 列出库里的皮肤（跳过读不出来的文件，按名字排序）。
     *
     * <p>不缓存：一次列表最多几十个几十 KB 的 PNG，直接读比维护缓存简单，
     * 也不会出现「手动删了文件界面还在」的错位。</p>
     */
    public List<SkinInfo> list() {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<SkinInfo> out = new ArrayList<>();
        try (var stream = Files.list(dir)) {
            for (Path file : stream.toList()) {
                if (!isPng(file)) {
                    continue;
                }
                SkinInfo info = inspect(file);
                if (info != null) {
                    out.add(info);
                }
            }
        } catch (IOException e) {
            return List.of();
        }
        out.sort(Comparator.comparing(SkinInfo::name, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    /** 按名字拿文件路径（不保证存在）。 */
    public Path file(String name) {
        return dir.resolve(sanitizeName(name) + ".png");
    }

    /** 读单个皮肤；文件不存在或不是合法 PNG 返回 null。 */
    public SkinInfo read(String name) {
        Path target = file(name);
        return Files.isRegularFile(target) ? inspect(target) : null;
    }

    /**
     * 校验一个候选 PNG 文件（不复制、不入库）。
     *
     * @return 合法返回 null，非法返回中文原因
     */
    public static String validate(Path png) {
        if (png == null || !Files.isRegularFile(png)) {
            return "文件不存在：" + png;
        }
        String name = png.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!name.endsWith(".png")) {
            return "只支持 PNG 文件（当前是 " + png.getFileName() + "）";
        }
        if (!hasPngMagic(png)) {
            return "这不是有效的 PNG 图片（文件头不对，可能是改了后缀的其它格式）";
        }
        BufferedImage image;
        try {
            image = ImageIO.read(png.toFile());
        } catch (IOException e) {
            return "PNG 解码失败：" + e.getMessage();
        }
        if (image == null) {
            return "PNG 解码失败（ImageIO 读不出像素数据）";
        }
        int w = image.getWidth();
        int h = image.getHeight();
        if (w == MODERN_SIZE && (h == MODERN_SIZE || h == LEGACY_HEIGHT)) {
            return null;
        }
        return "皮肤尺寸必须是 64×64（现代）或 64×32（旧版），当前是 " + w + "×" + h;
    }

    /**
     * 导入一个 PNG 到皮肤库（复制）。
     *
     * @param source 源文件
     * @param wanted 期望的皮肤名（空则用源文件名）；重名自动加 {@code -2}、{@code -3}
     */
    public SkinResult importSkin(Path source, String wanted) {
        String problem = validate(source);
        if (problem != null) {
            return SkinResult.failure("导入失败：" + problem);
        }
        String base = (wanted == null || wanted.isBlank())
                ? source.getFileName().toString()
                : wanted;
        String clean = sanitizeName(base);
        if (clean.isEmpty()) {
            return SkinResult.failure("导入失败：皮肤名不能为空");
        }
        if (!ensureDir()) {
            return SkinResult.failure("导入失败：无法创建皮肤库目录 " + dir);
        }
        Path target = uniqueTarget(clean);
        try {
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            return SkinResult.failure("导入失败：复制到皮肤库出错 —— " + e.getMessage());
        }
        return SkinResult.success("已导入皮肤「" + stripPng(target.getFileName().toString()) + "」", target);
    }

    /** 导入并沿用源文件名。 */
    public SkinResult importSkin(Path source) {
        return importSkin(source, null);
    }

    /** 删除库里的某个皮肤（只删库文件，不影响已经写进游戏的资源包 / 配置副本）。 */
    public SkinResult delete(String name) {
        Path target = file(name);
        if (!Files.isRegularFile(target)) {
            return SkinResult.failure("皮肤「" + sanitizeName(name) + "」不在库里");
        }
        try {
            Files.delete(target);
        } catch (IOException e) {
            return SkinResult.failure("删除失败：" + e.getMessage());
        }
        return SkinResult.success("已从皮肤库删除「" + sanitizeName(name) + "」", null);
    }

    // ===== 内部工具 =====

    /** 读尺寸 + 大小，顺便再校验一次（库里可能被人手动塞了非法文件）。 */
    private static SkinInfo inspect(Path file) {
        if (validate(file) != null) {
            return null;
        }
        try {
            BufferedImage image = ImageIO.read(file.toFile());
            if (image == null) {
                return null;
            }
            return new SkinInfo(stripPng(file.getFileName().toString()), file,
                    image.getWidth(), image.getHeight(), Files.size(file));
        } catch (IOException e) {
            return null;
        }
    }

    private Path uniqueTarget(String clean) {
        Path target = dir.resolve(clean + ".png");
        int suffix = 2;
        while (Files.exists(target)) {
            target = dir.resolve(clean + "-" + suffix + ".png");
            suffix++;
        }
        return target;
    }

    private static boolean isPng(Path file) {
        return Files.isRegularFile(file)
                && file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".png");
    }

    private static boolean hasPngMagic(Path file) {
        byte[] head = new byte[PNG_MAGIC.length];
        try (InputStream in = Files.newInputStream(file)) {
            int read = in.readNBytes(head, 0, head.length);
            if (read < head.length) {
                return false;
            }
        } catch (IOException e) {
            return false;
        }
        for (int i = 0; i < PNG_MAGIC.length; i++) {
            if (head[i] != PNG_MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * 文件名清洗：去掉 Windows 非法字符与路径分隔符，去掉 .png 后缀，限长 60。
     *
     * <p>皮肤名是用户从「导入」对话框里带进来的，绝不能让它把路径带出皮肤库目录
     * （{@code ../} 之类），所以这里一律把非法字符替换成下划线。</p>
     */
    public static String sanitizeName(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.strip();
        if (value.toLowerCase(Locale.ROOT).endsWith(".png")) {
            value = value.substring(0, value.length() - 4);
        }
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean bad = c < 0x20 || "<>:\"/\\|?*".indexOf(c) >= 0;
            sb.append(bad ? '_' : c);
        }
        String clean = sb.toString().strip();
        if (clean.length() > 60) {
            clean = clean.substring(0, 60);
        }
        return clean;
    }

    private static String stripPng(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        return lower.endsWith(".png") ? fileName.substring(0, fileName.length() - 4) : fileName;
    }
}
