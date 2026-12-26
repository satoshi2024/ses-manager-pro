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
    /** 署名の区切り線（{@code ----}・{@code ━━━━}・{@code -- } など）。 */
    private static final Pattern SIGNATURE_DIVIDER = Pattern.compile(
            "^[ \\t　]*(?:--[ \\t　]*|[-=━─_＊*~〜]{3,}[ \\t　]*)$");
    /** 本文の締めの挨拶。これより後は署名とみなす（要員の見出しの後に現れた場合だけ）。 */
    private static final Pattern CLOSING_LINE = Pattern.compile(
            "よろしくお願い|宜しくお願い|何卒よろしく|敬具");
    /** 番号付き経歴の行に現れる語（人の見出しではなく経歴の項目）。 */
    private static final Pattern CAREER_LINE = Pattern.compile(
            "案件|参画|稼働中|プロジェクト|業務内容|担当業務|開発業務|保守業務");
    /** 【要員2】や番号など、人の列挙であることが明示された見出し。 */
    private static final Pattern ENUMERATED_HEADING = Pattern.compile(
            "^[ \\t　]*(?:【[^】]{1,20}】|[①-⑳]|\\(\\d{1,2}\\)|\\d{1,2}[.)、．]|\\d{1,2}人目)");
    /** 見出しの列挙番号（【要員2】・【2】・丸数字・番号・N人目）。 */
    private static final Pattern ENUMERATION_NUMBER = Pattern.compile(
            "^[ \\t　]*(?:【[ \\t　]*(?:要員[ \\t　]*)?([0-9０-９]{1,2})[ \\t　]*】"
                    + "|([①-⑳])|\\(([0-9]{1,2})\\)|([0-9]{1,2})(?:[.)、．]|人目))");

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
        // starts と同じ順序で、各区切りの列挙番号・イニシャル・氏名を保持する。
        List<Integer> startEnumerations = new ArrayList<>();
        List<String> startInitials = new ArrayList<>();
        List<String> startNames = new ArrayList<>();
        java.util.Set<String> seenInitials = new java.util.HashSet<>();
        java.util.Set<String> seenNames = new java.util.HashSet<>();
        boolean afterSignature = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            // 署名の区切り線・締めの挨拶より後は署名とみなし、氏名ラベル等を
            // 要員の見出しにしない。ただし前置きの装飾線や冒頭の挨拶で
            // 要員一覧そのものを潰さないよう、見出しを1件見つけた後だけ効かせる。
            if (!starts.isEmpty()
                    && (SIGNATURE_DIVIDER.matcher(line).matches()
                        || CLOSING_LINE.matcher(line).find())) {
                afterSignature = true;
                continue;
            }
            boolean numbered = NUMBERED_NAME_LINE.matcher(line).find()
                    || NUMBERED_INITIAL_LINE.matcher(line).find();
            if (!isHeadingLine(line)) {
                continue;
            }
            // 番号付きの経歴（「1. K.T Java案件 稼働中」等）は人の見出しではない。
            // 次の見出しまでに単価・即日があれば要員の見出しとして残す。
            if (numbered && CAREER_LINE.matcher(line).find()
                    && !hasPriceOrImmediateInSegment(lines, i)) {
                continue;
            }
            String initial = headingInitial(line);
            String name = headingName(line);
            Integer enumeration = enumerationNumber(line);
            // 番号・丸数字・【要員N】で列挙され、まだ使われていない番号で、
            // 前の人の区切りにもこの見出しの区切りにも単価・即日がある場合は、
            // イニシャル・氏名が同じでも別の人として分ける（同イニシャルの
            // 別人は1通に数人を書くメールでは珍しくない）。番号の無い再掲や
            // 同じ番号の再掲は、従来どおり同じ人として扱う。
            boolean distinctEnumerated = isDistinctEnumeratedHeading(lines, i, enumeration,
                    initial, name, starts, startEnumerations, startInitials, startNames);
            // 同じイニシャル・同じ氏名の見出しが再び現れたら同じ人として扱い、
            // 1人分のメールを2人に分けない。
            if (!distinctEnumerated
                    && ((initial != null && seenInitials.contains(initial))
                        || (name != null && seenNames.contains(name)))) {
                continue;
            }
            // 署名区間では、列挙やイニシャルが明示され、単価・即日が続く
            // 見出しだけを次の要員として認める（区切り線で人を分ける形式の救済）。
            // 署名の「氏名：山田太郎＋稼働時間」はここで落ちる。
            if (afterSignature
                    && !((ENUMERATED_HEADING.matcher(line).find() || initial != null)
                        && hasPriceOrImmediate(lines, i))) {
                continue;
            }
            // 同じ人の見出しが続く場合（イニシャル行の直後の氏名行など）は1つの区切りにする。
            // 間に単価・開始時期があれば前の人の本文なので、別の人の区切りとして扱う（#1447）。
            if (!distinctEnumerated && !starts.isEmpty()
                    && i - starts.get(starts.size() - 1) <= 2
                    && !hasPriceOrDate(String.join("\n",
                            List.of(lines).subList(starts.get(starts.size() - 1), i)))) {
                // 同じ人の別表記として記録し、後段の再掲でも分けない。
                if (initial != null) {
                    seenInitials.add(initial);
                }
                if (name != null) {
                    seenNames.add(name);
                }
                int last = starts.size() - 1;
                if (enumeration != null && startEnumerations.get(last) == null) {
                    startEnumerations.set(last, enumeration);
                }
                if (initial != null && startInitials.get(last) == null) {
                    startInitials.set(last, initial);
                }
                if (name != null && startNames.get(last) == null) {
                    startNames.set(last, name);
                }
                continue;
            }
            starts.add(i);
            startEnumerations.add(enumeration);
            startInitials.add(initial);
            startNames.add(name);
            if (initial != null) {
                seenInitials.add(initial);
            }
            if (name != null) {
                seenNames.add(name);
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
            if (segment.isBlank() || !hasPersonBody(segment)) {
                return List.of();
            }
            segments.add(preamble.isEmpty() ? segment : preamble + "\n" + segment);
        }
        return segments;
    }

    /** 人の見出しらしい行か（担当者・差出人の氏名ラベルは除く）。 */
    private static boolean isHeadingLine(String line) {
        return INITIAL_LINE.matcher(line).find()
                || NUMBERED_NAME_LINE.matcher(line).find()
                || NUMBERED_INITIAL_LINE.matcher(line).find()
                || ((NAME_LABEL_LINE.matcher(line).find()
                        || PREFIXED_NAME_LABEL_LINE.matcher(line).find())
                    && !isSenderLabelLine(line));
    }

    /** 見出し行から次の見出し行の手前までに単価または即日があるか。 */
    private static boolean hasPriceOrImmediateInSegment(String[] lines, int from) {
        for (int i = from; i < lines.length; i++) {
            if (i > from && isHeadingLine(lines[i])) {
                return false;
            }
            if (PRICE.matcher(lines[i]).find() || lines[i].contains("即日")
                    || lines[i].contains("単価")) {
                return true;
            }
        }
        return false;
    }

    /** 見出し行に書かれたイニシャル（無ければ null）。 */
    private static String headingInitial(String line) {
        Matcher matcher = INITIAL.matcher(line);
        return matcher.find() ? matcher.group() : null;
    }

    /** 氏名・名前ラベルの値（空白を除いて正規化。ラベル行でなければ null）。 */
    private static String headingName(String line) {
        Matcher matcher = NAME_LABEL_ANYWHERE.matcher(line);
        if (!matcher.find()) {
            return null;
        }
        String value = line.substring(matcher.end()).strip();
        int end = value.length();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '、' || c == '，' || c == ',' || c == '（' || c == '(' || c == '／' || c == '/') {
                end = i;
                break;
            }
        }
        String name = value.substring(0, end).replaceAll("[ \\t　]", "");
        // イニシャルだけの値は氏名として扱わない（イニシャル側で照合する）。
        return name.isEmpty() || INITIAL.matcher(name).matches() ? null : name;
    }

    /** 見出しの列挙番号（【要員2】・②・2.・2人目など。無ければ null）。 */
    private static Integer enumerationNumber(String line) {
        Matcher matcher = ENUMERATION_NUMBER.matcher(line);
        if (!matcher.find()) {
            return null;
        }
        if (matcher.group(2) != null) {
            return matcher.group(2).charAt(0) - '①' + 1;
        }
        String digits = matcher.group(1) != null ? matcher.group(1)
                : matcher.group(3) != null ? matcher.group(3) : matcher.group(4);
        StringBuilder normalized = new StringBuilder();
        for (int i = 0; i < digits.length(); i++) {
            char c = digits.charAt(i);
            normalized.append(c >= '０' && c <= '９' ? (char) ('0' + c - '０') : c);
        }
        return Integer.valueOf(normalized.toString());
    }

    /**
     * 列挙番号の付いた見出しが、前の人とは別の人を指すか。まだ使われていない
     * 番号で、前の区切りにもこの区切りにも単価・即日がある場合だけ別の人と
     * みなす（番号の無い再掲・同じ番号の再掲は同じ人として残す）。
     */
    private static boolean isDistinctEnumeratedHeading(String[] lines, int index,
            Integer enumeration, String initial, String name, List<Integer> starts,
            List<Integer> startEnumerations, List<String> startInitials,
            List<String> startNames) {
        if (enumeration == null || starts.isEmpty()) {
            return false;
        }
        boolean priorDifferent = false;
        for (Integer prior : startEnumerations) {
            if (prior == null) {
                continue;
            }
            if (prior.equals(enumeration)) {
                return false;
            }
            priorDifferent = true;
        }
        if (!priorDifferent
                || !currentSegmentHasPriceOrImmediate(lines, index, enumeration, initial, name)) {
            return false;
        }
        int last = starts.size() - 1;
        if (segmentHasPriceOrImmediate(lines, starts.get(last), index)) {
            return true;
        }
        // 直前の区切りに単価・即日が無くても、同じイニシャル・氏名の前の
        // 区切りにあれば、列挙された2人分として扱う。
        for (int k = 0; k < starts.size(); k++) {
            boolean sameIdentity = (initial != null && initial.equals(startInitials.get(k)))
                    || (name != null && name.equals(startNames.get(k)));
            int to = k + 1 < starts.size() ? starts.get(k + 1) : index;
            if (sameIdentity && segmentHasPriceOrImmediate(lines, starts.get(k), to)) {
                return true;
            }
        }
        return false;
    }

    /** 見出し行から次の人の見出し・区切り線の手前までに単価・即日があるか。 */
    private static boolean currentSegmentHasPriceOrImmediate(String[] lines, int from,
            Integer enumeration, String initial, String name) {
        for (int i = from; i < lines.length; i++) {
            if (i > from) {
                if (SIGNATURE_DIVIDER.matcher(lines[i]).matches()
                        || CLOSING_LINE.matcher(lines[i]).find()) {
                    return false;
                }
                if (isHeadingLine(lines[i])) {
                    Integer other = enumerationNumber(lines[i]);
                    if (other != null && !other.equals(enumeration)) {
                        return false;
                    }
                    String otherInitial = headingInitial(lines[i]);
                    String otherName = headingName(lines[i]);
                    if ((initial != null && otherInitial != null
                                && !initial.equals(otherInitial))
                            || (name != null && otherName != null
                                && !name.equals(otherName))) {
                        return false;
                    }
                }
            }
            if (lineHasPriceOrImmediate(lines[i])) {
                return true;
            }
        }
        return false;
    }

    private static boolean segmentHasPriceOrImmediate(String[] lines, int from, int to) {
        for (int i = from; i < to; i++) {
            if (lineHasPriceOrImmediate(lines[i])) {
                return true;
            }
        }
        return false;
    }

    /** 単価・即日の裏付けになる行か（署名の資本金・売上などの金額は除く）。 */
    private static boolean lineHasPriceOrImmediate(String line) {
        return line.contains("即日") || lineHasPrice(line);
    }

    /** 単価の裏付けになる行か（署名の資本金・売上などの金額は除く）。 */
    private static boolean lineHasPrice(String line) {
        if (line.contains("単価")) {
            return true;
        }
        if (line.contains("資本金") || line.contains("売上") || line.contains("年商")) {
            return false;
        }
        return PRICE.matcher(line).find();
    }

    /** 見出し行以降に単価または即日があるか（署名区間の要員見出しの裏付け）。 */
    private static boolean hasPriceOrImmediate(String[] lines, int from) {
        for (int i = from; i < lines.length; i++) {
            if (PRICE.matcher(lines[i]).find() || lines[i].contains("即日")) {
                return true;
            }
        }
        return false;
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
     * 空欄にしないよう、裏付けの弱い繰り返し（番号の無い同じイニシャルの再掲など）
     * だけでは複数名にしない。異なるイニシャルが無くても、番号の違う列挙見出しに
     * それぞれ単価・即日がある場合と、区切り線の後に別の氏名と単価が続く
     * 場合は複数名とみなす（後者は署名と区別できないため分割はせず、警告で止める）。
     */
    public static boolean looksLikeMultiplePersons(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        if (hasDistinctEnumeratedHeadingsWithPrice(text)
                || hasDividerSeparatedNameWithPrice(text)) {
            return true;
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

    /** 番号の違う列挙見出しが2件以上あり、それぞれに単価・即日が続くか。 */
    private static boolean hasDistinctEnumeratedHeadingsWithPrice(String text) {
        String[] lines = text.split("\\R", -1);
        java.util.Set<Integer> enumerations = new java.util.HashSet<>();
        for (int i = 0; i < lines.length; i++) {
            Integer enumeration = enumerationNumber(lines[i]);
            // 番号付き経歴の項目は人の列挙ではない（分割側の経歴判定と揃える）。
            if (enumeration == null || !isHeadingLine(lines[i])
                    || CAREER_LINE.matcher(lines[i]).find()
                    || (headingInitial(lines[i]) == null && headingName(lines[i]) == null)) {
                continue;
            }
            if (currentSegmentHasPriceOrImmediate(lines, i, enumeration,
                    headingInitial(lines[i]), headingName(lines[i]))) {
                enumerations.add(enumeration);
            }
        }
        return enumerations.size() >= 2;
    }

    /**
     * 区切り線の後に、線より前とは別の氏名と単価が続くか。署名の氏名と
     * 区別できないため分割の根拠にはしないが、1人目だけ黙って残さないよう
     * 複数名の警告の根拠にする。線より前にも単価・即日がある場合だけ数える
     * （署名の「氏名：山田太郎＋稼働時間」や資本金の金額では警告しない）。
     */
    private static boolean hasDividerSeparatedNameWithPrice(String text) {
        String[] lines = text.split("\\R", -1);
        java.util.Set<String> namesSeen = new java.util.HashSet<>();
        java.util.Set<String> namesBeforeDivider = java.util.Set.of();
        boolean priceSeen = false;
        boolean priceBeforeDivider = false;
        boolean afterDivider = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (SIGNATURE_DIVIDER.matcher(line).matches()) {
                namesBeforeDivider = new java.util.HashSet<>(namesSeen);
                priceBeforeDivider = priceSeen;
                afterDivider = true;
                continue;
            }
            String name = isHeadingLine(line) && !isSenderLabelLine(line)
                    ? headingName(line) : null;
            if (afterDivider && priceBeforeDivider && name != null
                    && !namesBeforeDivider.contains(name)) {
                for (int j = i; j < lines.length; j++) {
                    if (j > i && (SIGNATURE_DIVIDER.matcher(lines[j]).matches()
                            || CLOSING_LINE.matcher(lines[j]).find())) {
                        break;
                    }
                    // 線より後は署名区間なので、即日だけでは数えず単価を必須にする。
                    if (lineHasPrice(lines[j])) {
                        return true;
                    }
                }
            }
            if (name != null) {
                namesSeen.add(name);
            }
            if (lineHasPriceOrImmediate(line)) {
                priceSeen = true;
            }
        }
        return false;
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
