"""
图标变体：看看不同处理下的 N 长什么样。
用法: python make-icon3-variants.py
输出: assets/var-*.png
"""
import os
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

SIZE = 256
HERE = os.path.dirname(os.path.abspath(__file__))

PURPLE_LIGHT = (196, 181, 253)
PURPLE_DEEP = (109, 78, 214)
RED = (248, 113, 113)


def radial(size, inner, outer, cx=0.5, cy=0.32, radius=1.05):
    y, x = np.ogrid[0:size, 0:size]
    d = np.sqrt((x - cx * size) ** 2 + (y - cy * size) ** 2) / (radius * size)
    d = np.clip(d, 0, 1)[..., None] ** 1.6
    a, b = np.array(inner, float), np.array(outer, float)
    return Image.fromarray((a * (1 - d) + b * d).astype(np.uint8), "RGB").convert("RGBA")


def capsule(draw, p1, p2, width, fill):
    draw.line([p1, p2], fill=fill, width=width)
    r = width / 2.0
    for (x, y) in (p1, p2):
        draw.ellipse([x - r, y - r, x + r, y + r], fill=fill)


def build(mode):
    img = radial(SIZE, (58, 42, 108), (11, 11, 17))

    vig = Image.new("L", (SIZE, SIZE), 0)
    ImageDraw.Draw(vig).ellipse([-60, -60, SIZE + 60, SIZE + 60], fill=255)
    vig = vig.filter(ImageFilter.GaussianBlur(60))
    dark = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 255))
    img = Image.composite(img, Image.alpha_composite(img, dark.point(lambda v: 110)), vig)

    W = 25
    left_x, right_x = 80, 176
    top_y, bot_y = 70, 186

    def slant(t):
        return (left_x + (right_x - left_x) * t, top_y + (bot_y - top_y) * t)

    strokes = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    sd = ImageDraw.Draw(strokes)
    capsule(sd, (left_x, top_y), (left_x, bot_y), W, (*PURPLE_DEEP, 255))
    capsule(sd, (right_x, top_y), (right_x, bot_y), W, (*PURPLE_DEEP, 255))

    if mode == "full":
        capsule(sd, slant(0.0), slant(1.0), W, (*PURPLE_DEEP, 255))
    elif mode == "broken":
        capsule(sd, slant(0.0), slant(0.42), W, (*PURPLE_DEEP, 255))
        capsule(sd, slant(0.58), slant(1.0), W, (*PURPLE_DEEP, 255))
    elif mode == "no-slant":
        pass  # 只有两根竖线
    elif mode == "thin-slant":
        capsule(sd, slant(0.0), slant(0.42), int(W * 0.6), (*PURPLE_DEEP, 255))
        capsule(sd, slant(0.58), slant(1.0), int(W * 0.6), (*PURPLE_DEEP, 255))
    elif mode == "no-hilite":
        capsule(sd, slant(0.0), slant(0.42), W, (*PURPLE_DEEP, 255))
        capsule(sd, slant(0.58), slant(1.0), W, (*PURPLE_DEEP, 255))
    elif mode == "hilite-center":
        capsule(sd, slant(0.0), slant(0.42), W, (*PURPLE_DEEP, 255))
        capsule(sd, slant(0.58), slant(1.0), W, (*PURPLE_DEEP, 255))

    hilite = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    hd = ImageDraw.Draw(hilite)
    if mode not in ("no-hilite",):
        if mode == "hilite-center":
            capsule(hd, (left_x, top_y + 8), (left_x, bot_y - 30), 8, (*PURPLE_LIGHT, 80))
            capsule(hd, (right_x, top_y + 8), (right_x, bot_y - 30), 8, (*PURPLE_LIGHT, 60))
        else:
            capsule(hd, (left_x - 3, top_y + 6), (left_x - 3, bot_y - 30), 9, (*PURPLE_LIGHT, 90))
            capsule(hd, (right_x - 3, top_y + 6), (right_x - 3, bot_y - 30), 9, (*PURPLE_LIGHT, 70))

    glow = strokes.filter(ImageFilter.GaussianBlur(16))
    glow.putalpha(glow.split()[3].point(lambda v: min(255, int(v * 0.75))))

    img = Image.alpha_composite(img, glow)
    img = Image.alpha_composite(img, strokes)
    img = Image.alpha_composite(img, hilite)

    if mode in ("broken", "thin-slant", "no-hilite", "hilite-center"):
        bx, by = slant(0.50)
        spark = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
        spd = ImageDraw.Draw(spark)
        spd.ellipse([bx - 6, by - 6, bx + 6, by + 6], fill=(*RED, 255))
        spd.ellipse([bx + 11, by - 18, bx + 17, by - 12], fill=(*RED, 190))
        spd.ellipse([bx - 11, by + 12, bx - 6, by + 17], fill=(*RED, 160))
        sglow = spark.filter(ImageFilter.GaussianBlur(9))
        sglow.putalpha(sglow.split()[3].point(lambda v: min(255, int(v * 0.9))))
        img = Image.alpha_composite(img, sglow)
        img = Image.alpha_composite(img, spark)

    mask = Image.new("L", (SIZE, SIZE), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, SIZE - 1, SIZE - 1], radius=56, fill=255)
    img.putalpha(mask)

    arr = np.array(img).astype(np.int16)
    noise = np.random.default_rng(11).integers(-4, 5, arr[:, :, :3].shape)
    arr[:, :, :3] = np.clip(arr[:, :, :3] + noise, 0, 255)
    return Image.fromarray(arr.astype(np.uint8), "RGBA")


if __name__ == "__main__":
    for mode, name in {
        "no-slant": "var-no-slant.png",
        "full": "var-full-n.png",
        "broken": "var-broken.png",
        "thin-slant": "var-thin-slant.png",
        "no-hilite": "var-no-hilite.png",
        "hilite-center": "var-hilite-center.png",
    }.items():
        build(mode).save(os.path.join(HERE, name))
        print("OK", name)
