package com.ses.dto.quotation;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 見積作成・更新リクエスト（#825 で取引条件と複数明細を追加）。
 * 明細（lines）送信時は明細が正で、親の engineerId/unitPrice/settlementHours* は
 * 先頭行の写しになる。lines 未送信の旧クライアントは従来どおり親項目から1行を作る。
 */
@Data
public class QuotationSaveRequest {
    @NotNull(message = "error.quotation.validation.customerRequired")
    private Long customerId;

    private Long projectId;
    private Long engineerId;
    private Long proposalId;

    @NotBlank(message = "error.quotation.validation.titleRequired")
    @Size(max = 200, message = "error.quotation.validation.titleTooLong")
    private String title;

    // 明細送信時は先頭行から写すため必須にしない。明細未送信時の必須判定はサービス側。
    @PositiveOrZero(message = "error.quotation.validation.unitPriceNegative")
    @Digits(integer = 10, fraction = 0, message = "error.quotation.validation.unitPriceDigits")
    private BigDecimal unitPrice;

    @PositiveOrZero(message = "error.quotation.validation.settlementMinNegative")
    @Digits(integer = 4, fraction = 1, message = "error.quotation.validation.settlementMinDigits")
    private BigDecimal settlementHoursMin;

    @PositiveOrZero(message = "error.quotation.validation.settlementMaxNegative")
    @Digits(integer = 4, fraction = 1, message = "error.quotation.validation.settlementMaxDigits")
    private BigDecimal settlementHoursMax;

    private LocalDate validUntil;

    @Size(max = 500, message = "error.quotation.validation.remarksTooLong")
    private String remarks;

    // ===== #825 取引条件・宛名・担当 =====
    /** 宛名の顧客担当者ID（任意。同一顧客の担当者のみ） */
    private Long contactId;

    @Size(max = 50, message = "error.quotation.validation.contractTypeTooLong")
    private String contractType;

    private LocalDate workPeriodFrom;
    private LocalDate workPeriodTo;

    @Size(max = 200, message = "error.quotation.validation.renewalNoteTooLong")
    private String renewalNote;

    @Size(max = 200, message = "error.quotation.validation.workLocationTooLong")
    private String workLocation;

    @Size(max = 200, message = "error.quotation.validation.remoteNoteTooLong")
    private String remoteNote;

    @Size(max = 200, message = "error.quotation.validation.paymentTermsTooLong")
    private String paymentTerms;

    /** 精算単位（分。1〜1440） */
    @Min(value = 1, message = "error.quotation.validation.settlementUnitMinutesRange")
    @Max(value = 1440, message = "error.quotation.validation.settlementUnitMinutesRange")
    private Integer settlementUnitMinutes;

    /** 精算方式（上下割／中間割／直接指定。他値はサービス側で400。#858） */
    @Size(max = 20, message = "error.quotation.validation.settlementMethodTooLong")
    private String settlementMethod;

    /** 年齢・性別を印字するか（1=出す。既定0） */
    private Integer showAgeGender;

    /** 期間全体額を印字するか（1=出す。既定0） */
    private Integer showPeriodTotal;

    /** 自社担当者（sys_user ID） */
    private Long salesUserId;

    /** 編集開始時に取得した版（#1691）。更新時は必須で、現在の版と違えば409。作成時は使わない。 */
    private Integer version;

    /** 明細（未送信=nullは旧クライアント互換。送信時は1件以上必須） */
    @Valid
    private List<Line> lines;

    /** JSON に出現した ALWAYS フィールド名。未出現は既存値保持、明示 null は NULL 保存。 */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private final Set<String> presentAlwaysFields = new HashSet<>();

    @com.fasterxml.jackson.annotation.JsonIgnore
    public Set<String> getPresentAlwaysFields() {
        return Collections.unmodifiableSet(presentAlwaysFields);
    }

    public void setProjectId(Long projectId) {
        this.projectId = projectId;
        presentAlwaysFields.add("projectId");
    }

    public void setEngineerId(Long engineerId) {
        this.engineerId = engineerId;
        presentAlwaysFields.add("engineerId");
    }

    public void setSettlementHoursMin(BigDecimal settlementHoursMin) {
        this.settlementHoursMin = settlementHoursMin;
        presentAlwaysFields.add("settlementHoursMin");
    }

    public void setSettlementHoursMax(BigDecimal settlementHoursMax) {
        this.settlementHoursMax = settlementHoursMax;
        presentAlwaysFields.add("settlementHoursMax");
    }

    public void setValidUntil(LocalDate validUntil) {
        this.validUntil = validUntil;
        presentAlwaysFields.add("validUntil");
    }

    public void setRemarks(String remarks) {
        this.remarks = remarks;
        presentAlwaysFields.add("remarks");
    }

    public void setContactId(Long contactId) {
        this.contactId = contactId;
        presentAlwaysFields.add("contactId");
    }

    public void setContractType(String contractType) {
        this.contractType = contractType;
        presentAlwaysFields.add("contractType");
    }

    public void setWorkPeriodFrom(LocalDate workPeriodFrom) {
        this.workPeriodFrom = workPeriodFrom;
        presentAlwaysFields.add("workPeriodFrom");
    }

    public void setWorkPeriodTo(LocalDate workPeriodTo) {
        this.workPeriodTo = workPeriodTo;
        presentAlwaysFields.add("workPeriodTo");
    }

    public void setRenewalNote(String renewalNote) {
        this.renewalNote = renewalNote;
        presentAlwaysFields.add("renewalNote");
    }

    public void setWorkLocation(String workLocation) {
        this.workLocation = workLocation;
        presentAlwaysFields.add("workLocation");
    }

    public void setRemoteNote(String remoteNote) {
        this.remoteNote = remoteNote;
        presentAlwaysFields.add("remoteNote");
    }

    public void setPaymentTerms(String paymentTerms) {
        this.paymentTerms = paymentTerms;
        presentAlwaysFields.add("paymentTerms");
    }

    public void setSettlementUnitMinutes(Integer settlementUnitMinutes) {
        this.settlementUnitMinutes = settlementUnitMinutes;
        presentAlwaysFields.add("settlementUnitMinutes");
    }

    public void setSalesUserId(Long salesUserId) {
        this.salesUserId = salesUserId;
        presentAlwaysFields.add("salesUserId");
    }

    /** 見積明細1行（#825）。超過・控除単価は直接指定の時だけ手入力を受け付け、他方式は自動算出する（#858）。 */
    @Data
    public static class Line {
        private Long engineerId;

        @Size(max = 500, message = "error.quotation.validation.workDescriptionTooLong")
        private String workDescription;

        @Size(max = 500, message = "error.quotation.validation.skillSummaryTooLong")
        private String skillSummary;

        @NotNull(message = "error.quotation.validation.lineUnitPriceRequired")
        @PositiveOrZero(message = "error.quotation.validation.unitPriceNegative")
        @Digits(integer = 10, fraction = 0, message = "error.quotation.validation.unitPriceDigits")
        private BigDecimal unitPrice;

        @PositiveOrZero(message = "error.quotation.validation.settlementMinNegative")
        @Digits(integer = 4, fraction = 1, message = "error.quotation.validation.settlementMinDigits")
        private BigDecimal settlementMin;

        @PositiveOrZero(message = "error.quotation.validation.settlementMaxNegative")
        @Digits(integer = 4, fraction = 1, message = "error.quotation.validation.settlementMaxDigits")
        private BigDecimal settlementMax;

        /** 超過単価（円/h。直接指定時は必須・正値。他方式では自動算出で上書き。#858） */
        @Digits(integer = 10, fraction = 0, message = "error.quotation.validation.directUnitPriceDigits")
        private BigDecimal overUnitPrice;

        /** 控除単価（円/h。直接指定時は必須・正値。他方式では自動算出で上書き。#858） */
        @Digits(integer = 10, fraction = 0, message = "error.quotation.validation.directUnitPriceDigits")
        private BigDecimal underUnitPrice;
    }
}
