#!/usr/bin/env python3
"""帳票PDF（zh/ko）用 Noto Sans CJK サブセットフォントの再生成スクリプト。

同梱の ipaexg.ttf はハングルを含まず簡体字も一部欠けるため、zh/ko の
帳票ラベルが OpenPDF（IDENTITY_H）で欠字になる（PR #961 review 高3）。
そこで Noto Sans CJK（SIL OFL 1.1）の SC/KR フェイスを、実データ
（顧客名・担当者名等）で想定される文字範囲まで含めてサブセット化し、
src/main/resources/fonts/ に同梱する。ja/en は従来どおり ipaexg.ttf。

文字集合:
  共通: ASCII / Latin-1 / Latin Extended / ギリシャ / キリル /
        一般句読点・通貨・文字様記号・矢印・囲み英数字 /
        CJK記号・かな・囲みCJK・互換漢字・全角半角 /
        全 messages*.properties の *.pdf.* ラベル全文字 /
        *PdfServiceImpl.java の文字列リテラル中の非ASCII文字
  zh (SC): 共通 + GB2312 + JIS X 0208（shift_jis で符号化可能な文字）
  ko (KR): 共通 + JIS X 0208 + ハングル音節全て（U+AC00–U+D7A3）+ 互換字母

使い方:
  python3 scripts/subset-noto-cjk.py [NotoSansCJK-Regular.ttc のパス]
  （既定: /usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc）
要 fontTools（python3 -m fontTools.subset）。
ライセンス表記は src/main/resources/licenses/NotoSansCJK-OFL-1.1.txt。
"""
import pathlib
import re
import base64
import gzip
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
TTC = sys.argv[1] if len(sys.argv) > 1 else \
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"

COMMON_RANGES = [
    (0x20, 0x7E), (0xA0, 0xFF), (0x100, 0x24F), (0x1E00, 0x1EFF),
    (0x370, 0x3FF), (0x400, 0x4FF), (0x2000, 0x206F), (0x20A0, 0x20BF),
    (0x2100, 0x214F), (0x2190, 0x21FF), (0x2460, 0x24FF),
    (0x3000, 0x30FF), (0x31F0, 0x31FF), (0x3200, 0x33FF),
    (0xFE30, 0xFE6F), (0xFF00, 0xFFEF), (0xF900, 0xFAFF),
]


def encodable(codec):
    chars = set()
    for code in range(0x2000, 0xA000):
        try:
            chr(code).encode(codec)
            chars.add(code)
        except UnicodeEncodeError:
            pass
    return chars


def common_chars():
    chars = set()
    for lo, hi in COMMON_RANGES:
        chars.update(range(lo, hi + 1))
    # 描画言語ラベル全文字（4バンドルの *.pdf.* 値）
    for bundle in ROOT.glob("src/main/resources/messages*.properties"):
        for line in bundle.read_text(encoding="utf-8").splitlines():
            if re.match(r"[A-Za-z]+\.pdf\.", line) and "=" in line:
                chars.update(ord(ch) for ch in line.split("=", 1)[1])
    # 帳票PDF実装のハードコード文字列（zh/ko の件名等）と、
    # 共通帳票部品（再発行印・日付書式等の zh/ko 文字列）
    for impl in ROOT.glob("src/main/java/com/ses/service/impl/*PdfServiceImpl.java"):
        chars.update(ord(ch) for ch in impl.read_text(encoding="utf-8")
                     if ord(ch) > 0x7F)
    for form in ROOT.glob("src/main/java/com/ses/common/form/*.java"):
        chars.update(ord(ch) for ch in form.read_text(encoding="utf-8")
                     if ord(ch) > 0x7F)
    return chars


def face_index(family):
    from fontTools.ttLib import TTCollection
    for index, font in enumerate(TTCollection(TTC).fonts):
        if font["name"].getDebugName(1) == family:
            return index
    raise SystemExit(f"face not found in {TTC}: {family}")


def subset(family, chars, output):
    with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False) as tmp:
        tmp.write("\n".join(f"U+{c:04X}" for c in sorted(chars)))
        unicodes_file = tmp.name
    subprocess.run(
        [sys.executable, "-m", "fontTools.subset", TTC,
         f"--font-number={face_index(family)}",
         f"--unicodes-file={unicodes_file}",
         f"--output-file={output}",
         "--layout-features=", "--no-hinting",
         "--drop-tables+=VORG,vhea,vmtx"],
        check=True)
    print(output, pathlib.Path(output).stat().st_size, "bytes,",
          len(chars), "requested codepoints")


def main():
    base = common_chars()
    jis = encodable("shift_jis")          # JIS X 0208
    zh = base | jis | encodable("gb2312")  # GB2312
    ko = base | jis | set(range(0xAC00, 0xD7A4)) | set(range(0x3130, 0x3190))
    fonts = ROOT / "src/main/resources/fonts"
    for family, chars, name in [
            ("Noto Sans CJK SC", zh, "noto-sans-cjk-sc-subset.otf"),
            ("Noto Sans CJK KR", ko, "noto-sans-cjk-kr-subset.otf")]:
        subset(family, chars, fonts / name)
        # 実体は gzip+base64 テキストで同梱する（PdfFontUtils が復号。
        # 通常の .otf を置けばそちらが優先される）
        encoded = base64.encodebytes(
            gzip.compress((fonts / name).read_bytes(), 9, mtime=0))
        (fonts / (name + ".gz.b64")).write_bytes(encoded)
        (fonts / name).unlink()
        print(name + ".gz.b64", len(encoded), "bytes")


if __name__ == "__main__":
    main()
