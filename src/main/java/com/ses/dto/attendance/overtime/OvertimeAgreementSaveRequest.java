package com.ses.dto.attendance.overtime;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;

/**
 * 36協定（m_overtime_agreement）の登録・変更リクエスト（#1131）。
 * 上限は分で受け取る。空欄（null）の項目は判定時にシステム設定・法定既定へ
 * fall through する（OvertimeComplianceCalculator の解決順）。
 * 検証メッセージは bundle の key で書き、利用者の言語で返す。
 * 有効期間の前後・重なりは service で確かめる。
 */
@Data
public class OvertimeAgreementSaveRequest {

    @NotNull(message = "overtimeAgreement.validation.legalEntityRequired")
    private Long legalEntityId;

    @NotNull(message = "overtimeAgreement.validation.validFromRequired")
    private LocalDate validFrom;

    private LocalDate validTo;

    /** 特別条項の有無。未指定は無しとして扱う。 */
    private Boolean specialClause;

    @Min(value = 0, message = "overtimeAgreement.validation.limitNegative")
    private Integer normalMonthLimitMinutes;

    @Min(value = 0, message = "overtimeAgreement.validation.limitNegative")
    private Integer normalYearLimitMinutes;

    @Min(value = 0, message = "overtimeAgreement.validation.limitNegative")
    private Integer specialYearLimitMinutes;

    @Min(value = 0, message = "overtimeAgreement.validation.limitNegative")
    private Integer totalMonthLimitMinutes;

    @Min(value = 0, message = "overtimeAgreement.validation.limitNegative")
    private Integer multiMonthAverageLimitMinutes;

    @Min(value = 0, message = "overtimeAgreement.validation.limitNegative")
    private Integer exceedMonthCountLimit;

    @Min(value = 0, message = "overtimeAgreement.validation.warningThresholdRange")
    @Max(value = 100, message = "overtimeAgreement.validation.warningThresholdRange")
    private Integer warningThresholdPercent;

    @Size(max = 100, message = "overtimeAgreement.validation.warningRecipientsTooLong")
    private String warningRecipients;

    /** 変更時の楽観ロック用 version（登録時は不要）。 */
    private Integer version;
}
