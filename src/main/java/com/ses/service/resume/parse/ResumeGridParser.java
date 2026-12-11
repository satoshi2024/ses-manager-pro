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
        LABELS.put(Field.BIRTH, List.of("生年月日", "誕生日"));
        LABELS.put(Field.AGE, List.of("年齢", "年令"));
        LABELS.put(Field.NATIONALITY, List.of("国籍"));
        LABELS.put(Field.STATION, List.of("最寄駅", "最寄り駅", "最寄", "最寄り", "最寄駅路線", "最寄路線駅", "住所最寄駅"));
        LABELS.put(Field.EXPERIENCE, List.of("経験年数", "it経験年数", "it経験", "実務経験年数", "実務経験", "業界経験年数", "業界経験",
                "開発経験年数", "開発経験", "エンジニア歴", "経験期間", "総経験年数"));
        LABELS.put(Field.JAPANESE, List.of("日本語", "日本語レベル", "日本語能力", "jlpt", "語学"));
        LABELS.put(Field.PRICE, List.of("希望単価", "単価", "希望金額", "希望額", "単金"));
        LABELS.put(Field.AVAILABLE, List.of("稼働可能日", "稼働開始可能日", "参画可能日", "稼働可能時期", "入場可能日", "稼働開始日",
                "稼働日", "参画可能時期", "稼働可能"));
        LABELS.put(Field.PR, List.of("自己pr", "アピールポイント", "アピール", "pr", "自己紹介", "得意分野", "セールスポイント"));
    }

    private static final Map<String, Field> LABEL_INDEX = new HashMap<>();

    static {
        LABELS.forEach((field, labels) -> labels.forEach(l -> LABEL_INDEX.put(l, field)));
    }

    private static final Pattern INLINE_LABEL = Pattern.compile("^\\s*[■□◆◇●・]?\\s*([^:：]{1,12})\\s*[:：]\\s*(.+)$", Pattern.DOTALL);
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
        for (SheetGrid sheet : grid.sheets()) {
            Set<Integer> careerRows = new HashSet<>();
            for (CareerTableExtractor.Table table : CareerTableExtractor.extract(sheet, skills, warnings)) {
                careers.addAll(table.careers());
                for (int r = table.firstRow(); r <= table.lastRow(); r++) {
                    careerRows.add(r);
                }
            }
            readLabels(sheet, careerRows, values);
            marks.addAll(SkillMatrixExtractor.extract(sheet, careerRows));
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
                        String value = valueFor(sheet, r, c);
                        if (value != null && acceptable(field, value)) {
                            values.put(field, value);
                        }
                    }
                } else {
                    Matcher inline = INLINE_LABEL.matcher(text);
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

    /** ラベルの右（同じ行で最初の空でないセル）、無ければ下のセルを値とする。値の位置に別のラベルがあれば使わない。 */
    private static String valueFor(SheetGrid sheet, int r, int c) {
        int col = sheet.lastCol(r, c) + 1;
        int steps = 0;
        while (sheet.inRange(r, col) && steps < 8) {
            String t = sheet.text(r, col);
            if (!t.isBlank()) {
                if (labelField(t) == null && !isInlineLabel(t)) {
                    return t.strip();
                }
                break;
            }
            col = sheet.lastCol(r, col) + 1;
            steps++;
        }
        // 下を見るのは、ラベルの行がラベルだけの行（「氏名｜性別｜年齢」の見出し行）のとき。表の見出し（「スキル｜経験年数」）の下は値ではない
        int below = sheet.lastRow(r, c) + 1;
        if (sheet.inRange(below, c) && rowHasOnlyLabels(sheet, r)) {
            String t = sheet.text(below, c);
            if (!t.isBlank() && labelField(t) == null && !isInlineLabel(t)) {
                return t.strip();
            }
        }
        return null;
    }

    private static boolean rowHasOnlyLabels(SheetGrid sheet, int r) {
        for (String t : sheet.rowTexts(r)) {
            if (labelField(t) == null && !isInlineLabel(t)) {
                return false;
            }
        }
        return true;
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
                    warnings.add("最寄駅「" + match.get().station() + "」は同名の駅が複数あるため、路線・都道府県を確認してください");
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
        if (t.contains("N1") || t.contains("ビジネス")) {
            return "ビジネスレベル";
        }
        if (t.contains("N2") || t.contains("日常会話")) {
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
