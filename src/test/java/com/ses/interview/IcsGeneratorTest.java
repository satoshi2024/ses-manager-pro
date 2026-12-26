package com.ses.interview;

import com.ses.service.interview.IcsGenerator;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** .ics生成の単体試験（日本語・改行・カンマ・長い行・日付またぎ・UID/SEQUENCE）。 */
class IcsGeneratorTest {

    private final IcsGenerator generator = new IcsGenerator(
            Clock.fixed(LocalDateTime.of(2027, 1, 10, 9, 0).atZone(ZoneId.of("Asia/Tokyo")).toInstant(),
                    ZoneId.of("Asia/Tokyo")));

    @Test
    void 日本時間がUTCになり必須項目が入る() {
        String ics = generator.generate("REQUEST", List.of(event(
                LocalDateTime.of(2027, 1, 15, 10, 0), LocalDateTime.of(2027, 1, 15, 11, 0), 3)));
        assertTrue(ics.contains("METHOD:REQUEST\r\n"));
        assertTrue(ics.contains("UID:interview-test@ses-manager-pro\r\n"));
        assertTrue(ics.contains("SEQUENCE:3\r\n"));
        assertTrue(ics.contains("DTSTART:20270115T010000Z\r\n"), ics);
        assertTrue(ics.contains("DTEND:20270115T020000Z\r\n"));
        assertTrue(ics.contains("DTSTAMP:20270110T000000Z\r\n"));
        assertTrue(ics.contains("ORGANIZER:mailto:organizer@example.com\r\n"));
        assertTrue(ics.contains("ATTENDEE;CN=顧客担当:mailto:contact@example.com\r\n"));
        assertTrue(ics.contains("STATUS:CONFIRMED\r\n"));
    }

    @Test
    void 取消はCANCELとCANCELLEDになる() {
        IcsGenerator.IcsEvent e = new IcsGenerator.IcsEvent("uid-1", 4, "CANCEL", "CANCELLED",
                "面談", null, null, LocalDateTime.of(2027, 1, 15, 10, 0),
                LocalDateTime.of(2027, 1, 15, 11, 0), "o@example.com", "a@example.com", "宛先");
        String ics = generator.generate("CANCEL", List.of(e));
        assertTrue(ics.contains("METHOD:CANCEL\r\n"));
        assertTrue(ics.contains("STATUS:CANCELLED\r\n"));
        assertTrue(ics.contains("SEQUENCE:4\r\n"));
    }

    @Test
    void escapeと75オクテット折返しと日付またぎ() {
        String longSummary = "面談,重要;確認\\メモ\n" + "あ".repeat(60);
        IcsGenerator.IcsEvent e = new IcsGenerator.IcsEvent("uid-2", 0, "REQUEST", "CONFIRMED",
                longSummary, "一行目\n二行目,三行目", "東京,会議室",
                LocalDateTime.of(2027, 1, 15, 23, 30), LocalDateTime.of(2027, 1, 16, 0, 30),
                "o@example.com", "a@example.com", "宛先");
        String ics = generator.generate("REQUEST", List.of(e));
        assertTrue(ics.contains("DTSTART:20270115T143000Z"));
        assertTrue(ics.contains("DTEND:20270115T153000Z"));
        assertTrue(ics.contains("\\,") && ics.contains("\\;") && ics.contains("\\\\")
                && ics.contains("\\n"));
        for (String line : ics.split("\r\n")) {
            assertTrue(line.getBytes(StandardCharsets.UTF_8).length <= 75,
                    "75オクテット超: " + line);
        }
        // 折返しを戻すと元のescape済み文字列になる
        String unfolded = ics.replace("\r\n ", "");
        assertTrue(unfolded.contains("SUMMARY:面談\\,重要\\;確認\\\\メモ\\n" + "あ".repeat(60)));
        assertEquals(ics, ics.replace("\n", "\r\n").replace("\r\r\n", "\r\n"));
    }

    @Test
    void 宛先名の記号はCNパラメーターとして引用符で囲む() {
        // #1365: TEXT 用 escape（\\,）ではなく RFC 5545 のパラメーター引用にする。
        IcsGenerator.IcsEvent e = new IcsGenerator.IcsEvent("uid-3", 0, "REQUEST", "CONFIRMED",
                "面談", null, null, LocalDateTime.of(2027, 1, 15, 10, 0),
                LocalDateTime.of(2027, 1, 15, 11, 0), "o@example.com",
                "cn@example.com", "Smith, John");
        String ics = generator.generate("REQUEST", List.of(e));
        assertTrue(ics.contains("ATTENDEE;CN=\"Smith, John\":mailto:cn@example.com\r\n"), ics);

        IcsGenerator.IcsEvent e2 = new IcsGenerator.IcsEvent("uid-4", 0, "REQUEST", "CONFIRMED",
                "面談", null, null, LocalDateTime.of(2027, 1, 15, 10, 0),
                LocalDateTime.of(2027, 1, 15, 11, 0), "o@example.com",
                "cn@example.com", "架空商事, 部長: 四郎; \"甲\"");
        String ics2 = generator.generate("REQUEST", List.of(e2));
        assertTrue(ics2.contains(
                "ATTENDEE;CN=\"架空商事, 部長: 四郎; '甲'\":mailto:cn@example.com\r\n"), ics2);
    }

    private IcsGenerator.IcsEvent event(LocalDateTime start, LocalDateTime end, int sequence) {
        return new IcsGenerator.IcsEvent("interview-test@ses-manager-pro", sequence, "REQUEST",
                "CONFIRMED", "面談", "説明", "会議室A", start, end,
                "organizer@example.com", "contact@example.com", "顧客担当");
    }
}
