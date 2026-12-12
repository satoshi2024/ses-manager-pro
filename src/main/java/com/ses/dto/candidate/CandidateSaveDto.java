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
}
