"""
NullPointer Launcher 图标 v3 —— 精修「断开的 N」。
用法: python make-icon3.py
输出: assets/v3-letter-n.png (256x256) + assets/app.ico
"""
import os
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

SIZE = 256
HERE = os.path.dirname(os.path.abspath(__file__))

PURPLE_LIGHT = (196, 181, 253)
PURPLE = (167, 139, 250)
PURPLE_DEEP = (109, 78, 214)
RED = (248, 113, 113)


def radial(size, inner, outer, cx=0.5, cy=0.32, radius=1.05):
    y, x = np.ogrid[0:size, 0:size]
    d = np.sqrt((x - cx * size) ** 2 + (y - cy * size) ** 2) / (radius * size)
    d = np.clip(d, 0, 1)[..., None] ** 1.6
    a, b = np.array(inner, float), np.array(outer, float)
    return Image.fromarray((a * (1 - d) + b * d).astype(np.uint8), "RGB").convert("RGBA")


def capsule(draw, p1, p2, width, fill):
    """圆头粗线，像个胶囊，比拼多边形好看。"""
    draw.line([p1, p2], fill=fill, width=width)
    r = width / 2.0
    for (x, y) in (p1, p2):
        draw.ellipse([x - r, y - r, x + r, y + r], fill=fill)


def build():
    # 背景：深紫径向渐变
    img = radial(SIZE, (58, 42, 108), (11, 11, 17))

    # 暗角，让中间更聚光
    vig = Image.new("L", (SIZE, SIZE), 0)
    ImageDraw.Draw(vig).ellipse([-60, -60, SIZE + 60, SIZE + 60], fill=255)
    vig = vig.filter(ImageFilter.GaussianBlur(60))
    dark = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 255))
    img = Image.composite(img, Image.alpha_composite(img, dark.point(lambda v: 110)), vig)

    # N 的笔画
    W = 25
    left_x, right_x = 80, 176
    top_y, bot_y = 70, 186

    # 斜线必须严格共线：用起点→终点的参数方程取点，否则两段斜率不一致会显得「歪」
    def slant(t):
        return (left_x + (right_x - left_x) * t, top_y + (bot_y - top_y) * t)

    up_end = slant(0.42)
    down_start = slant(0.58)
    break_pt = slant(0.50)

    strokes = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    sd = ImageDraw.Draw(strokes)
    capsule(sd, (left_x, top_y), (left_x, bot_y), W, (*PURPLE_DEEP, 255))
    capsule(sd, (right_x, top_y), (right_x, bot_y), W, (*PURPLE_DEEP, 255))
    capsule(sd, slant(0.0), up_end, W, (*PURPLE_DEEP, 255))      # 斜线上段
    capsule(sd, down_start, slant(1.0), W, (*PURPLE_DEEP, 255))  # 斜线下段

    # 上缘提亮（模拟光从左上打来）
    hilite = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    hd = ImageDraw.Draw(hilite)
    capsule(hd, (left_x - 3, top_y + 6), (left_x - 3, bot_y - 30), 9, (*PURPLE_LIGHT, 90))
    capsule(hd, (right_x - 3, top_y + 6), (right_x - 3, bot_y - 30), 9, (*PURPLE_LIGHT, 70))
    capsule(hd, (left_x - 2, top_y + 8), slant(0.40), 8, (*PURPLE_LIGHT, 80))

    # 外发光
    glow = strokes.filter(ImageFilter.GaussianBlur(16))
    glow.putalpha(glow.split()[3].point(lambda v: min(255, int(v * 0.75))))

    img = Image.alpha_composite(img, glow)
    img = Image.alpha_composite(img, strokes)
    img = Image.alpha_composite(img, hilite)

    # 断口处的红色火花（严格落在斜线中点，断口两侧对称）
    bx, by = break_pt
    spark = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    spd = ImageDraw.Draw(spark)
    spd.ellipse([bx - 6, by - 6, bx + 6, by + 6], fill=(*RED, 255))
    # 两个小火星沿断口方向散开
    spd.ellipse([bx + 11, by - 18, bx + 17, by - 12], fill=(*RED, 190))
    spd.ellipse([bx - 11, by + 12, bx - 6, by + 17], fill=(*RED, 160))
    sglow = spark.filter(ImageFilter.GaussianBlur(9))
    sglow.putalpha(sglow.split()[3].point(lambda v: min(255, int(v * 0.9))))
    img = Image.alpha_composite(img, sglow)
    img = Image.alpha_composite(img, spark)

    # 圆角裁切
    mask = Image.new("L", (SIZE, SIZE), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, SIZE - 1, SIZE - 1], radius=56, fill=255)
    img.putalpha(mask)

    # 细噪点，避免大面积渐变出现色带
    arr = np.array(img).astype(np.int16)
    noise = np.random.default_rng(11).integers(-4, 5, arr[:, :, :3].shape)
    arr[:, :, :3] = np.clip(arr[:, :, :3] + noise, 0, 255)
    return Image.fromarray(arr.astype(np.uint8), "RGBA")


if __name__ == "__main__":
    icon = build()
    png = os.path.join(HERE, "v3-letter-n.png")
    icon.save(png)
    print("PNG:", png)
    ico = os.path.join(HERE, "app.ico")
    icon.save(ico, format="ICO",
              sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)])
    print("ICO:", ico, os.path.getsize(ico), "bytes")
