package com.ses.dto.project;

import lombok.Data;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import com.ses.entity.ProjectSkill;

/**
 * 案件登録・更新 payload。バリデーション文言は message key で持ち、
 * 項目別メッセージとして利用者の locale で表示する（#279）。
 */
@Data
public class ProjectSaveDto {
    private Long id;
    
    /** t_project.project_name は VARCHAR(200)。超過を500にせず400で返す（#523）。 */
    @NotBlank(message = "error.project.nameRequired")
    @Size(max = 200, message = "error.project.validation.projectNameTooLong")
    private String projectName;

    @NotNull(message = "error.project.validation.customerRequired")
    private Long customerId;

    private String commercialFlow;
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
    private String workLocation;
    private String remoteType;
    private LocalDate startDate;
    private LocalDate endDate;
    private String status;
    private String priority;
    private String remarks;
    
    private List<ProjectSkill> skills;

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
