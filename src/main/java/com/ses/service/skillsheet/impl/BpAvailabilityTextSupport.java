package com.ses.service.skillsheet.impl;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 空き状況メールの複数名分割と、AI が返した警告文の利用者向け整形（#1186）。
 *
 * <p>BP 会社からのメールは 1 通に数人書くのが普通だが、取込ジョブは 1 件＝1 人分しか
 * 持てない。そのまま解析すると複数人のスキル・単価が 1 人に混ざるため、人の区切りが
 * 読み取れる場合は人数分に分けてから解析する。区切りが読み取れない場合は分割せず、
 * 呼び出し側が日本語の案内を出して手入力に回す。</p>
 */
public final class BpAvailabilityTextSupport {

    /** 行頭のイニシャル（例: {@code M.T：}、{@code ①M.T}、{@code 1. M.T}）。 */
    private static final Pattern INITIAL_LINE = Pattern.compile(
            "^[ \\t　]*(?:[①-⑳]|\\(\\d{1,2}\\)|\\d{1,2}[.)、．])?[ \\t　]*"
                    + "(?:イニシャル|氏名|名前)?[ \\t　]*[:：]?[ \\t　]*[A-Z]\\.[A-Z]\\.?[ \\t　]*[:：]");
    /** 丸数字・番号で始まる人の見出し（例: {@code ①田中：}）。 */
    private static final Pattern NUMBERED_NAME_LINE = Pattern.compile(
            "^[ \\t　]*(?:[①-⑳]|\\(\\d{1,2}\\)|\\d{1,2}[.)、．])[ \\t　]*[^\\s:：、，]{1,20}[ \\t　]*[:：]");
    /** 氏名・イニシャルのラベル行（ブロック形式で人が繰り返される場合の区切り）。 */
    private static final Pattern NAME_LABEL_LINE = Pattern.compile(
            "^[ \\t　]*(?:【|■|●|◆)?[ \\t　]*(?:イニシャル|氏名|名前)[ \\t　]*[:：][ \\t　]*\\S");
    private static final Pattern INITIAL = Pattern.compile("[A-Z]\\.[A-Z]");

    private BpAvailabilityTextSupport() {
    }

    /**
     * 人ごとの区切りが読み取れれば人数分のテキストに分ける。読み取れなければ空リスト。
     * 先頭の挨拶・会社名などの前置きは、各人のテキストの前に付けて残す
     * （BP 会社名が前置きにしか無いメールでも各候補で参照できるようにするため）。
     */
    public static List<String> splitPersons(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String[] lines = text.split("\\R", -1);
        List<Integer> starts = new ArrayList<>();
        boolean sawNameLabel = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            boolean initial = INITIAL_LINE.matcher(line).find();
            boolean numbered = NUMBERED_NAME_LINE.matcher(line).find();
            boolean nameLabel = NAME_LABEL_LINE.matcher(line).find();
            if (initial || numbered) {
                starts.add(i);
                sawNameLabel = sawNameLabel || nameLabel;
            } else if (nameLabel) {
                // 1 人目の氏名ラベルは区切りではない。2 つ目以降が次の人の始まり。
                if (sawNameLabel || !starts.isEmpty()) {
                    starts.add(i);
                }
                sawNameLabel = true;
            }
        }
        if (starts.size() < 2) {
            return List.of();
        }
        String preamble = String.join("\n", List.of(lines).subList(0, starts.get(0))).strip();
        List<String> segments = new ArrayList<>();
        for (int s = 0; s < starts.size(); s++) {
            int from = starts.get(s);
            int to = s + 1 < starts.size() ? starts.get(s + 1) : lines.length;
            String segment = String.join("\n", List.of(lines).subList(from, to)).strip();
            // 番号付きのスキル一覧などを人と誤認しないよう、各区切りに
            // 単価・開始時期・イニシャルのいずれかがある場合だけ人の区切りとみなす。
            if (segment.isBlank()
                    || !(segment.contains("円") || segment.contains("万") || segment.contains("即日")
                            || segment.contains("稼働") || segment.contains("開始")
                            || INITIAL.matcher(segment).find())) {
                return List.of();
            }
            segments.add(preamble.isEmpty() ? segment : preamble + "\n" + segment);
        }
        return segments;
    }

    /** 警告文が「複数名が混ざっている」ことを示しているか。 */
    public static boolean indicatesMultiplePersons(List<String> warnings) {
        if (warnings == null) {
            return false;
        }
        for (String warning : warnings) {
            if (warning == null) {
                continue;
            }
            if ((warning.contains("複数") && (warning.contains("名") || warning.contains("人")
                    || warning.contains("要員")))
                    || warning.contains("統合できません") || warning.contains("統合できない")) {
                return true;
            }
        }
        return false;
    }

    /**
     * AI の警告文から内部用語（JSON の項目名など）を利用者向けの日本語に置き換える。
     * 原文に無いイニシャルに言及する警告（AI の作り話）は落とす。
     */
    public static List<String> sanitizeWarnings(List<String> warnings, String sourceText) {
        List<String> sanitized = new ArrayList<>();
        if (warnings == null) {
            return sanitized;
        }
        for (String warning : warnings) {
            if (warning == null || warning.isBlank()) {
                continue;
            }
            Matcher initials = INITIAL.matcher(warning);
            boolean inventedInitial = false;
            while (initials.find()) {
                if (sourceText == null || !sourceText.contains(initials.group())) {
                    inventedInitial = true;
                    break;
                }
            }
            if (inventedInitial) {
                continue;
            }
            String text = warning
                    .replaceAll("(?i)schema", "形式")
                    .replace("スキーマ", "形式")
                    .replaceAll("(?i)availability", "要員情報")
                    .replace("unitPrice", "単価")
                    .replace("initialName", "イニシャル")
                    .replace("bpCompany", "BP会社")
                    .replace("availableFrom", "開始日")
                    .replace("experienceYears", "経験年数")
                    .replaceAll("(?i)\\bskills?\\b", "スキル")
                    .replaceAll("(?i)\\bjson\\b", "解析結果")
                    .strip();
            if (!text.isEmpty() && !sanitized.contains(text)) {
                sanitized.add(text);
            }
        }
        return sanitized;
    }
}
