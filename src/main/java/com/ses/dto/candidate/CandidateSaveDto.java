package com.ses.dto.candidate;

import lombok.Data;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;

// 文字数・桁数の上限は t_candidate のカラム定義（V16）に合わせ、桁あふれの500を防ぐ（#218）
@Data
public class CandidateSaveDto {
    private Long id;

    @NotBlank(message = "氏名は必須です")
    @Size(max = 100, message = "error.candidate.validation.nameTooLong")
    private String name;

    @Email(message = "error.candidate.validation.contactEmailInvalid")
    @Size(max = 200, message = "error.candidate.validation.contactEmailTooLong")
    private String contactEmail;
    @Size(max = 20, message = "error.candidate.validation.contactPhoneTooLong")
    @jakarta.validation.constraints.Pattern(regexp = com.ses.dto.crm.LeadSaveRequest.PHONE_PATTERN,
            message = "error.common.phoneInvalid")
    private String contactPhone;
    @Size(max = 1000, message = "error.candidate.validation.skillSummaryTooLong")
    private String skillSummary;
    @PositiveOrZero(message = "error.candidate.validation.desiredRateNegative")
    @Digits(integer = 10, fraction = 0, message = "error.candidate.validation.desiredRateDigits")
    private BigDecimal desiredRate;
    @Size(max = 50, message = "error.candidate.validation.sourceTooLong")
    private String source;
    private String currentStage;
    private LocalDate nextActionDate;
    private Long convertedEngineerId;
    @Size(max = 1000, message = "error.candidate.validation.remarksTooLong")
    private String remarks;

    /** 更新時の楽観ロック値。新規登録時は不要。 */
    private Integer expectedVersion;

    /** 要求に出現した任意項目名（空にして送った項目を未設定へ戻すため。#513） */
    @lombok.Getter(lombok.AccessLevel.NONE)
    @lombok.Setter(lombok.AccessLevel.NONE)
    @lombok.EqualsAndHashCode.Exclude
    @lombok.ToString.Exclude
    private final java.util.Set<String> presentOptionalFields = new java.util.HashSet<>();

    public void setContactEmail(String contactEmail) {
        this.contactEmail = contactEmail;
        presentOptionalFields.add("contactEmail");
    }

    public void setContactPhone(String contactPhone) {
        this.contactPhone = contactPhone;
        presentOptionalFields.add("contactPhone");
    }

    public void setSkillSummary(String skillSummary) {
        this.skillSummary = skillSummary;
        presentOptionalFields.add("skillSummary");
    }

    public void setDesiredRate(BigDecimal desiredRate) {
        this.desiredRate = desiredRate;
        presentOptionalFields.add("desiredRate");
    }

    public void setSource(String source) {
        this.source = source;
        presentOptionalFields.add("source");
    }

    public void setNextActionDate(LocalDate nextActionDate) {
        this.nextActionDate = nextActionDate;
        presentOptionalFields.add("nextActionDate");
    }

    public void setRemarks(String remarks) {
        this.remarks = remarks;
        presentOptionalFields.add("remarks");
    }

    /**
     * 明示的に null（画面で空欄）として送られた任意項目名。更新ではこれらを NULL で保存する（#513）。
     * 送られなかった項目は含めないため、部分的な要求で既存値が消えることはない。
     */
    public java.util.Set<String> optionalFieldsToClear() {
        java.util.Set<String> clear = new java.util.HashSet<>();
        if (presentOptionalFields.contains("contactEmail") && contactEmail == null) clear.add("contactEmail");
        if (presentOptionalFields.contains("contactPhone") && contactPhone == null) clear.add("contactPhone");
        if (presentOptionalFields.contains("skillSummary") && skillSummary == null) clear.add("skillSummary");
        if (presentOptionalFields.contains("desiredRate") && desiredRate == null) clear.add("desiredRate");
        if (presentOptionalFields.contains("source") && source == null) clear.add("source");
        if (presentOptionalFields.contains("nextActionDate") && nextActionDate == null) clear.add("nextActionDate");
        if (presentOptionalFields.contains("remarks") && remarks == null) clear.add("remarks");
        return clear;
    }
}
