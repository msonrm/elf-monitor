#!/usr/bin/env python3
"""表示「ゲーム」で使う fake-08 とその中の部品のライセンス文を、アプリに入れる 1 つのファイルにまとめる。

fake-08(サブモジュール)の版を上げたら、作り直す:
    python3 tools/make_licenses.py   (android/ で実行)
"""
import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parent.parent
F8 = ROOT / "third_party" / "fake-08"
OUT = ROOT / "app" / "src" / "main" / "assets" / "third_party_licenses.txt"


def lua_notice() -> str:
    text = (F8 / "libs" / "z8lua" / "lua.h").read_text(encoding="utf-8")
    block = text[text.index("* Copyright (C) 1994"):]
    block = block[: block.index("******")]
    return "\n".join(re.sub(r"^\* ?", "", line) for line in block.splitlines()).strip()


def simpleini_notice() -> str:
    lines = (F8 / "libs" / "simpleini" / "SimpleIni.h").read_text(encoding="utf-8").splitlines()
    start = next(i for i, l in enumerate(lines) if "Copyright (c)" in l)
    end = next(i for i in range(start, len(lines)) if "SOFTWARE." in lines[i] and "OTHER DEALINGS" in lines[i])
    return "\n".join(l.strip() for l in lines[start:end + 1])


def convertutf_notice() -> str:
    text = (F8 / "libs" / "simpleini" / "ConvertUTF.c").read_text(encoding="utf-8", errors="replace")
    block = text[text.index("/*") + 2: text.index("*/")]
    return "\n".join(re.sub(r"^ ?\* ?", "", line) for line in block.splitlines()).strip()


parts = [
    "Elf Monitor: third-party software used by the \"Game\" display\n"
    "(表示「ゲーム」で使っているソフトウェアのライセンス)\n\n"
    "The \"Game\" display runs PICO-8 compatible carts with fake-08\n"
    "(https://github.com/jtothebell/fake-08). A few fake-08 and z8lua source files\n"
    "are modified at build time (android/app/src/main/cpp/fake08_patch.cmake).\n"
    "fake-08 and this app are not related to PICO-8 or Lexaloffle Software.",
    "=" * 60 + "\nfake-08 LICENSE.MD\n" + "=" * 60 + "\n" + (F8 / "LICENSE.MD").read_text(encoding="utf-8").strip(),
    "=" * 60 + "\nLua (z8lua is based on Lua 5.2)\n" + "=" * 60 + "\n" + lua_notice(),
    "=" * 60 + "\nminiz\n" + "=" * 60 + "\n" + (F8 / "libs" / "miniz" / "LICENSE").read_text(encoding="utf-8").strip(),
    "=" * 60 + "\nLodePNG\n" + "=" * 60 + "\n" + (F8 / "libs" / "lodepng" / "LICENSE").read_text(encoding="utf-8").strip(),
    "=" * 60 + "\nsimpleini\n" + "=" * 60 + "\n" + simpleini_notice(),
    "=" * 60 + "\nConvertUTF (simpleini)\n" + "=" * 60 + "\n" + convertutf_notice(),
]
OUT.parent.mkdir(parents=True, exist_ok=True)
OUT.write_text("\n\n".join(parts) + "\n", encoding="utf-8")
print(f"wrote {OUT.relative_to(ROOT)} ({OUT.stat().st_size} bytes)")
