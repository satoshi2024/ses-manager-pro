# 項目ごとに 4 つに分ける: 正 / 空（注記あり） / 空（注記なし） / 誤（違う値が入った。推定・補正の印が付いていれば「誤・印あり」）
import json, sys, unicodedata, re
from collections import Counter

exp = json.load(open(sys.argv[1], encoding="utf-8"))
res = json.load(open(sys.argv[2], encoding="utf-8"))
verbose = "-v" in sys.argv


def norm(v):
    if v is None:
        return None
    s = unicodedata.normalize("NFKC", str(v)).strip()
    s = re.sub(r"\s+", " ", s)
    try:
        f = float(s)
        if f == int(f):
            return str(int(f))
    except ValueError:
        pass
    return s


def flagged(notes, field):
    return any(n.get("field") == field and n.get("status") in ("INFERRED", "CORRECTED") for n in (notes or []))


def noted(notes, field):
    return any(n.get("field") == field for n in (notes or []))


def judge(expected, got, notes, field, cmp=None):
    eq = cmp(expected, got) if cmp else norm(expected) == norm(got)
    if expected is None:
        if got in (None, ""):
            return "正"  # 無いものを入れなかった
        return "誤・印あり" if flagged(notes, field) else "誤"
    if got in (None, ""):
        return "空・注記" if noted(notes, field) else "空"
    if eq:
        return "正"
    return "誤・印あり" if flagged(notes, field) else "誤"


rows = []
total = Counter()
details = {}
for item in res:
    f = item["file"]
    if f not in exp:
        continue
    ex = exp[f]; d = item["dto"]; e = d["engineer"]; c = Counter(); miss = []
    # 基本情報: 期待に書いた項目だけ採点（無いはずの項目は None と書いてある）
    for k, v in ex["engineer"].items():
        g = e.get(k)
        if k == "birthDate" and g:
            g = g[:10]
        if k == "availableDate" and g:
            g = g[:10]
        r = judge(v, g, e.get("notes"), k)
        c[r] += 1
        if r != "正":
            miss.append(f"{k}: {r} 期待={v} 実際={g}")
    # スキル: 名前とレベル
    got = {s["name"]: s for s in d["skills"]}
    for name, lvl in ex["skills"].items():
        s = got.get(name)
        if not s:
            c["空"] += 1; miss.append(f"スキル {name}: 無し"); continue
        c["正"] += 1  # 名前
        if flagged(s.get("notes"), "name"):
            pass
        if lvl is not None:
            r = judge(lvl, s.get("proficiency"), s.get("notes"), "proficiency")
            c[r] += 1
            if r != "正":
                miss.append(f"スキル {name} レベル: {r} 期待={lvl} 実際={s.get('proficiency')}")
    careers_tech = set()
    for cc in ex["careers"]:
        careers_tech.update(cc["tech"])
    for name, s in got.items():
        if name not in ex["skills"]:
            from_career = name in careers_tech
            notes = s.get("notes") or []
            if from_career and any(n.get("status") == "INFERRED" for n in notes):
                continue  # 経歴の使用技術から足したもの（推定の印あり）は採点しない
            r = "誤・印あり" if any(n.get("status") in ("INFERRED", "CORRECTED") for n in notes) else "誤"
            c[r] += 1; miss.append(f"余分なスキル {name}: {r}")
    # 経歴
    cs = d["careers"]
    for i, cc in enumerate(ex["careers"]):
        if i >= len(cs):
            c["空"] += 6; miss.append(f"経歴{i+1}: 無し"); continue
        g = cs[i]; notes = g.get("notes")
        for k in ("periodFrom", "periodTo"):
            gv = (g.get(k) or "")[:7] or None
            r = judge(cc[k], gv, notes, k); c[r] += 1
            if r != "正": miss.append(f"経歴{i+1} {k}: {r} 期待={cc[k]} 実際={gv}")
        for k in ("projectName", "role", "teamSize"):
            r = judge(cc[k], g.get(k), notes, k); c[r] += 1
            if r != "正": miss.append(f"経歴{i+1} {k}: {r} 期待={cc[k]} 実際={g.get(k)}")
        gt = [norm(t).lower() for t in re.split(r",\s*", g.get("techStack") or "") if t]
        want = [norm(t).lower() for t in cc["tech"]]
        if not gt:
            r = "空"
        elif set(want) <= set(gt) and len(gt) <= len(want) + 1:
            r = "正"
        else:
            r = "誤・印あり" if flagged(notes, "techStack") else "誤"
        c[r] += 1
        if r != "正": miss.append(f"経歴{i+1} techStack: {r} 期待={cc['tech']} 実際={g.get('techStack')}")
    if len(cs) > len(ex["careers"]):
        c["誤"] += len(cs) - len(ex["careers"]); miss.append(f"経歴が {len(cs)-len(ex['careers'])} 件多い")
    n = sum(c.values())
    rows.append((f, item.get("structured"), c, n))
    total.update(c)
    details[f] = miss

cols = ["正", "空・注記", "空", "誤・印あり", "誤"]
print("| ファイル | 読み方 | 項目数 | " + " | ".join(cols) + " |")
print("|---|---|---|" + "---|" * len(cols))
for f, st, c, n in rows:
    print(f"| {f} | {'表' if st else '本文'} | {n} | " + " | ".join(str(c[k]) for k in cols) + " |")
N = sum(total.values())
print(f"| 合計 | | {N} | " + " | ".join(f"{total[k]} ({100*total[k]/N:.0f}%)" for k in cols) + " |")
if verbose:
    for f, m in details.items():
        print("\n##", f)
        for x in m:
            print("  -", x)
