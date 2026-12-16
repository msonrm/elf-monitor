#!/usr/bin/env python3
# make_selfie_icon.py
# Web 版の自撮り(sELFie、selfie.html)のアイコンを描く。Android アプリのアイコン(make_icon.py)と同じ形で、
# 画面の中の時計の代わりに、カメラのレンズを描く。
#
#   python3 android/tools/make_selfie_icon.py      (リポジトリの一番上に selfie-icon-*.png を書き出す)
from pathlib import Path

from PIL import Image, ImageDraw

import make_icon as A

OUT = Path(__file__).resolve().parent.parent.parent
BLUE = (64, 160, 255, 255)


def foreground():
    """108dp 四方の前景(本体・画面・レンズ)。マスクで切り抜かれても欠けない範囲に収まる"""
    size = int(A.dp(A.CANVAS))
    im = Image.new('RGBA', (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    c = size / 2
    b = A.dp(A.BODY) / 2
    # 本体は黒い線で囲む(背景のアンバーに溶け込まないように)
    d.rounded_rectangle((c - b, c - b, c + b, c + b), radius=A.dp(A.BODY_R), fill=A.CREAM,
                        outline=A.BLACK, width=int(A.dp(2.2)))
    sw, sh = A.dp(A.SCREEN_W) / 2, A.dp(A.SCREEN_H) / 2
    d.rounded_rectangle((c - sw, c - sh, c + sw, c + sh), radius=A.dp(A.SCREEN_R), fill=A.BLACK)
    # レンズ: 青い円と、真ん中の白い点
    r = sw * 0.62
    d.ellipse((c - r, c - r, c + r, c + r), fill=BLUE)
    r2 = sw * 0.2
    d.ellipse((c - r2, c - r2, c + r2, c + r2), fill=A.WHITE)
    return im


def main():
    fg = foreground()
    size = fg.size[0]
    full = Image.new('RGBA', fg.size, A.BG)
    full.alpha_composite(fg)
    # maskable: 背景を全面に(ランチャーが形を切り抜く)
    full.resize((512, 512), Image.LANCZOS).save(OUT / 'selfie-icon-maskable-512.png')
    # any: 真ん中の 80dp 四方を、角を丸めて使う(そのまま表示されるとき用)
    m = int(A.dp((A.CANVAS - 80) / 2))
    crop = full.crop((m, m, size - m, size - m))
    mask = Image.new('L', crop.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, crop.size[0] - 1, crop.size[1] - 1), radius=crop.size[0] * 0.22, fill=255)
    crop.putalpha(mask)
    for s in (192, 512):
        crop.resize((s, s), Image.LANCZOS).save(OUT / f'selfie-icon-{s}.png')


if __name__ == '__main__':
    main()
