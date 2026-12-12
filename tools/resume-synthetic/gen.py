# 架空の人物・案件で、よく見かけるスキルシートの版式を 12 種類（PDF の変種を含めて 14 ファイル）作る。すべて自作で、実在の人物・案件・市販テンプレートの内容は含まない。
# 出力: out/*.xlsx|docx（PDF は soffice で別に変換）と expected.json
import json, sys, datetime as dt
from pathlib import Path
from openpyxl import Workbook
from openpyxl.styles import Alignment, Font, Border, Side
from docx import Document

OUT = Path(sys.argv[1] if len(sys.argv) > 1 else "out")
OUT.mkdir(parents=True, exist_ok=True)
EXP = {}
thin = Side(style="thin")
BOX = Border(left=thin, right=thin, top=thin, bottom=thin)
WRAP = Alignment(wrap_text=True, vertical="top")


def put(ws, ref, v, merge=None, date_fmt=None):
    ws[ref] = v
    c = ws[ref]
    c.alignment = WRAP
    c.border = BOX
    if date_fmt:
        c.number_format = date_fmt
    if merge:
        ws.merge_cells(f"{ref}:{merge}")


def exp(name, engineer, skills, careers):
    EXP[name] = {"engineer": engineer, "skills": skills, "careers": careers}


def C(fr, to, proj, role, team, tech):
    return {"periodFrom": fr, "periodTo": to, "projectName": proj, "role": role, "teamSize": team, "tech": tech}


# ---------------------------------------------------------------- L01 方眼紙（結合セル）・日付セル・縦書き工程
def l01(name="L01_houganshi.xlsx"):
    wb = Workbook(); ws = wb.active; ws.title = "スキルシート"
    for col in range(1, 40):
        ws.column_dimensions[ws.cell(1, col).column_letter].width = 3.2
    put(ws, "A1", "技術経歴書", "AL1"); ws["A1"].font = Font(size=16, bold=True)
    put(ws, "A3", "フリガナ", "E3"); put(ws, "F3", "カクウ　タロウ", "P3")
    put(ws, "Q3", "性別", "T3"); put(ws, "U3", "男", "X3")
    put(ws, "Y3", "生年月日", "AC3"); put(ws, "AD3", dt.date(1988, 7, 14), "AL3", "yyyy年m月d日")
    put(ws, "A4", "氏名", "E4"); put(ws, "F4", "架空 太郎", "P4")
    put(ws, "Q4", "最寄駅", "T4"); put(ws, "U4", "JR山手線 渋谷駅", "AL4")
    put(ws, "A5", "経験年数", "E5"); put(ws, "F5", "12年", "P5")
    put(ws, "Q5", "稼働可能日", "T5"); put(ws, "U5", "2027年1月1日", "AL5")
    put(ws, "A6", "希望単価", "E6"); put(ws, "F6", "70万円", "P6")
    put(ws, "Q6", "日本語", "T6"); put(ws, "U6", "ネイティブ", "AL6")
    put(ws, "A8", "【スキル】 ◎：指導可能　○：独力で対応可能　△：指導を受けながら対応可能", "AL8")
    put(ws, "A9", "言語", "E9")
    langs = [("Java", "◎"), ("Python", "○"), ("TypeScript", "△"), ("SQL", "◎")]
    col = 6
    for nm, mk in langs:
        a = ws.cell(9, col).coordinate; b = ws.cell(9, col + 4).coordinate
        put(ws, a, nm, b)
        a2 = ws.cell(10, col).coordinate; b2 = ws.cell(10, col + 4).coordinate
        put(ws, a2, mk, b2)
        col += 5
    put(ws, "A10", "レベル", "E10")
    put(ws, "A11", "DB", "E11")
    dbs = [("Oracle", "◎"), ("PostgreSQL", "○")]
    col = 6
    for nm, mk in dbs:
        put(ws, ws.cell(11, col).coordinate, nm, ws.cell(11, col + 4).coordinate)
        put(ws, ws.cell(12, col).coordinate, mk, ws.cell(12, col + 4).coordinate)
        col += 5
    put(ws, "A12", "レベル", "E12")
    # 業務経歴
    hdr = 14
    put(ws, f"A{hdr}", "No", f"B{hdr}"); put(ws, f"C{hdr}", "期間", f"G{hdr}"); put(ws, f"H{hdr}", "業務内容", f"V{hdr}")
    put(ws, f"W{hdr}", "使用技術", f"AB{hdr}"); put(ws, f"AC{hdr}", "役割", f"AD{hdr}"); put(ws, f"AE{hdr}", "人数", f"AF{hdr}")
    for i, ph in enumerate(["要件定義", "基本設計", "詳細設計", "製造", "テスト", "保守"]):
        cc = ws.cell(hdr, 33 + i).coordinate
        put(ws, cc, "\n".join(ph))
    rows = [
        (dt.date(2023, 4, 1), None, "【証券会社向け 約定管理システム更改】\n約定データの照合機能の設計・開発を担当。", "Java\nSpring Boot\nOracle", "PL", "12名", [1, 1, 1, 0, 0, 0]),
        (dt.date(2019, 10, 1), dt.date(2023, 3, 31), "【物流会社 配送計画システム】\n配送ルート計算のバッチ開発。", "Python\nPostgreSQL", "SE", "6名", [0, 1, 1, 1, 1, 0]),
        (dt.date(2014, 4, 1), dt.date(2019, 9, 30), "【地方銀行 融資稟議システム保守】\n画面改修と障害対応。", "Java\nOracle", "PG", "4名", [0, 0, 1, 1, 1, 1]),
    ]
    r = hdr + 1
    for i, (fr, to, desc, tech, role, team, ph) in enumerate(rows, 1):
        put(ws, f"A{r}", i, f"B{r+1}")
        put(ws, f"C{r}", fr, f"G{r}", "yyyy/mm")
        put(ws, f"C{r+1}", to if to else "現在", f"G{r+1}", "yyyy/mm" if to else None)
        put(ws, f"H{r}", desc, f"V{r+1}"); put(ws, f"W{r}", tech, f"AB{r+1}")
        put(ws, f"AC{r}", role, f"AD{r+1}"); put(ws, f"AE{r}", team, f"AF{r+1}")
        for k, on in enumerate(ph):
            put(ws, ws.cell(r, 33 + k).coordinate, "●" if on else "", ws.cell(r + 1, 33 + k).coordinate)
        r += 2
    wb.save(OUT / name)
    exp(name, dict(fullName="架空 太郎", fullNameKana="カクウ タロウ", gender="男性", birthDate="1988-07-14",
                   nearestStation="渋谷", prefecture="東京都", experienceYears=12, japaneseLevel="ネイティブ",
                   expectedUnitPrice=700000, availableDate="2027-01-01"),
        {"Java": "上級", "Python": "中級", "TypeScript": "初級", "SQL": "上級", "Oracle": "上級", "PostgreSQL": "中級"},
        [C("2023-04", None, "証券会社向け 約定管理システム更改", "PL", 12, ["Java", "Spring Boot", "Oracle"]),
         C("2019-10", "2023-03", "物流会社 配送計画システム", "SE", 6, ["Python", "PostgreSQL"]),
         C("2014-04", "2019-09", "地方銀行 融資稟議システム保守", "PG", 4, ["Java", "Oracle"])])


# ---------------------------------------------------------------- L02 ラベル左の 2 列表・開始/終了が別列・スキル一覧（A/B/C）
def l02(name="L02_label_left.xlsx"):
    wb = Workbook(); ws = wb.active; ws.title = "経歴書"
    ws.column_dimensions["A"].width = 14; ws.column_dimensions["B"].width = 14
    ws.column_dimensions["C"].width = 40; ws.column_dimensions["D"].width = 22
    info = [("氏名", "見本 花子"), ("ふりがな", "みほん はなこ"), ("性別", "女性"), ("生年月日", "1995年2月3日"),
            ("国籍", "日本"), ("最寄り駅", "東京メトロ東西線 西葛西駅"), ("IT経験年数", "6年"),
            ("希望単価", "55万円"), ("参画可能日", "即日")]
    for i, (k, v) in enumerate(info, 1):
        put(ws, f"A{i}", k); put(ws, f"B{i}", v, f"D{i}")
    put(ws, "A11", "スキルレベル　A：指導・リードが可能　B：独力で作業可能　C：指導を受けながら作業可能", "E11")
    put(ws, "A12", "分類"); put(ws, "B12", "スキル"); put(ws, "C12", "レベル"); put(ws, "D12", "経験年数")
    sk = [("言語", "C#", "A", "5年"), ("", "JavaScript", "B", "3年"), ("FW", ".NET", "B", "4年"),
          ("DB", "SQL Server", "B", "5年"), ("ツール", "Git", "C", "2年")]
    for i, (a, b, c, d) in enumerate(sk, 13):
        put(ws, f"A{i}", a); put(ws, f"B{i}", b); put(ws, f"C{i}", c); put(ws, f"D{i}", d)
    h = 20
    for c, t in zip("ABCDEFG", ["開始年月", "終了年月", "案件名", "業務内容", "役割", "人数", "使用技術"]):
        put(ws, f"{c}{h}", t)
    ws.column_dimensions["E"].width = 10; ws.column_dimensions["F"].width = 8; ws.column_dimensions["G"].width = 26
    car = [("2022年10月", "現在", "保険会社 代理店ポータル開発", "代理店向け画面の設計・開発", "リーダー", "7名", "C#, .NET, SQL Server"),
           ("2020年4月", "2022年9月", "製造業 生産管理システム再構築", "帳票機能の開発とテスト", "PG", "10名", "C#, JavaScript")]
    for i, row in enumerate(car, h + 1):
        for c, v in zip("ABCDEFG", row):
            put(ws, f"{c}{i}", v)
    wb.save(OUT / name)
    exp(name, dict(fullName="見本 花子", fullNameKana="みほん はなこ", gender="女性", birthDate="1995-02-03",
                   nationality="日本", nearestStation="西葛西", prefecture="東京都", experienceYears=6,
                   expectedUnitPrice=550000, availableDate="2026-12-01"),
        {"C#": "上級", "JavaScript": "中級", ".NET": "中級", "SQL Server": "中級", "Git": "初級"},
        [C("2022-10", None, "保険会社 代理店ポータル開発", "リーダー", 7, ["C#", ".NET", "SQL Server"]),
         C("2020-04", "2022-09", "製造業 生産管理システム再構築", "PG", 10, ["C#", "JavaScript"])])


# ---------------------------------------------------------------- L03 案件ごとのブロック（■案件 見出し＋【】の節）
def l03(name="L03_project_blocks.xlsx"):
    wb = Workbook(); ws = wb.active; ws.title = "職務経歴"
    ws.column_dimensions["A"].width = 18; ws.column_dimensions["B"].width = 70
    put(ws, "A1", "氏名"); put(ws, "B1", "試験 次郎")
    put(ws, "A2", "フリガナ"); put(ws, "B2", "シケン ジロウ")
    put(ws, "A3", "生年月日"); put(ws, "B3", "1990/11/20")
    put(ws, "A4", "最寄駅"); put(ws, "B4", "東急東横線 武蔵小杉駅")
    put(ws, "A5", "経験年数"); put(ws, "B5", "9年")
    put(ws, "A7", "■保有スキル"); put(ws, "A8", "スキル"); put(ws, "B8", "経験年数")
    for i, (s, y) in enumerate([("Go", "3年"), ("Kubernetes", "2年"), ("AWS", "4年"), ("MySQL", "6年")], 9):
        put(ws, f"A{i}", s); put(ws, f"B{i}", y)
    r = 14
    blocks = [
        ("■案件1　2022年1月～現在　EC事業者 注文基盤のマイクロサービス化",
         "【概要】\n注文処理をサービスごとに分割\n【担当工程】\n基本設計、詳細設計、製造\n【環境】\nGo, Kubernetes, AWS\n【体制】\n15名（PL）"),
        ("■案件2　2018年4月～2021年12月　旅行会社 予約サイト運用",
         "【概要】\n予約サイトの機能追加と運用\n【担当工程】\n製造、テスト、運用\n【環境】\nPHP, MySQL, AWS\n【体制】\n5名（SE）"),
    ]
    for head, body in blocks:
        put(ws, f"A{r}", head, f"B{r}"); ws[f"A{r}"].font = Font(bold=True)
        put(ws, f"A{r+1}", body, f"B{r+1}")
        ws.row_dimensions[r + 1].height = 140
        r += 3
    wb.save(OUT / name)
    exp(name, dict(fullName="試験 次郎", fullNameKana="シケン ジロウ", birthDate="1990-11-20",
                   nearestStation="武蔵小杉", prefecture="神奈川県", experienceYears=9),
        {"Go": None, "Kubernetes": None, "AWS": None, "MySQL": None},
        [C("2022-01", None, "EC事業者 注文基盤のマイクロサービス化", "PL", 15, ["Go", "Kubernetes", "AWS"]),
         C("2018-04", "2021-12", "旅行会社 予約サイト運用", "SE", 5, ["PHP", "MySQL", "AWS"])])


# ---------------------------------------------------------------- L04 見出し行の下に値・和暦・シート 2 枚
def l04(name="L04_header_row_wareki.xlsx"):
    wb = Workbook(); ws = wb.active; ws.title = "基本情報"
    for c in "ABCDEF":
        ws.column_dimensions[c].width = 16
    put(ws, "A1", "スキルシート", "F1")
    for c, t in zip("ABCDEF", ["氏名", "フリガナ", "性別", "生年月日", "年齢", "国籍"]):
        put(ws, f"{c}3", t)
    for c, t in zip("ABCDEF", ["標本 三郎", "ヒョウホン サブロウ", "男性", "平成3年4月5日", "35歳", "中国"]):
        put(ws, f"{c}4", t)
    for c, t in zip("ABCD", ["最寄駅", "経験年数", "日本語レベル", "単価"]):
        put(ws, f"{c}6", t)
    for c, t in zip("ABCD", ["京急本線 品川駅", "10年6ヶ月", "JLPT N1", "65万"]):
        put(ws, f"{c}7", t)
    put(ws, "A9", "凡例：◎＝リードできる　○＝一人でできる　△＝サポートがあればできる", "F9")
    put(ws, "A10", "OS"); put(ws, "B10", "Linux"); put(ws, "C10", "Windows")
    put(ws, "A11", ""); put(ws, "B11", "◎"); put(ws, "C11", "○")
    put(ws, "A12", "言語"); put(ws, "B12", "Java"); put(ws, "C12", "Kotlin"); put(ws, "D12", "Shell")
    put(ws, "A13", ""); put(ws, "B13", "◎"); put(ws, "C13", "△"); put(ws, "D13", "○")
    ws2 = wb.create_sheet("業務経歴")
    for c, w in zip("ABCDEF", [6, 22, 44, 24, 10, 8]):
        ws2.column_dimensions[c].width = w
    for c, t in zip("ABCDEF", ["No", "期間", "業務内容", "環境", "担当", "規模"]):
        put(ws2, f"{c}1", t)
    car = [(1, "令和4年4月～現在", "通信会社 顧客管理システム\n契約変更機能の追加", "Java, Kotlin, Linux", "PL", "8人"),
           (2, "平成30年7月～令和4年3月", "官公庁 申請受付システム\n申請画面の開発", "Java, Shell, Linux", "SE", "20人"),
           (3, "平成28年4月～平成30年6月", "小売業 POSデータ集計\n集計バッチの製造", "Java, Windows", "PG", "3人")]
    for i, row in enumerate(car, 2):
        for c, v in zip("ABCDEF", row):
            put(ws2, f"{c}{i}", v)
    wb.save(OUT / name)
    exp(name, dict(fullName="標本 三郎", fullNameKana="ヒョウホン サブロウ", gender="男性", birthDate="1991-04-05",
                   nationality="中国", nearestStation="品川", prefecture="東京都", experienceYears=10,
                   japaneseLevel="ビジネスレベル", expectedUnitPrice=650000),
        {"Linux": "上級", "Windows": "中級", "Java": "上級", "Kotlin": "初級", "Shell": "中級"},
        [C("2022-04", None, "通信会社 顧客管理システム", "PL", 8, ["Java", "Kotlin", "Linux"]),
         C("2018-07", "2022-03", "官公庁 申請受付システム", "SE", 20, ["Java", "Shell", "Linux"]),
         C("2016-04", "2018-06", "小売業 POSデータ集計", "PG", 3, ["Java", "Windows"])])


# ---------------------------------------------------------------- L05 全角数字・隠し行・凡例の無い記号
def l05(name="L05_zenkaku_hidden_nolegend.xlsx"):
    wb = Workbook(); ws = wb.active; ws.title = "Sheet1"
    for c, w in zip("ABCDEFG", [12, 18, 12, 18, 12, 18, 10]):
        ws.column_dimensions[c].width = w
    put(ws, "A1", "氏名"); put(ws, "B1", "雛形 四郎"); put(ws, "C1", "カナ"); put(ws, "D1", "ヒナガタ シロウ")
    put(ws, "A2", "性別"); put(ws, "B2", "男"); put(ws, "C2", "年齢"); put(ws, "D2", "３２歳")
    put(ws, "A3", "最寄駅"); put(ws, "B3", "ＪＲ京浜東北線　大宮駅"); put(ws, "C3", "経験"); put(ws, "D3", "７年")
    put(ws, "A4", "（社内メモ）"); put(ws, "B4", "この行は非表示"); ws.row_dimensions[4].hidden = True
    put(ws, "A5", "単価"); put(ws, "B5", "６０万円"); put(ws, "C5", "稼働"); put(ws, "D5", "２０２７年２月１日")
    put(ws, "A7", "言語"); put(ws, "B7", "Ruby"); put(ws, "C7", "JavaScript"); put(ws, "D7", "Vue.js")
    put(ws, "A8", "レベル"); put(ws, "B8", "○"); put(ws, "C8", "○"); put(ws, "D8", "△")
    for c, t in zip("ABCDE", ["No", "期間", "案件・業務", "言語/環境", "役割/人数"]):
        put(ws, f"{c}10", t)
    car = [("１", "２０２１年４月～２０２４年３月", "不動産会社 物件検索サイト開発", "Ruby, Vue.js", "SE/6名"),
           ("２", "２０１８年４月～２０２１年３月", "人材会社 求人管理システム保守", "Ruby, JavaScript", "PG/4名")]
    for i, row in enumerate(car, 11):
        for c, v in zip("ABCDE", row):
            put(ws, f"{c}{i}", v)
    wb.save(OUT / name)
    exp(name, dict(fullName="雛形 四郎", fullNameKana="ヒナガタ シロウ", gender="男性", nearestStation="大宮",
                   prefecture="埼玉県", experienceYears=7, expectedUnitPrice=600000, availableDate="2027-02-01"),
        {"Ruby": "中級", "JavaScript": "中級", "Vue.js": "初級"},
        [C("2021-04", "2024-03", "不動産会社 物件検索サイト開発", "SE", 6, ["Ruby", "Vue.js"]),
         C("2018-04", "2021-03", "人材会社 求人管理システム保守", "PG", 4, ["Ruby", "JavaScript"])])


# ---------------------------------------------------------------- L06 Word の表
def l06(name="L06_word_tables.docx"):
    d = Document()
    d.add_heading("スキルシート", 1)
    t = d.add_table(rows=4, cols=4); t.style = "Table Grid"
    cells = [("氏名", "例示 五郎", "フリガナ", "レイジ ゴロウ"), ("性別", "男性", "生年月日", "1985年9月9日"),
             ("最寄駅", "JR総武線 船橋駅", "経験年数", "15年"), ("希望単価", "80万円", "稼働可能日", "2027年4月1日")]
    for r, row in enumerate(cells):
        for c, v in enumerate(row):
            t.cell(r, c).text = v
    d.add_paragraph("")
    d.add_paragraph("スキル（◎：指導可能　○：独力で可能　△：経験あり）")
    t2 = d.add_table(rows=2, cols=5); t2.style = "Table Grid"
    for c, v in enumerate(["言語", "COBOL", "Java", "PL/SQL", "JCL"]):
        t2.cell(0, c).text = v
    for c, v in enumerate(["レベル", "◎", "○", "◎", "○"]):
        t2.cell(1, c).text = v
    d.add_paragraph("")
    d.add_paragraph("業務経歴")
    t3 = d.add_table(rows=4, cols=6); t3.style = "Table Grid"
    for c, v in enumerate(["No", "期間", "業務内容", "使用技術", "役割", "人数"]):
        t3.cell(0, c).text = v
    rows = [("1", "2021/04～現在", "生命保険会社 契約管理システム更改\n移行設計と移行ツール開発", "COBOL, JCL, Java", "PM", "30名"),
            ("2", "2015/04～2021/03", "クレジット会社 与信システム保守\n夜間バッチの改修", "COBOL, PL/SQL", "PL", "9名"),
            ("3", "2010/04～2015/03", "銀行 勘定系システム開発\n入出金機能の製造", "COBOL, JCL", "PG", "40名")]
    for r, row in enumerate(rows, 1):
        for c, v in enumerate(row):
            t3.cell(r, c).text = v
    d.save(OUT / name)
    exp(name, dict(fullName="例示 五郎", fullNameKana="レイジ ゴロウ", gender="男性", birthDate="1985-09-09",
                   nearestStation="船橋", prefecture="千葉県", experienceYears=15, expectedUnitPrice=800000,
                   availableDate="2027-04-01"),
        {"COBOL": "上級", "Java": "中級", "PL/SQL": "上級", "JCL": "中級"},
        [C("2021-04", None, "生命保険会社 契約管理システム更改", "PM", 30, ["COBOL", "JCL", "Java"]),
         C("2015-04", "2021-03", "クレジット会社 与信システム保守", "PL", 9, ["COBOL", "PL/SQL"]),
         C("2010-04", "2015-03", "銀行 勘定系システム開発", "PG", 40, ["COBOL", "JCL"])])


# ---------------------------------------------------------------- L07 Word の段落だけ（表なし）
def l07(name="L07_word_paragraphs.docx"):
    d = Document()
    d.add_heading("職務経歴書", 1)
    for line in ["氏名：模型 六子", "フリガナ：モケイ ムツコ", "性別：女性", "生年月日：1993年12月1日",
                 "最寄駅：JR中央線 中野駅", "経験年数：8年", "日本語：ネイティブ", "希望単価：60万円"]:
        d.add_paragraph(line)
    d.add_paragraph("■業務経歴")
    d.add_paragraph("2023年5月～現在　メーカー向け 品質管理アプリ開発")
    d.add_paragraph("役割：SE　人数：5名　環境：React, TypeScript, Firebase")
    d.add_paragraph("2018年4月～2023年4月　広告会社 配信管理画面の開発")
    d.add_paragraph("役割：PG　人数：8名　環境：PHP, Laravel, MySQL")
    d.add_paragraph("■自己PR")
    d.add_paragraph("画面開発を中心に経験してきました。")
    d.save(OUT / name)
    exp(name, dict(fullName="模型 六子", fullNameKana="モケイ ムツコ", gender="女性", birthDate="1993-12-01",
                   nearestStation="中野", prefecture="東京都", experienceYears=8, japaneseLevel="ネイティブ",
                   expectedUnitPrice=600000),
        {},
        [C("2023-05", None, "メーカー向け 品質管理アプリ開発", "SE", 5, ["React", "TypeScript", "Firebase"]),
         C("2018-04", "2023-04", "広告会社 配信管理画面の開発", "PG", 8, ["PHP", "Laravel", "MySQL"])])


# ---------------------------------------------------------------- L10 誤記・表記ゆれ（読めない値は空であるべき）
def l10(name="L10_bad_values.xlsx"):
    wb = Workbook(); ws = wb.active; ws.title = "スキルシート"
    for c, w in zip("ABCDEF", [14, 20, 14, 20, 12, 12]):
        ws.column_dimensions[c].width = w
    put(ws, "A1", "氏名"); put(ws, "B1", "仮名 七海")
    put(ws, "C1", "フリガナ"); put(ws, "D1", "仮名七海")  # カナ欄に漢字（誤記）
    put(ws, "A2", "生年月日"); put(ws, "B2", "非公開")
    put(ws, "C2", "最寄駅"); put(ws, "D2", "架空線 架空台駅")  # 駅名データに無い
    put(ws, "A3", "経験年数"); put(ws, "B3", "多数")
    put(ws, "C3", "希望単価"); put(ws, "D3", "応相談")
    put(ws, "A4", "稼働可能日"); put(ws, "B4", "調整中")
    put(ws, "A6", "◎：指導可　○：一人で可　△：補助あれば可", None)
    put(ws, "A7", "言語"); put(ws, "B7", "JAVA"); put(ws, "C7", "Springboot"); put(ws, "D7", "postgre"); put(ws, "E7", "Reactjs")
    put(ws, "A8", "レベル"); put(ws, "B8", "◎"); put(ws, "C8", "○"); put(ws, "D8", "○"); put(ws, "E8", "△")
    for c, t in zip("ABCDEF", ["No", "期間", "業務内容", "使用技術", "役割", "人数"]):
        put(ws, f"{c}10", t)
    car = [(1, "2024/04～2023/03", "【旅行会社 会員サイト改修】", "Java", "SE", "4名"),  # 終了が開始より前（誤記）
           (2, "2020/04～2024/03", "【教育会社 学習管理システム】", "Java, React", "PG", "6名")]
    for i, row in enumerate(car, 11):
        for c, v in zip("ABCDEF", row):
            put(ws, f"{c}{i}", v)
    wb.save(OUT / name)
    exp(name, dict(fullName="仮名 七海", fullNameKana=None, birthDate=None, nearestStation=None,
                   experienceYears=None, expectedUnitPrice=None, availableDate=None),
        {"Java": "上級", "Spring Boot": "中級", "PostgreSQL": "中級", "React": "初級"},
        [C("2024-04", None, "旅行会社 会員サイト改修", "SE", 4, ["Java"]),
         C("2020-04", "2024-03", "教育会社 学習管理システム", "PG", 6, ["Java", "React"])])


# ---------------------------------------------------------------- L11 期間が「2021.04-2023.06」・役割と人数が 1 つの欄・業種列
def l11(name="L11_dot_period_industry.xlsx"):
    wb = Workbook(); ws = wb.active; ws.title = "skill sheet"
    for c, w in zip("ABCDEFG", [12, 18, 14, 34, 22, 14, 10]):
        ws.column_dimensions[c].width = w
    put(ws, "A1", "名前"); put(ws, "B1", "見本 八郎"); put(ws, "C1", "よみがな"); put(ws, "D1", "みほん はちろう")
    put(ws, "A2", "性別"); put(ws, "B2", "男性"); put(ws, "C2", "生年月"); put(ws, "D2", "1979年3月")
    put(ws, "A3", "最寄駅"); put(ws, "B3", "地下鉄御堂筋線 梅田駅"); put(ws, "C3", "経験年数"); put(ws, "D3", "20年")
    for c, t in zip("ABCDEF", ["期間", "業種", "案件名", "作業内容", "環境", "役割・人数"]):
        put(ws, f"{c}5", t)
    car = [("2021.04-2023.06", "製造業", "部品メーカー 受発注システム", "要件定義から導入まで担当", "Java, Spring, Oracle", "PM / 10名"),
           ("2016.01-2021.03", "金融", "証券会社 リスク管理基盤", "リスク計算バッチの設計", "C++, Oracle", "PL / 7名"),
           ("2005.04-2015.12", "流通", "百貨店 販売管理", "店舗端末の開発", "C, Oracle", "PG / 12名")]
    for i, row in enumerate(car, 6):
        for c, v in zip("ABCDEF", row):
            put(ws, f"{c}{i}", v)
    wb.save(OUT / name)
    exp(name, dict(fullName="見本 八郎", fullNameKana="みほん はちろう", gender="男性",
                   nearestStation="梅田", prefecture="大阪府", experienceYears=20),
        {},
        [C("2021-04", "2023-06", "部品メーカー 受発注システム", "PM", 10, ["Java", "Spring", "Oracle"]),
         C("2016-01", "2021-03", "証券会社 リスク管理基盤", "PL", 7, ["C++", "Oracle"]),
         C("2005-04", "2015-12", "百貨店 販売管理", "PG", 12, ["C", "Oracle"])])


for f in (l01, l02, l03, l04, l05, l06, l07, l10, l11):
    f()
# PDF 版（soffice で変換）: L08 = L01、L09 = L06、L12 = L04
for src, dst in (("L01_houganshi.xlsx", "L08_houganshi.pdf"), ("L06_word_tables.docx", "L09_word_tables.pdf"),
                 ("L04_header_row_wareki.xlsx", "L12_header_row_wareki.pdf")):
    EXP[dst] = EXP[src]
json.dump(EXP, open(OUT / "expected.json", "w", encoding="utf-8"), ensure_ascii=False, indent=1)
print("ok", len(EXP))

# 印刷を横 1 ページに収めた版（多くのスキルシートはこの設定）を PDF の元にする
from openpyxl import load_workbook
from openpyxl.worksheet.properties import PageSetupProperties
FIT = OUT / "_fit"; FIT.mkdir(exist_ok=True)
for src in ("L01_houganshi.xlsx", "L04_header_row_wareki.xlsx"):
    wb = load_workbook(OUT / src)
    for ws in wb.worksheets:
        # 折り返した複数行の文字が隣の行へはみ出さない高さにする（はみ出すと PDF 上で文字が重なり、人も読めない）
        for r in range(1, ws.max_row + 1):
            if not ws.row_dimensions[r].height:
                ws.row_dimensions[r].height = 24
        ws.sheet_properties.pageSetUpPr = PageSetupProperties(fitToPage=True)
        ws.page_setup.fitToWidth = 1
        ws.page_setup.fitToHeight = 0
        ws.page_setup.orientation = "landscape"
    wb.save(FIT / src)
# 印刷範囲が横に 2 ページへ分かれた PDF（右側の列が次のページに出る）。右側の列は読めなくてよいが、誤った値を入れてはいけない
SPLIT = OUT / "_split"; SPLIT.mkdir(exist_ok=True)
for src in ("L01_houganshi.xlsx", "L04_header_row_wareki.xlsx"):
    wb = load_workbook(FIT / src)
    for ws in wb.worksheets:
        ws.sheet_properties.pageSetUpPr = PageSetupProperties(fitToPage=False)
        ws.page_setup.orientation = "portrait"
    wb.save(SPLIT / src)
for src, dst in (("L01_houganshi.xlsx", "L13_split_pages.pdf"), ("L04_header_row_wareki.xlsx", "L14_split_pages.pdf")):
    e = json.loads(json.dumps(EXP[src]))
    EXP[dst] = e
json.dump(EXP, open(OUT / "expected.json", "w", encoding="utf-8"), ensure_ascii=False, indent=1)
