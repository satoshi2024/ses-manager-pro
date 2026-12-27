package com.ses.dto.dispatch;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * マージン率等の情報提供（#1027）の入出力DTO。
 * 出力（HTML・PDF・CSV）には個人名・派遣先名・個人の賃金を入れないため、
 * snapshot側のDTOにもそれらを持たせない。
 */
public final class DispatchMarginDtos {

    private DispatchMarginDtos() {
    }

    /** 賃金月次の手入力・編集。 */
    @Data
    public static class WageSaveRequest {
        @NotNull(message = "dispatchMargin.validation.engineerRequired")
        private Long engineerId;
        private Long contractId;
        @NotBlank(message = "dispatchMargin.validation.monthRequired")
        @Pattern(regexp = "\\d{4}-(0[1-9]|1[0-2])", message = "dispatchMargin.validation.monthFormat")
        private String targetMonth;
        @NotNull(message = "dispatchMargin.validation.wageRequired")
        @DecimalMin(value = "0", message = "dispatchMargin.validation.wageMin")
        // DBのDECIMAL(14,2)とCSV取込の上限に合わせ、超えたら500でなく入力エラーにする（#1117）。
        @DecimalMax(value = "999999999999.99", message = "dispatchMargin.validation.wageMax")
        @Digits(integer = 12, fraction = 2, message = "dispatchMargin.validation.wageMax")
        private BigDecimal wageAmount;
        @NotNull(message = "dispatchMargin.validation.hoursRequired")
        @DecimalMin(value = "0", message = "dispatchMargin.validation.hoursMin")
        // DBのDECIMAL(10,2)に合わせ、超えたら500でなく入力エラーにする（#1117同型）。
        @DecimalMax(value = "99999999.99", message = "dispatchMargin.validation.hoursMax")
        @Digits(integer = 8, fraction = 2, message = "dispatchMargin.validation.hoursMax")
        private BigDecimal laborHours;
        @Size(max = 2000, message = "dispatchMargin.validation.noteTooLong")
        private String note;
        private Integer version;
    }

    /** 賃金月次の一覧行（要員名は画面表示用。公開出力には使わない）。 */
    @Data
    public static class WageDto {
        private Long id;
        private Long engineerId;
        private String engineerName;
        private Long contractId;
        private String targetMonth;
        private BigDecimal wageAmount;
        private BigDecimal laborHours;
        private String source;
        private String note;
        private Integer version;
    }

    /** CSV取込の行ごとの誤り。 */
    @Data
    public static class CsvRowError {
        private int line;
        private String message;
        public CsvRowError(int line, String message) {
            this.line = line;
            this.message = message;
        }
    }

    /** CSV取込の結果。1行でも誤りがあれば全部入れず imported は0。 */
    @Data
    public static class CsvImportResult {
        private boolean success;
        private int inserted;
        private int updated;
        private int unchanged;
        private List<CsvRowError> errors = List.of();
    }

    /** 賃金の無い人・月（確定を止める理由。誰の何月か分かる形で出す）。 */
    @Data
    public static class MissingWage {
        private Long engineerId;
        private String engineerName;
        private String targetMonth;
    }

    /** 実績の未確定の月（確定を止める理由）。 */
    @Data
    public static class UnconfirmedRecord {
        private Long engineerId;
        private String engineerName;
        private String targetMonth;
        private String status;
    }

    /** 派遣元事業所が決まっていない派遣契約（確定を止める理由）。 */
    @Data
    public static class UnassignedContract {
        private Long contractId;
        private String engineerName;
        private String customerName;
    }

    /** 集計の途中結果と確定可否。 */
    @Data
    public static class SummaryDto {
        private Long dispatchOfficeId;
        private String officeName;
        private Integer fiscalYear;
        private String periodStartMonth;
        private String periodEndMonth;
        private boolean noResult;
        private int workerCount;
        private LocalDate workerCountAsOf;
        private String workerCountBasis;
        /** 集計の母集団の人数（2人以下なら確定前に注意を出す）。 */
        private int populationWorkerCount;
        private boolean smallPopulationWarning;
        private int clientCount;
        private BigDecimal feeTotal;
        private BigDecimal wageTotal;
        private BigDecimal laborHoursTotal;
        private BigDecimal wageHoursTotal;
        private Long feeAverage;
        private Long wageAverage;
        private BigDecimal marginRate;
        private boolean feeTaxIncluded;
        private BigDecimal feeTaxRatePercent;
        private List<MissingWage> missingWages = List.of();
        private List<UnconfirmedRecord> unconfirmedRecords = List.of();
        private List<UnassignedContract> unassignedContracts = List.of();
        private boolean confirmable;
        /** 現在の労使協定（確定画面への初期値。無ければnull）。 */
        private Long suggestedLaborAgreementId;
        private String suggestedAgreementScope;
        private LocalDate suggestedAgreementValidTo;
    }

    /** 確定の入力（説明文は確定snapshotへ固定する）。 */
    @Data
    public static class ConfirmRequest {
        @NotNull(message = "dispatchMargin.validation.officeRequired")
        private Long dispatchOfficeId;
        @NotNull(message = "dispatchMargin.validation.fiscalYearRequired")
        @Min(value = 2000, message = "dispatchMargin.error.fiscalYearRange")
        @Max(value = 2100, message = "dispatchMargin.error.fiscalYearRange")
        private Integer fiscalYear;
        /** LATEST / JUNE1。 */
        private String workerCountBasis;
        private Long laborAgreementId;
        private Boolean agreementFlag;
        @Size(max = 10000, message = "dispatchMargin.validation.textTooLong")
        private String agreementScope;
        private LocalDate agreementValidTo;
        @Size(max = 10000, message = "dispatchMargin.validation.textTooLong")
        private String trainingContent;
        @Size(max = 10000, message = "dispatchMargin.validation.textTooLong")
        private String consultationContact;
        @Size(max = 10000, message = "dispatchMargin.validation.textTooLong")
        private String otherNote;
    }

    /** 公開の記録の入力（#1523）。 */
    @Data
    public static class PublicationRequest {
        /** COMPANY_SITE / JINZAI_SERVICE_SITE / OTHER。 */
        @NotNull(message = "dispatchMargin.validation.placeTypeRequired")
        @Pattern(regexp = "COMPANY_SITE|JINZAI_SERVICE_SITE|OTHER",
                message = "dispatchMargin.validation.placeTypeRequired")
        private String placeType;
        @NotNull(message = "dispatchMargin.validation.publishedDateRequired")
        private LocalDate publishedDate;
        @Size(max = 1000, message = "dispatchMargin.validation.urlTooLong")
        private String publishedUrl;
        /** 確定snapshotの版。画面を開いた後に誰かが公開の記録を変えていたら断る。 */
        @NotNull(message = "dispatchMargin.validation.versionRequired")
        private Integer version;
    }

    /** 公開の記録1件の表示用（#1523）。 */
    @Data
    public static class PublicationDto {
        private Long id;
        private String placeType;
        private LocalDate publishedDate;
        private String publishedUrl;
        private String publishedByName;
    }

    /** 確定snapshotの表示用（変更・出し直しの知らせを含む）。 */
    @Data
    public static class SnapshotDto {
        private Long id;
        private Long dispatchOfficeId;
        private String officeName;
        private Integer fiscalYear;
        private String periodStartMonth;
        private String periodEndMonth;
        private Integer versionNo;
        private boolean noResult;
        private Integer workerCount;
        private LocalDate workerCountAsOf;
        private String workerCountBasis;
        private Integer clientCount;
        private Long feeAverage;
        private Long wageAverage;
        private BigDecimal marginRate;
        private boolean feeTaxIncluded;
        private BigDecimal feeTaxRatePercent;
        private Long laborAgreementId;
        private boolean agreementFlag;
        private String agreementScope;
        private LocalDate agreementValidTo;
        private String trainingContent;
        private String consultationContact;
        private String otherNote;
        private String confirmedByName;
        private String confirmedAt;
        /** 公開の記録（公開した日の順）。 */
        private List<PublicationDto> publications;
        private Integer version;
        /** 確定後に元の数字が変わっているか。 */
        private boolean sourceChanged;
        /** 協定の期限が変わって出し直しが要るか。 */
        private boolean republishNeeded;
    }
}
