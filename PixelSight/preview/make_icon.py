#!/usr/bin/env python3
# 正式版应用图标：圆角深色底 + 发光芯片 + 白色 E 字标，程序化绘制，无外部依赖。
# 输出 preview/formal/res/mipmap-*/ic_launcher.png 全密度。
import math, os
from PIL import Image, ImageDraw, ImageFont, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, "formal", "res")
S = 512

BG = (20, 22, 28, 255)          # 深石墨底
CHIP = (63, 191, 143, 255)      # 品牌绿
CHIP_DIM = (44, 120, 92, 255)
GLOW = (63, 191, 143)
INK = (238, 243, 248, 255)

img = Image.new("RGBA", (S, S), (0, 0, 0, 0))

# 底：圆角方块 + 中央微弱径向提亮
bg = Image.new("RGBA", (S, S), (0, 0, 0, 0))
d = ImageDraw.Draw(bg)
d.rounded_rectangle([8, 8, S - 8, S - 8], radius=110, fill=BG)
glow = Image.new("RGBA", (S, S), (0, 0, 0, 0))
dg = ImageDraw.Draw(glow)
dg.ellipse([S*0.16, S*0.16, S*0.84, S*0.84], fill=(30, 40, 34, 255))
glow = glow.filter(ImageFilter.GaussianBlur(60))
bg = Image.alpha_composite(bg, glow)
img = Image.alpha_composite(img, bg)

d = ImageDraw.Draw(img)

# 芯片本体
cx = cy = S // 2
chip_w = int(S * 0.44)
chip = [cx - chip_w // 2, cy - chip_w // 2, cx + chip_w // 2, cy + chip_w // 2]
d.rounded_rectangle(chip, radius=26, outline=CHIP, width=10, fill=(28, 46, 39, 255))

# 内芯
inset = int(S * 0.035)
d.rounded_rectangle([chip[0] + inset, chip[1] + inset, chip[2] - inset, chip[3] - inset],
                    radius=16, outline=CHIP_DIM, width=4)

# 引脚：四边各 6 根短线
pin_len = int(S * 0.075)
pin_gap = chip_w // 7
for i in range(1, 7):
    off = chip[0] + i * pin_gap
    for (a, b, c, e) in (
        (off, chip[1], off, chip[1] - pin_len),           # 上
        (off, chip[3], off, chip[3] + pin_len),           # 下
        (chip[0], off, chip[0] - pin_len, off),           # 左
        (chip[2], off, chip[2] + pin_len, off),           # 右
    ):
        d.line([a, b, c, e], fill=CHIP_DIM, width=8)

# 四角焊点
for (px, py) in (chip[0], chip[1]), (chip[2], chip[1]), (chip[0], chip[3]), (chip[2], chip[3]):
    d.ellipse([px - 12, py - 12, px + 12, py + 12], fill=CHIP)

# 走线光晕：芯片外一圈细描边
halo = Image.new("RGBA", (S, S), (0, 0, 0, 0))
dh = ImageDraw.Draw(halo)
dh.rounded_rectangle([chip[0] - 6, chip[1] - 6, chip[2] + 6, chip[3] + 6], radius=30,
                     outline=GLOW, width=4)
halo = halo.filter(ImageFilter.GaussianBlur(6))
img = Image.alpha_composite(img, halo)
d = ImageDraw.Draw(img)

# E 字标：白色，粗体，居中在芯片上
font = None
for fp in ("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
           "/usr/share/fonts/dejavu/DejaVuSans-Bold.ttf"):
    if os.path.isfile(fp):
        font = ImageFont.truetype(fp, int(S * 0.21))
        break
if font is None:
    font = ImageFont.load_default()
text = "E"
tb = d.textbbox((0, 0), text, font=font)
tw, th = tb[2] - tb[0], tb[3] - tb[1]
d.text((cx - tw / 2 - tb[0], cy - th / 2 - tb[1]), text, font=font, fill=INK)

out = os.path.join(RES, "mipmap-xxxhdpi")
DENSITIES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
for name, side in DENSITIES.items():
    folder = os.path.join(RES, "mipmap-" + name)
    os.makedirs(folder, exist_ok=True)
    im = img if side >= S else img.resize((side, side), Image.LANCZOS)
    if side >= S:
        im = img.resize((side, side), Image.LANCZOS)
    im.save(os.path.join(folder, "ic_launcher.png"))
print("icon ok:", {k: v for k, v in DENSITIES.items()})
