package com.ses.dto.dispatch;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PastOrPresent;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 事業報告書（様式第11号）の集計・確定・期限のDTO（#1028）。 */
public final class DispatchAnnualReportDtos {

    private DispatchAnnualReportDtos() {
    }

    /** 元の一覧の1件（数えた契約・人・記録）。 */
    @Data
    public static class SourceItem {
        private String type;
        private Long id;
        private String label;
        private String detail;

        public SourceItem() {
        }

        public SourceItem(String type, Long id, String label, String detail) {
            this.type = type;
            this.id = id;
            this.label = label;
            this.detail = detail;
        }
    }

    /** 面・欄番号付きの1欄。計算値と手修正を並べて持つ。 */
    @Data
    public static class Cell {
        private int face;
        private String fieldKey;
        private String label;
        /** 表示する値（手修正があれば手修正の値）。 */
        private String value;
        private String unit;
        /** 計算した値（手修正と並べて見せる）。 */
        private String computedValue;
        private String adjustedValue;
        private String adjustmentReason;
        private List<SourceItem> sourceItems = new ArrayList<>();

        /** 元の一覧の件数。snapshotのJSONから読むときは受け取らない（件数は一覧から数える）。 */
        @JsonProperty(access = JsonProperty.Access.READ_ONLY)
        public int getSourceCount() {
            return sourceItems == null ? 0 : sourceItems.size();
        }
    }

    /** 面ごとの表。 */
    @Data
    public static class FaceTable {
        private int face;
        private String title;
        private List<Cell> cells = new ArrayList<>();
    }

    /** 数えられないものの不足（推測で埋めず先に出す）。 */
    @Data
    public static class Missing {
        private String kind;
        private String label;
        private String detail;
        private Long engineerId;
        private Long contractId;
        private String targetMonth;

        public Missing() {
        }

        public Missing(String kind, String label, String detail) {
            this.kind = kind;
            this.label = label;
            this.detail = detail;
        }
    }

    /** 年8時間に足りない人（1年以上の見込み）。 */
    @Data
    public static class TrainingShortfall {
        private Long engineerId;
        private String engineerName;
        private BigDecimal careerTrainingHours;
        private String note;
    }

    /** 年3報告の期限と提出記録。 */
    @Data
    public static class Deadline {
        private String reportKind;
        private String label;
        private LocalDate deadline;
        private boolean submitted;
        private LocalDate submittedDate;
        private String receiptNumber;
        private String note;
    }

    /** 関係派遣先（様式第12号-2）の集計。 */
    @Data
    public static class RelatedClient {
        private BigDecimal totalHours = BigDecimal.ZERO;
        private BigDecimal relatedHours = BigDecimal.ZERO;
        private BigDecimal excludedRetireeHours = BigDecimal.ZERO;
        private BigDecimal ratioPercent;
        private boolean overLimit;
        private List<CustomerHours> customers = new ArrayList<>();
    }

    /** 派遣先ごとの労働時間。 */
    @Data
    public static class CustomerHours {
        private Long customerId;
        private String customerName;
        private boolean related;
        private BigDecimal hours = BigDecimal.ZERO;
    }

    /** 手修正（理由付き）。 */
    @Data
    public static class Adjustment {
        @NotBlank(message = "dispatchReport.validation.fieldKeyRequired")
        private String fieldKey;
        @NotBlank(message = "dispatchReport.validation.adjustmentValueRequired")
        private String value;
        @NotBlank(message = "dispatchReport.validation.adjustmentReasonRequired")
        private String reason;
    }

    /** 集計結果。 */
    @Data
    public static class Summary {
        private Long dispatchOfficeId;
        private String officeName;
        private int fiscalYear;
        private int formYear;
        private LocalDate periodStartDate;
        private LocalDate periodEndDate;
        private LocalDate june1AsOfDate;
        private boolean noResult;
        private String noResultLabel;
        private boolean agreementValidOnJune1;
        private String agreementAttachmentNote;
        private List<FaceTable> faces = new ArrayList<>();
        private List<Missing> missing = new ArrayList<>();
        private List<TrainingShortfall> trainingShortfalls = new ArrayList<>();
        private List<Deadline> deadlines = new ArrayList<>();
        private RelatedClient relatedClient = new RelatedClient();
        private Map<String, String> manual = new LinkedHashMap<>();
        private List<Adjustment> adjustments = new ArrayList<>();
        private boolean confirmable;
        /** 下書きの版（下書きが無ければnull）。保存・確定のときにversionとして送り返す。 */
        private Integer draftVersion;
        private String transcriptionNote;
    }

    /** 下書き保存・確定の入力。 */
    @Data
    public static class SaveRequest {
        @NotNull(message = "dispatchReport.validation.officeRequired")
        private Long dispatchOfficeId;
        @NotNull(message = "dispatchReport.validation.fiscalYearRequired")
        @Min(value = 2000, message = "dispatchReport.error.fiscalYearRange")
        @Max(value = 2100, message = "dispatchReport.error.fiscalYearRange")
        private Integer fiscalYear;
        private Map<String, String> manual = new LinkedHashMap<>();
        private List<Adjustment> adjustments = new ArrayList<>();
        /** 画面を開いたときの下書きの版。下書きがあるのに合わなければ409。 */
        private Integer version;
    }

    /** 確定snapshotの表示。 */
    @Data
    public static class Snapshot {
        private Long id;
        private Long dispatchOfficeId;
        private String officeName;
        private int fiscalYear;
        private int formYear;
        private int versionNo;
        private boolean noResult;
        private LocalDate periodStartDate;
        private LocalDate periodEndDate;
        private LocalDate june1AsOfDate;
        private LocalDate deadlineDate;
        private String confirmedByName;
        private String confirmedAt;
        private boolean sourceChanged;
        private List<FaceTable> faces = new ArrayList<>();
    }

    /** 提出記録の入力。提出済みは人が日付と受付番号を入れる。 */
    @Data
    public static class SubmissionRequest {
        @NotNull(message = "dispatchReport.validation.officeRequired")
        private Long dispatchOfficeId;
        @NotNull(message = "dispatchReport.validation.fiscalYearRequired")
        @Min(value = 2000, message = "dispatchReport.error.fiscalYearRange")
        @Max(value = 2100, message = "dispatchReport.error.fiscalYearRange")
        private Integer fiscalYear;
        @NotBlank(message = "dispatchReport.validation.reportKindRequired")
        private String reportKind;
        @NotNull(message = "dispatchReport.validation.submittedDateRequired")
        @PastOrPresent(message = "dispatchReport.error.submittedDateFuture")
        private LocalDate submittedDate;
        @NotBlank(message = "dispatchReport.validation.receiptNumberRequired")
        private String receiptNumber;
        private String note;
    }

    /** 関係派遣先の印の付け替え。 */
    @Data
    public static class RelatedFlagRequest {
        @NotNull(message = "dispatchReport.validation.relatedFlagRequired")
        private Boolean related;
    }

    /** 業務分類の選択肢と、分類の無い派遣契約の一覧。 */
    @Data
    public static class ClassificationOptions {
        private int formYear;
        private List<ClassificationOption> options = new ArrayList<>();
        private List<SourceItem> unclassifiedContracts = new ArrayList<>();
    }

    @Data
    public static class ClassificationOption {
        private String code;
        private String name;
        private int faceNo;
    }
}
