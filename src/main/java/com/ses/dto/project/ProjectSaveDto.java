package com.ses.dto.project;

import lombok.Data;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import com.ses.entity.ProjectSkill;

/**
 * 案件登録・更新 payload。バリデーション文言は message key で持ち、
 * 項目別メッセージとして利用者の locale で表示する（#279）。
 */
@Data
public class ProjectSaveDto {
    private Long id;

    /**
     * 楽観ロック用バージョン（#854）。新規作成時は不要（サーバ側で無視する）、
     * 更新時は編集画面を開いた時点で読み取った版を必須とする。未送信は400、
     * 現在版との不一致は409（契約 ContractSaveDto と同じ規約）。tenant外案件への
     * 404を先に返すため、必須チェックはDTO検証ではなくサービス側で行う。
     */
    @PositiveOrZero(message = "error.project.validation.versionRequired")
    private Integer version;
    
    /** t_project.project_name は VARCHAR(200)。超過を500にせず400で返す（#523）。 */
    @NotBlank(message = "error.project.nameRequired")
    @Size(max = 200, message = "error.project.validation.projectNameTooLong")
    private String projectName;

    @NotNull(message = "error.project.validation.customerRequired")
    private Long customerId;

    /** t_project.commercial_flow は VARCHAR(50)（#1251）。 */
    @Size(max = 50, message = "error.project.validation.commercialFlowTooLong")
    private String commercialFlow;
    /** t_project.description は TEXT。utf8mb4で1文字最大4byteとして安全側の上限（#1251）。 */
    @Size(max = 16383, message = "error.project.validation.descriptionTooLong")
    private String description;
    /** 募集人数。未入力は可、入力する場合は1名以上（0名・負数は保存しない）。 */
    @Positive(message = "error.project.validation.requiredCountPositive")
    private Integer requiredCount;

    /** 単価下限（円/月）。DB は DECIMAL(10,0) のため桁あふれも入力エラーにする。 */
    @PositiveOrZero(message = "error.project.validation.unitPriceMinNegative")
    @Digits(integer = 10, fraction = 0, message = "error.project.validation.unitPriceMinDigits")
    private BigDecimal unitPriceMin;

    /** 単価上限（円/月）。DB は DECIMAL(10,0) のため桁あふれも入力エラーにする。 */
    @PositiveOrZero(message = "error.project.validation.unitPriceMaxNegative")
    @Digits(integer = 10, fraction = 0, message = "error.project.validation.unitPriceMaxDigits")
    private BigDecimal unitPriceMax;
    /** t_project.work_location は VARCHAR(200)（#1251）。 */
    @Size(max = 200, message = "error.project.validation.workLocationTooLong")
    private String workLocation;
    /** t_project.remote_type は ENUM。許容外（長すぎる文字を含む）は500にせず400（#1251）。 */
    @Pattern(regexp = "フル出社|フルリモート|ハイブリッド",
            message = "error.project.validation.remoteTypeInvalid")
    private String remoteType;
    private LocalDate startDate;
    private LocalDate endDate;
    /** t_project.status は ENUM。許容外は400（#1251）。未指定（null）は従来どおり可。 */
    @Pattern(regexp = "募集中|選考中|充足|クローズ",
            message = "error.project.validation.statusInvalid")
    private String status;
    /** t_project.priority は ENUM。許容外は400（#1251）。 */
    @Pattern(regexp = "通常|急募|高利益",
            message = "error.project.validation.priorityInvalid")
    private String priority;
    /** t_project.remarks は TEXT（#1251）。 */
    @Size(max = 16383, message = "error.project.validation.remarksTooLong")
    private String remarks;
    
    private List<ProjectSkill> skills;

    /**
     * JSON に出現した「空にできる任意項目」名（#524）。未出現は既存値保持、明示 null は NULL 保存。
     * 更新は not_null 戦略で null を飛ばすため、サービスがこの集合を見て列指定で NULL を書く。
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private final Set<String> presentClearableFields = new HashSet<>();

    @com.fasterxml.jackson.annotation.JsonIgnore
    public Set<String> getPresentClearableFields() {
        return Collections.unmodifiableSet(presentClearableFields);
    }

    public void setRequiredCount(Integer requiredCount) {
        this.requiredCount = requiredCount;
        presentClearableFields.add("requiredCount");
    }

    public void setUnitPriceMin(BigDecimal unitPriceMin) {
        this.unitPriceMin = unitPriceMin;
        presentClearableFields.add("unitPriceMin");
    }

    public void setUnitPriceMax(BigDecimal unitPriceMax) {
        this.unitPriceMax = unitPriceMax;
        presentClearableFields.add("unitPriceMax");
    }

    // #1560: 登録・編集画面で入力できるようになった詳細項目も、空欄（明示 null）で消せる
    public void setStartDate(LocalDate startDate) {
        this.startDate = startDate;
        presentClearableFields.add("startDate");
    }

    public void setEndDate(LocalDate endDate) {
        this.endDate = endDate;
        presentClearableFields.add("endDate");
    }

    public void setCommercialFlow(String commercialFlow) {
        this.commercialFlow = commercialFlow;
        presentClearableFields.add("commercialFlow");
    }

    public void setWorkLocation(String workLocation) {
        this.workLocation = workLocation;
        presentClearableFields.add("workLocation");
    }

    public void setPriority(String priority) {
        this.priority = priority;
        presentClearableFields.add("priority");
    }

    public void setDescription(String description) {
        this.description = description;
        presentClearableFields.add("description");
    }

    public void setRemarks(String remarks) {
        this.remarks = remarks;
        presentClearableFields.add("remarks");
    }

    @AssertTrue(message = "error.project.validation.unitPriceRange")
    public boolean isUnitPriceRangeValid() {
        return unitPriceMin == null || unitPriceMax == null
                || unitPriceMin.compareTo(unitPriceMax) <= 0;
    }

    @AssertTrue(message = "error.project.validation.dateRange")
    public boolean isDateRangeValid() {
        return startDate == null || endDate == null || !endDate.isBefore(startDate);
    }
}
