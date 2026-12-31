package com.ses.dto.portal;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * BP portalの空き要員登録/更新リクエスト（R3.1）。
 */
@Data
public class PortalBpAvailabilityRequest {

    @NotBlank(message = "error.portal.bp.availabilityNameRequired")
    @Size(max = 50, message = "error.portal.bp.availabilityNameTooLong")
    private String initialName;

    @Size(max = 2000, message = "error.portal.bp.skillsTooLong")
    private String skillsJson;

    @NotNull(message = "error.portal.bp.unitPriceRequired")
    @PositiveOrZero(message = "error.portal.bp.unitPriceNegative")
    @Digits(integer = 18, fraction = 0, message = "error.portal.bp.unitPriceInvalid")
    @DecimalMax(value = "9999999999", message = "error.portal.bp.unitPriceTooLarge")
    private BigDecimal unitPrice;

    private LocalDate availableFrom;

    @Min(value = 0, message = "error.portal.bp.experienceYearsNegative")
    @Max(value = 100, message = "error.portal.bp.experienceYearsTooLarge")
    private Integer experienceYears;

    @Size(max = 500, message = "error.portal.bp.remarksTooLong")
    private String remarks;

    /**
     * 編集画面を開いた時の版（#1690、更新時のみ必須）。社内画面
     * （BpAvailabilityServiceImpl）と同じく、未送信・古い版はどちらも409で断り、
     * 社内の編集を古いポータル画面から消さない。登録時は使わない。
     */
    private Integer version;
}
