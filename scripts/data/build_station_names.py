#!/usr/bin/env python3
"""最寄り駅の候補（src/main/resources/static/data/station_names.json）を、駅データ.jp の無料の data から作り直す。

    python3 -I scripts/data/build_station_names.py --stations <駅データ.csv> --lines <路線データ.csv> --out <station_names.json>

入力は「駅データ.jp」（株式会社バリューアンドビジョン、https://ekidata.jp/ ）から、会員登録をして取った CSV（UTF-8）。利用の条件は
https://ekidata.jp/agreement.php （出所と取得日は scripts/release/bundled-components.json の station_names の行に書く）。入力の CSV は
repo に入れない。

変換の規則（engineer.js の最寄り駅の候補と路線の選択が読む形。1 行が {"name": 駅名, "pref": "都道府県 路線"}）:
- 駅（駅データ）も路線（路線データ）も、e_status が 0（運用中）の物だけを使う。
- name は station_name をそのまま使う（全角・半角を変えない）。
- pref は、pref_cd（JIS X 0401 の 1〜47）の都道府県名と、路線の line_name_h を半角の空白 1 つで繋いだ物。
- (name, pref) の重なりを除き、name・pref の順（文字の番号の順）に並べる。
- 出力は空白の無い JSON（ASCII にしない）に改行 1 つを付けた物。UTF-8・BOM なし・LF。
列が無い・値が空・都道府県の番号が 1〜47 でない・路線データの line_cd が重なる・運用中の駅の line_cd が路線データに無い（data の食い違い）
時は、何も書かずに止める。運用中でない路線の運用中の駅は使わず、件数を報告する。

Python の標準 library だけを使う。network は使わない。
"""
import argparse
import csv
import hashlib
import json
import os
import sys

# JIS X 0401 の都道府県の番号と名前
PREFECTURES = (
    "北海道", "青森県", "岩手県", "宮城県", "秋田県", "山形県", "福島県", "茨城県", "栃木県", "群馬県", "埼玉県", "千葉県", "東京都", "神奈川県",
    "新潟県", "富山県", "石川県", "福井県", "山梨県", "長野県", "岐阜県", "静岡県", "愛知県", "三重県", "滋賀県", "京都府", "大阪府", "兵庫県",
    "奈良県", "和歌山県", "鳥取県", "島根県", "岡山県", "広島県", "山口県", "徳島県", "香川県", "愛媛県", "高知県", "福岡県", "佐賀県", "長崎県",
    "熊本県", "大分県", "宮崎県", "鹿児島県", "沖縄県",
)
ACTIVE = "0"


class BuildError(Exception):
    """入力が規則に合わない。"""


def read_rows(path, columns):
    """CSV の行（列の名前 -> 値）。要る列が無ければ止める。"""
    with open(path, encoding="utf-8-sig", newline="") as stream:
        reader = csv.DictReader(stream)
        missing = [column for column in columns if column not in (reader.fieldnames or [])]
        if missing:
            raise BuildError("%s に列が無い: %s" % (os.path.basename(path), "・".join(missing)))
        return list(reader)


def value(row, column, path):
    text = (row.get(column) or "").strip()
    if not text:
        raise BuildError("%s の %s が空の行がある: %r" % (os.path.basename(path), column, row))
    return text


def build(stations_path, lines_path):
    """(出力の行の list, 件数の報告) を返す。"""
    lines, known = {}, set()
    for row in read_rows(lines_path, ("line_cd", "line_name_h", "e_status")):
        code = value(row, "line_cd", lines_path)
        if code in known:
            raise BuildError("%s の line_cd が重なる: %s" % (os.path.basename(lines_path), code))
        known.add(code)
        if row["e_status"].strip() == ACTIVE:
            lines[code] = value(row, "line_name_h", lines_path)
    found, used, inactive_line = set(), 0, 0
    for row in read_rows(stations_path, ("station_name", "line_cd", "pref_cd", "e_status")):
        if row["e_status"].strip() != ACTIVE:
            continue
        line = row["line_cd"].strip()
        if line not in known:
            raise BuildError("%s の運用中の駅の line_cd が、路線データに無い: %r" % (os.path.basename(stations_path), row))
        if line not in lines:
            inactive_line += 1
            continue
        code = value(row, "pref_cd", stations_path)
        if not code.isdigit() or not 1 <= int(code) <= len(PREFECTURES):
            raise BuildError("%s の pref_cd が 1〜47 でない行がある: %r" % (os.path.basename(stations_path), row))
        # 駅名は空白を含むことがある（engineer.js の splitPref は pref だけを分けるので、そのまま使う）
        name = row["station_name"]
        if not name.strip():
            raise BuildError("%s の station_name が空の行がある: %r" % (os.path.basename(stations_path), row))
        found.add((name, "%s %s" % (PREFECTURES[int(code) - 1], lines[line])))
        used += 1
    items = [{"name": name, "pref": pref} for name, pref in sorted(found)]
    return items, {"lines": len(lines), "stations": used, "rows": len(items), "names": len({name for name, _ in found}),
                   "inactiveLine": inactive_line}


def sha256(path):
    with open(path, "rb") as stream:
        return hashlib.sha256(stream.read()).hexdigest()


def main(argv):
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description="駅データ.jp の CSV から station_names.json を作る", allow_abbrev=False)
    parser.add_argument("--stations", required=True, help="駅データ.csv")
    parser.add_argument("--lines", required=True, help="路線データ.csv")
    parser.add_argument("--out", required=True, help="書く station_names.json")
    arguments = parser.parse_args(argv)
    try:
        items, counts = build(arguments.stations, arguments.lines)
    except (BuildError, OSError, UnicodeDecodeError, csv.Error) as error:
        print("FAIL station_names.json を作れない: %s" % error, file=sys.stderr)
        return 1
    if not items:
        print("FAIL station_names.json を作れない: 運用中の駅が 1 つも無い", file=sys.stderr)
        return 1
    with open(arguments.out, "w", encoding="utf-8", newline="\n") as stream:
        stream.write(json.dumps(items, ensure_ascii=False, separators=(",", ":")) + "\n")
    print("入力: 駅データ sha256 %s・路線データ sha256 %s" % (sha256(arguments.stations), sha256(arguments.lines)))
    print("運用中の路線 %d・運用中の路線の運用中の駅 %d → 行 %d（駅名 %d）。運用中でない路線の運用中の駅 %d（使わない）"
          % (counts["lines"], counts["stations"], counts["rows"], counts["names"], counts["inactiveLine"]))
    print("出力: %s sha256 %s" % (arguments.out, sha256(arguments.out)))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
