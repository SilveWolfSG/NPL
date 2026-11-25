"""
NullPointer Launcher 图标 v2 —— 追求好看而不是直白。
用法: python make-icon2.py
输出: assets/v2-*.png (256x256)
"""
import os
import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

SIZE = 256
HERE = os.path.dirname(os.path.abspath(__file__))

# 主题色（与启动器左栏一致）
PURPLE = (167, 139, 250)
PURPLE_DEEP = (91, 61, 168)
CYAN = (125, 211, 252)
GREEN = (74, 222, 128)


def load_font(size, bold=True):
    names = ("consolab.ttf", "consola.ttf") if bold else ("consola.ttf",)
    for n in names:
        p = os.path.join(r"C:\Windows\Fonts", n)
        if os.path.exists(p):
            return ImageFont.truetype(p, size)
    return ImageFont.load_default()


def radial(size, inner_rgb, outer_rgb, cx=0.5, cy=0.35, radius=0.95):
    y, x = np.ogrid[0:size, 0:size]
    d = np.sqrt((x - cx * size) ** 2 + (y - cy * size) ** 2) / (radius * size)
    d = np.clip(d, 0, 1)[..., None]
    inner = np.array(inner_rgb, dtype=float)
    outer = np.array(outer_rgb, dtype=float)
    arr = inner * (1 - d) + outer * d
    return Image.fromarray(arr.astype(np.uint8), "RGB").convert("RGBA")


def apply_alpha(img, radius=56):
    mask = Image.new("L", (SIZE, SIZE), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, SIZE - 1, SIZE - 1], radius=radius, fill=255)
    img.putalpha(mask)
    return img


def add_noise(img, strength=6):
    arr = np.array(img).astype(np.int16)
    noise = np.random.default_rng(7).integers(-strength, strength + 1, arr[:, :, :3].shape)
    arr[:, :, :3] = np.clip(arr[:, :, :3] + noise, 0, 255)
    return Image.fromarray(arr.astype(np.uint8), "RGBA")


def glow(layer, blur=18, alpha=170):
    g = layer.filter(ImageFilter.GaussianBlur(blur))
    a = g.split()[3].point(lambda v: min(255, int(v * alpha / 255)))
    g.putalpha(a)
    return g


# ---------- A: 空集符号 ∅ ----------
def icon_empty_set():
    img = radial(SIZE, (46, 34, 82), (14, 15, 22))
    d = ImageDraw.Draw(img)
    # 发光圆环
    ring = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    rd = ImageDraw.Draw(ring)
    rd.ellipse([62, 62, 194, 194], outline=(*PURPLE, 255), width=13)
    rd.line([84, 172, 172, 84], fill=(*PURPLE, 255), width=13)
    img = Image.alpha_composite(img, glow(ring, 20, 200))
    img = Image.alpha_composite(img, ring)
    # 中心一点冷光
    dot = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    ImageDraw.Draw(dot).ellipse([118, 118, 138, 138], fill=(*CYAN, 220))
    img = Image.alpha_composite(img, glow(dot, 14, 160))
    img = Image.alpha_composite(img, dot)
    return apply_alpha(add_noise(img))


# ---------- B: null 精修 ----------
def icon_null_refined():
    img = radial(SIZE, (52, 38, 92), (13, 13, 20))
    d = ImageDraw.Draw(img)
    # 细网格
    grid = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    gd = ImageDraw.Draw(grid)
    for i in range(0, SIZE, 32):
        gd.line([(i, 0), (i, SIZE)], fill=(*PURPLE, 16), width=1)
        gd.line([(0, i), (SIZE, i)], fill=(*PURPLE, 16), width=1)
    img = Image.alpha_composite(img, grid)

    font = load_font(78)
    txt = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    td = ImageDraw.Draw(txt)
    bbox = td.textbbox((0, 0), "null", font=font)
    w, h = bbox[2] - bbox[0], bbox[3] - bbox[1]
    pos = ((SIZE - w) / 2 - bbox[0], (SIZE - h) / 2 - bbox[1] - 6)
    td.text(pos, "null", font=font, fill=(255, 255, 255, 255))
    img = Image.alpha_composite(img, glow(txt, 16, 190))
    img = Image.alpha_composite(img, txt)

    # 底部一条渐隐横线做平衡
    line = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    ld = ImageDraw.Draw(line)
    for i in range(60):
        a = int(120 * (1 - i / 60))
        ld.line([(70 + i * 2, 186), (70 + i * 2, 188)], fill=(*PURPLE, a))
    img = Image.alpha_composite(img, line)
    return apply_alpha(add_noise(img))


# ---------- C: 像素草方块 + 断裂 ----------
def icon_pixel_grass():
    img = radial(SIZE, (40, 52, 44), (12, 13, 16))
    d = ImageDraw.Draw(img)
    # 像素草方块
    x0, y0, s = 56, 56, 144
    px = s // 4
    d.rectangle([x0, y0, x0 + s, y0 + s], fill=(93, 64, 45))          # 土
    d.rectangle([x0, y0, x0 + s, y0 + px], fill=(74, 160, 74))        # 草
    for i in range(4):
        d.rectangle([x0 + i * px, y0 + px, x0 + (i + 1) * px, y0 + px + 6], fill=(58, 132, 60))
    # 像素高光/暗部
    d.rectangle([x0, y0 + s - 8, x0 + s, y0 + s], fill=(72, 49, 35))
    # 断裂箭头（亮色）
    y = y0 + s // 2 + 18
    d.rectangle([x0 + 16, y - 6, x0 + 52, y + 6], fill=(255, 255, 255))
    d.rectangle([x0 + 84, y - 6, x0 + 112, y + 6], fill=(255, 255, 255))
    d.polygon([(x0 + 128, y), (x0 + 104, y - 18), (x0 + 104, y + 18)], fill=(255, 255, 255))
    # 断裂处红色小火花
    d.line([x0 + 62, y - 14, x0 + 78, y + 14], fill=(248, 113, 113), width=7)
    d.line([x0 + 78, y - 14, x0 + 62, y + 14], fill=(248, 113, 113), width=7)
    return apply_alpha(img)


# ---------- D: 字母 N 断裂 ----------
def icon_letter_n():
    img = radial(SIZE, (60, 40, 104), (12, 12, 18))
    layer = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    # 用粗线画一个断开的 N
    w = 20
    left, right, top, bot = 74, 182, 66, 190
    d.line([(left, bot), (left, top)], fill=(*PURPLE, 255), width=w)
    d.line([(left, top), (94, 96)], fill=(*PURPLE, 255), width=w)      # 斜线上半
    d.line([(146, 160), (right, bot)], fill=(*PURPLE, 255), width=w)   # 斜线下半（中间断开）
    d.line([(right, bot), (right, top)], fill=(*PURPLE, 255), width=w)
    img = Image.alpha_composite(img, glow(layer, 18, 200))
    img = Image.alpha_composite(img, layer)
    # 断口处的红点
    dot = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    ImageDraw.Draw(dot).ellipse([116, 120, 132, 136], fill=(248, 113, 113, 255))
    img = Image.alpha_composite(img, glow(dot, 10, 170))
    img = Image.alpha_composite(img, dot)
    return apply_alpha(add_noise(img))


def main():
    makers = {
        "v2-empty-set.png": icon_empty_set,
        "v2-null.png": icon_null_refined,
        "v2-pixel-grass.png": icon_pixel_grass,
        "v2-letter-n.png": icon_letter_n,
    }
    for name, fn in makers.items():
        try:
            fn().save(os.path.join(HERE, name))
            print("OK  ", name)
        except Exception as e:
            print("FAIL", name, e)


if __name__ == "__main__":
    main()
