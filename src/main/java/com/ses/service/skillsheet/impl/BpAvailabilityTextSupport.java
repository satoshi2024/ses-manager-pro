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
    /** 【要員1】イニシャル：A.Z のように見出しが前に付くラベル行（#1447）。 */
    private static final Pattern PREFIXED_NAME_LABEL_LINE = Pattern.compile(
            "^[ \t　]*(?:【[^】]{1,20}】|■|●|◆|\\d{1,2}人目[ \t　]*[:：]?)[ \t　]*"
                    + "(?:イニシャル|氏名|名前)[ \t　]*[:：][ \t　]*\\S");
    /** 番号・丸数字付きでコロンの無いイニシャル見出し（例: {@code 1. A.Z Java}、#1447）。 */
    private static final Pattern NUMBERED_INITIAL_LINE = Pattern.compile(
            "^[ \t　]*(?:[①-⑳]|\\(\\d{1,2}\\)|\\d{1,2}[.)、．])[ \t　]*[A-Z]\\.[A-Z]\\.?[ \t　、，]");
    private static final Pattern INITIAL = Pattern.compile("[A-Z]\\.[A-Z]");
    private static final Pattern NAME_LABEL_ANYWHERE = Pattern.compile(
            "(?:イニシャル|氏名|名前)[ \t　]*[:：]");
    private static final Pattern PRICE = Pattern.compile("[0-9][0-9,]*[ \t　]*(?:円|万円|万)");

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
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            boolean heading = INITIAL_LINE.matcher(line).find()
                    || NUMBERED_NAME_LINE.matcher(line).find()
                    || NUMBERED_INITIAL_LINE.matcher(line).find()
                    || ((NAME_LABEL_LINE.matcher(line).find()
                            || PREFIXED_NAME_LABEL_LINE.matcher(line).find())
                        && !isSenderLabelLine(line));
            if (!heading) {
                continue;
            }
            // 同じ人の見出しが続く場合（イニシャル行の直後の氏名行など）は1つの区切りにする。
            // 間に単価・開始時期があれば前の人の本文なので、別の人の区切りとして扱う（#1447）。
            if (!starts.isEmpty() && i - starts.get(starts.size() - 1) <= 2
                    && !hasPriceOrDate(String.join("\n",
                            List.of(lines).subList(starts.get(starts.size() - 1), i)))) {
                continue;
            }
            starts.add(i);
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
            if (segment.isBlank() || !hasPersonBody(segment)) {
                return List.of();
            }
            segments.add(preamble.isEmpty() ? segment : preamble + "\n" + segment);
        }
        return segments;
    }

    private static boolean hasPriceOrDate(String segment) {
        return segment.contains("円") || segment.contains("万") || segment.contains("即日")
                || segment.contains("稼働") || segment.contains("開始");
    }

    private static boolean hasPersonBody(String segment) {
        return segment.contains("円") || segment.contains("万") || segment.contains("即日")
                || segment.contains("稼働") || segment.contains("開始")
                || INITIAL.matcher(segment).find();
    }

    /** 担当者・差出人の氏名ラベルは要員の区切りではない。 */
    private static boolean isSenderLabelLine(String line) {
        int label = Math.max(line.indexOf("イニシャル"),
                Math.max(line.indexOf("氏名"), line.indexOf("名前")));
        String prefix = label < 0 ? line : line.substring(0, label);
        return prefix.contains("担当") || prefix.contains("連絡先")
                || prefix.contains("送信者") || prefix.contains("差出人");
    }

    /**
     * 区切りを読み取れなくても複数名らしい本文か（#1447）。規則解析は複数名の警告を
     * 出さないため、ラベル・イニシャル・単価の繰り返しから推定する。1人分を誤って
     * 空欄にしないよう、異なるイニシャルが複数あることを必須にする。
     */
    public static boolean looksLikeMultiplePersons(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        java.util.Set<String> initials = new java.util.HashSet<>();
        Matcher initialMatcher = INITIAL.matcher(text);
        while (initialMatcher.find()) {
            initials.add(initialMatcher.group());
        }
        if (initials.size() < 2) {
            return false;
        }
        int labels = 0;
        Matcher labelMatcher = NAME_LABEL_ANYWHERE.matcher(text);
        while (labelMatcher.find()) {
            labels++;
        }
        if (labels >= 2) {
            return true;
        }
        int prices = 0;
        Matcher priceMatcher = PRICE.matcher(text);
        while (priceMatcher.find()) {
            prices++;
        }
        return initials.size() >= 3 && prices >= 2;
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
