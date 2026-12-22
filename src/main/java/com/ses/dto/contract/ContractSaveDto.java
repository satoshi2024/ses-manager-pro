package com.ses.dto.contract;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Getter;
import lombok.Setter;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import jakarta.validation.groups.Default;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 契約画面の登録・更新 payload。
 * <p>
 * {@link com.ses.entity.Contract} の {@code FieldStrategy.ALWAYS} 列のうち、本 DTO が運ぶものは
 * JSON にキーが来た時点で「payload 出現」とみなし、明示 null ならクリアを許可する。
 * 本 DTO に存在しない ALWAYS 列（{@code positionId} / {@code renewalDecision}）は画面保存では
 * 触れないため、更新時はサービス側で行ロック後の旧値から補完する（CON-01）。
 */
@Getter
@Setter
public class ContractSaveDto {

    /** 更新時だけ要求する入力グループ。新規登録ではDB採番前のversionを送らない。 */
    public interface Update extends Default {
    }

    /**
     * 本 DTO が運ぶ ALWAYS フィールド名。コントローラ経由の更新ではこれらを「payload 出現」と扱う。
     * ここに無い ALWAYS 列は未出現として old から補完する。
     */
    public static final Set<String> SAVE_PAYLOAD_ALWAYS_FIELDS = Set.of(
            "endDate",
            "settlementHoursMin",
            "settlementHoursMax",
            "settlementUnitMinutes",
            "overUnitPrice",
            "underUnitPrice",
            "costOverUnitPrice",
            "costUnderUnitPrice",
            "fractionRule",
            "salesUserId",
            "commissionBaseType",
            "commissionRate",
            "acceptanceExemptionReason",
            // #723: 発注コンプライアンス必須明示事項。明示 null でクリアできるよう
            // ALWAYS 列と同じ present 追跡に載せる（entity の updateStrategy は変えない）。
            "contractDate",
            "jobDescription",
            "workLocation",
            "inspectionDueDate",
            "paymentDueDate",
            "paymentMethod");

    /** Contract エンティティ上の ALWAYS フィールド名一覧（補完対象の照合用）。 */
    public static final Set<String> ALL_ALWAYS_FIELDS = Set.of(
            "positionId",
            "endDate",
            "settlementHoursMin",
            "settlementHoursMax",
            "settlementUnitMinutes",
            "overUnitPrice",
            "underUnitPrice",
            "costOverUnitPrice",
            "costUnderUnitPrice",
            "fractionRule",
            "salesUserId",
            "commissionBaseType",
            "commissionRate",
            "acceptanceExemptionReason",
            "renewalDecision",
            "contractDate",
            "jobDescription",
            "workLocation",
            "inspectionDueDate",
            "paymentDueDate",
            "paymentMethod");

    private Long id;
    private String contractNo;
    private Long proposalId;

    @NotNull(message = "error.contract.validation.engineerRequired")
    private Long engineerId;

    @NotNull(message = "error.contract.validation.projectRequired")
    private Long projectId;

    @NotNull(message = "error.contract.validation.customerRequired")
    private Long customerId;

    private String contractType;

    @NotNull(message = "error.contract.validation.startDateRequired")
    private LocalDate startDate;

    private LocalDate endDate;

    @NotNull(message = "error.contract.validation.sellingPriceRequired")
    @Positive(message = "error.contract.validation.sellingPriceNotPositive")
    // t_contract.selling_price は DECIMAL(10,0)。超える桁はDBで500になるため入力エラーにする（#534）。
    @Digits(integer = 10, fraction = 0, message = "error.contract.validation.sellingPriceDigits")
    private BigDecimal sellingPrice;

    /**
     * 原価。必須かどうかは原価閲覧権限（{@code contract.cost.view}）で変わるため、
     * ここでは必須にしない（#636）。閲覧できない利用者の更新では送られず、
     * サーバが行ロック後の旧値を保つ。新規登録と閲覧できる利用者の更新では
     * コントローラが必須を検査する。
     */
    @PositiveOrZero(message = "error.contract.validation.costPriceNegative")
    // t_contract.cost_price は DECIMAL(10,0)（#534）。送られたときだけ桁を検査する。
    @Digits(integer = 10, fraction = 0, message = "error.contract.validation.costPriceDigits")
    private BigDecimal costPrice;
    /** 明示指定時のみ。NULLは要員既定原価部門へフォールバックする。 */
    private Long costCenterId;

    /** t_contract.settlement_hours_min/max は DECIMAL(5,1)（#534）。 */
    @PositiveOrZero(message = "error.contract.settlementHoursInvalid")
    @Digits(integer = 4, fraction = 1, message = "error.contract.validation.settlementMinDigits")
    private BigDecimal settlementHoursMin;
    @PositiveOrZero(message = "error.contract.settlementHoursInvalid")
    @Digits(integer = 4, fraction = 1, message = "error.contract.validation.settlementMaxDigits")
    private BigDecimal settlementHoursMax;
    /** 精算単位（分。#828）。NULL=丸めなし。 */
    @Positive(message = "error.contract.settlementUnitInvalid")
    @Max(value = 1440, message = "error.contract.settlementUnitInvalid")
    private Integer settlementUnitMinutes;
    /** 精算方式（上下割／中間割／直接指定。#858。未送信は旧値保持、未設定の新規は上下割） */
    @Size(max = 20, message = "error.contract.validation.settlementMethodTooLong")
    private String settlementMethod;
    /** 超過単価（円/h。直接指定時の売単価側。#858） */
    @Digits(integer = 10, fraction = 0, message = "error.contract.validation.directUnitPriceDigits")
    private BigDecimal overUnitPrice;
    /** 控除単価（円/h。直接指定時の売単価側。#858） */
    @Digits(integer = 10, fraction = 0, message = "error.contract.validation.directUnitPriceDigits")
    private BigDecimal underUnitPrice;
    /** 超過単価（円/h。直接指定時の原価側。原価閲覧権限が無い利用者の値は無視する。#858） */
    @Digits(integer = 10, fraction = 0, message = "error.contract.validation.directUnitPriceDigits")
    private BigDecimal costOverUnitPrice;
    /** 控除単価（円/h。直接指定時の原価側。#858） */
    @Digits(integer = 10, fraction = 0, message = "error.contract.validation.directUnitPriceDigits")
    private BigDecimal costUnderUnitPrice;
    private String fractionRule;
    private Integer autoRenew;
    private String status;
    private String remarks;
    private Boolean directCommandFlag;
    private Long salesUserId;
    private String commissionBaseType;

    @DecimalMin(value = "0", message = "error.contract.commissionRateInvalid")
    @DecimalMax(value = "100", message = "error.contract.commissionRateInvalid")
    // t_contract.commission_rate は DECIMAL(5,2)。桁あふれ・丸めを500/黙認にせず入力エラーにする。
    @Digits(integer = 3, fraction = 2, message = "error.contract.commissionRateInvalid")
    private BigDecimal commissionRate;

    private Long renewedFromContractId;
    private Long quotationId;
    /** 検収要否（false=検収不要契約。理由必須）。 */
    private Boolean acceptanceRequired;
    /** 検収不要理由（acceptanceRequired=false時は必須。R3.3）。 */
    private String acceptanceExemptionReason;

    /**
     * 発注コンプライアンス必須明示事項（#723）。BP所属のある要員では稼働開始までに
     * 必須だが、登録・準備中の編集では空欄を許可するためここでは必須にしない。
     * 具体的支払期日はBP会社の支払条件（BpTerms）があれば空欄でよい。
     */
    private LocalDate contractDate;

    /** t_contract.job_description は TEXT。画面入力の上限として2000文字に限る。 */
    @Size(max = 2000, message = "error.contract.validation.jobDescriptionTooLong")
    private String jobDescription;

    /** t_contract.work_location は VARCHAR(255)。 */
    @Size(max = 255, message = "error.contract.validation.workLocationTooLong")
    private String workLocation;

    private LocalDate inspectionDueDate;

    private LocalDate paymentDueDate;

    /** t_contract.payment_method は VARCHAR(100)。 */
    @Size(max = 100, message = "error.contract.validation.paymentMethodTooLong")
    private String paymentMethod;

    /** 更新対象としてクライアントが読み取った契約行の版番号。 */
    @NotNull(groups = Update.class, message = "error.contract.validation.versionRequired")
    @PositiveOrZero(groups = Update.class, message = "error.contract.validation.versionRequired")
    private Integer version;

    /**
     * Jackson が setter を呼んだ ALWAYS フィールド（キー出現＝明示 null もクリア可）。
     * 未出現キーはここに入らない。
     */
    @JsonIgnore
    private final Set<String> presentAlwaysFields = new HashSet<>();

    public void setEndDate(LocalDate endDate) {
        this.endDate = endDate;
        presentAlwaysFields.add("endDate");
    }

    public void setSettlementHoursMin(BigDecimal settlementHoursMin) {
        this.settlementHoursMin = settlementHoursMin;
        presentAlwaysFields.add("settlementHoursMin");
    }

    public void setSettlementHoursMax(BigDecimal settlementHoursMax) {
        this.settlementHoursMax = settlementHoursMax;
        presentAlwaysFields.add("settlementHoursMax");
    }

    public void setSettlementUnitMinutes(Integer settlementUnitMinutes) {
        this.settlementUnitMinutes = settlementUnitMinutes;
        presentAlwaysFields.add("settlementUnitMinutes");
    }

    public void setOverUnitPrice(BigDecimal overUnitPrice) {
        this.overUnitPrice = overUnitPrice;
        presentAlwaysFields.add("overUnitPrice");
    }

    public void setUnderUnitPrice(BigDecimal underUnitPrice) {
        this.underUnitPrice = underUnitPrice;
        presentAlwaysFields.add("underUnitPrice");
    }

    public void setCostOverUnitPrice(BigDecimal costOverUnitPrice) {
        this.costOverUnitPrice = costOverUnitPrice;
        presentAlwaysFields.add("costOverUnitPrice");
    }

    public void setCostUnderUnitPrice(BigDecimal costUnderUnitPrice) {
        this.costUnderUnitPrice = costUnderUnitPrice;
        presentAlwaysFields.add("costUnderUnitPrice");
    }

    public void setFractionRule(String fractionRule) {
        this.fractionRule = fractionRule;
        presentAlwaysFields.add("fractionRule");
    }

    public void setSalesUserId(Long salesUserId) {
        this.salesUserId = salesUserId;
        presentAlwaysFields.add("salesUserId");
    }

    public void setCommissionBaseType(String commissionBaseType) {
        this.commissionBaseType = commissionBaseType;
        presentAlwaysFields.add("commissionBaseType");
    }

    public void setCommissionRate(BigDecimal commissionRate) {
        this.commissionRate = commissionRate;
        presentAlwaysFields.add("commissionRate");
    }

    public void setAcceptanceExemptionReason(String acceptanceExemptionReason) {
        this.acceptanceExemptionReason = acceptanceExemptionReason;
        presentAlwaysFields.add("acceptanceExemptionReason");
    }

    public void setContractDate(LocalDate contractDate) {
        this.contractDate = contractDate;
        presentAlwaysFields.add("contractDate");
    }

    public void setJobDescription(String jobDescription) {
        this.jobDescription = jobDescription;
        presentAlwaysFields.add("jobDescription");
    }

    public void setWorkLocation(String workLocation) {
        this.workLocation = workLocation;
        presentAlwaysFields.add("workLocation");
    }

    public void setInspectionDueDate(LocalDate inspectionDueDate) {
        this.inspectionDueDate = inspectionDueDate;
        presentAlwaysFields.add("inspectionDueDate");
    }

    public void setPaymentDueDate(LocalDate paymentDueDate) {
        this.paymentDueDate = paymentDueDate;
        presentAlwaysFields.add("paymentDueDate");
    }

    public void setPaymentMethod(String paymentMethod) {
        this.paymentMethod = paymentMethod;
        presentAlwaysFields.add("paymentMethod");
    }

    /** JSON に出現した ALWAYS フィールド名（変更不可ビュー）。 */
    @JsonIgnore
    public Set<String> getPresentAlwaysFields() {
        return Collections.unmodifiableSet(presentAlwaysFields);
    }

    @AssertTrue(message = "error.contract.endDateInvalid")
    public boolean isDateRangeValid() {
        return startDate == null || endDate == null || !endDate.isBefore(startDate);
    }

    @AssertTrue(message = "error.contract.settlementRangeInvalid")
    public boolean isSettlementHoursRangeValid() {
        return settlementHoursMin == null || settlementHoursMax == null
                || settlementHoursMin.compareTo(settlementHoursMax) <= 0;
    }
}
