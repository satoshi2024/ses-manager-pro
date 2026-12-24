package com.ses.service.resume.parse;

import com.ses.dto.resume.ParsedResumeDto;
import com.ses.dto.resume.ParsedResumeDto.CareerPart;
import com.ses.dto.resume.ParsedResumeDto.EngineerPart;
import com.ses.dto.resume.ParsedResumeDto.FieldNote;
import com.ses.dto.resume.ParsedResumeDto.SkillPart;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * スキルシートの格子（{@link WorkbookGrid}）から、AI を使わずに要員情報・スキル・業務経歴を読み取る。
 *
 * <p>読み取れなかった項目は空のままにし、推定や補正をした箇所は {@code warnings} に残して確認画面で人が直せるようにする。
 * 氏名が読めないときに仮の名前を入れることはしない。</p>
 */
@Component
public class ResumeGridParser {

    enum Field { NAME, KANA, GENDER, BIRTH, AGE, NATIONALITY, STATION, EXPERIENCE, JAPANESE, PRICE, AVAILABLE, PR }

    /** ラベルから読んだ値と、その原文の場所（確認画面に出す）。 */
    record Located(String text, String source) {
    }

    private static final Map<Field, List<String>> LABELS = new EnumMap<>(Field.class);

    static {
        LABELS.put(Field.NAME, List.of("氏名", "名前", "お名前", "氏名漢字", "要員名", "技術者名", "name"));
        LABELS.put(Field.KANA, List.of("フリガナ", "ふりがな", "よみがな", "ヨミガナ", "カナ", "氏名カナ", "氏名フリガナ", "カナ氏名"));
        LABELS.put(Field.GENDER, List.of("性別"));
        LABELS.put(Field.BIRTH, List.of("生年月日", "誕生日", "出生年月", "出生年月日", "生年月"));
        LABELS.put(Field.AGE, List.of("年齢", "年令"));
        LABELS.put(Field.NATIONALITY, List.of("国籍"));
        LABELS.put(Field.STATION, List.of("最寄駅", "最寄り駅", "最寄", "最寄り", "最寄駅路線", "最寄路線駅", "住所最寄駅"));
        LABELS.put(Field.EXPERIENCE, List.of("経験年数", "it経験年数", "it経験", "実務経験年数", "実務経験", "業界経験年数", "業界経験",
                "開発経験年数", "開発経験", "エンジニア歴", "経験期間", "総経験年数", "実務年数", "it業界経験年数", "it業務経験",
                "it業務経験年数", "業務経験年数", "it経験期間"));
        LABELS.put(Field.JAPANESE, List.of("日本語", "日本語レベル", "日本語能力", "jlpt", "語学", "日本語等級"));
        LABELS.put(Field.PRICE, List.of("希望単価", "単価", "希望金額", "希望額", "単金"));
        LABELS.put(Field.AVAILABLE, List.of("稼働可能日", "稼働開始可能日", "参画可能日", "稼働可能時期", "入場可能日", "稼働開始日",
                "稼働日", "参画可能時期", "稼働可能", "稼動可能日", "稼動開始可能日", "稼動可能", "入社可能日", "入場可能時期"));
        LABELS.put(Field.PR, List.of("自己pr", "アピールポイント", "アピール", "pr", "自己紹介", "得意分野", "セールスポイント"));
    }

    private static final Map<String, Field> LABEL_INDEX = new HashMap<>();

    /** 項目と確認画面の入力欄（DTO のプロパティ）の対応。 */
    private static final Map<Field, String> PROPERTY = new EnumMap<>(Map.ofEntries(
            Map.entry(Field.NAME, "fullName"), Map.entry(Field.KANA, "fullNameKana"), Map.entry(Field.GENDER, "gender"),
            Map.entry(Field.BIRTH, "birthDate"), Map.entry(Field.AGE, "birthDate"), Map.entry(Field.NATIONALITY, "nationality"),
            Map.entry(Field.STATION, "nearestStation"), Map.entry(Field.EXPERIENCE, "experienceYears"),
            Map.entry(Field.JAPANESE, "japaneseLevel"), Map.entry(Field.PRICE, "expectedUnitPrice"),
            Map.entry(Field.AVAILABLE, "availableDate"), Map.entry(Field.PR, "resumeSummary")));
    /** フリガナとして受け入れる文字（カタカナ・ひらがな・長音・中黒・空白）。 */
    private static final Pattern KANA = Pattern.compile("^(?=.*[\\p{InKatakana}\\p{InHiragana}])[\\p{InKatakana}\\p{InHiragana}ー・ 　A-Za-z.]+$");
    /** 「-」「なし」のように、値が無いことを示すだけの書き方。読めなかった原文としては出さない。 */
    private static final Pattern PLACEHOLDER = Pattern.compile("^[\\s\\-‐－―ー−・/／*＊]*$|^(?:なし|無し|未定|不明|N/?A)$", Pattern.CASE_INSENSITIVE);

    /** 項目としては読まないが、基本情報の欄でラベルとして使われる語。値の位置にあれば値ではないと判断する。 */
    private static final Set<String> OTHER_LABELS = Set.of(
            "在日年数", "在日期間", "来日年月", "来日時期", "来日年度", "来日年", "来日日", "日本滞在年数", "滞在年数", "滞在期間",
            "結婚", "婚姻", "配偶者", "現住所", "住所", "最終学歴", "学歴", "卒業年月", "卒業年月日", "卒業年", "学校名", "学校",
            "専攻", "専攻学科", "学部学科", "学部", "学位", "資格", "取得資格", "保有資格", "職歴", "最終更新日", "作成日", "更新日",
            "就学期間", "語学能力", "他の言語", "言語種別", "会話レベル", "日本語能力試験", "英語等級", "家族", "扶養");

    /** 「年」「歳」「線」のように、数値や名前の後ろに置かれるだけのセル。見出し行の判定では数えない。 */
    private static final Pattern UNIT_CELL = Pattern.compile("^(?:年|月|日|歳|才|ヶ月|か月|カ月|線|駅|～|~|-|ー|:|：)$");
    private static final Pattern JLPT_CERT = Pattern.compile("(?:日本語能力試験|jlpt)\\(?(?:N[1-5]|[1-4]級)", Pattern.CASE_INSENSITIVE);
    private static final Pattern JLPT_GRADE = Pattern.compile("N[1-5]|(?:日本語能力試験|jlpt)\\s*[1-4]\\s*級|^[1-4]級$", Pattern.CASE_INSENSITIVE);

    static {
        LABELS.forEach((field, labels) -> labels.forEach(l -> LABEL_INDEX.put(l, field)));
    }

    // 空白は所有量指定子で受ける。空白を何千個も並べたセルで空白の分け方を総当たりさせないため
    private static final Pattern INLINE_LABEL = Pattern.compile("^\\s*+[■□◆◇●・]?\\s*+([^:：]{1,12})\\s*+[:：]\\s*+(.+)$", Pattern.DOTALL);
    /** Word の段落でよくある「氏名　山田　太郎」（ラベルと値を全角空白でつなぐ）。 */
    private static final Pattern SPACED_LABEL = Pattern.compile("^\\s*+[■□◆◇●・]?\\s*+(\\S{1,8}?)[\\s\u3000]++(\\S.*)$");
    /** 年齢。年の途中（{@code 2015} の {@code 15}）を年齢と読まないよう、前後に数字が続くものは採らない。 */
    private static final Pattern AGE = Pattern.compile("(?<!\\d)(\\d{1,2})(?!\\d)\\s*(?:歳|才)?");
    /**
     * 数値。桁区切り（{@code 600,000}）と小数（{@code 60.5}）だけを認める。
     * {@code 2015.4.1}・{@code 60.5.0} のような日付や版番号の並びは数値として読まず（前後の数字・区切りで弾く）、
     * 読めなかった値として確認画面に出す。
     */
    private static final Pattern NUMBER = Pattern.compile(
            "(?<![\\d.,])(\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?)(?![\\d.,])");
    /** 「10年3ヶ月」。開始年月（{@code 2015年4月～}）の末尾を経験年数と読まないよう、前に数字・区切りが続くものは採らない。 */
    private static final Pattern YEARS_MONTHS = Pattern.compile(
            "(?<![\\d.,])(\\d{1,2}(?:[.,]\\d)?)\\s*年(?:\\s*(\\d{1,2})(?!\\d)\\s*(?:ヶ月|か月|カ月|ヵ月|ケ月|月))?");
    private static final Pattern STUDY = Pattern.compile("勉強中|学習中|独学|習得中|勉強しています|学習しています");
    private static final Pattern NOT_A_NAME = Pattern.compile("\\d|[:：@]|性別|年齢|生年月日|最寄|国籍");
    /** 「見本 花江(ミホン ハナエ)」のように氏名の後ろに括弧でふりがなが付く形（NFKC 後は半角括弧）。 */
    private static final Pattern NAME_WITH_KANA = Pattern.compile(
            "^(.+?)\\s*\\(([\\p{InKatakana}\\p{InHiragana}ー・ 　]+)\\)$");

    private final StationDictionary stations;
    private Clock clock = Clock.systemDefaultZone();

    public ResumeGridParser(StationDictionary stations) {
        this.stations = stations;
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    public ParsedResumeDto parse(WorkbookGrid grid, SkillNameNormalizer skills) {
        LocalDate today = LocalDate.now(clock);
        // 読み取り時に飛ばしたシート・切り捨てたセルがあれば、確認画面の警告として出す
        List<String> warnings = new ArrayList<>(grid.allWarnings());
        ParsedResumeDto dto = new ParsedResumeDto();
        EngineerPart engineer = new EngineerPart();
        dto.setEngineer(engineer);

        Map<Field, Located> values = new EnumMap<>(Field.class);
        Map<Field, Located> rejected = new EnumMap<>(Field.class);
        List<CareerPart> careers = new ArrayList<>();
        List<SkillMatrixExtractor.Mark> marks = new ArrayList<>();
        List<String> inferredLevels = new ArrayList<>();
        for (SheetGrid sheet : grid.sheets()) {
            Set<Integer> careerRows = new HashSet<>();
            for (CareerTableExtractor.Table table : CareerTableExtractor.extract(sheet, skills, warnings)) {
                careers.addAll(table.careers());
                for (int r = table.firstRow(); r <= table.lastRow(); r++) {
                    careerRows.add(r);
                }
            }
            // 案件ごとに見出し行がある形（Word の職務経歴書に多い）
            for (CareerTableExtractor.Table table : ProjectBlockExtractor.extract(sheet, careerRows, skills, warnings,
                    careers.size() + 1)) {
                careers.addAll(table.careers());
                for (int r = table.firstRow(); r <= table.lastRow(); r++) {
                    careerRows.add(r);
                }
            }
            // 「使用期間｜レベル（文章）」のスキル一覧
            SkillListExtractor.Result list = SkillListExtractor.extract(sheet, careerRows);
            marks.addAll(list.marks());
            inferredLevels.addAll(list.inferred());
            careerRows.addAll(list.rows());
            readLabels(sheet, careerRows, values, rejected);
            marks.addAll(SkillMatrixExtractor.extract(sheet, careerRows));
        }
        if (!inferredLevels.isEmpty()) {
            warnings.add("スキルのレベルは説明文から推定しました（要確認）: " + String.join("、", inferredLevels));
        }

        fillEngineer(engineer, values, rejected, careers, today, warnings);
        dto.setCareers(careers);
        Located pr = values.get(Field.PR);
        dto.setSkills(buildSkills(marks, careers, pr == null ? null : pr.text(), skills, today, warnings));
        // 表の形として読めた場合でも、スキル・経歴が空なら黙って確定させない（#1185）。
        // AI 補完の許可がある場合は呼び出し側がこの空きを見て補う。
        if (dto.getSkills().isEmpty()) {
            warnings.add("スキルを読み取れませんでした。確認画面で入力してください");
        }
        if (careers.isEmpty()) {
            warnings.add("業務経歴を読み取れませんでした。確認画面で入力してください");
        }
        dto.setWarnings(warnings);
        return dto;
    }

    // ---------------------------------------------------------------- 基本情報

    private static void readLabels(SheetGrid sheet, Set<Integer> skipRows, Map<Field, Located> values,
                                   Map<Field, Located> rejected) {
        for (int r = 0; r < sheet.rowCount(); r++) {
            if (skipRows.contains(r)) {
                continue;
            }
            int c = 0;
            while (c < sheet.colCount()) {
                int next = Math.max(c + 1, sheet.lastCol(r, c) + 1);
                if (!sheet.isOwner(r, c) || sheet.isBlank(r, c)) {
                    c = next;
                    continue;
                }
                String text = sheet.text(r, c);
                Field field = labelField(text);
                if (field != null) {
                    if (!values.containsKey(field)) {
                        Located value = valueFor(sheet, r, c, field);
                        if (field == Field.JAPANESE && (value == null || japaneseLevel(value.text()) == null)) {
                            // 「日本語｜資格｜N1相当」のように、級が同じ行の少し先に書かれていることがある
                            Located grade = jlptInRow(sheet, r, c);
                            value = grade != null ? grade : value;
                        }
                        if (value != null && acceptable(field, value.text())) {
                            values.put(field, value);
                        } else if (value != null && field != Field.AGE) {
                            // 形の合わない値は採らない。同じラベルが後に無ければ、原文として確認画面に出す
                            rejected.putIfAbsent(field, value);
                        }
                    }
                } else {
                    if (!values.containsKey(Field.JAPANESE) && JLPT_CERT.matcher(ResumeText.compact(text)).find()) {
                        // 資格の欄に「日本語能力試験 N2」とだけ書かれている
                        values.put(Field.JAPANESE, new Located(text.strip(), sheet.location(r, c)));
                    }
                    Matcher inline = INLINE_LABEL.matcher(text);
                    if (!inline.matches() && !text.contains("\n")) {
                        inline = SPACED_LABEL.matcher(text);
                    }
                    if (inline.matches()) {
                        Field f = labelField(inline.group(1));
                        if (f != null && !values.containsKey(f) && acceptable(f, inline.group(2).strip())) {
                            values.put(f, new Located(inline.group(2).strip(), sheet.location(r, c)));
                        }
                    }
                }
                c = next;
            }
        }
    }

    /** 値の形が項目に合うか。合わないもの（表の見出しの隣の別の見出し等）は採らず、後の同じラベルを待つ。 */
    static boolean acceptable(Field field, String value) {
        String t = ResumeText.nfkc(value).strip();
        if (t.isEmpty()) {
            return false;
        }
        return switch (field) {
            case EXPERIENCE, AGE, BIRTH -> t.matches(".*\\d.*");
            case PRICE -> t.matches(".*\\d.*") || t.contains("相談");
            case GENDER -> gender(t) != null;
            case NAME, KANA -> t.length() <= 40 && !NOT_A_NAME.matcher(t).find();
            case AVAILABLE -> t.matches(".*\\d.*") || t.contains("即");
            case JAPANESE -> japaneseLevel(t) != null;
            case NATIONALITY -> t.length() <= 20 && !t.matches(".*\\d.*");
            default -> true;
        };
    }

    static Field labelField(String text) {
        if (text == null || text.length() > 30) {
            return null;
        }
        Field f = LABEL_INDEX.get(ResumeText.labelKey(text));
        if (f == null) {
            f = LABEL_INDEX.get(ResumeText.labelKeyWithoutParen(text));
        }
        return f;
    }

    /**
     * ラベルの右（同じ行で最初の空でないセル）、無ければ下のセルを値とする。値の位置に別のラベルがあれば使わない。
     *
     * <p>「フリガナ｜性別｜生年月日｜国籍」のようにラベルだけが並ぶ行（見出し行）では、ラベルの真下（空行は 2 行まで飛ばす）を値とする。
     * 最寄駅は「都営新宿線｜線｜新宿三丁目｜駅」や「東西線」の下に「西葛西」のように分けて書かれることがあるので、続くセルをつなげる。</p>
     */
    private static Located valueFor(SheetGrid sheet, int r, int c, Field field) {
        // 見出し行では真下が値。真下がラベルなら（「フリガナ｜カナ」の行の下が「氏名」）右を見る
        boolean labelRow = isLabelRow(sheet, r);
        if (labelRow) {
            Located below = valueBelow(sheet, r, c, field);
            if (below != null) {
                return below;
            }
        }
        List<String> right = new ArrayList<>();
        String source = null;
        int col = sheet.lastCol(r, c) + 1;
        int steps = 0;
        // 結合していない表では値までに空のセルが 10 列近く続くことがある
        while (sheet.inRange(r, col) && steps < 16) {
            String t = sheet.text(r, col);
            if (!t.isBlank()) {
                if (isLabelLike(t)) {
                    break;
                }
                right.add(t.strip());
                if (source == null) {
                    source = sheet.location(r, col);
                }
                if (field != Field.STATION) {
                    break;
                }
            }
            col = sheet.lastCol(r, col) + 1;
            steps++;
        }
        return right.isEmpty() ? null : new Located(String.join(" ", right), source);
    }

    /** 見出し行のラベルの真下の値。表の見出し（「スキル｜経験年数」）の下は値ではないので、見出し行のときだけ使う。 */
    private static Located valueBelow(SheetGrid sheet, int r, int c, Field field) {
        List<String> below = new ArrayList<>();
        String source = null;
        int row = sheet.lastRow(r, c) + 1;
        int blanks = 0;
        while (sheet.inRange(row, c) && blanks <= 2) {
            String t = sheet.text(row, c);
            if (t.isBlank()) {
                blanks++;
                if (field == Field.PR && !below.isEmpty() && blanks > 1) {
                    break;
                }
                row++;
                continue;
            }
            if (isLabelLike(t)) {
                break;
            }
            if (field == Field.PR && !below.isEmpty() && (sheet.rowTexts(row).size() > 1 || t.strip().matches("^[■□◆◇【].*"))) {
                // 自己PR の段落の続きではない（表や次の節）
                break;
            }
            below.add(t.strip());
            if (source == null) {
                source = sheet.location(row, c);
            }
            if (field == Field.PR && sheet.rowTexts(row).size() == 1 && sheet.rowTexts(r).size() == 1) {
                // Word の「■自己PR」の下は段落が続く。次の節・表・空行 2 つまでをつなぐ
                blanks = 0;
                row = sheet.lastRow(row, c) + 1;
                continue;
            }
            if (field != Field.STATION || below.size() >= 2) {
                break;
            }
            blanks = 0;
            row = sheet.lastRow(row, c) + 1;
        }
        if (field == Field.PR && below.size() > 1) {
            if (below.get(below.size() - 1).equals("以上")) {
                below.remove(below.size() - 1);
            }
            return new Located(String.join("\n", below), source);
        }
        return below.isEmpty() ? null : new Located(String.join(" ", below), source);
    }

    /** ラベルとして使われる語か（読み取る項目のラベル・読み取らない欄のラベル・「氏名：」の形）。 */
    static boolean isLabelLike(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return labelField(text) != null || OTHER_LABELS.contains(ResumeText.labelKeyWithoutParen(text)) || isInlineLabel(text);
    }

    /**
     * ラベルだけの行か、ラベルが 2 つ以上あり単位だけのセルを除いた値の数以上ある行。
     * ただし「フリガナ｜カクウ タロウ｜性別｜男｜生年月日｜1988/7/14」のようにラベルの半分以上がすぐ右に値を持つ行は、
     * ラベルと値が交互に並ぶ行で、見出し行ではない（下の行は別の項目）。
     */
    private static boolean isLabelRow(SheetGrid sheet, int r) {
        List<String> texts = sheet.rowTexts(r);
        int labels = 0;
        int values = 0;
        int labelThenValue = 0;
        for (int i = 0; i < texts.size(); i++) {
            String t = texts.get(i);
            if (isLabelLike(t)) {
                labels++;
                if (i + 1 < texts.size() && isPlainValue(texts.get(i + 1))) {
                    labelThenValue++;
                }
            } else if (!UNIT_CELL.matcher(ResumeText.compact(t)).matches()) {
                values++;
            }
        }
        if (labels >= 2 && labelThenValue * 2 >= labels) {
            return false;
        }
        return labels >= 1 && (values == 0 || (labels >= 2 && labels >= values));
    }

    private static boolean isPlainValue(String t) {
        return !isLabelLike(t) && !UNIT_CELL.matcher(ResumeText.compact(t)).matches();
    }

    private static Located jlptInRow(SheetGrid sheet, int r, int c) {
        int col = sheet.lastCol(r, c) + 1;
        for (int steps = 0; sheet.inRange(r, col) && steps < 6; steps++) {
            String t = sheet.text(r, col);
            if (!t.isBlank() && JLPT_GRADE.matcher(ResumeText.compact(t)).find()) {
                return new Located(t.strip(), sheet.location(r, col));
            }
            col = sheet.lastCol(r, col) + 1;
        }
        return null;
    }

    private static boolean isInlineLabel(String text) {
        Matcher m = INLINE_LABEL.matcher(text);
        return m.matches() && labelField(m.group(1)) != null;
    }

    /** 読めなかった項目の注記を付ける。原文が「-」「なし」のような空の印だけなら付けない。 */
    private static void noteUnread(EngineerPart e, String field, String raw, String source, String message) {
        if (raw != null && PLACEHOLDER.matcher(ResumeText.nfkc(raw).strip()).matches()) {
            return;
        }
        e.note(FieldNote.unread(field, raw, source, message));
    }

    private void fillEngineer(EngineerPart e, Map<Field, Located> v, Map<Field, Located> rejected, List<CareerPart> careers,
                              LocalDate today, List<String> warnings) {
        // 原文はあるが形が合わず採らなかった項目は、空のまま原文と場所を示す
        for (Map.Entry<Field, Located> r : rejected.entrySet()) {
            if (!v.containsKey(r.getKey()) && r.getKey() != Field.PR) {
                String property = PROPERTY.get(r.getKey());
                noteUnread(e, property, r.getValue().text(), r.getValue().source(),
                        "ラベルの横の値が項目の形に合わないため、入れませんでした");
            }
        }
        Located nameValue = v.get(Field.NAME);
        String name = text(nameValue);
        String kanaInName = null;
        if (name != null) {
            name = ResumeText.nfkc(name).replaceAll("\\s+", " ").replaceAll("(様|さん)$", "").strip();
            // 「見本 花江（ミホン ハナエ）」のように氏名セルにふりがなが括弧で入っている形は分ける（#1185）。
            // 括弧内がカナでない場合（所属・資格など）は氏名の一部として残す。
            Matcher parenthesized = NAME_WITH_KANA.matcher(name);
            if (parenthesized.matches()) {
                name = parenthesized.group(1).strip();
                kanaInName = parenthesized.group(2).replaceAll("\\s+", " ").strip();
            }
        }
        if (name == null || name.isEmpty() || name.length() > 40 || NOT_A_NAME.matcher(name).find()) {
            warnings.add("氏名を読み取れませんでした。確認画面で入力してください");
            if (nameValue != null) {
                noteUnread(e, "fullName", nameValue.text(), nameValue.source(), "氏名の形ではないため、入れませんでした");
            }
        } else {
            e.setFullName(name);
            if (name.matches("^[A-Za-z]\\s*[.．]\\s*[A-Za-z]\\s*[.．]?$")) {
                warnings.add("氏名がイニシャル（" + name + "）で書かれています");
            }
        }
        Located kana = v.get(Field.KANA);
        if (kana != null) {
            String k = ResumeText.nfkc(kana.text()).replaceAll("\\s+", " ").strip();
            if (k.length() <= 60 && KANA.matcher(k).matches()) {
                e.setFullNameKana(k);
            } else {
                noteUnread(e, "fullNameKana", kana.text(), kana.source(), "カナ以外の文字があるため、入れませんでした");
            }
        }
        if (e.getFullNameKana() == null && kanaInName != null && !kanaInName.isBlank()) {
            e.setFullNameKana(kanaInName);
        }
        Located genderValue = v.get(Field.GENDER);
        e.setGender(gender(text(genderValue)));
        Located nationality = v.get(Field.NATIONALITY);
        if (nationality != null && nationality.text().length() <= 30) {
            e.setNationality(nationality.text().strip());
        }

        Located birth = v.get(Field.BIRTH);
        if (birth != null) {
            List<JapaneseDateParser.DateToken> tokens = JapaneseDateParser.findDates(birth.text());
            Optional<LocalDate> date = tokens.isEmpty() ? Optional.empty() : Optional.of(tokens.get(0).date());
            if (date.isPresent() && !date.get().isAfter(today) && date.get().isAfter(today.minusYears(100))) {
                e.setBirthDate(date.get());
                if (!tokens.get(0).hasDay()) {
                    // 「1988年7月」のように日が無い表記は 1 日に寄せている。書かれていない日を黙って入れない
                    e.note(FieldNote.inferredInfo("birthDate", birth.text(), birth.source(),
                            "日が書かれていないため、1日として入れました"));
                }
            } else {
                warnings.add("生年月日「" + birth.text() + "」を日付として読めませんでした（" + birth.source() + "）");
                noteUnread(e, "birthDate", birth.text(), birth.source(), "日付として読めないため、入れませんでした");
            }
        }
        Located ageText = v.get(Field.AGE);
        if (ageText != null && e.getBirthDate() != null) {
            Matcher m = AGE.matcher(ResumeText.nfkc(ageText.text()));
            if (m.find()) {
                int stated = Integer.parseInt(m.group(1));
                int computed = Period.between(e.getBirthDate(), today).getYears();
                if (Math.abs(stated - computed) > 1) {
                    warnings.add("年齢（" + stated + "歳）と生年月日から計算した年齢（" + computed + "歳）が合いません");
                    e.note(FieldNote.inferred("birthDate", birth.text(), birth.source(),
                            "年齢欄（" + stated + "歳）と合いません。生年月日を確認してください"));
                }
            }
        }

        Located station = v.get(Field.STATION);
        if (station != null) {
            Optional<StationDictionary.StationMatch> match = stations.lookup(station.text());
            if (match.isPresent()) {
                e.setNearestStation(match.get().station());
                e.setPrefecture(match.get().prefecture());
                e.setRailwayCompany(match.get().line());
                if (match.get().ambiguous()) {
                    boolean noPrefecture = match.get().prefecture() == null;
                    warnings.add(noPrefecture
                            ? "最寄駅「" + match.get().station() + "」は同名の駅が複数あるため、都道府県と路線を確認してください"
                            : "最寄駅「" + match.get().station() + "」は複数の路線が通るため、路線を確認してください");
                    if (noPrefecture) {
                        noteUnread(e, "prefecture", station.text(), station.source(), "同名の駅が複数あるため、決められませんでした");
                    }
                    noteUnread(e, "railwayCompany", station.text(), station.source(),
                            noPrefecture ? "同名の駅が複数あるため、決められませんでした" : "複数の路線が通るため、決められませんでした");
                }
            } else {
                String raw = ResumeText.tidy(station.text()).replace('\n', ' ');
                warnings.add("最寄駅「" + raw + "」を駅名データで確認できませんでした（" + station.source() + "）");
                noteUnread(e, "nearestStation", raw, station.source(), "駅名データに無いため、入れませんでした");
            }
        }

        Located experience = v.get(Field.EXPERIENCE);
        e.setExperienceYears(experienceYears(text(experience), warnings,
                message -> e.note(FieldNote.inferred("experienceYears", experience.text(), experience.source(), message))));
        if (experience != null && e.getExperienceYears() == null) {
            noteUnread(e, "experienceYears", experience.text(), experience.source(), "年数として読めないため、入れませんでした");
        }
        // 経験年数の欄があって読めなかった（「多数」等）ときは、経歴から数えた値で埋めない（書いた人の意図と違いうる）
        if (e.getExperienceYears() == null && experience == null && !rejected.containsKey(Field.EXPERIENCE) && !careers.isEmpty()) {
            int months = CareerTableExtractor.unionMonths(careers, today);
            if (months > 0) {
                e.setExperienceYears(months / 12);
                warnings.add("経験年数は業務経歴の期間から計算しました（" + months / 12 + "年" + months % 12 + "ヶ月）");
                e.note(FieldNote.inferredInfo("experienceYears", null, null,
                        "経験年数の欄が無いため、業務経歴の期間から計算しました（" + months / 12 + "年" + months % 12 + "ヶ月）"));
            }
        }
        Located japanese = v.get(Field.JAPANESE);
        e.setJapaneseLevel(japaneseLevel(text(japanese)));
        Located price = v.get(Field.PRICE);
        if (price != null) {
            List<String> priceWarnings = new ArrayList<>();
            e.setExpectedUnitPrice(price(price.text(), priceWarnings));
            warnings.addAll(priceWarnings);
            if (e.getExpectedUnitPrice() == null) {
                if (!ResumeText.compact(price.text()).contains("相談")) {
                    noteUnread(e, "expectedUnitPrice", price.text(), price.source(), "金額として読めないため、入れませんでした");
                }
            } else if (!priceWarnings.isEmpty()) {
                e.note(FieldNote.inferred("expectedUnitPrice", price.text(), price.source(), "単位が無いため万円とみなしました"));
            }
        }
        Located available = v.get(Field.AVAILABLE);
        if (available != null) {
            DatedValue dated = availableDate(available.text(), today);
            e.setAvailableDate(dated.date());
            if (e.getAvailableDate() == null) {
                noteUnread(e, "availableDate", available.text(), available.source(), "日付として読めないため、入れませんでした");
            } else if (dated.inferredMessage() != null) {
                e.note(FieldNote.inferredInfo("availableDate", available.text(), available.source(), dated.inferredMessage()));
            }
        }
        Located pr = v.get(Field.PR);
        if (pr != null) {
            e.setResumeSummary(ResumeText.truncate(ResumeText.tidy(pr.text()), 1000));
        }
    }

    private static String text(Located value) {
        return value == null ? null : value.text();
    }

    static String gender(String raw) {
        if (raw == null) {
            return null;
        }
        String t = ResumeText.compact(raw).toLowerCase();
        if (t.startsWith("男") || t.equals("m") || t.equals("male")) {
            return "男性";
        }
        if (t.startsWith("女") || t.equals("f") || t.equals("female")) {
            return "女性";
        }
        return null;
    }

    /**
     * 経験年数を読む。単位の無い大きな数（{@code 60}）は月数とみなすが、その推定は {@code inferred} で知らせ、
     * 確認画面で確かめてから確定させる。読めない形（{@code 2015.4.1} 等）は例外にせず null を返す。
     */
    static Integer experienceYears(String raw, List<String> warnings, java.util.function.Consumer<String> inferred) {
        if (raw == null) {
            return null;
        }
        String t = ResumeText.nfkc(raw);
        int months;
        String inferredMessage = null;
        Matcher ym = YEARS_MONTHS.matcher(t);
        if (ym.find()) {
            months = (int) Math.round(Double.parseDouble(ym.group(1).replace(',', '.')) * 12)
                    + (ym.group(2) == null ? 0 : Integer.parseInt(ym.group(2)));
        } else {
            int m = ResumeText.parseMonths(t);
            if (m >= 0) {
                months = m;
            } else {
                Matcher n = NUMBER.matcher(t);
                if (!n.find()) {
                    return null;
                }
                double value;
                try {
                    value = Double.parseDouble(n.group(1).replace(",", ""));
                } catch (NumberFormatException ex) {
                    return null;
                }
                if (value > 50) {
                    months = (int) value;
                    inferredMessage = "単位が書かれていないため、月数（" + months + "ヶ月）とみなしました";
                } else {
                    months = (int) Math.round(value * 12);
                    // 単位の無い整数は月数とも読める（「24」が 24 ヶ月＝2 年の可能性）。
                    // 欄名が経験年数であることから年数とみなすが、月数と紛れる大きさ
                    // （13 以上。小さい数と小数は年数として無理が無い）では推定として知らせる
                    if (value >= 13 && value == Math.rint(value)) {
                        inferredMessage = "単位が書かれていないため、年数（" + (int) value
                                + "年）とみなしました。月数の場合は直してください";
                    }
                }
            }
        }
        int years = months / 12;
        if (years > 50) {
            warnings.add("経験年数「" + raw.strip() + "」が大きすぎるため空欄にしました");
            return null;
        }
        if (inferredMessage != null) {
            inferred.accept(inferredMessage);
        }
        return years;
    }

    static String japaneseLevel(String raw) {
        if (raw == null) {
            return null;
        }
        String t = ResumeText.compact(raw).toUpperCase();
        if (t.contains("ネイティブ") || t.contains("母国語") || t.contains("母語") || t.contains("NATIVE")) {
            return "ネイティブ";
        }
        if (t.contains("N1") || t.contains("ビジネス") || t.matches("(?:.*日本語能力試験|.*JLPT)?1級.*")) {
            return "ビジネスレベル";
        }
        if (t.contains("N2") || t.contains("日常会話") || t.matches("(?:.*日本語能力試験|.*JLPT)?2級.*")) {
            return "日常会話レベル";
        }
        if (t.matches(".*N[345].*") || t.contains("基礎")) {
            return "基礎レベル";
        }
        return null;
    }

    static BigDecimal price(String raw, List<String> warnings) {
        if (raw == null) {
            return null;
        }
        String t = ResumeText.nfkc(raw).replaceAll("\\s+", "");
        Matcher n = NUMBER.matcher(t);
        if (!n.find()) {
            return null;
        }
        BigDecimal value;
        try {
            value = new BigDecimal(n.group(1).replace(",", ""));
        } catch (NumberFormatException ex) {
            // 数値の形が崩れている（60.5.0 等）。例外で取込全体を落とさず、読めなかった値として扱う
            return null;
        }
        String after = t.substring(n.end());
        if (after.startsWith("万")) {
            return value.multiply(BigDecimal.valueOf(10_000));
        }
        if (value.compareTo(BigDecimal.valueOf(1000)) < 0) {
            warnings.add("希望単価「" + raw.strip() + "」に単位が無いため万円とみなしました");
            return value.multiply(BigDecimal.valueOf(10_000));
        }
        return value;
    }

    /** 日付と、推定して補ったときの説明（補っていなければ null）。 */
    record DatedValue(LocalDate date, String inferredMessage) {
    }

    DatedValue availableDate(String raw, LocalDate today) {
        if (raw == null) {
            return new DatedValue(null, null);
        }
        String t = ResumeText.compact(raw);
        if (t.contains("即日") || t.contains("即時") || t.contains("即可") || t.equals("即")) {
            // 「即日」は解析した日でしかない。確定が遅れればずれるため、推定として確認させる
            return new DatedValue(today, "「即日」と書かれているため、解析した日（" + today + "）として入れました");
        }
        List<JapaneseDateParser.DateToken> tokens = JapaneseDateParser.findDates(t);
        if (tokens.isEmpty()) {
            return new DatedValue(null, null);
        }
        JapaneseDateParser.DateToken token = tokens.get(0);
        return new DatedValue(token.date(),
                token.hasDay() ? null : "日が書かれていないため、1日として入れました");
    }

    // ---------------------------------------------------------------- スキル

    private static List<SkillPart> buildSkills(List<SkillMatrixExtractor.Mark> marks, List<CareerPart> careers, String pr,
                                               SkillNameNormalizer skills, LocalDate today, List<String> warnings) {
        Map<String, SkillPart> byName = new LinkedHashMap<>();
        Set<String> unknown = new LinkedHashSet<>();
        for (SkillMatrixExtractor.Mark mark : marks) {
            for (String rawName : splitNames(mark.rawName(), skills)) {
                SkillNameNormalizer.Resolution res = skills.resolve(rawName);
                if (res.kind() == SkillNameNormalizer.Kind.UNKNOWN) {
                    unknown.add(res.name());
                }
                Integer years = mark.months() >= 12 ? mark.months() / 12 : null;
                FieldNote levelNote = mark.levelNote() == null ? null
                        : FieldNote.inferredInfo("proficiency", mark.rawName(), mark.address(), mark.levelNote());
                SkillPart part = merge(byName, res.name(), mark.proficiency(), years, levelNote);
                if (res.kind() == SkillNameNormalizer.Kind.FUZZY) {
                    warnings.add("スキル名「" + rawName + "」を「" + res.name() + "」に補正しました（" + mark.address() + "、要確認）");
                    part.note(FieldNote.corrected("name", rawName, mark.address(),
                            "書かれた名前「" + rawName + "」に近い「" + res.name() + "」に補正しました"));
                } else if (res.kind() == SkillNameNormalizer.Kind.ALIAS || res.kind() == SkillNameNormalizer.Kind.VERSION) {
                    // 別名（JDK→Java）や版番号（Java17→Java）で寄せた名前も、黙って統合せず確認させる
                    noteAliasOnce(part, rawName, mark.address(), res);
                }
            }
        }
        if (!unknown.isEmpty()) {
            warnings.add("辞書に無いスキル名です。表記を確認してください: " + String.join("、", unknown));
        }

        // 業務経歴の使用技術から経験年数を補い、表に無い技術を追加する
        Map<String, Set<Integer>> monthsBySkill = new LinkedHashMap<>();
        Map<String, SkillNameNormalizer.Resolution> aliasBySkill = new LinkedHashMap<>();
        for (CareerPart career : careers) {
            if (career.getTechStack() == null) {
                continue;
            }
            for (String token : career.getTechStack().split(",\\s*")) {
                SkillNameNormalizer.Resolution res = skills.resolve(token);
                if (!skills.isKnownExactly(token)) {
                    continue;
                }
                if (res.kind() == SkillNameNormalizer.Kind.ALIAS || res.kind() == SkillNameNormalizer.Kind.VERSION) {
                    aliasBySkill.putIfAbsent(res.name(), res);
                }
                CareerTableExtractor.addMonths(monthsBySkill.computeIfAbsent(res.name(), k -> new HashSet<>()), career, today);
            }
        }
        List<String> added = new ArrayList<>();
        for (Map.Entry<String, Set<Integer>> entry : monthsBySkill.entrySet()) {
            int months = entry.getValue().size();
            Integer years = months >= 12 ? months / 12 : null;
            SkillPart existing = byName.get(entry.getKey());
            String fromCareers = "業務経歴の使用技術の期間から計算しました（" + months + "ヶ月）";
            if (existing != null) {
                if (existing.getExperienceYears() == null && years != null) {
                    existing.setExperienceYears(years);
                    existing.note(FieldNote.inferredInfo("experienceYears", null, null, fromCareers));
                }
            } else {
                SkillPart part = new SkillPart();
                part.setName(entry.getKey());
                part.setExperienceYears(years);
                part.setProficiency(months >= 60 ? SkillMatrixExtractor.ADVANCED
                        : months >= 24 ? SkillMatrixExtractor.INTERMEDIATE : SkillMatrixExtractor.BEGINNER);
                part.note(FieldNote.inferredInfo("proficiency", null, null,
                        "スキル表に無く業務経歴の使用技術にあったため追加し、レベルは経験月数（" + months + "ヶ月）から推定しました"));
                if (years != null) {
                    part.note(FieldNote.inferredInfo("experienceYears", null, null, fromCareers));
                }
                SkillNameNormalizer.Resolution alias = aliasBySkill.get(entry.getKey());
                if (alias != null) {
                    noteAliasOnce(part, alias.raw(), null, alias);
                }
                byName.put(entry.getKey(), part);
                added.add(entry.getKey());
            }
        }
        if (!added.isEmpty()) {
            warnings.add("業務経歴の使用技術から追加したスキル（習熟度は経験月数から推定）: " + String.join("、", added));
        }

        // 自己PR に出てくるスキル
        if (pr != null) {
            List<String> studying = new ArrayList<>();
            List<String> mentioned = new ArrayList<>();
            String text = ResumeText.nfkc(pr);
            for (String name : skills.findMentions(text)) {
                if (byName.containsKey(name)) {
                    continue;
                }
                if (STUDY.matcher(sentenceAround(text, name)).find()) {
                    merge(byName, name, SkillMatrixExtractor.BEGINNER, null, FieldNote.inferredInfo("proficiency",
                            sentenceAround(text, name).strip(), "自己PR", "自己PR で学習中と書かれているため、初級として追加しました"));
                    studying.add(name);
                } else {
                    mentioned.add(name);
                }
            }
            if (!studying.isEmpty()) {
                warnings.add("自己PR で学習中と書かれているスキルを初級で追加しました: " + String.join("、", studying));
            }
            if (!mentioned.isEmpty()) {
                warnings.add("自己PR に書かれているがスキル表に無いスキル: " + String.join("、", mentioned));
            }
        }
        return new ArrayList<>(byName.values());
    }

    private static String sentenceAround(String text, String canonicalName) {
        String lower = text.toLowerCase();
        int at = lower.indexOf(canonicalName.toLowerCase());
        if (at < 0) {
            return text;
        }
        int start = Math.max(Math.max(text.lastIndexOf('。', at), text.lastIndexOf('\n', at)) + 1, 0);
        int endDot = text.indexOf('。', at);
        int endLine = text.indexOf('\n', at);
        int end = text.length();
        if (endDot >= 0) {
            end = Math.min(end, endDot);
        }
        if (endLine >= 0) {
            end = Math.min(end, endLine);
        }
        return text.substring(start, end);
    }

    /** 「Java/Kotlin」のように複数のスキルが 1 セルに書かれ、どれも辞書にあるときは分ける。 */
    private static List<String> splitNames(String rawName, SkillNameNormalizer skills) {
        String[] parts = rawName.split("\\s*[/／・、,，]\\s*");
        if (parts.length < 2) {
            return List.of(rawName);
        }
        for (String part : parts) {
            if (part.isBlank() || !skills.isKnownExactly(part)) {
                return List.of(rawName);
            }
        }
        return List.of(parts);
    }

    /** 別名・版番号で正式名へ寄せたことを注記する（同じ原文の注記は重ねない）。 */
    private static void noteAliasOnce(SkillPart part, String rawName, String source, SkillNameNormalizer.Resolution res) {
        if (part.getNotes() != null && part.getNotes().stream()
                .anyMatch(n -> "name".equals(n.getField()) && rawName.equals(n.getRaw()))) {
            return;
        }
        String message = res.kind() == SkillNameNormalizer.Kind.VERSION
                ? "版番号を外して「" + rawName + "」を「" + res.name() + "」に寄せました"
                : "別名「" + rawName + "」を正式名「" + res.name() + "」に寄せました";
        part.note(FieldNote.correctedInfo("name", rawName, source, message));
    }

    /** 同じスキルの記号をまとめる。習熟度は高い方を採り、その習熟度を推定したときの注記だけを残す。 */
    private static SkillPart merge(Map<String, SkillPart> byName, String name, String proficiency, Integer years, FieldNote levelNote) {
        SkillPart part = byName.get(name);
        if (part == null) {
            part = new SkillPart();
            part.setName(name);
            byName.put(name, part);
        }
        if (rank(proficiency) > rank(part.getProficiency())) {
            part.setProficiency(proficiency);
            if (part.getNotes() != null) {
                part.getNotes().removeIf(n -> "proficiency".equals(n.getField()));
            }
            if (levelNote != null) {
                part.note(levelNote);
            }
        } else if (rank(proficiency) == rank(part.getProficiency()) && levelNote == null && part.getNotes() != null) {
            // 同じレベルが凡例どおりにも読めたなら、推定の注記は要らない
            part.getNotes().removeIf(n -> "proficiency".equals(n.getField()));
        }
        if (years != null && (part.getExperienceYears() == null || years > part.getExperienceYears())) {
            part.setExperienceYears(years);
        }
        return part;
    }

    private static int rank(String proficiency) {
        if (proficiency == null) {
            return 0;
        }
        return switch (proficiency) {
            case SkillMatrixExtractor.ADVANCED -> 3;
            case SkillMatrixExtractor.INTERMEDIATE -> 2;
            case SkillMatrixExtractor.BEGINNER -> 1;
            default -> 0;
        };
    }
}
