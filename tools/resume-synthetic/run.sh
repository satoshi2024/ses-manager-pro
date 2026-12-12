#!/usr/bin/env bash
# 合成スキルシートを作り、取込と同じ読み取りにかけて項目ごとに採点する。
# 必要なもの: python3（openpyxl, python-docx）、LibreOffice（soffice、PDF への変換）、Maven
# 使い方: tools/resume-synthetic/run.sh [-v]   （-v で項目ごとの違いも出す。Maven は環境変数 MVN で差し替えられる）
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
WORK="${SYNTH_WORK:-$(mktemp -d)}"
OUT="$WORK/out"
python3 -I "$HERE/gen.py" "$OUT"
CONV="$WORK/conv"; mkdir -p "$CONV"
pdf() { # 元ファイル 出力名
  (cd "$(dirname "$1")" && timeout 180 soffice --headless --convert-to pdf --outdir "$CONV" "$(basename "$1")" >/dev/null 2>&1)
  mv "$CONV/$(basename "${1%.*}").pdf" "$OUT/$2.pdf"
}
pdf "$OUT/_fit/L01_houganshi.xlsx" L08_houganshi
pdf "$OUT/L06_word_tables.docx" L09_word_tables
pdf "$OUT/_fit/L04_header_row_wareki.xlsx" L12_header_row_wareki
pdf "$OUT/_split/L01_houganshi.xlsx" L13_split_pages
pdf "$OUT/_split/L04_header_row_wareki.xlsx" L14_split_pages
cd "$ROOT"
${MVN:-mvn} -q test -Dtest=SyntheticResumeScoreTest -Dsynth.dir="$OUT" -Dsynth.out="$WORK/result.json" -Dsurefire.failIfNoSpecifiedTests=false
python3 -I "$HERE/score.py" "$OUT/expected.json" "$WORK/result.json" "$@"
