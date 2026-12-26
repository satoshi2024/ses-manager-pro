package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.ses.common.base.BaseEntity;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.AccessLevel;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.Setter;
import lombok.ToString;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;

/**
 * 案件ポジション（募集枠）。
 *
 * <p>状態機械: 募集中 → 候補選定 / 取消、候補選定 → 充足 / 保留 / 取消、
 * 充足 → 募集中（欠員発生）、保留 / 取消 → 募集中（design §5.4）。
 * {@code end_date IS NULL} はopen end（計画window末まで）。
 */
@Data
@EqualsAndHashCode(callSuper = true, exclude = "presentAlwaysFields")
@ToString(callSuper = true, exclude = "presentAlwaysFields")
@TableName("t_project_position")
public class ProjectPosition extends BaseEntity {

    public static final String STATUS_RECRUITING = "募集中";
    public static final String STATUS_CANDIDATE = "候補選定";
    public static final String STATUS_FILLED = "充足";
    public static final String STATUS_HOLD = "保留";
    public static final String STATUS_CANCELLED = "取消";

    /** 案件ID（APIではパスから設定されるためentity側では必須検証しない） */
    private Long projectId;

    /** ポジション番号（案件内一意） */
    @NotBlank(message = "error.staffing.validation.positionNoRequired")
    @Size(max = 50, message = "error.staffing.validation.positionNoTooLong")
    private String positionNo;

    /** 役割名 */
    @NotBlank(message = "error.staffing.validation.roleNameRequired")
    @Size(max = 200, message = "error.staffing.validation.roleNameTooLong")
    private String roleName;

    /** 募集人数 */
    @NotNull(message = "error.staffing.validation.requiredCountRequired")
    @Positive(message = "error.project.validation.requiredCountPositive")
    private Integer requiredCount;

    /** 必須/歓迎skillのJSON配列（例: ["Java","Spring"]）。明示nullでクリア可（#1165）。 */
    @Setter(AccessLevel.NONE)
    @TableField(updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.ALWAYS)
    @Size(max = 2000, message = "error.staffing.validation.skillsJsonTooLong")
    private String skillsJson;

    /** 単価帯下限（円/月）。明示nullでクリア可（#1166）。 */
    @Setter(AccessLevel.NONE)
    @TableField(updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.ALWAYS)
    @PositiveOrZero(message = "error.project.validation.unitPriceMinNegative")
    @Digits(integer = 10, fraction = 0, message = "error.project.validation.unitPriceMinDigits")
    private BigDecimal unitPriceMin;

    /** 単価帯上限（円/月）。明示nullでクリア可（#1166）。 */
    @Setter(AccessLevel.NONE)
    @TableField(updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.ALWAYS)
    @PositiveOrZero(message = "error.project.validation.unitPriceMaxNegative")
    @Digits(integer = 10, fraction = 0, message = "error.project.validation.unitPriceMaxDigits")
    private BigDecimal unitPriceMax;

    /** 開始日（inclusive） */
    private LocalDate startDate;

    /** 終了日（inclusive・NULL=open end: 計画window末まで） */
    @Setter(AccessLevel.NONE)
    @TableField(updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.ALWAYS)
    private LocalDate endDate;

    /**
     * JSON に出現した ALWAYS フィールド名（CON-01）。
     * setter 経由でキー出現を記録し、未出現はサービス側で既存値で補完する。
     */
    @JsonIgnore
    @TableField(exist = false)
    private final Set<String> presentAlwaysFields = new HashSet<>();

    /** 勤務地（VARCHAR(255)） */
    @Size(max = 255, message = "error.staffing.validation.locationTooLong")
    private String location;

    /** 想定稼働率(%) */
    @NotNull(message = "error.staffing.validation.percentRequired")
    @DecimalMin(value = "0.01", message = "error.staffing.validation.percentTooSmall")
    @DecimalMax(value = "100", message = "error.staffing.validation.percentTooLarge")
    private BigDecimal allocationPercent;

    /** 優先度（VARCHAR(20)） */
    @Size(max = 20, message = "error.staffing.validation.priorityTooLong")
    private String priority;

    /** 状態（serviceの状態機械が管理するためentity側では必須検証しない。status VARCHAR(20)超過は400。#1445） */
    @Size(max = 20, message = "error.staffing.validation.statusTooLong")
    private String status;

    /** 楽観ロック */
    @Version
    private Integer version;

    /**
     * endDate の setter。Jackson / MyBatis が呼んだ時点で「payload 出現」とみなす（明示 null もクリア可）。
     */
    public void setEndDate(LocalDate endDate) {
        this.endDate = endDate;
        presentAlwaysFields.add("endDate");
    }

    public void setSkillsJson(String skillsJson) {
        this.skillsJson = skillsJson;
        presentAlwaysFields.add("skillsJson");
    }

    public void setUnitPriceMin(BigDecimal unitPriceMin) {
        this.unitPriceMin = unitPriceMin;
        presentAlwaysFields.add("unitPriceMin");
    }

    public void setUnitPriceMax(BigDecimal unitPriceMax) {
        this.unitPriceMax = unitPriceMax;
        presentAlwaysFields.add("unitPriceMax");
    }

    @AssertTrue(message = "error.project.validation.unitPriceRange")
    public boolean isUnitPriceRangeValid() {
        return unitPriceMin == null || unitPriceMax == null
                || unitPriceMin.compareTo(unitPriceMax) <= 0;
    }

    @AssertTrue(message = "error.staffing.validation.dateRange")
    public boolean isDateRangeValid() {
        return startDate == null || endDate == null || !endDate.isBefore(startDate);
    }
}
