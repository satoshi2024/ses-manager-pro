package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.*;

import java.time.LocalDate;

/**
 * 外部要員在庫エンティティ
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_bp_availability")
public class BpAvailability extends BaseEntity {

    private String tenantId;

    /** 外部要員在庫を内部要員へ昇格する際の法人境界。 */
    private Long legalEntityId;
    private String initialName;
    private String bpCompany;
    private Long bpCompanyId;
    private String skillsJson;
    private Long unitPrice;
    private LocalDate availableFrom;
    private Integer experienceYears;
    private String status;
    private Long promotedEngineerId;
    private String remarks;

    /** 編集・要員化の競合検知用バージョン（#1690）。全ての業務更新で +1 する。 */
    @Version
    private Integer version;

    @TableField(fill = FieldFill.INSERT)
    private Long createdBy;

    /**
     * 編集モーダルで空にできる項目について、JSON に明示的に現れた項目名を記録する。
     * 未送信（部分更新）と明示的な null（クリア）を区別するため（Engineer と同じ方式）。
     * Bean プロパティとして露出しないよう JsonIgnore + Setter なしにする。
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @TableField(exist = false)
    @EqualsAndHashCode.Exclude
    @Setter(AccessLevel.NONE)
    @Builder.Default
    private java.util.Set<String> presentAlwaysFields = new java.util.HashSet<>();

    private void markPresent(String field) {
        if (presentAlwaysFields == null) {
            presentAlwaysFields = new java.util.HashSet<>();
        }
        presentAlwaysFields.add(field);
    }

    /** 明示的に出現した項目名（変更不可ビュー）。 */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public java.util.Set<String> getPresentAlwaysFields() {
        return presentAlwaysFields == null ? java.util.Set.of()
                : java.util.Collections.unmodifiableSet(presentAlwaysFields);
    }

    public void setBpCompany(String bpCompany) {
        this.bpCompany = bpCompany;
        markPresent("bpCompany");
    }

    public void setBpCompanyId(Long bpCompanyId) {
        this.bpCompanyId = bpCompanyId;
        markPresent("bpCompanyId");
    }

    public void setSkillsJson(String skillsJson) {
        this.skillsJson = skillsJson;
        markPresent("skillsJson");
    }

    public void setUnitPrice(Long unitPrice) {
        this.unitPrice = unitPrice;
        markPresent("unitPrice");
    }

    public void setAvailableFrom(LocalDate availableFrom) {
        this.availableFrom = availableFrom;
        markPresent("availableFrom");
    }

    public void setExperienceYears(Integer experienceYears) {
        this.experienceYears = experienceYears;
        markPresent("experienceYears");
    }

    public void setRemarks(String remarks) {
        this.remarks = remarks;
        markPresent("remarks");
    }
}
