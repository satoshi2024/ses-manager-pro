package com.ses.service.resume.parse;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 記号ではなく「使用期間」と「レベル（文章）」で書くスキル一覧を読む（Word の職務経歴書に多い）。
 *
 * <pre>
 * | 種類 |         | 使用期間  | レベル                         |
 * | OS   | Windows | 10年0カ月 | 環境設計・構築が可能           |
 * |      | Linux   | 3年2カ月  | 環境設計が可能                 |
 * | 言語 | Java    | 5年0カ月  | 最適なコード記述と、指示が可能 |
 * </pre>
 *
 * <p>期間の列の左にあるセルをスキル名、期間を経験年数とする。レベルの文章は語から上級・中級・初級を推定するので、
 * 推定したことを警告に残す。</p>
 */
final class SkillListExtractor {

    /** 読んだ結果。{@code rows} はほかの読み取り（基本情報・記号のスキル表）から外す。 */
    record Result(List<SkillMatrixExtractor.Mark> marks, Set<Integer> rows, List<String> inferred) {
    }

    private static final Pattern PERIOD_HEADER = Pattern.compile("^(?:使用期間|経験期間|経験年数|使用年数|実務期間|期間|年数)$");
    private static final Pattern LEVEL_HEADER = Pattern.compile("^(?:レベル|スキルレベル|習熟度|熟練度|評価|自己評価|level)$", Pattern.CASE_INSENSITIVE);
    /** レベル欄の無い「スキル｜経験年数」の表で、名前の列の見出し。 */
    private static final Pattern NAME_HEADER = Pattern.compile("^(?:スキル|スキル名|技術|技術名|言語|項目|名称|ツール|保有スキル)$");
    private static final Pattern LEVEL_WORD = Pattern.compile("^(上級|中級|初級)$");
    private static final Pattern BEGINNER = Pattern.compile("基本的|基礎|簡単な|初歩|入門");
    /** 「指示を受けて」は初級側なので、受け身でない「指示」だけを上級の語にする。 */
    private static final Pattern ADVANCED = Pattern.compile("最適|設計|指示(?!.{0,4}(?:受け|もと|下))|指導|レビュー|リード|選定|教育|改善提案");
    private static final Pattern INTERMEDIATE = Pattern.compile("可能|できる|出来る|構築|改修|開発|実装|作成");
    private static final Pattern NOTE = Pattern.compile("^[■□◆◇]");

    private SkillListExtractor() {
    }

    static Result extract(SheetGrid sheet, Set<Integer> skipRows) {
        List<SkillMatrixExtractor.Mark> marks = new ArrayList<>();
        Set<Integer> rows = new java.util.HashSet<>();
        List<String> inferred = new ArrayList<>();
        for (int r = 0; r < sheet.rowCount(); r++) {
            if (skipRows.contains(r)) {
                continue;
            }
            int periodCol = -1;
            int levelCol = -1;
            for (int c = 0; c < sheet.colCount(); c++) {
                if (!sheet.isOwner(r, c) || sheet.isBlank(r, c)) {
                    continue;
                }
                String t = ResumeText.compact(sheet.text(r, c));
                if (periodCol < 0 && PERIOD_HEADER.matcher(t).matches()) {
                    periodCol = c;
                } else if (periodCol >= 0 && levelCol < 0 && LEVEL_HEADER.matcher(t).matches()) {
                    levelCol = c;
                }
            }
            if (periodCol > 0 && levelCol < 0 && nameHeaderLeftOf(sheet, r, periodCol)) {
                // レベルの無い「スキル｜経験年数」の表。レベルは書かれていないので入れず、年数だけ読む
                int row = r + 1;
                List<SkillMatrixExtractor.Mark> tableMarks = new ArrayList<>();
                Set<Integer> tableRows = new java.util.HashSet<>();
                tableRows.add(r);
                for (; row < sheet.rowCount(); row++) {
                    String yearsText = sheet.text(row, periodCol);
                    if (skipRows.contains(row) || sheet.isRowBlank(row) || isNote(sheet, row) || !ResumeText.isYearsText(yearsText)) {
                        break;
                    }
                    tableRows.add(row);
                    String name = nameOf(sheet, row, periodCol);
                    if (name != null) {
                        tableMarks.add(new SkillMatrixExtractor.Mark(name, null, ResumeText.parseMonths(yearsText),
                                sheet.location(row, periodCol), null));
                    }
                }
                if (!tableMarks.isEmpty()) {
                    marks.addAll(tableMarks);
                    rows.addAll(tableRows);
                    r = row - 1;
                }
                continue;
            }
            if (periodCol <= 0 || levelCol < 0) {
                continue;
            }
            List<SkillMatrixExtractor.Mark> tableMarks = new ArrayList<>();
            Set<Integer> tableRows = new java.util.HashSet<>();
            List<String> tableInferred = new ArrayList<>();
            boolean described = false;
            tableRows.add(r);
            int row = r + 1;
            for (; row < sheet.rowCount(); row++) {
                if (skipRows.contains(row) || sheet.isRowBlank(row) || isNote(sheet, row)) {
                    break;
                }
                String yearsText = sheet.text(row, periodCol);
                if (!ResumeText.isYearsText(yearsText) && !yearsText.isBlank()) {
                    break;
                }
                tableRows.add(row);
                String name = nameOf(sheet, row, periodCol);
                if (name == null) {
                    continue;
                }
                int months = yearsText.isBlank() ? -1 : ResumeText.parseMonths(yearsText);
                String levelText = sheet.isOwner(row, levelCol) ? sheet.text(row, levelCol).strip() : "";
                String level = level(levelText);
                described |= ResumeText.compact(levelText).length() > 2;
                String note = null;
                if (level != null && !LEVEL_WORD.matcher(ResumeText.compact(levelText)).matches()) {
                    tableInferred.add(name + "（" + level + "）");
                    note = "レベル欄の文章「" + ResumeText.tidy(levelText).replace('\n', ' ') + "」から推定しました";
                }
                if (SkillMatrixExtractor.NONE.equals(level)) {
                    continue;
                }
                tableMarks.add(new SkillMatrixExtractor.Mark(name, level, months, sheet.location(row, levelCol), note));
            }
            // レベルが記号だけの表は記号のスキル表として読む（凡例で意味が変わるため）
            if (!described) {
                continue;
            }
            marks.addAll(tableMarks);
            rows.addAll(tableRows);
            inferred.addAll(tableInferred);
            r = row - 1;
        }
        return new Result(marks, rows, inferred);
    }

    private static boolean nameHeaderLeftOf(SheetGrid sheet, int r, int periodCol) {
        for (int c = periodCol - 1; c >= 0; c--) {
            if (!sheet.isBlank(r, c)) {
                return NAME_HEADER.matcher(ResumeText.compact(sheet.text(r, c))).matches();
            }
        }
        return false;
    }

    /** 期間の列のすぐ左のセル。空なら更に左（分類の列しか無い表）。縦に結合した分類の欄は使わない。 */
    private static String nameOf(SheetGrid sheet, int r, int periodCol) {
        for (int c = periodCol - 1; c >= 0; c--) {
            if (sheet.isBlank(r, c)) {
                continue;
            }
            if (sheet.ownerRow(r, c) != r && sheet.lastCol(r, c) < periodCol - 1) {
                // 上から続く分類の欄
                return null;
            }
            String name = ResumeText.nfkc(sheet.text(r, c)).replaceAll("\\s+", " ").replaceAll("^[■□◆◇●・*※]+", "").strip();
            if (name.isEmpty() || name.length() > 40 || name.contains("。")) {
                return null;
            }
            return name;
        }
        return null;
    }

    /** レベル欄の文章から上級・中級・初級を推定する。分からなければ null。 */
    static String level(String text) {
        String t = ResumeText.compact(text);
        if (t.isEmpty()) {
            return null;
        }
        if (LEVEL_WORD.matcher(t).matches()) {
            return t;
        }
        String mark = SkillMatrixExtractor.normalizeMark(t).toLowerCase(Locale.ROOT);
        switch (mark) {
            case "◎", "a" -> {
                return SkillMatrixExtractor.ADVANCED;
            }
            case "○", "b" -> {
                return SkillMatrixExtractor.INTERMEDIATE;
            }
            case "△", "c" -> {
                return SkillMatrixExtractor.BEGINNER;
            }
            default -> {
            }
        }
        if (BEGINNER.matcher(t).find()) {
            return SkillMatrixExtractor.BEGINNER;
        }
        String described = SkillMatrixExtractor.classifyDescription(t);
        if (described != null && !SkillMatrixExtractor.INTERMEDIATE.equals(described)) {
            return described;
        }
        if (ADVANCED.matcher(t).find()) {
            return SkillMatrixExtractor.ADVANCED;
        }
        if (described != null || INTERMEDIATE.matcher(t).find()) {
            return SkillMatrixExtractor.INTERMEDIATE;
        }
        return null;
    }

    private static boolean isNote(SheetGrid sheet, int r) {
        for (String t : sheet.rowTexts(r)) {
            return NOTE.matcher(t.strip()).find();
        }
        return false;
    }
}
