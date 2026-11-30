package com.ses.privacy.production;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class PrivacyBusinessDateTest {

    @Test
    void 業務日はJSTで判定する() {
        Clock lateUtc = Clock.fixed(Instant.parse("2026-11-13T15:30:00Z"), ZoneOffset.UTC);
        assertThat(PrivacyBusinessDate.businessDate(lateUtc)).isEqualTo(LocalDate.of(2026, 11, 14));
        assertThat(PrivacyBusinessDate.businessDate(null)).isNotNull();
        assertThat(PrivacyBusinessDate.BUSINESS_ZONE.getId()).isEqualTo("Asia/Tokyo");
    }
}
