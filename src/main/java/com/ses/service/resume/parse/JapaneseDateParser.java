package com.ses.service.resume.parse;

import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.chrono.JapaneseChronology;
import java.time.chrono.JapaneseEra;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * スキルシートの日付・期間の読み取り。和暦（{@code 令和7年8月}・{@code H30.4}）は標準の {@link JapaneseChronology} で西暦にする。
 *
 * <p>期間は {@code 2025/3～現在}・{@code 2024.7～現在}・{@code 2020.9-2021.1}・{@code 2024/\n6～\n2025/3}（セル内改行）・
 * {@code 2023/4 - 2024/3}（列をまたいで連結したもの）を読む。日の無い月は、開始を月初・終了を月末にする。</p>
 */
public final class JapaneseDateParser {

    private static final Pattern ERA = Pattern.compile(
            "(令和|平成|昭和|大正|(?<![A-Za-z])[RHST])\\s*(\\d{1,2}|元)\\s*(?:年|[./\\-])\\s*(\\d{1,2})(?!\\d)"
                    + "(?:\\s*(?:月|[./\\-])\\s*(\\d{1,2})(?!\\d))?");
    private static final Pattern WESTERN = Pattern.compile(
            "(?<![\\d.])((?:19|20)\\d{2})\\s*(?:年|[./\\-])\\s*(\\d{1,2})(?!\\d)"
                    + "(?:\\s*(?:月|[./\\-])\\s*(\\d{1,2})(?!\\d))?");
    /** Excel の日付シリアル値（1954〜2064 年）。他の日付と重ならず、電話番号のようにハイフンで続かないものだけ使う。 */
    private static final Pattern SERIAL = Pattern.compile("(?<![\\d.])([2-5]\\d{4})(?:\\.0+)?(?![\\d.])");
    private static final Pattern ONGOING = Pattern.compile("現在|至今|継続|稼働中|稼動中|参画中|進行中|now|present",
            Pattern.CASE_INSENSITIVE);

    private JapaneseDateParser() {
    }

    /** 見つかった日付 1 つ。{@code hasDay} は元の表記に日があったか。 */
    public record DateToken(LocalDate date, boolean hasDay, int start, int end) {
    }

    /** 期間。{@code ongoing} は「現在」等で終わりが無いこと。{@code dateCount} は読めた日付の数。 */
    public record Period(LocalDate from, LocalDate to, boolean ongoing, int dateCount) {
        public boolean isEmpty() {
            return from == null && to == null;
        }
    }

    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        return Normalizer.normalize(text, Normalizer.Form.NFKC)
                .replace('〜', '~').replace('～', '~').replace('－', '-').replace('−', '-')
                .replace('–', '-').replace('—', '-').replace('‐', '-');
    }

    public static List<DateToken> findDates(String raw) {
        String text = normalize(raw);
        List<DateToken> tokens = new ArrayList<>();
        Matcher era = ERA.matcher(text);
        while (era.find()) {
            toEraDate(era).ifPresent(d -> tokens.add(new DateToken(d, era.group(4) != null, era.start(), era.end())));
        }
        Matcher western = WESTERN.matcher(text);
        while (western.find()) {
            if (overlaps(tokens, western.start(), western.end())) {
                continue;
            }
            int year = Integer.parseInt(western.group(1));
            int month = Integer.parseInt(western.group(2));
            Integer day = western.group(3) == null ? null : Integer.parseInt(western.group(3));
            of(year, month, day).ifPresent(d -> tokens.add(new DateToken(d, day != null, western.start(), western.end())));
        }
        {
            // 「2025/02」と書かれたセルと、書式の無い日付セル（45261）が同じ期間に混ざることがある
            Matcher serial = SERIAL.matcher(text);
            while (serial.find()) {
                if (overlaps(tokens, serial.start(), serial.end()) || (serial.start() > 0 && text.charAt(serial.start() - 1) == '-')
                        || (serial.end() < text.length() && text.charAt(serial.end()) == '-')) {
                    continue;
                }
                long value = Long.parseLong(serial.group(1));
                LocalDate date = LocalDate.of(1899, 12, 30).plusDays(value);
                tokens.add(new DateToken(date, true, serial.start(), serial.end()));
            }
        }
        tokens.sort(Comparator.comparingInt(DateToken::start));
        return tokens;
    }

    /** 最初に見つかった日付。日の無い表記は月初。 */
    public static Optional<LocalDate> parseDate(String text) {
        List<DateToken> tokens = findDates(text);
        return tokens.isEmpty() ? Optional.empty() : Optional.of(tokens.get(0).date());
    }

    public static Period parsePeriod(String raw) {
        List<DateToken> tokens = findDates(raw);
        if (tokens.isEmpty()) {
            return new Period(null, null, false, 0);
        }
        String text = normalize(raw);
        DateToken first = tokens.get(0);
        LocalDate from = first.date();
        if (tokens.size() >= 2) {
            DateToken second = tokens.get(1);
            LocalDate to = second.hasDay() ? second.date() : second.date().withDayOfMonth(second.date().lengthOfMonth());
            return new Period(from, to, false, tokens.size());
        }
        boolean ongoing = ONGOING.matcher(text.substring(first.end())).find();
        return new Period(from, null, ongoing, 1);
    }

    /** 期間の文字列が範囲の区切り（{@code ～}・{@code -}）で終わるか・始まるか。行をまたぐ期間の連結に使う。 */
    public static boolean endsWithRangeSeparator(String raw) {
        String t = normalize(raw).strip();
        return t.endsWith("~") || t.endsWith("-") || t.endsWith("から");
    }

    public static boolean startsWithRangeSeparator(String raw) {
        String t = normalize(raw).strip();
        return t.startsWith("~") || t.startsWith("-") || t.startsWith("まで");
    }

    public static boolean mentionsOngoing(String raw) {
        return ONGOING.matcher(normalize(raw)).find();
    }

    private static boolean overlaps(List<DateToken> tokens, int start, int end) {
        for (DateToken t : tokens) {
            if (start < t.end() && end > t.start()) {
                return true;
            }
        }
        return false;
    }

    private static Optional<LocalDate> toEraDate(Matcher m) {
        JapaneseEra era = switch (m.group(1).toUpperCase(Locale.ROOT)) {
            case "令和", "R" -> JapaneseEra.REIWA;
            case "平成", "H" -> JapaneseEra.HEISEI;
            case "昭和", "S" -> JapaneseEra.SHOWA;
            case "大正", "T" -> JapaneseEra.TAISHO;
            default -> null;
        };
        if (era == null) {
            return Optional.empty();
        }
        int yearOfEra = "元".equals(m.group(2)) ? 1 : Integer.parseInt(m.group(2));
        int month = Integer.parseInt(m.group(3));
        int day = m.group(4) == null ? 1 : Integer.parseInt(m.group(4));
        if (month < 1 || month > 12) {
            return Optional.empty();
        }
        try {
            return Optional.of(LocalDate.from(JapaneseChronology.INSTANCE.date(era, yearOfEra, month, day)));
        } catch (DateTimeException e) {
            return Optional.empty();
        }
    }

    private static Optional<LocalDate> of(int year, int month, Integer day) {
        if (month < 1 || month > 12) {
            return Optional.empty();
        }
        try {
            return Optional.of(LocalDate.of(year, month, day == null ? 1 : day));
        } catch (DateTimeException e) {
            return Optional.empty();
        }
    }
}
