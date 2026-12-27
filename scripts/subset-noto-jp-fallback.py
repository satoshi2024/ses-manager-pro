#!/usr/bin/env python3
"""帳票PDF（全言語）の欠字補完用 Noto Sans CJK JP サブセット生成スクリプト（#1515）。

同梱の ipaexg.ttf には「𠮷」（つちよし、U+20BB7）など一部の人名・地名漢字の字形が
無いため、労働条件通知書ではエラーで作成できず、ほかの帳票では文字が消え得る。
そこで Noto Sans CJK JP Regular（SIL OFL 1.1）から ipaexg.ttf に無い漢字だけを取り出し、
既定フォントに字形が無い文字だけを描く字ごとの代替フォントとして同梱する。

- 既存の見た目と改行を変えないよう、ipaexg.ttf に有る字は含めない（代替専用）。
- ASCII の ':' / ';' 等を含めないため、FormLayout に記録のある CFF サブセット崩れを避けられる。
- --retain-gids は必須（#996）。CID=GID を保たないと OpenPDF の IDENTITY_H 埋め込みで
  文字が空白になる。生成後に全グリフで CID=GID を検証する。
- 実体は gzip+base64 テキスト（noto-sans-cjk-jp-fallback.otf.gz.b64）で同梱し、
  PdfFontUtils が必要時だけ復号して読み込む。

使い方:
  python3 scripts/subset-noto-jp-fallback.py <NotoSansCJKjp-Regular.otf のパス>
要 fontTools（python3 -m fontTools.subset）。
ライセンス表記は src/main/resources/licenses/NotoSansCJK-OFL-1.1.txt。
"""
import base64
import gzip
import pathlib
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
if len(sys.argv) < 2:
    raise SystemExit("使い方: python3 scripts/subset-noto-jp-fallback.py <NotoSansCJKjp-Regular.otf>")
SOURCE = pathlib.Path(sys.argv[1])

# CJK統合漢字（拡張A〜I含む）と互換漢字（補助含む）。絵文字等は含めない。
KANJI_RANGES = [
    (0x3400, 0x4DBF),
    (0x4E00, 0x9FFF),
    (0xF900, 0xFAFF),
    (0x20000, 0x2FA1F),
    (0x30000, 0x323AF),
]

REQUIRED_CHARS = [
    0x20BB7,  # 𠮷（つちよし）
]


def is_kanji(cp):
    return any(lo <= cp <= hi for lo, hi in KANJI_RANGES)


def main():
    from fontTools.ttLib import TTFont

    ipa_cmap = set(TTFont(ROOT / "src/main/resources/fonts/ipaexg.ttf").getBestCmap())
    jp_cmap = set(TTFont(SOURCE).getBestCmap())
    chars = sorted(cp for cp in (jp_cmap - ipa_cmap) if is_kanji(cp))
    print(f"ipaexg cmap={len(ipa_cmap)}, source cmap={len(jp_cmap)}, fallback kanji={len(chars)}")
    for cp in REQUIRED_CHARS:
        if cp not in chars and cp not in ipa_cmap:
            raise SystemExit(f"必須字がソースフォントにありません: {chr(cp)}(U+{cp:X})")

    out_dir = ROOT / "src/main/resources/fonts"
    out_otf = out_dir / "noto-sans-cjk-jp-fallback.otf"
    with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False) as tmp:
        tmp.write("\n".join(f"U+{c:04X}" for c in chars))
        unicodes_file = tmp.name
    try:
        subprocess.run(
            [
                sys.executable, "-m", "fontTools.subset", str(SOURCE),
                f"--unicodes-file={unicodes_file}",
                f"--output-file={out_otf}",
                "--layout-features=", "--no-hinting", "--retain-gids",
                "--drop-tables+=VORG,vhea,vmtx",
            ],
            check=True,
        )
    finally:
        pathlib.Path(unicodes_file).unlink(missing_ok=True)

    subset_font = TTFont(out_otf)
    subset_cmap = set(subset_font.getBestCmap())
    missing = [cp for cp in chars if cp not in subset_cmap]
    if missing:
        raise SystemExit(f"サブセット後に欠落した字があります: {len(missing)}字")
    glyph_order = subset_font.getGlyphOrder()
    mismatched = [
        f"{name} at GID {gid}" for gid, name in enumerate(glyph_order)
        if name.startswith("cid") and int(name[3:]) != gid
    ]
    if mismatched:
        raise SystemExit(f"CID と GID がずれたグリフがあります: {mismatched[:10]}")

    raw_bytes = out_otf.read_bytes()
    encoded = base64.encodebytes(gzip.compress(raw_bytes, 9, mtime=0))
    out_b64 = out_dir / "noto-sans-cjk-jp-fallback.otf.gz.b64"
    out_b64.write_bytes(encoded)
    out_otf.unlink()
    print(f"raw={len(raw_bytes)} bytes, gz.b64={len(encoded)} bytes, cmap={len(subset_cmap)}, CID=GID OK")


if __name__ == "__main__":
    main()
