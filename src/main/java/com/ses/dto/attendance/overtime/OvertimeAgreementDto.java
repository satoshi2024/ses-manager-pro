package com.ses.dto.attendance.overtime;

import com.ses.entity.OvertimeAgreement;
import lombok.Data;

import java.time.LocalDate;

/**
 * 36協定（m_overtime_agreement）の表示用 DTO（#1131）。
 * 内部 entity を直接公開せず、法人の表示名を添える。
 * 法人マスタは未導入のため、表示名は組織から借用する（Autocomplete と同じ考え方）。
 */
@Data
public class OvertimeAgreementDto {

    private Long id;
    private Long legalEntityId;
    private String legalEntityName;
    private LocalDate validFrom;
    private LocalDate validTo;
    private boolean specialClause;
    private Integer normalMonthLimitMinutes;
    private Integer normalYearLimitMinutes;
    private Integer specialYearLimitMinutes;
    private Integer totalMonthLimitMinutes;
    private Integer multiMonthAverageLimitMinutes;
    private Integer exceedMonthCountLimit;
    private Integer warningThresholdPercent;
    private String warningRecipients;
    private Integer version;

    public static OvertimeAgreementDto from(OvertimeAgreement agreement, String legalEntityName) {
        OvertimeAgreementDto dto = new OvertimeAgreementDto();
        dto.setId(agreement.getId());
        dto.setLegalEntityId(agreement.getLegalEntityId());
        dto.setLegalEntityName(legalEntityName);
        dto.setValidFrom(agreement.getValidFrom());
        dto.setValidTo(agreement.getValidTo());
        dto.setSpecialClause(Integer.valueOf(1).equals(agreement.getSpecialClause()));
        dto.setNormalMonthLimitMinutes(agreement.getNormalMonthLimitMinutes());
        dto.setNormalYearLimitMinutes(agreement.getNormalYearLimitMinutes());
        dto.setSpecialYearLimitMinutes(agreement.getSpecialYearLimitMinutes());
        dto.setTotalMonthLimitMinutes(agreement.getTotalMonthLimitMinutes());
        dto.setMultiMonthAverageLimitMinutes(agreement.getMultiMonthAverageLimitMinutes());
        dto.setExceedMonthCountLimit(agreement.getExceedMonthCountLimit());
        dto.setWarningThresholdPercent(agreement.getWarningThresholdPercent());
        dto.setWarningRecipients(agreement.getWarningRecipients());
        dto.setVersion(agreement.getVersion());
        return dto;
    }
}
