package com.ses.dto.order;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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

/** 注文作成・更新リクエスト。 */
@Data
public class SalesOrderSaveRequest {

    private Long customerId;
    private Long contactId;
    private Long quotationId;
    private Long legalEntityId;
    private String customerPoNo;
    @NotNull(message = "error.order.orderDateRequired")
    private LocalDate orderDate;
    private LocalDate startDate;
    private LocalDate endDate;
    private String paymentTerms;
    // ===== #826 注文請書の請書日・取引条件（任意項目は presentAlways 方式） =====
    /** 請書日（任意。未設定なら受領確認遷移で当日を固定する） */
    private LocalDate acknowledgedDate;
    /** 顧客注文書の日付（任意） */
    private LocalDate customerPoDate;
    @Size(max = 200, message = "error.order.validation.workLocationTooLong")
    private String workLocation;
    @Size(max = 50, message = "error.order.validation.contractTypeTooLong")
    private String contractType;
    @Min(value = 1, message = "error.order.validation.settlementUnitMinutesInvalid")
    @Max(value = 1440, message = "error.order.validation.settlementUnitMinutesInvalid")
    private Integer settlementUnitMinutes;
    /** 精算方式（上下割／中間割／直接指定。他値はサービス側で400。#858） */
    private String settlementMethod;
    /** 編集開始時に取得した版（#1691）。更新時は必須で、現在の版と違えば409。作成時は使わない。 */
    private Integer version;

    @NotNull(message = "error.order.lineRequired")
    @Valid
    private List<Line> lines;

    /** JSON に出現した任意項目名。未出現は既存値保持、明示 null は NULL 保存（#240 の部分更新対策）。 */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private final Set<String> presentAlwaysFields = new HashSet<>();

    @com.fasterxml.jackson.annotation.JsonIgnore
    public Set<String> getPresentAlwaysFields() {
        return Collections.unmodifiableSet(presentAlwaysFields);
    }

    public void setContactId(Long contactId) {
        this.contactId = contactId;
        presentAlwaysFields.add("contactId");
    }

    public void setCustomerPoNo(String customerPoNo) {
        this.customerPoNo = customerPoNo;
        presentAlwaysFields.add("customerPoNo");
    }

    public void setStartDate(LocalDate startDate) {
        this.startDate = startDate;
        presentAlwaysFields.add("startDate");
    }

    public void setEndDate(LocalDate endDate) {
        this.endDate = endDate;
        presentAlwaysFields.add("endDate");
    }

    public void setPaymentTerms(String paymentTerms) {
        this.paymentTerms = paymentTerms;
        presentAlwaysFields.add("paymentTerms");
    }

    public void setAcknowledgedDate(LocalDate acknowledgedDate) {
        this.acknowledgedDate = acknowledgedDate;
        presentAlwaysFields.add("acknowledgedDate");
    }

    public void setCustomerPoDate(LocalDate customerPoDate) {
        this.customerPoDate = customerPoDate;
        presentAlwaysFields.add("customerPoDate");
    }

    public void setWorkLocation(String workLocation) {
        this.workLocation = workLocation;
        presentAlwaysFields.add("workLocation");
    }

    public void setContractType(String contractType) {
        this.contractType = contractType;
        presentAlwaysFields.add("contractType");
    }

    public void setSettlementUnitMinutes(Integer settlementUnitMinutes) {
        this.settlementUnitMinutes = settlementUnitMinutes;
        presentAlwaysFields.add("settlementUnitMinutes");
    }

    public void setSettlementMethod(String settlementMethod) {
        this.settlementMethod = settlementMethod;
        presentAlwaysFields.add("settlementMethod");
    }

    @Data
    public static class Line {
        private Long id;
        @NotNull(message = "error.order.engineerRequired")
        private Long engineerId;
        private Long projectId;
        @PositiveOrZero(message = "error.order.validation.unitPriceNegative")
        @NotNull(message = "error.order.unitPriceRequired")
        // t_sales_order_line.unit_price は DECIMAL(12,0)。桁あふれを500にせず400で返す（#241）。
        @Digits(integer = 12, fraction = 0, message = "error.order.validation.unitPriceDigits")
        private BigDecimal unitPrice;
        // settlement_min/max は DECIMAL(5,1)。精算時間の負数は見積と同様に拒否する（#242）。
        @Digits(integer = 4, fraction = 1, message = "error.order.validation.settlementMinDigits")
        @PositiveOrZero(message = "error.order.validation.settlementMinNegative")
        private BigDecimal settlementMin;
        @Digits(integer = 4, fraction = 1, message = "error.order.validation.settlementMaxDigits")
        @PositiveOrZero(message = "error.order.validation.settlementMaxNegative")
        private BigDecimal settlementMax;
        private String remarks;
        // ===== #826 明細の作業内容・期間・超過/控除単価 =====
        @Size(max = 500, message = "error.order.validation.workDescriptionTooLong")
        private String workDescription;
        private LocalDate periodFrom;
        private LocalDate periodTo;
        /**
         * 超過単価（円/h。#858）。直接指定時は必須・正値でそのまま保存し、
         * 他方式では保存時に方式で自動算出して上書きする。
         */
        @Digits(integer = 10, fraction = 0, message = "error.order.validation.directUnitPriceDigits")
        private BigDecimal overUnitPrice;
        /** 控除単価（円/h。overUnitPrice と同じ扱い。#858） */
        @Digits(integer = 10, fraction = 0, message = "error.order.validation.directUnitPriceDigits")
        private BigDecimal underUnitPrice;
    }
}
