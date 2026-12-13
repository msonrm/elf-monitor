#!/usr/bin/env python3
# make_icon.py
# アプリのアイコン(アダプティブアイコン)を描いて、res/ に書き出す。
#
#   python3 android/tools/make_icon.py <Roboto の可変フォント.ttf> [確認用 PNG の出力先]
#
# フォントは Android の /system/fonts/Roboto-Regular.ttf(太さ・幅を変えられる版)。
# アプリの時計と同じ書体(太字・幅の狭い Roboto)で数字を描くため。
#
# 寸法(単位 dp。アダプティブアイコンは 108dp 四方、どの形に切り抜かれても欠けないのは中央の直径 66dp の円):
#   デバイスの外形: 一辺 56dp、角の半径 16.5dp の角丸正方形。角の外側までの距離は約 32.8dp で、半径 33dp に収まる
#   画面: 実物と同じ 240:296 の縦長。高さ 46dp、幅 37.3dp。角の半径は実物と同じ比率(幅 240 に対して 50)
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parent.parent / 'app' / 'src' / 'main' / 'res'
PX = 16                      # 描くときの 1dp あたりの画素数(あとで縮める)
CANVAS = 108                 # dp
BODY, BODY_R = 56.0, 16.5    # dp
SCREEN_H = 46.0              # dp
SCREEN_W = SCREEN_H * 240 / 296
SCREEN_R = SCREEN_W * 50 / 240

BG = '#FFB300'               # 背景(アプリの差し色と同じ)
CREAM = (243, 235, 221, 255)
BLACK = (18, 18, 22, 255)
WHITE = (255, 255, 255, 255)
AMBER = (255, 179, 0, 255)
TRACK = (48, 48, 56, 255)

DENSITIES = {'mdpi': 1, 'hdpi': 1.5, 'xhdpi': 2, 'xxhdpi': 3, 'xxxhdpi': 4}


def dp(v):
    return v * PX


def draw(font_path, mono=False):
    """前景を描く。mono=True なら、テーマアイコン用の 1 色の形(画面は抜き)"""
    size = int(dp(CANVAS))
    im = Image.new('RGBA', (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    c = size / 2
    fg = WHITE if mono else CREAM

    # 本体と画面
    b = dp(BODY) / 2
    d.rounded_rectangle((c - b, c - b, c + b, c + b), radius=dp(BODY_R), fill=fg)
    sw, sh = dp(SCREEN_W) / 2, dp(SCREEN_H) / 2
    screen = (c - sw, c - sh, c + sw, c + sh)
    d.rounded_rectangle(screen, radius=dp(SCREEN_R), fill=(0, 0, 0, 0) if mono else BLACK)

    # 画面の中: アプリのデジタル時計と同じ並び(時刻と、その下の秒の棒)
    x0, y0, x1, y1 = screen
    w, h = x1 - x0, y1 - y0
    font = ImageFont.truetype(font_path, 100)
    font.set_variation_by_axes([700, 75, 0])
    text = '12:34'
    bb = d.textbbox((0, 0), text, font=font)
    scale = (w * 0.86) / (bb[2] - bb[0])
    font = ImageFont.truetype(font_path, int(100 * scale))
    font.set_variation_by_axes([700, 75, 0])
    bb = d.textbbox((0, 0), text, font=font)
    cy = y0 + h * 0.47
    d.text((x0 + w / 2 - (bb[0] + bb[2]) / 2, cy - (bb[1] + bb[3]) / 2), text, font=font, fill=WHITE)

    bar_top = y0 + h * 0.64
    bar_h = h * 0.045
    left, right = x0 + w * 0.16, x1 - w * 0.16
    if not mono:
        d.rounded_rectangle((left, bar_top, right, bar_top + bar_h), radius=bar_h / 2, fill=TRACK)
    d.rounded_rectangle((left, bar_top, left + (right - left) * 0.4, bar_top + bar_h), radius=bar_h / 2,
                        fill=WHITE if mono else AMBER)
    return im


def write_res(font_path):
    fg = draw(font_path)
    mono = draw(font_path, mono=True)
    for name, k in DENSITIES.items():
        n = int(CANVAS * k)
        out = ROOT / f'mipmap-{name}'
        out.mkdir(parents=True, exist_ok=True)
        fg.resize((n, n), Image.LANCZOS).save(out / 'ic_launcher_foreground.png', optimize=True)
        mono.resize((n, n), Image.LANCZOS).save(out / 'ic_launcher_monochrome.png', optimize=True)

    (ROOT / 'values').mkdir(exist_ok=True)
    (ROOT / 'values' / 'ic_launcher_background.xml').write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n'
        f'    <color name="ic_launcher_background">{BG}</color>\n</resources>\n')
    adaptive = ('<?xml version="1.0" encoding="utf-8"?>\n'
                '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
                '    <background android:drawable="@color/ic_launcher_background" />\n'
                '    <foreground android:drawable="@mipmap/ic_launcher_foreground" />\n'
                '    <monochrome android:drawable="@mipmap/ic_launcher_monochrome" />\n'
                '</adaptive-icon>\n')
    any_dir = ROOT / 'mipmap-anydpi-v26'
    any_dir.mkdir(exist_ok=True)
    (any_dir / 'ic_launcher.xml').write_text(adaptive)
    (any_dir / 'ic_launcher_round.xml').write_text(adaptive)
    return fg, mono


def preview(fg, mono, path):
    """いろいろな切り抜き方で並べた確認用の絵(108dp のうち、表示される中央 72dp を切り出す)"""
    size = fg.size[0]
    bg = Image.new('RGBA', fg.size, BG)
    full = Image.alpha_composite(bg, fg)
    inset = int(size * 18 / 108)
    view = full.crop((inset, inset, size - inset, size - inset))
    v = view.size[0]

    def mask(kind):
        m = Image.new('L', (v, v), 0)
        md = ImageDraw.Draw(m)
        if kind == 'circle':
            md.ellipse((0, 0, v - 1, v - 1), fill=255)
        elif kind == 'squircle':
            md.rounded_rectangle((0, 0, v - 1, v - 1), radius=v * 0.32, fill=255)
        elif kind == 'rounded':
            md.rounded_rectangle((0, 0, v - 1, v - 1), radius=v * 0.12, fill=255)
        elif kind == 'teardrop':
            md.rounded_rectangle((0, 0, v - 1, v - 1), radius=v * 0.5, fill=255)
            md.rectangle((v / 2, v / 2, v - 1, v - 1), fill=255)
        return m

    kinds = ['circle', 'squircle', 'rounded', 'teardrop']
    big, small = 240, 64
    sheet = Image.new('RGBA', (len(kinds) * (big + 30) + 30 + 300, big + 60), (245, 245, 245, 255))
    for i, k in enumerate(kinds):
        sheet.paste(view.resize((big, big), Image.LANCZOS), (30 + i * (big + 30), 30), mask(k).resize((big, big)))
    # ホーム画面くらいの大きさ(と、テーマアイコンの 1 色版)
    x = 30 + len(kinds) * (big + 30)
    sheet.paste(view.resize((small, small), Image.LANCZOS), (x, 40), mask('circle').resize((small, small)))
    mview = Image.alpha_composite(Image.new('RGBA', mono.size, (60, 70, 90, 255)), mono)
    mview = mview.crop((inset, inset, size - inset, size - inset))
    sheet.paste(mview.resize((small, small), Image.LANCZOS), (x + 90, 40), mask('circle').resize((small, small)))
    sheet.paste(mview.resize((big // 2, big // 2), Image.LANCZOS), (x + 60, 130), mask('circle').resize((big // 2, big // 2)))
    sheet.save(path)


if __name__ == '__main__':
    fg, mono = write_res(sys.argv[1])
    if len(sys.argv) > 2:
        preview(fg, mono, sys.argv[2])
    print('書き出しました:', ROOT)
