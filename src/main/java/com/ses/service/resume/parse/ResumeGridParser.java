package com.ses.service.resume.parse;

import com.ses.dto.resume.ParsedResumeDto;
import com.ses.dto.resume.ParsedResumeDto.CareerPart;
import com.ses.dto.resume.ParsedResumeDto.EngineerPart;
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

    private static final Map<Field, List<String>> LABELS = new EnumMap<>(Field.class);

    static {
        LABELS.put(Field.NAME, List.of("氏名", "名前", "お名前", "氏名漢字", "要員名", "技術者名", "name"));
        LABELS.put(Field.KANA, List.of("フリガナ", "ふりがな", "カナ", "氏名カナ", "氏名フリガナ", "カナ氏名"));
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

    private static final Pattern INLINE_LABEL = Pattern.compile("^\\s*[■□◆◇●・]?\\s*([^:：]{1,12})\\s*[:：]\\s*(.+)$", Pattern.DOTALL);
    /** Word の段落でよくある「氏名　山田　太郎」（ラベルと値を全角空白でつなぐ）。 */
    private static final Pattern SPACED_LABEL = Pattern.compile("^\\s*[■□◆◇●・]?\\s*(\\S{1,8}?)[\\s\u3000]+(\\S.*)$");
    private static final Pattern AGE = Pattern.compile("(\\d{1,2})\\s*(?:歳|才)?");
    private static final Pattern NUMBER = Pattern.compile("(\\d+(?:[.,]\\d+)*)");
    private static final Pattern YEARS_MONTHS = Pattern.compile("(\\d{1,2}(?:\\.\\d)?)\\s*年(?:\\s*(\\d{1,2})\\s*(?:ヶ月|か月|カ月|ヵ月|ケ月|月))?");
    private static final Pattern STUDY = Pattern.compile("勉強中|学習中|独学|習得中|勉強しています|学習しています");
    private static final Pattern NOT_A_NAME = Pattern.compile("\\d|[:：@]|性別|年齢|生年月日|最寄|国籍");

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
        List<String> warnings = new ArrayList<>();
        ParsedResumeDto dto = new ParsedResumeDto();
        EngineerPart engineer = new EngineerPart();
        dto.setEngineer(engineer);

        Map<Field, String> values = new EnumMap<>(Field.class);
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
            readLabels(sheet, careerRows, values);
            marks.addAll(SkillMatrixExtractor.extract(sheet, careerRows));
        }
        if (!inferredLevels.isEmpty()) {
            warnings.add("スキルのレベルは説明文から推定しました（要確認）: " + String.join("、", inferredLevels));
        }

        fillEngineer(engineer, values, careers, today, warnings);
        dto.setCareers(careers);
        dto.setSkills(buildSkills(marks, careers, values.get(Field.PR), skills, today, warnings));
        dto.setWarnings(warnings);
        return dto;
    }

    // ---------------------------------------------------------------- 基本情報

    private static void readLabels(SheetGrid sheet, Set<Integer> skipRows, Map<Field, String> values) {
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
                        String value = valueFor(sheet, r, c, field);
                        if (field == Field.JAPANESE && (value == null || japaneseLevel(value) == null)) {
                            // 「日本語｜資格｜N1相当」のように、級が同じ行の少し先に書かれていることがある
                            value = jlptInRow(sheet, r, c);
                        }
                        if (value != null && acceptable(field, value)) {
                            values.put(field, value);
                        }
                    }
                } else {
                    if (!values.containsKey(Field.JAPANESE) && JLPT_CERT.matcher(ResumeText.compact(text)).find()) {
                        // 資格の欄に「日本語能力試験 N2」とだけ書かれている
                        values.put(Field.JAPANESE, text.strip());
                    }
                    Matcher inline = INLINE_LABEL.matcher(text);
                    if (!inline.matches() && !text.contains("\n")) {
                        inline = SPACED_LABEL.matcher(text);
                    }
                    if (inline.matches()) {
                        Field f = labelField(inline.group(1));
                        if (f != null && !values.containsKey(f) && acceptable(f, inline.group(2).strip())) {
                            values.put(f, inline.group(2).strip());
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
    private static String valueFor(SheetGrid sheet, int r, int c, Field field) {
        // 見出し行では真下が値。真下がラベルなら（「フリガナ｜カナ」の行の下が「氏名」）右を見る
        boolean labelRow = isLabelRow(sheet, r);
        if (labelRow) {
            String below = valueBelow(sheet, r, c, field);
            if (below != null) {
                return below;
            }
        }
        List<String> right = new ArrayList<>();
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
                if (field != Field.STATION) {
                    break;
                }
            }
            col = sheet.lastCol(r, col) + 1;
            steps++;
        }
        return right.isEmpty() ? null : String.join(" ", right);
    }

    /** 見出し行のラベルの真下の値。表の見出し（「スキル｜経験年数」）の下は値ではないので、見出し行のときだけ使う。 */
    private static String valueBelow(SheetGrid sheet, int r, int c, Field field) {
        List<String> below = new ArrayList<>();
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
            return String.join("\n", below);
        }
        return below.isEmpty() ? null : String.join(" ", below);
    }

    /** ラベルとして使われる語か（読み取る項目のラベル・読み取らない欄のラベル・「氏名：」の形）。 */
    static boolean isLabelLike(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return labelField(text) != null || OTHER_LABELS.contains(ResumeText.labelKeyWithoutParen(text)) || isInlineLabel(text);
    }

    /** ラベルだけの行か、ラベルが 2 つ以上あり単位だけのセルを除いた値の数以上ある行。 */
    private static boolean isLabelRow(SheetGrid sheet, int r) {
        int labels = 0;
        int values = 0;
        for (String t : sheet.rowTexts(r)) {
            if (isLabelLike(t)) {
                labels++;
            } else if (!UNIT_CELL.matcher(ResumeText.compact(t)).matches()) {
                values++;
            }
        }
        return labels >= 1 && (values == 0 || (labels >= 2 && labels >= values));
    }

    private static String jlptInRow(SheetGrid sheet, int r, int c) {
        int col = sheet.lastCol(r, c) + 1;
        for (int steps = 0; sheet.inRange(r, col) && steps < 6; steps++) {
            String t = sheet.text(r, col);
            if (!t.isBlank() && JLPT_GRADE.matcher(ResumeText.compact(t)).find()) {
                return t.strip();
            }
            col = sheet.lastCol(r, col) + 1;
        }
        return null;
    }

    private static boolean isInlineLabel(String text) {
        Matcher m = INLINE_LABEL.matcher(text);
        return m.matches() && labelField(m.group(1)) != null;
    }

    private void fillEngineer(EngineerPart e, Map<Field, String> v, List<CareerPart> careers, LocalDate today,
                              List<String> warnings) {
        String name = v.get(Field.NAME);
        if (name != null) {
            name = ResumeText.nfkc(name).replaceAll("\\s+", " ").replaceAll("(様|さん)$", "").strip();
        }
        if (name == null || name.isEmpty() || name.length() > 40 || NOT_A_NAME.matcher(name).find()) {
            warnings.add("氏名を読み取れませんでした。確認画面で入力してください");
        } else {
            e.setFullName(name);
            if (name.matches("^[A-Za-z]\\s*[.．]\\s*[A-Za-z]\\s*[.．]?$")) {
                warnings.add("氏名がイニシャル（" + name + "）で書かれています");
            }
        }
        String kana = v.get(Field.KANA);
        if (kana != null && kana.length() <= 60) {
            e.setFullNameKana(ResumeText.nfkc(kana).replaceAll("\\s+", " ").strip());
        }
        e.setGender(gender(v.get(Field.GENDER)));
        String nationality = v.get(Field.NATIONALITY);
        if (nationality != null && nationality.length() <= 30) {
            e.setNationality(nationality.strip());
        }

        String birth = v.get(Field.BIRTH);
        if (birth != null) {
            JapaneseDateParser.parseDate(birth).ifPresentOrElse(e::setBirthDate,
                    () -> warnings.add("生年月日「" + birth + "」を日付として読めませんでした"));
        }
        String ageText = v.get(Field.AGE);
        if (ageText != null && e.getBirthDate() != null) {
            Matcher m = AGE.matcher(ResumeText.nfkc(ageText));
            if (m.find()) {
                int stated = Integer.parseInt(m.group(1));
                int computed = Period.between(e.getBirthDate(), today).getYears();
                if (Math.abs(stated - computed) > 1) {
                    warnings.add("年齢（" + stated + "歳）と生年月日から計算した年齢（" + computed + "歳）が合いません");
                }
            }
        }

        String station = v.get(Field.STATION);
        if (station != null) {
            Optional<StationDictionary.StationMatch> match = stations.lookup(station);
            if (match.isPresent()) {
                e.setNearestStation(match.get().station());
                e.setPrefecture(match.get().prefecture());
                e.setRailwayCompany(match.get().line());
                if (match.get().ambiguous()) {
                    warnings.add(match.get().prefecture() == null
                            ? "最寄駅「" + match.get().station() + "」は同名の駅が複数あるため、都道府県と路線を確認してください"
                            : "最寄駅「" + match.get().station() + "」は複数の路線が通るため、路線を確認してください");
                }
            } else {
                String raw = ResumeText.tidy(station).replace('\n', ' ');
                e.setNearestStation(ResumeText.truncate(raw, 50));
                warnings.add("最寄駅「" + raw + "」を駅名データで確認できませんでした");
            }
        }

        e.setExperienceYears(experienceYears(v.get(Field.EXPERIENCE), warnings));
        if (e.getExperienceYears() == null && !careers.isEmpty()) {
            int months = CareerTableExtractor.unionMonths(careers, today);
            if (months > 0) {
                e.setExperienceYears(months / 12);
                warnings.add("経験年数は業務経歴の期間から計算しました（" + months / 12 + "年" + months % 12 + "ヶ月）");
            }
        }
        e.setJapaneseLevel(japaneseLevel(v.get(Field.JAPANESE)));
        e.setExpectedUnitPrice(price(v.get(Field.PRICE), warnings));
        e.setAvailableDate(availableDate(v.get(Field.AVAILABLE), today));
        String pr = v.get(Field.PR);
        if (pr != null) {
            e.setResumeSummary(ResumeText.truncate(ResumeText.tidy(pr), 1000));
        }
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

    static Integer experienceYears(String raw, List<String> warnings) {
        if (raw == null) {
            return null;
        }
        String t = ResumeText.nfkc(raw);
        int months;
        Matcher ym = YEARS_MONTHS.matcher(t);
        if (ym.find()) {
            months = (int) Math.round(Double.parseDouble(ym.group(1)) * 12) + (ym.group(2) == null ? 0 : Integer.parseInt(ym.group(2)));
        } else {
            int m = ResumeText.parseMonths(t);
            if (m >= 0) {
                months = m;
            } else {
                Matcher n = NUMBER.matcher(t);
                if (!n.find()) {
                    return null;
                }
                double value = Double.parseDouble(n.group(1).replace(",", ""));
                months = value > 50 ? (int) value : (int) Math.round(value * 12);
            }
        }
        int years = months / 12;
        if (years > 50) {
            warnings.add("経験年数「" + raw.strip() + "」が大きすぎるため空欄にしました");
            return null;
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
        BigDecimal value = new BigDecimal(n.group(1).replace(",", ""));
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

    LocalDate availableDate(String raw, LocalDate today) {
        if (raw == null) {
            return null;
        }
        String t = ResumeText.compact(raw);
        if (t.contains("即日") || t.contains("即時") || t.contains("即可") || t.equals("即")) {
            return today;
        }
        return JapaneseDateParser.parseDate(t).orElse(null);
    }

    // ---------------------------------------------------------------- スキル

    private static List<SkillPart> buildSkills(List<SkillMatrixExtractor.Mark> marks, List<CareerPart> careers, String pr,
                                               SkillNameNormalizer skills, LocalDate today, List<String> warnings) {
        Map<String, SkillPart> byName = new LinkedHashMap<>();
        Set<String> unknown = new LinkedHashSet<>();
        for (SkillMatrixExtractor.Mark mark : marks) {
            for (String rawName : splitNames(mark.rawName(), skills)) {
                SkillNameNormalizer.Resolution res = skills.resolve(rawName);
                if (res.kind() == SkillNameNormalizer.Kind.FUZZY) {
                    warnings.add("スキル名「" + rawName + "」を「" + res.name() + "」に補正しました（" + mark.address() + "、要確認）");
                } else if (res.kind() == SkillNameNormalizer.Kind.UNKNOWN) {
                    unknown.add(res.name());
                }
                Integer years = mark.months() >= 12 ? mark.months() / 12 : null;
                merge(byName, res.name(), mark.proficiency(), years);
            }
        }
        if (!unknown.isEmpty()) {
            warnings.add("辞書に無いスキル名です。表記を確認してください: " + String.join("、", unknown));
        }

        // 業務経歴の使用技術から経験年数を補い、表に無い技術を追加する
        Map<String, Set<Integer>> monthsBySkill = new LinkedHashMap<>();
        for (CareerPart career : careers) {
            if (career.getTechStack() == null) {
                continue;
            }
            for (String token : career.getTechStack().split(",\\s*")) {
                SkillNameNormalizer.Resolution res = skills.resolve(token);
                if (!skills.isKnownExactly(token)) {
                    continue;
                }
                CareerTableExtractor.addMonths(monthsBySkill.computeIfAbsent(res.name(), k -> new HashSet<>()), career, today);
            }
        }
        List<String> added = new ArrayList<>();
        for (Map.Entry<String, Set<Integer>> entry : monthsBySkill.entrySet()) {
            int months = entry.getValue().size();
            Integer years = months >= 12 ? months / 12 : null;
            SkillPart existing = byName.get(entry.getKey());
            if (existing != null) {
                if (existing.getExperienceYears() == null) {
                    existing.setExperienceYears(years);
                }
            } else {
                SkillPart part = new SkillPart();
                part.setName(entry.getKey());
                part.setExperienceYears(years);
                part.setProficiency(months >= 60 ? SkillMatrixExtractor.ADVANCED
                        : months >= 24 ? SkillMatrixExtractor.INTERMEDIATE : SkillMatrixExtractor.BEGINNER);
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
                    merge(byName, name, SkillMatrixExtractor.BEGINNER, null);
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

    private static void merge(Map<String, SkillPart> byName, String name, String proficiency, Integer years) {
        SkillPart part = byName.get(name);
        if (part == null) {
            part = new SkillPart();
            part.setName(name);
            byName.put(name, part);
        }
        if (rank(proficiency) > rank(part.getProficiency())) {
            part.setProficiency(proficiency);
        }
        if (years != null && (part.getExperienceYears() == null || years > part.getExperienceYears())) {
            part.setExperienceYears(years);
        }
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
