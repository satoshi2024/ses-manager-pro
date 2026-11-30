package com.ses.privacy.production;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;

/** NF07 の業務日（日本時間）。期限・保存期間の判定と scheduler の時刻帯に使う。 */
public final class PrivacyBusinessDate {

    public static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Tokyo");

    private PrivacyBusinessDate() {
    }

    /** clock の現在時刻を日本時間の業務日へ変換する。 */
    public static LocalDate businessDate(Clock clock) {
        return LocalDate.ofInstant((clock == null ? Clock.systemUTC() : clock).instant(), BUSINESS_ZONE);
    }
}
