"""
生成 YLauncher 图标候选。
用法: python make-icon.py
输出: assets/icon-*.png (256x256)，选定后再转 .ico
"""
from PIL import Image, ImageDraw, ImageFont
import os

SIZE = 256
BG = (20, 22, 28)          # 与左栏主题色一致
PURPLE = (167, 139, 250)
PURPLE_DARK = (124, 92, 220)
GREEN = (52, 211, 153)
WHITE = (244, 244, 255)

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = HERE


def load_font(size):
    for name in ("consolab.ttf", "consola.ttf", "arialbd.ttf"):
        p = os.path.join(r"C:\Windows\Fonts", name)
        if os.path.exists(p):
            return ImageFont.truetype(p, size)
    return ImageFont.load_default()


def base_canvas(accent=PURPLE, radius=54):
    img = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle([0, 0, SIZE - 1, SIZE - 1], radius=radius, fill=BG)

    # 顶部对角光晕，让纯色块不那么死板
    glow = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    gd = ImageDraw.Draw(glow)
    gd.ellipse([-SIZE * 0.35, -SIZE * 0.65, SIZE * 1.25, SIZE * 0.55],
               fill=(*accent, 55))
    img = Image.alpha_composite(img, glow)

    # 底部一圈暗色压一下，增加层次
    shade = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    sd = ImageDraw.Draw(shade)
    sd.ellipse([-SIZE * 0.2, SIZE * 0.62, SIZE * 1.2, SIZE * 1.35],
               fill=(0, 0, 0, 60))
    img = Image.alpha_composite(img, shade)

    # 圆角裁切
    mask = Image.new("L", (SIZE, SIZE), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, SIZE - 1, SIZE - 1],
                                           radius=radius, fill=255)
    img.putalpha(mask)
    return img


def centered_text(img, text, font, fill):
    d = ImageDraw.Draw(img)
    bbox = d.textbbox((0, 0), text, font=font)
    w, h = bbox[2] - bbox[0], bbox[3] - bbox[1]
    d.text(((SIZE - w) / 2 - bbox[0], (SIZE - h) / 2 - bbox[1]),
           text, font=font, fill=fill)
    return img


def icon_null():
    """最直白的 NPE 梗：null"""
    img = base_canvas()
    return centered_text(img, "null", load_font(84), PURPLE)


def icon_0x00():
    """空指针地址梗：0x00"""
    img = base_canvas(accent=GREEN)
    return centered_text(img, "0x00", load_font(74), GREEN)


def icon_broken_arrow():
    """空指针的视觉化：一根断掉的箭头"""
    img = base_canvas()
    d = ImageDraw.Draw(img)
    y = SIZE // 2
    # 箭杆左段
    d.rounded_rectangle([44, y - 9, 106, y + 9], radius=9, fill=PURPLE)
    # 断开处画一个 X
    d.line([124, y - 16, 152, y + 16], fill=(240, 80, 80), width=8)
    d.line([152, y - 16, 124, y + 16], fill=(240, 80, 80), width=8)
    # 箭杆右段 + 箭头
    d.rounded_rectangle([170, y - 9, 198, y + 9], radius=9, fill=PURPLE)
    d.polygon([(214, y), (186, y - 22), (186, y + 22)], fill=PURPLE)
    return img


def icon_silverwolf():
    """从内置背景图裁银狼头部"""
    src_path = os.path.join(HERE, "..", "ui", "src", "main", "resources",
                            "backgrounds", "default.jpg")
    src = Image.open(src_path).convert("RGB")
    w, h = src.size
    # 头部大致区域（相对原图），按 1920x1080 估算
    cx, cy = int(w * 0.44), int(h * 0.34)
    half = int(min(w, h) * 0.26)
    box = (cx - half, cy - half, cx + half, cy + half)
    crop = src.crop(box).resize((SIZE, SIZE), Image.LANCZOS).convert("RGBA")

    mask = Image.new("L", (SIZE, SIZE), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, SIZE - 1, SIZE - 1],
                                           radius=54, fill=255)
    crop.putalpha(mask)
    return crop


def main():
    makers = {
        "icon-null.png": icon_null,
        "icon-0x00.png": icon_0x00,
        "icon-broken-arrow.png": icon_broken_arrow,
        "icon-silverwolf.png": icon_silverwolf,
    }
    for name, fn in makers.items():
        try:
            img = fn()
            path = os.path.join(OUT, name)
            img.save(path)
            print(f"OK  {name}")
        except Exception as e:
            print(f"FAIL {name}: {e}")


if __name__ == "__main__":
    main()
