package com.yjx.launcher.ui.view;

import com.yjx.launcher.net.Http;
import com.yjx.launcher.skin.SkinTextures;
import javafx.scene.image.Image;
import javafx.scene.image.PixelReader;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;

import java.io.ByteArrayInputStream;

/**
 * 皮肤头像：从皮肤 PNG 裁出玩家正面头部（8x8 像素，游戏里头像就是这块）。
 *
 * <p>正版账号通过 {@link SkinTextures} 查皮肤；离线账号没有皮肤数据，界面保留首字母头像。</p>
 */
public final class SkinAvatar {

    private SkinAvatar() {
    }

    /** 按 UUID 查正版皮肤并裁成头像；失败（离线/接口挂/无皮肤）返回 null。后台线程调用。 */
    public static Image loadPremium(String uuid) {
        byte[] bytes = SkinTextures.fetchSkinBytes(new Http(), uuid);
        if (bytes == null || bytes.length < 100) {
            return null;
        }
        try {
            return cropHead(new Image(new ByteArrayInputStream(bytes)));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 从 64x64（或 64x32）皮肤图裁出头部并放大成 64x64 的像素块（最近邻，避免缩放糊化）。 */
    public static Image cropHead(Image skin) {
        if (skin == null || skin.isError()) {
            return null;
        }
        int width = (int) skin.getWidth();
        int height = (int) skin.getHeight();
        if (width < 64 || height < 32) {
            return null;
        }
        PixelReader reader = skin.getPixelReader();
        if (reader == null) {
            return null;
        }
        // 头部正面区域是 8x8，放大 8 倍 = 64x64：手动最近邻放大，
        // 交给 ImageView 缩放会经过纹理过滤，在 DPI 缩放下发糊
        int size = 8;
        int scale = 8;
        int outSize = size * scale;
        WritableImage out = new WritableImage(outSize, outSize);
        PixelWriter writer = out.getPixelWriter();
        for (int x = 0; x < size; x++) {
            for (int y = 0; y < size; y++) {
                int argb = reader.getArgb(8 + x, 8 + y);
                // 帽子层（hat layer）叠在头部正面之上：皮肤里的帽层是透明背景，
                // 只叠 alpha > 0 的像素。PCL 的头像就是这个效果（耳机 / 头盔 / 发饰都在帽层），
                // 看起来比纯头部有立体感
                int hat = reader.getArgb(40 + x, 8 + y);
                if ((hat >>> 24) > 0) {
                    argb = hat;
                }
                for (int dx = 0; dx < scale; dx++) {
                    for (int dy = 0; dy < scale; dy++) {
                        writer.setArgb(x * scale + dx, y * scale + dy, argb);
                    }
                }
            }
        }
        return out;
    }

    /** 默认皮肤头像缓存（从已安装版本 jar 里提取的史蒂夫头）。 */
    private static Image defaultHead;

    /** 离线头像：优先用内置默认皮肤，其次从已安装版本的 client jar 里提取；失败返回 null。 */
    public static Image loadDefault(java.nio.file.Path gameDir) {
        if (defaultHead != null) {
            return defaultHead;
        }
        // 内置默认皮肤（随应用发布）：不管游戏目录里有没有版本都能显示头像
        try (var in = SkinAvatar.class.getResourceAsStream("/com/yjx/launcher/ui/default-skin.png")) {
            if (in != null) {
                Image head = cropHead(new Image(in));
                if (head != null) {
                    defaultHead = head;
                    return head;
                }
            }
        } catch (Throwable ignored) {
            // 资源读不到就退回扫版本 jar
        }
        if (gameDir == null) {
            return null;
        }
        java.nio.file.Path versions = gameDir.resolve("versions");
        if (!java.nio.file.Files.isDirectory(versions)) {
            return null;
        }
        try (var dirs = java.nio.file.Files.list(versions)) {
            for (java.nio.file.Path dir : dirs.filter(java.nio.file.Files::isDirectory).toList()) {
                try (var files = java.nio.file.Files.list(dir)) {
                    for (java.nio.file.Path jar : files
                            .filter(path -> path.toString().endsWith(".jar")).toList()) {
                        Image head = defaultHeadFromJar(jar);
                        if (head != null) {
                            defaultHead = head;
                            return head;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // 没有可用的 jar 就返回 null，界面退回首字母
        }
        return null;
    }

    private static Image defaultHeadFromJar(java.nio.file.Path jar) {
        try (var zip = new java.util.zip.ZipFile(jar.toFile())) {
            for (String name : new String[]{
                    "assets/minecraft/textures/entity/player/wide/steve.png",
                    "assets/minecraft/textures/entity/steve.png"}) {
                var entry = zip.getEntry(name);
                if (entry != null) {
                    try (var in = zip.getInputStream(entry)) {
                        return cropHead(new Image(new ByteArrayInputStream(in.readAllBytes())));
                    }
                }
            }
        } catch (Throwable ignored) {
            // 不是有效 jar / 没有默认皮肤
        }
        return null;
    }
}
