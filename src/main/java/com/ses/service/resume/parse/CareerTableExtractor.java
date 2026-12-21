package com.ses.service.resume.parse;

import com.ses.dto.resume.ParsedResumeDto.CareerPart;
import com.ses.dto.resume.ParsedResumeDto.FieldNote;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 業務経歴の表を読む。
 *
 * <p>「期間」系の見出しと「業務内容」系の見出しが同じ行（または直下の行）にある行を表の見出しとみなし、
 * 見出しの列の意味（期間・No・内容・言語・人数・役割・業種・工程）を決めてから、1 案件ずつ（No の列の新しい値、
 * または新しい開始日で区切る）読み取る。見出しは 2 行（工程の小見出し・開始/終了）まで、縦書きの見出しも読める。</p>
 */
final class CareerTableExtractor {

    /** ROLE_TEAM は「役割/人数」のように 1 つの欄に役割と人数を書く列。 */
    enum ColumnType { PHASE, PHASE_TEXT, PERIOD, NO, CONTENT, LANG, TEAM, ROLE, ROLE_TEAM, INDUSTRY, OTHER }

    /** 見つけた表。{@code firstRow}〜{@code lastRow} はスキル表の読み取りから外す。 */
    record Table(SheetGrid sheet, int firstRow, int lastRow, List<CareerPart> careers) {
    }

    /**
     * 工程列の見出しとして認識する語。スキルシート出力の見出し（{@code CareerPhases.LABELS} の
     * 「要件定義/基本設計/詳細設計/製造/試験/運用保守」と {@code SHORT_LABELS} の短縮形
     * 「要件/基本/詳細/製造/試験/運用」）を必ず含める（#867。「試験」が無く TEST 工程だけ
     * 黙って欠落していた）。判定は見出し全体との完全一致（{@link #phaseName}）のため、
     * 「基本情報」「試験結果」のような部分一致では工程列にならない。
     */
    static final List<String> PHASE_WORDS = List.of(
            "調査分析", "要件定義", "要件分析", "要件", "基本設計", "外部設計", "概要設計", "基本",
            "詳細設計", "内部設計", "機能設計", "詳細",
            "製造", "開発", "実装", "コーディング", "プログラミング", "PG", "単体テスト", "単体試験", "UT", "結合テスト", "結合試験",
            "IT", "総合テスト", "総合試験", "機能試験", "システムテスト", "ST", "運用テスト", "受入テスト", "受入試験", "UAT",
            "試験", "テスト", "移行", "導入", "保守", "運用", "運用保守",
            "保守運用", "環境構築", "PMO", "マネジメント");

    private static final Pattern PERIOD_HEADER = Pattern.compile("期間|年月|参画|従事|稼働|開始|終了|始期|終期|^from$|^to$|period", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONTENT_HEADER = Pattern.compile("業務内容|作業内容|案件内容|業務概要|案件概要|プロジェクト概要|システム概要|業務名|案件名|プロジェクト名|システム名|内容|概要|^案件");
    private static final Pattern NO_HEADER = Pattern.compile("^(?:no\\.?|№|#|番号|項番|項)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern LANG_HEADER = Pattern.compile("言語|技術|環境|ツール|fw|フレームワーク|ミドル|os|db|データベース|サーバ|機種|language|tool", Pattern.CASE_INSENSITIVE);
    private static final Pattern TEAM_HEADER = Pattern.compile("人数|規模|体制|チーム|メンバー");
    private static final Pattern ROLE_HEADER = Pattern.compile("役割|役職|ポジション|立場|職位|職務|担当$|^担当");
    private static final Pattern INDUSTRY_HEADER = Pattern.compile("業種|業界|顧客|クライアント|業務分野|分野");
    private static final Pattern PHASE_TEXT_HEADER = Pattern.compile("工程|フェーズ|phase", Pattern.CASE_INSENSITIVE);
    private static final Pattern STOP_LABEL = Pattern.compile("^(?:自己pr|自己ＰＲ|アピール|資格|保有資格|取得資格|特記事項|備考|その他|研修|学歴|趣味|スキル|技術スキル|スキル一覧|得意分野|得意な分野|得意言語|得意技術|稼働可能日|稼動可能日|入社可能日|参画可能日)$", Pattern.CASE_INSENSITIVE);
    /** No の欄の値（「1」「(2)」「No.3」「①」）。 */
    private static final Pattern NO_VALUE = Pattern.compile("^(?:no\\.?\\s*)?[(（\\[]?\\d{1,3}[)）\\].]?$|^[①-⑳]$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ROLE_AND_TEAM_HEADER = Pattern.compile("役割|役職|ポジション|担当");
    private static final Pattern TEAM_SIZE = Pattern.compile("(?<!\\d)(\\d{1,4})\\s*(?:名|人)");
    private static final Pattern PLAIN_NUMBER = Pattern.compile("^\\d{1,4}$");
    private static final Pattern PROJECT_LABEL = Pattern.compile("^(?:システム名|プロジェクト名|案件名|PJ名|業務名|案件)\\s*[:：]\\s*(.+)$");
    private static final Pattern INDUSTRY_LABEL = Pattern.compile("^(?:業種|業界|顧客|クライアント)\\s*[:：]\\s*(.+)$");
    /** 業務内容の欄の中で、値が次のセル（次の行）に書かれるラベル（「システム名｜eCTDシステム｜業種｜情報通信業」）。 */
    private static final Pattern PROJECT_LABEL_ONLY = Pattern.compile("^(?:システム名|プロジェクト名|案件名|PJ名|業務名|職務)$");
    private static final Pattern INDUSTRY_LABEL_ONLY = Pattern.compile("^(?:業種|業界)$");
    private static final Pattern INDUSTRY_NOT_VALUE = Pattern.compile("規模|担当|体制|人数|\\d+\\s*(?:名|人)|[・•·]");
    private static final int MAX_INDUSTRY = 30;
    private static final Pattern LEADING_MARK = Pattern.compile("^[■□◆◇●・•·\\s]+");
    private static final Pattern LEADING_BRACKET = Pattern.compile("^【([^】]{1,80})】");
    /** 案件名のあとに説明が始まる目印。 */
    private static final Pattern TITLE_END = Pattern.compile(
            "[【◆■□◇]|\\s[・•·]|(?:システム内容|業務内容|担当機能|担当業務|担当内容|担当|内容|概要)\\s*[:：]|。");
    private static final int MAX_TITLE = 40;
    private static final Pattern TEAM_IN_TEXT = Pattern.compile("(?:規模|体制|人数|チーム)\\s*[:：]?\\s*(?:全体)?\\s*(?<!\\d)(\\d{1,4})\\s*(?:名|人)|(?<!\\d)(\\d{1,4})\\s*(?:名|人)\\s*体制");
    private static final Pattern NON_IT = Pattern.compile("留学|語学学校|営業事務|一般事務|事務職|アルバイト|販売|接客|飲食|工場|倉庫|配送|介護|コールセンター");
    private static final Pattern IT_HINT = Pattern.compile("システム|開発|設計|テスト|プログラム|サーバ|ネットワーク|インフラ|db|sql|java|web|アプリ|保守|運用|構築", Pattern.CASE_INSENSITIVE);
    private static final Pattern MARK = Pattern.compile("^[◎○〇◯●■□◆◇△▲✓✔レ●＊*]$|^(?:済|有|あり|yes|y)$", Pattern.CASE_INSENSITIVE);

    private static final int MAX_BLANK_RUN = 15;

    private CareerTableExtractor() {
    }

    static List<Table> extract(SheetGrid sheet, SkillNameNormalizer skills, List<String> warnings) {
        List<Table> tables = new ArrayList<>();
        int r = 0;
        while (r < sheet.rowCount()) {
            if (isHeaderRow(sheet, r)) {
                Table table = readTable(sheet, r, skills, warnings);
                tables.add(table);
                r = Math.max(r + 1, table.lastRow() + 1);
            } else {
                r++;
            }
        }
        return tables;
    }

    static boolean isHeaderRow(SheetGrid sheet, int r) {
        boolean period = false;
        boolean content = false;
        int headerLike = 0;
        for (String text : sheet.rowTexts(r)) {
            String t = ResumeText.compact(text);
            if (t.length() > 20 || JapaneseDateParser.parseDate(t).isPresent()) {
                return false;
            }
            if (PERIOD_HEADER.matcher(t).find()) {
                period = true;
                headerLike++;
            } else if (CONTENT_HEADER.matcher(t).find()) {
                content = true;
                headerLike++;
            }
        }
        if (period && !content) {
            for (String text : sheet.rowTexts(r + 1)) {
                String t = ResumeText.compact(text);
                if (t.length() <= 20 && CONTENT_HEADER.matcher(t).find() && JapaneseDateParser.parseDate(t).isEmpty()) {
                    content = true;
                }
            }
        }
        return period && content && headerLike >= 1;
    }

    private static Table readTable(SheetGrid sheet, int headerRow, SkillNameNormalizer skills, List<String> warnings) {
        int headerEnd = headerRow;
        for (int c = 0; c < sheet.colCount(); c++) {
            if (!sheet.isBlank(headerRow, c)) {
                headerEnd = Math.max(headerEnd, sheet.lastRow(headerRow, c));
            }
        }
        if (headerEnd == headerRow && isSubHeaderRow(sheet, headerRow + 1)) {
            headerEnd = headerRow + 1;
        }
        ColumnType[] types = new ColumnType[sheet.colCount()];
        String[] phaseNames = new String[sheet.colCount()];
        for (int c = 0; c < sheet.colCount(); c++) {
            types[c] = ColumnType.OTHER;
            for (int r = headerEnd; r >= headerRow; r--) {
                String t = ResumeText.compact(sheet.text(r, c));
                if (t.isEmpty()) {
                    continue;
                }
                ColumnType type = classify(t);
                if (type == ColumnType.PHASE) {
                    phaseNames[c] = phaseName(t);
                }
                if (type != ColumnType.OTHER) {
                    types[c] = type;
                    break;
                }
            }
        }
        inheritBlankHeaders(sheet, headerRow, headerEnd, types, phaseNames);
        boolean hasNo = false;
        boolean hasPeriod = false;
        for (ColumnType t : types) {
            hasNo |= t == ColumnType.NO;
            hasPeriod |= t == ColumnType.PERIOD;
        }
        if (!hasPeriod) {
            return new Table(sheet, headerRow, headerEnd, List.of());
        }

        List<List<Integer>> blocks = new ArrayList<>();
        List<Integer> current = null;
        String currentPeriodText = "";
        Set<String> seenNos = new HashSet<>();
        String currentNo = null;
        int blankRun = 0;
        int lastRow = headerEnd;
        for (int r = headerEnd + 1; r < sheet.rowCount(); r++) {
            if (sheet.isRowBlank(r)) {
                if (++blankRun >= MAX_BLANK_RUN) {
                    break;
                }
                continue;
            }
            List<String> texts = sheet.rowTexts(r);
            if (texts.size() <= 2 && STOP_LABEL.matcher(ResumeText.labelKeyWithoutParen(texts.get(0))).matches()) {
                break;
            }
            if (ResumeGridParser.labelField(texts.get(0)) != null && !isHeaderRow(sheet, r)) {
                // 「生年月日」「最寄駅」などの基本情報の欄が始まった（PDF の 2 ページ目など）。経歴の表はここで終わり
                break;
            }
            if (isHeaderRow(sheet, r)) {
                // ページの区切りで見出しが繰り返されている。読み飛ばす。
                int skipTo = r;
                for (int c = 0; c < sheet.colCount(); c++) {
                    if (!sheet.isBlank(r, c)) {
                        skipTo = Math.max(skipTo, sheet.lastRow(r, c));
                    }
                }
                if (skipTo == r && isSubHeaderRow(sheet, r + 1)) {
                    skipTo = r + 1;
                }
                r = skipTo;
                lastRow = r;
                blankRun = 0;
                continue;
            }
            blankRun = 0;
            lastRow = r;
            String no = ownedText(sheet, r, types, ColumnType.NO);
            String periodText = ownedText(sheet, r, types, ColumnType.PERIOD);
            boolean startsBlock;
            if (hasNo && !no.isBlank() && !NO_VALUE.matcher(ResumeText.nfkc(no).strip()).matches()) {
                // No の欄に番号でない文字（別の表の見出しや、ページの右側に分かれた列の値）が来たら表は終わり
                break;
            }
            if (hasNo) {
                startsBlock = !no.isBlank();
                if (startsBlock && current != null && ResumeText.compact(no).equals(currentNo)
                        && JapaneseDateParser.findDates(periodText).isEmpty()) {
                    // 直前と同じ No で開始年月が無い行は、ページ区切りで分かれた同じ行の続き（No のセルが次のページにも描かれる）。
                    // 年月のある行は、番号の付け間違いでも別の案件として読む
                    startsBlock = false;
                } else if (startsBlock) {
                    currentNo = ResumeText.compact(no);
                }
                if (startsBlock && !seenNos.add(ResumeText.compact(no))) {
                    warnings.add("業務経歴の No「" + no.strip() + "」が重複しています（" + sheet.address(r, 0) + " 付近）");
                }
            } else {
                boolean hasDate = !JapaneseDateParser.findDates(periodText).isEmpty();
                startsBlock = hasDate && !isContinuation(currentPeriodText, periodText, sheet, r, types);
            }
            if (startsBlock) {
                current = new ArrayList<>();
                blocks.add(current);
                currentPeriodText = periodText;
            } else if (current != null && !periodText.isBlank()) {
                currentPeriodText = currentPeriodText + " " + periodText;
            }
            if (current != null) {
                current.add(r);
            }
        }

        List<CareerPart> careers = new ArrayList<>();
        int index = 0;
        for (List<Integer> block : blocks) {
            index++;
            CareerPart part = readBlock(sheet, block, types, phaseNames, skills, warnings, index);
            if (part != null) {
                careers.add(part);
            }
        }
        return new Table(sheet, headerRow, lastRow, careers);
    }

    /**
     * 見出しが空の列は、左の見出しの続きとみなす。結合セルの見出しは結合の範囲すべてが同じ見出しになるが、
     * 結合を使わずに「期間｜(空)｜(空)」と書かれた表や、セルの位置だけが残ったデータでも列の意味を取れるようにする。
     * 見出しと見出しの間の列は、間がどれだけ空いていても左の見出しの続きとする（結合が失われると、
     * 「システム名｜…｜業種｜情報通信業」の業種の値だけが内容の列から外れ、次の行の本文を業種と読んでしまうため）。
     */
    private static void inheritBlankHeaders(SheetGrid sheet, int headerRow, int headerEnd, ColumnType[] types, String[] phaseNames) {
        boolean[] blank = new boolean[types.length];
        int rightmostHeader = -1;
        for (int c = 0; c < types.length; c++) {
            blank[c] = true;
            for (int r = headerRow; r <= headerEnd; r++) {
                if (!sheet.isBlank(r, c)) {
                    blank[c] = false;
                    rightmostHeader = c;
                    break;
                }
            }
        }
        int lastHeader = -1;
        for (int c = 0; c < types.length; c++) {
            if (!blank[c]) {
                lastHeader = c;
                continue;
            }
            // 2 つの見出しの間の列は、離れていても左の見出しに属する。右端の見出しより右だけ、離れすぎた列を外す。
            boolean between = c < rightmostHeader;
            if (lastHeader >= 0 && (between || c - lastHeader <= 12) && types[c] == ColumnType.OTHER) {
                types[c] = types[c - 1];
                phaseNames[c] = phaseNames[c - 1];
            }
        }
    }

    private static boolean isSubHeaderRow(SheetGrid sheet, int r) {
        List<String> texts = sheet.rowTexts(r);
        if (texts.isEmpty()) {
            return false;
        }
        int headerish = 0;
        for (String text : texts) {
            String t = ResumeText.compact(text);
            if (JapaneseDateParser.parseDate(t).isPresent() || t.length() > 20) {
                return false;
            }
            if (classify(t) != ColumnType.OTHER) {
                headerish++;
            }
        }
        return headerish * 2 >= texts.size();
    }

    static ColumnType classify(String compactHeader) {
        String t = compactHeader;
        if (phaseName(t) != null) {
            return ColumnType.PHASE;
        }
        if (PERIOD_HEADER.matcher(t).find() && !CONTENT_HEADER.matcher(t).find()) {
            return ColumnType.PERIOD;
        }
        if (NO_HEADER.matcher(t).matches()) {
            return ColumnType.NO;
        }
        if (PHASE_TEXT_HEADER.matcher(t).find()) {
            return ColumnType.PHASE_TEXT;
        }
        if (CONTENT_HEADER.matcher(t).find()) {
            return ColumnType.CONTENT;
        }
        if (LANG_HEADER.matcher(t).find()) {
            return ColumnType.LANG;
        }
        if (TEAM_HEADER.matcher(t).find()) {
            return ROLE_AND_TEAM_HEADER.matcher(t).find() ? ColumnType.ROLE_TEAM : ColumnType.TEAM;
        }
        if (ROLE_HEADER.matcher(t).find()) {
            return ColumnType.ROLE;
        }
        if (INDUSTRY_HEADER.matcher(t).find()) {
            return ColumnType.INDUSTRY;
        }
        return ColumnType.OTHER;
    }

    private static String phaseName(String compactHeader) {
        String t = compactHeader.replaceAll("[・/／]", "");
        for (String phase : PHASE_WORDS) {
            if (t.equalsIgnoreCase(phase)) {
                return phase;
            }
        }
        return null;
    }

    /** その行に左上がある（＝この行から始まる）セルだけを、指定した種類の列から集める。 */
    private static String ownedText(SheetGrid sheet, int r, ColumnType[] types, ColumnType type) {
        StringBuilder sb = new StringBuilder();
        Set<Integer> seen = new HashSet<>();
        for (int c = 0; c < types.length; c++) {
            if (types[c] != type || sheet.ownerRow(r, c) != r || !seen.add(sheet.ownerKey(r, c))) {
                continue;
            }
            String t = sheet.text(r, c);
            if (!t.isBlank()) {
                if (!sb.isEmpty()) {
                    sb.append(" ~ ");
                }
                sb.append(t);
            }
        }
        return sb.toString();
    }

    /** 期間が 2 行に分かれて書かれている（{@code 2020年4月～} の次の行に {@code 2021年3月}）か。 */
    private static boolean isContinuation(String currentPeriod, String periodText, SheetGrid sheet, int r, ColumnType[] types) {
        if (currentPeriod.isBlank()) {
            return false;
        }
        JapaneseDateParser.Period current = JapaneseDateParser.parsePeriod(currentPeriod);
        if (current.dateCount() != 1 || current.ongoing()) {
            return false;
        }
        if (JapaneseDateParser.endsWithRangeSeparator(currentPeriod) || JapaneseDateParser.startsWithRangeSeparator(periodText)) {
            return true;
        }
        String content = ownedText(sheet, r, types, ColumnType.CONTENT);
        return content.isBlank();
    }

    private static CareerPart readBlock(SheetGrid sheet, List<Integer> rows, ColumnType[] types, String[] phaseNames,
                                        SkillNameNormalizer skills, List<String> warnings, int index) {
        Map<ColumnType, List<String>> texts = new EnumMap<>(ColumnType.class);
        Set<String> phases = new LinkedHashSet<>();
        Set<Integer> seen = new HashSet<>();
        for (int r : rows) {
            for (int c = 0; c < types.length; c++) {
                if (types[c] == ColumnType.OTHER || !seen.add(sheet.ownerKey(r, c))) {
                    continue;
                }
                String t = sheet.text(r, c);
                if (t.isBlank()) {
                    continue;
                }
                if (types[c] == ColumnType.PHASE) {
                    if (MARK.matcher(ResumeText.compact(t)).matches() && phaseNames[c] != null) {
                        phases.add(phaseNames[c]);
                    }
                    continue;
                }
                texts.computeIfAbsent(types[c], k -> new ArrayList<>()).add(t);
            }
        }
        String periodText = String.join(" ~ ", texts.getOrDefault(ColumnType.PERIOD, List.of()));
        JapaneseDateParser.Period period = JapaneseDateParser.parsePeriod(periodText);
        String content = ResumeText.tidy(String.join("\n", texts.getOrDefault(ColumnType.CONTENT, List.of())));
        if (period.isEmpty() && content.isBlank()) {
            return null;
        }
        String where = "業務経歴 " + index + " 件目（" + sheet.address(rows.get(0), 0) + " 付近）";
        String loc = sheet.location(rows.get(0), 0);
        CareerPart part = new CareerPart();
        applyPeriod(part, period, periodText, loc, where, warnings);

        String projectName = null;
        String industry = firstLine(texts.get(ColumnType.INDUSTRY));
        List<String> contentLines = new ArrayList<>(List.of(content.isBlank() ? new String[0] : content.split("\n")));
        for (int li = 0; li + 1 < contentLines.size(); li++) {
            String label = ResumeText.compact(contentLines.get(li));
            if (projectName == null && PROJECT_LABEL_ONLY.matcher(label).matches()) {
                projectName = contentLines.get(li + 1).strip();
            } else if (industry == null && INDUSTRY_LABEL_ONLY.matcher(label).matches()) {
                String value = ResumeText.nfkc(contentLines.get(li + 1)).replaceAll("\\s+", "");
                // 業種は短い語。長い文や「規模」「担当」で始まる行は次の本文で、業種の値ではない。
                if (value.length() <= MAX_INDUSTRY && !INDUSTRY_NOT_VALUE.matcher(value).find()) {
                    industry = value;
                }
            }
        }
        for (String line : contentLines) {
            Matcher m = PROJECT_LABEL.matcher(line);
            if (m.matches() && projectName == null) {
                projectName = m.group(1).strip();
            }
            Matcher i = INDUSTRY_LABEL.matcher(line);
            if (i.matches() && industry == null) {
                industry = i.group(1).strip();
            }
        }
        if (projectName == null && !contentLines.isEmpty()) {
            String first = texts.get(ColumnType.CONTENT).get(0);
            projectName = projectTitle(first);
            if (projectName != null && !projectName.isBlank()) {
                part.note(FieldNote.inferredInfo("projectName", ResumeText.truncate(ResumeText.tidy(first), 120), loc,
                        "案件名の欄が無いため、業務内容の書き出しから取り出しました"));
            }
        }
        part.setProjectName(ResumeText.truncate(projectName, 100));
        part.setClientIndustry(ResumeText.truncate(industry, 100));

        String phaseText = firstLine(texts.get(ColumnType.PHASE_TEXT));
        if (phaseText != null) {
            phases.add(phaseText);
        }
        // 工程列（●）の材料として構造化して持つ（#830）。説明文の【担当工程】行は
        // 確認画面で原文として見えるよう従来どおり残す（出力時に工程列へ移して外す）。
        part.setPhases(com.ses.dto.skillsheet.CareerPhases.normalize(String.join("、", phases)));
        StringBuilder description = new StringBuilder();
        if (!phases.isEmpty()) {
            description.append("【担当工程】").append(String.join("、", phases)).append('\n');
        }
        description.append(content);
        part.setDescription(ResumeText.truncate(description.toString().strip(), 2000));

        List<String> techTokens = techTokens(texts.get(ColumnType.LANG), skills);
        if (techTokens.isEmpty()) {
            techTokens = skills.findMentions(content);
            if (!techTokens.isEmpty()) {
                part.note(FieldNote.inferredInfo("techStack", null, loc, "使用技術の欄が無いため、業務内容の文中に出てくる技術名を拾いました"));
            }
        }
        part.setTechStack(techTokens.isEmpty() ? null : ResumeText.truncate(String.join(", ", techTokens), 500));
        part.setTeamSize(teamSize(texts.get(ColumnType.TEAM)));
        if (part.getTeamSize() == null) {
            part.setTeamSize(teamSize(texts.get(ColumnType.ROLE_TEAM)));
        }
        if (part.getTeamSize() == null) {
            Matcher team = TEAM_IN_TEXT.matcher(ResumeText.nfkc(content));
            if (team.find()) {
                part.setTeamSize(Integer.parseInt(team.group(1) != null ? team.group(1) : team.group(2)));
                part.note(FieldNote.inferredInfo("teamSize", team.group(), loc, "人数の欄が無いため、業務内容の文中の人数を使いました"));
            }
        }
        part.setRole(ResumeText.truncate(firstLine(texts.get(ColumnType.ROLE)), 100));
        if (part.getRole() == null && texts.get(ColumnType.ROLE_TEAM) != null) {
            // 「役割/人数」の欄に「PM / 10名」と書かれている
            String rest = TEAM_SIZE.matcher(ResumeText.nfkc(firstLine(texts.get(ColumnType.ROLE_TEAM)))).replaceAll(" ")
                    .replaceAll("[\\s　/／・、,()（）]+", " ").strip();
            if (!rest.isEmpty() && rest.length() <= 20 && !PLAIN_NUMBER.matcher(rest).matches()) {
                part.setRole(rest);
            }
        }

        String all = content + " " + (projectName == null ? "" : projectName);
        if (NON_IT.matcher(all).find() && phases.isEmpty() && !IT_HINT.matcher(all).find()) {
            warnings.add(where + "は IT 以外の経歴の可能性があります（取り込みは続けています）");
        }
        return part;
    }

    /**
     * 期間を入れる。読めない日付は入れず、原文と場所を注記に残す。終了日が開始日より前なら終了日は入れない
     * （どちらが誤りか分からないため、人が確かめる）。
     */
    static void applyPeriod(CareerPart part, JapaneseDateParser.Period period, String raw, String loc,
                            String where, List<String> warnings) {
        String rawText = raw == null || raw.isBlank() ? null : ResumeText.tidy(raw).replace('\n', ' ');
        part.setPeriodFrom(period.from());
        part.setPeriodTo(period.to());
        if (period.from() == null) {
            warnings.add(where + "の期間を読み取れませんでした" + (rawText == null ? "" : "（原文「" + rawText + "」）"));
            part.note(FieldNote.unread("periodFrom", rawText, loc, "開始年月を読み取れませんでした"));
            if (period.to() != null) {
                part.setPeriodTo(null);
                part.note(FieldNote.unread("periodTo", rawText, loc, "開始年月が読めないため、終了年月も入れていません"));
            }
        } else if (period.to() != null && period.to().isBefore(period.from())) {
            warnings.add(where + "の終了日が開始日より前のため、終了日は空欄にしました（原文「" + rawText + "」）");
            part.setPeriodTo(null);
            part.note(FieldNote.unread("periodTo", rawText, loc, "終了年月が開始年月より前です"));
        } else if (period.to() == null && !period.ongoing() && period.dateCount() == 1) {
            warnings.add(where + "の終了日が書かれていないため、空欄にしました");
            part.note(FieldNote.unread("periodTo", rawText, loc, "終了年月が書かれていません"));
        }
    }

    /**
     * 業務内容の欄の書き出しから案件名を取り出す。案件名の欄が無い表では、案件名のあとに同じセルで説明が続く
     * （「IFSCLOUD【概要】…」「OA管理システム システム内容：…」「…管理システム開発。詳細設計書…」）ため、
     * 最初の行（改行か 2 つ以上の空白まで）を取り、説明の始まりの目印で切り、それでも長ければ文の切れ目で切る。
     */
    static String projectTitle(String cellText) {
        String t = ResumeText.nfkc(cellText == null ? "" : cellText).strip();
        for (String piece : t.split("\\n|[ \\t\\u3000]{2,}")) {
            String p = LEADING_MARK.matcher(piece).replaceAll("").strip();
            if (!p.isEmpty()) {
                t = p;
                break;
            }
        }
        Matcher bracket = LEADING_BRACKET.matcher(t);
        if (bracket.find()) {
            return bracket.group(1).strip();
        }
        Matcher end = TITLE_END.matcher(t);
        if (end.find() && end.start() > 0) {
            t = t.substring(0, end.start());
        }
        t = t.replaceAll("[\\s、,，:：]+$", "");
        if (t.length() > MAX_TITLE) {
            int comma = t.lastIndexOf('、', MAX_TITLE);
            if (comma >= 8) {
                t = t.substring(0, comma);
            }
        }
        return t.strip();
    }

    private static String firstLine(List<String> values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            String t = ResumeText.tidy(v);
            if (!t.isEmpty()) {
                return t.split("\n")[0];
            }
        }
        return null;
    }

    private static List<String> techTokens(List<String> values, SkillNameNormalizer skills) {
        if (values == null) {
            return List.of();
        }
        Map<String, Boolean> tokens = new LinkedHashMap<>();
        for (String v : values) {
            for (String part : ProjectBlockExtractor.splitTech(v, "[\\n,、/／・;；|]+", skills)) {
                String t = part.replaceAll("^[A-Za-z]{1,4}\\s*[:：]", "")
                        .replaceAll("^(?:言語|OS|DB|FW|ツール|環境|その他)\\s*[:：]", "")
                        .replaceAll("[\\s　]+", " ").strip();
                if (!t.isEmpty() && t.length() <= 60) {
                    tokens.putIfAbsent(t, Boolean.TRUE);
                }
            }
        }
        return new ArrayList<>(tokens.keySet());
    }

    private static Integer teamSize(List<String> values) {
        if (values == null) {
            return null;
        }
        for (String v : values) {
            String t = ResumeText.nfkc(v).strip();
            Matcher m = TEAM_SIZE.matcher(t);
            if (m.find()) {
                return Integer.parseInt(m.group(1));
            }
            if (PLAIN_NUMBER.matcher(t).matches()) {
                return Integer.parseInt(t);
            }
        }
        return null;
    }

    /** 経歴の期間を月単位で数える（重なりは一度だけ）。終わりが無いものは {@code today} まで。 */
    static int unionMonths(List<CareerPart> careers, LocalDate today) {
        Set<Integer> months = new HashSet<>();
        for (CareerPart c : careers) {
            addMonths(months, c, today);
        }
        return months.size();
    }

    static void addMonths(Set<Integer> months, CareerPart c, LocalDate today) {
        if (c.getPeriodFrom() == null) {
            return;
        }
        LocalDate to = c.getPeriodTo() != null ? c.getPeriodTo() : today;
        if (to.isBefore(c.getPeriodFrom())) {
            return;
        }
        int start = c.getPeriodFrom().getYear() * 12 + c.getPeriodFrom().getMonthValue() - 1;
        int end = to.getYear() * 12 + to.getMonthValue() - 1;
        for (int m = start; m <= end && m - start < 600; m++) {
            months.add(m);
        }
    }
}
