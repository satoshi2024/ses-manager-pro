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
        全 messages*.properties の managementReport.* ラベル全文字
        （定期管理レポートPDFが表示言語で描く。#1338） /
        *PdfServiceImpl.java と ReportDocumentServiceImpl.java の
        文字列リテラル中の非ASCII文字 /
        ipaexg.ttf の cmap 全文字（漢字・記号等。JIS X 0208 外の
        人名漢字「髙」「濵」「瀨」「桒」「栁」「彅」やローマ数字等は
        shift_jis 集合に無く、ja で出る宛名が zh/ko で欠字になって
        いたため。PR #961 再review 中1。元の SC/KR フェイスに字形の
        無い一部のラテン拡張・IPA記号等は入らないが、漢字
        （CJK統合・拡張A/B等・互換漢字）は全て入ることを生成時に検証）
  zh (SC): 共通 + GB2312 + JIS X 0208（shift_jis で符号化可能な文字）
  ko (KR): 共通 + JIS X 0208 + ハングル音節全て（U+AC00–U+D7A3）+ 互換字母

生成後は ipaexg 漢字がサブセット cmap に全て残ったか検証し、元の
SC/KR フェイスに字形が無く落ちた字があれば列挙して失敗する
（fontTools subset は字形の無い文字を黙って落とすため）。

--retain-gids は必須（#996）。Noto Sans CJK は CID キー付き CFF で、
通常のサブセットはグリフ番号（GID）を詰め直すため CID と GID が
ずれる。OpenPDF（IDENTITY_H）は文字コードに GID を書く一方、埋め込み
CFF の charset は CID で引くため、CJK・かな・ハングルが全て空白に
なった（英数字は CID=GID の範囲で偶然描画されていた。テキスト抽出は
ToUnicode 経由で正しく読めるため抽出検査では見つからない）。
GID を元の位置に保持すれば CID=GID となり正しく描画される。
生成時に全グリフで CID=GID を検証する。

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
    # 描画言語ラベル全文字（4バンドルの *.pdf.* 値）。
    # 定期管理レポートPDF（#1338）は managementReport.* を表示言語で描くため、
    # こちらも4バンドル分を共通収録する（実データの他言語文字でも欠字にしない）。
    for bundle in ROOT.glob("src/main/resources/messages*.properties"):
        for line in bundle.read_text(encoding="utf-8").splitlines():
            if re.match(r"([A-Za-z]+\.pdf\.|managementReport\.)", line) \
                    and "=" in line:
                chars.update(ord(ch) for ch in line.split("=", 1)[1])
    # 帳票PDF実装のハードコード文字列（zh/ko の件名等）と、
    # 共通帳票部品（再発行印・日付書式等の zh/ko 文字列）
    pdf_impls = list(ROOT.glob(
        "src/main/java/com/ses/service/impl/*PdfServiceImpl.java"))
    pdf_impls.append(ROOT / "src/main/java/com/ses/service/report/impl"
                     / "ReportDocumentServiceImpl.java")
    for impl in pdf_impls:
        chars.update(ord(ch) for ch in impl.read_text(encoding="utf-8")
                     if ord(ch) > 0x7F)
    for form in ROOT.glob("src/main/java/com/ses/common/form/*.java"):
        chars.update(ord(ch) for ch in form.read_text(encoding="utf-8")
                     if ord(ch) > 0x7F)
    return chars


# CJK統合漢字（拡張A/B等含む）と互換漢字の範囲
CJK_KANJI_RANGES = [
    (0x3400, 0x4DBF), (0x4E00, 0x9FFF),
    (0xF900, 0xFAFF), (0x20000, 0x2FA1F),
]


def ipaexg_chars():
    """同梱 ipaexg.ttf（ja/en 用）の cmap 全文字と、そのうち漢字の集合。

    ja 帳票で描画できる顧客名・担当者名は zh/ko 帳票でも欠字に
    しない、という不変条件のため cmap 全文字を文字集合に加える。
    漢字集合は生成後検証（元の SC/KR に字形が無く落ちていないか）の
    基準に使う。
    """
    from fontTools.ttLib import TTFont
    cmap = set(TTFont(ROOT / "src/main/resources/fonts/ipaexg.ttf")
               .getBestCmap())
    kanji = {cp for cp in cmap
             if any(lo <= cp <= hi for lo, hi in CJK_KANJI_RANGES)}
    return cmap, kanji


def face_index(family):
    from fontTools.ttLib import TTCollection
    for index, font in enumerate(TTCollection(TTC).fonts):
        if font["name"].getDebugName(1) == family:
            return index
    raise SystemExit(f"face not found in {TTC}: {family}")


def subset(family, chars, output, required):
    """chars でサブセット化し、required が全て残ったか cmap で検証する。"""
    with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False) as tmp:
        tmp.write("\n".join(f"U+{c:04X}" for c in sorted(chars)))
        unicodes_file = tmp.name
    subprocess.run(
        [sys.executable, "-m", "fontTools.subset", TTC,
         f"--font-number={face_index(family)}",
         f"--unicodes-file={unicodes_file}",
         f"--output-file={output}",
         "--layout-features=", "--no-hinting", "--retain-gids",
         "--drop-tables+=VORG,vhea,vmtx"],
        check=True)
    print(output, pathlib.Path(output).stat().st_size, "bytes,",
          len(chars), "requested codepoints")
    from fontTools.ttLib import TTFont
    cmap = set(TTFont(output).getBestCmap())
    missing = sorted(required - cmap)
    if missing:
        raise SystemExit(
            f"{family}: ipaexg 漢字 {len(missing)}字が元のフェイスに字形が"
            "無く欠字のままです: "
            + " ".join(f"{chr(cp)}(U+{cp:04X})" for cp in missing))
    print(f"  ipaexg 漢字 {len(required)}字すべて収録（cmap {len(cmap)}字）")
    # CID=GID の不変条件（#996）。ずれると OpenPDF で CJK が空白になる。
    glyph_order = TTFont(output).getGlyphOrder()
    mismatched = [f"{name} at GID {gid}" for gid, name in enumerate(glyph_order)
                  if name.startswith("cid") and int(name[3:]) != gid]
    if mismatched:
        raise SystemExit(
            f"{family}: CID と GID がずれたグリフが {len(mismatched)}件あります"
            f"（--retain-gids が効いていません）: " + " ".join(mismatched[:10]))
    print(f"  CID=GID 検証OK（グリフ {len(glyph_order)}件）")


def main():
    ipa_chars, kanji = ipaexg_chars()
    print("ipaexg cmap:", len(ipa_chars), "字（うち漢字", len(kanji), "字）")
    base = common_chars() | ipa_chars
    jis = encodable("shift_jis")          # JIS X 0208
    zh = base | jis | encodable("gb2312")  # GB2312
    ko = base | jis | set(range(0xAC00, 0xD7A4)) | set(range(0x3130, 0x3190))
    fonts = ROOT / "src/main/resources/fonts"
    for family, chars, name in [
            ("Noto Sans CJK SC", zh, "noto-sans-cjk-sc-subset.otf"),
            ("Noto Sans CJK KR", ko, "noto-sans-cjk-kr-subset.otf")]:
        subset(family, chars, fonts / name, kanji)
        # 実体は gzip+base64 テキストで同梱する（PdfFontUtils が復号。
        # 通常の .otf を置けばそちらが優先される）
        encoded = base64.encodebytes(
            gzip.compress((fonts / name).read_bytes(), 9, mtime=0))
        (fonts / (name + ".gz.b64")).write_bytes(encoded)
        (fonts / name).unlink()
        print(name + ".gz.b64", len(encoded), "bytes")


if __name__ == "__main__":
    main()
