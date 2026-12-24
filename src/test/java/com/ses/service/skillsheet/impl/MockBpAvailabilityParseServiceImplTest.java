package com.ses.service.skillsheet.impl;

import com.ses.dto.bpavailability.ParsedBpAvailabilityDto;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MockBpAvailabilityParseServiceImplTest {

    private final MockBpAvailabilityParseServiceImpl parser = new MockBpAvailabilityParseServiceImpl();

    @Test
    void parse_extractsSkills() {
        String text = "JavaとSpring Bootの経験があります。";
        ParsedBpAvailabilityDto dto = parser.parse(text);

        assertNotNull(dto);
        assertNotNull(dto.getAvailability());
        assertTrue(dto.getAvailability().getSkills().contains("Java"));
        assertTrue(dto.getAvailability().getSkills().contains("Spring Boot"));
    }

    /** #1190: AI 無効時に作り物の値（M.M・モックBP株式会社・70万円・5年）を入れない。 */
    @Test
    void parse_原文の値だけを入れて作り物を入れない() {
        ParsedBpAvailabilityDto dto = parser.parse(
                "イニシャル K.S、Java 6年・Spring 4年、580,000円/月、2027年1月10日から稼働可");

        assertEquals("K.S", dto.getAvailability().getInitialName());
        assertNull(dto.getAvailability().getBpCompany());
        assertEquals(580_000L, dto.getAvailability().getUnitPrice());
        assertEquals(6, dto.getAvailability().getExperienceYears());
        assertEquals("2027-01-10", dto.getAvailability().getAvailableFrom());
        assertNull(dto.getAvailability().getRemarks());
        assertTrue(dto.getWarnings().stream().anyMatch(w -> w.contains("自動解析なし（手入力）")));
    }

    @Test
    void parse_読み取れない項目は空欄にする() {
        ParsedBpAvailabilityDto dto = parser.parse("空き状況のお知らせです。よろしくお願いいたします。");

        assertNull(dto.getAvailability().getInitialName());
        assertNull(dto.getAvailability().getBpCompany());
        assertNull(dto.getAvailability().getUnitPrice());
        assertNull(dto.getAvailability().getExperienceYears());
        assertNull(dto.getAvailability().getAvailableFrom());
        assertTrue(dto.getAvailability().getSkills().isEmpty());
    }

    @Test
    void parse_即日は日付を作らず空欄と警告にする() {
        ParsedBpAvailabilityDto dto = parser.parse("H.N：COBOL 12年、600,000円/月、即日");

        assertEquals("H.N", dto.getAvailability().getInitialName());
        assertEquals(600_000L, dto.getAvailability().getUnitPrice());
        assertEquals(12, dto.getAvailability().getExperienceYears());
        assertNull(dto.getAvailability().getAvailableFrom());
        assertTrue(dto.getAvailability().getSkills().contains("COBOL"));
        assertTrue(dto.getWarnings().stream().anyMatch(w -> w.contains("即日")));
    }

    /** #1186: 複数名メールは人数分に分け、各候補に他人の値が混ざらない。 */
    @Test
    void splitPersons_複数名を人数分に分ける() {
        String text = "①M.T：AWS 5年、720,000円/月、2027年2月1日から\n"
                + "②H.N：COBOL 12年、600,000円/月、即日";
        List<String> segments = BpAvailabilityTextSupport.splitPersons(text);

        assertEquals(2, segments.size());
        ParsedBpAvailabilityDto first = parser.parse(segments.get(0));
        assertEquals("M.T", first.getAvailability().getInitialName());
        assertEquals(720_000L, first.getAvailability().getUnitPrice());
        assertEquals("2027-02-01", first.getAvailability().getAvailableFrom());
        assertTrue(first.getAvailability().getSkills().contains("AWS"));
        assertFalse(first.getAvailability().getSkills().contains("COBOL"));

        ParsedBpAvailabilityDto second = parser.parse(segments.get(1));
        assertEquals("H.N", second.getAvailability().getInitialName());
        assertEquals(600_000L, second.getAvailability().getUnitPrice());
        assertTrue(second.getAvailability().getSkills().contains("COBOL"));
        assertFalse(second.getAvailability().getSkills().contains("AWS"));
    }

    @Test
    void splitPersons_1人分は分けない() {
        assertTrue(BpAvailabilityTextSupport.splitPersons(
                "イニシャル K.S、Java 6年、580,000円/月、2027年1月10日から稼働可").isEmpty());
    }

    /** #1186: 警告文の内部用語を日本語にし、原文に無いイニシャルへの言及は落とす。 */
    @Test
    void sanitizeWarnings_内部用語を除去する() {
        List<String> sanitized = BpAvailabilityTextSupport.sanitizeWarnings(List.of(
                "複数名の要員が含まれています。スキーマは単一のavailabilityを想定しているため、1人分に統合できません。",
                "単価は複数人分あり、単一のunitPriceに統合できません。",
                "HP.Nのイニシャルは確認できません。"),
                "①M.T：AWS 5年\n②H.N：COBOL 12年");

        assertEquals(2, sanitized.size());
        assertTrue(sanitized.stream().noneMatch(w -> w.contains("availability")
                || w.contains("unitPrice") || w.contains("スキーマ") || w.contains("HP.N")));
        assertTrue(BpAvailabilityTextSupport.indicatesMultiplePersons(sanitized));
    }
}
