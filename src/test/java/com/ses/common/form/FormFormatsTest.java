package com.ses.common.form;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** #823 金額・日付・時間の共通書式。 */
class FormFormatsTest {

    @Test
    void yen_日本語は円記号と桁区切り_英語はJPY() {
        assertEquals("¥1,234,567", FormFormats.yen(new BigDecimal("1234567"), Locale.JAPANESE));
        assertEquals("JPY 1,234,567", FormFormats.yen(new BigDecimal("1234567.00"), Locale.ENGLISH));
        assertEquals("-¥50,000", FormFormats.yen(new BigDecimal("-50000"), Locale.JAPANESE));
        assertEquals("¥0", FormFormats.yen(null, Locale.JAPANESE));
        assertEquals("1,234,567", FormFormats.yenPlain(new BigDecimal("1234567.00")));
        assertEquals("-50,000", FormFormats.yenPlain(new BigDecimal("-50000")));
    }

    @Test
    void date_日本語と英語() {
        LocalDate d = LocalDate.of(2026, 12, 20);
        assertEquals("2026年12月20日", FormFormats.date(d, Locale.JAPANESE));
        assertEquals("Dec 20, 2026", FormFormats.date(d, Locale.ENGLISH));
        assertEquals("-", FormFormats.date(null, Locale.JAPANESE));
    }

    @Test
    void hoursとquantity() {
        assertEquals("160.25h", FormFormats.hours(new BigDecimal("160.25")));
        assertEquals("190.00h", FormFormats.hours(new BigDecimal("190")));
        assertEquals("-", FormFormats.hours(null));
        assertEquals("1", FormFormats.quantity(new BigDecimal("1.00")));
        assertEquals("10.5", FormFormats.quantity(new BigDecimal("10.50")));
        assertEquals("-", FormFormats.quantity(null));
    }
}
