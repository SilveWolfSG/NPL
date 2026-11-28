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

    /** 从 64x64（或 64x32）皮肤图裁出头部 8x8。 */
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
        int size = 8;
        WritableImage out = new WritableImage(size, size);
        PixelWriter writer = out.getPixelWriter();
        for (int x = 0; x < size; x++) {
            for (int y = 0; y < size; y++) {
                writer.setArgb(x, y, reader.getArgb(8 + x, 8 + y));
            }
        }
        return out;
    }
}
