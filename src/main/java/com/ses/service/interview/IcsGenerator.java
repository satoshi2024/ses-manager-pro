package com.ses.service.interview;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * RFC 5545/5546 の .ics 生成（#1255/#1256）。
 * 日時は Asia/Tokyo の壁時計を UTC（末尾 Z）へ変換し、CRLF・75オクテット折返し・
 * TEXT escape（\ , ; 改行）を行う。ORGANIZER/ATTENDEE/DTSTAMP は呼び出し側が渡す。
 */
@Component
public class IcsGenerator {

    public static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
    private static final DateTimeFormatter UTC_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");

    private final Clock clock;

    public IcsGenerator(Clock clock) {
        this.clock = clock;
    }

    public IcsGenerator() {
        this(Clock.system(TOKYO));
    }

    public record IcsEvent(String uid, int sequence, String method, String status,
                           String summary, String description, String location,
                           LocalDateTime startAt, LocalDateTime endAt,
                           String organizerEmail, String attendeeEmail, String attendeeName) {
    }

    /** 1予定分の VEVENT を含む VCALENDAR 文字列（CRLF）。 */
    public String generate(String method, List<IcsEvent> events) {
        StringBuilder sb = new StringBuilder();
        line(sb, "BEGIN:VCALENDAR");
        line(sb, "VERSION:2.0");
        line(sb, "PRODID:-//SES Manager Pro//Interview//JA");
        line(sb, "CALSCALE:GREGORIAN");
        line(sb, "METHOD:" + method);
        for (IcsEvent e : events) {
            line(sb, "BEGIN:VEVENT");
            line(sb, "UID:" + e.uid());
            line(sb, "DTSTAMP:" + utc(LocalDateTime.now(clock.withZone(TOKYO))));
            line(sb, "DTSTART:" + utc(e.startAt()));
            line(sb, "DTEND:" + utc(e.endAt()));
            line(sb, "SEQUENCE:" + Math.max(0, e.sequence()));
            if (e.status() != null) {
                line(sb, "STATUS:" + e.status());
            }
            line(sb, "SUMMARY:" + escape(e.summary()));
            if (e.description() != null && !e.description().isBlank()) {
                line(sb, "DESCRIPTION:" + escape(e.description()));
            }
            if (e.location() != null && !e.location().isBlank()) {
                line(sb, "LOCATION:" + escape(e.location()));
            }
            if (e.organizerEmail() != null && !e.organizerEmail().isBlank()) {
                line(sb, "ORGANIZER:mailto:" + e.organizerEmail().trim());
            }
            if (e.attendeeEmail() != null && !e.attendeeEmail().isBlank()) {
                String cn = e.attendeeName() == null || e.attendeeName().isBlank()
                        ? "" : ";CN=" + paramValue(e.attendeeName());
                line(sb, "ATTENDEE" + cn + ":mailto:" + e.attendeeEmail().trim());
            }
            line(sb, "END:VEVENT");
        }
        line(sb, "END:VCALENDAR");
        return sb.toString();
    }

    static String utc(LocalDateTime tokyoWallClock) {
        return tokyoWallClock.atZone(TOKYO).withZoneSameInstant(ZoneOffset.UTC).format(UTC_FORMAT);
    }

    /**
     * パラメーター値（CN）の書き方（RFC 5545 3.2、#1365）。
     * TEXT 用の escape（\\, \\;）は使わず、: ; , を含むときは値を二重引用符で囲む。
     * 値の中の二重引用符は使えないため単一引用符に置き換え、改行は取り除く。
     */
    static String paramValue(String text) {
        String cleaned = text.replace("\r", " ").replace("\n", " ")
                .replace("\"", "'").trim();
        if (cleaned.contains(":") || cleaned.contains(";") || cleaned.contains(",")) {
            return "\"" + cleaned + "\"";
        }
        return cleaned;
    }

    static String escape(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("\\", "\\\\")
                .replace(";", "\\;")
                .replace(",", "\\,")
                .replace("\r\n", "\\n")
                .replace("\n", "\\n")
                .replace("\r", "\\n");
    }

    /** 75オクテットで折る（継続行は先頭に空白1つ）。UTF-8 の文字境界を割らない。 */
    static void line(StringBuilder sb, String content) {
        for (String folded : fold(content)) {
            sb.append(folded).append("\r\n");
        }
    }

    static List<String> fold(String content) {
        List<String> lines = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int bytes = 0;
        for (int i = 0; i < content.length(); ) {
            int cp = content.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            int chBytes = ch.getBytes(StandardCharsets.UTF_8).length;
            if (bytes + chBytes > 75 && current.length() > 0) {
                lines.add(current.toString());
                current = new StringBuilder(" ");
                bytes = 1;
            }
            current.append(ch);
            bytes += chBytes;
            i += Character.charCount(cp);
        }
        lines.add(current.toString());
        return lines;
    }
}
