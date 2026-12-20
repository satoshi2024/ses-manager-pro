package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 見積エンティティ。
 */
@Data
@TableName("t_quotation")
public class Quotation {
    @TableId(type = IdType.AUTO)
    private Long id;

    private String quotationNo;

    @NotNull(message = "顧客は必須です")
    private Long customerId;

    // 任意項目は編集で空にした場合にNULLで保存できるようALWAYSにする（#180）。
    // 未送信項目は presentAlwaysFields で区別し、サービス側で既存値補完する（部分更新で黙って消さない）。
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long projectId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long engineerId;
    /** 任意紐付け（参照のみ）。 */
    private Long proposalId;

    @NotBlank(message = "件名は必須です")
    private String title;

    @NotNull(message = "単価は必須です")
    @PositiveOrZero(message = "単価は0以上で入力してください")
    private BigDecimal unitPrice;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private BigDecimal settlementHoursMin;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private BigDecimal settlementHoursMax;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate validUntil;

    /** '下書き','提出済','受注','失注' */
    private String status;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String remarks;

    /** 商機からの変換元ID */
    private Long sourceOpportunityId;

    @TableField(fill = FieldFill.INSERT)
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;

    @TableLogic
    private Integer deletedFlag;
    /** 発行時点の発行者snapshot（IssuerSnapshot JSON。#823。再発行でも当時の値を使う） */
    private String issuerSnapshotJson;

    /**
     * JSON／呼出元で明示的に出現した ALWAYS フィールド名（Engineer と同じ方式）。
     * Bean プロパティにすると BeanUtils.copyProperties が変更不可ビューを
     * コピー先へ入れ、その後の markPresent の add で
     * UnsupportedOperationException になるため setter は生成しない。
     * 項目を空にしたい場合は setter を使うこと（出現記録は setter 経由のみ）。
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @TableField(exist = false)
    @lombok.EqualsAndHashCode.Exclude
    @lombok.Setter(lombok.AccessLevel.NONE)
    private Set<String> presentAlwaysFields = new HashSet<>();

    @com.fasterxml.jackson.annotation.JsonIgnore
    public Set<String> getPresentAlwaysFields() {
        return presentAlwaysFields == null ? Set.of() : Collections.unmodifiableSet(presentAlwaysFields);
    }

    /**
     * 出現記録を差し替える（DTO 側の出現記録で上書きする用途）。
     * 項目を空にする場合は setter を使うこと（出現記録は setter 経由のみ）。
     */
    public void resetPresentAlwaysFields(Collection<String> fields) {
        presentAlwaysFields = fields == null ? new HashSet<>() : new HashSet<>(fields);
    }

    public void setProjectId(Long projectId) {
        this.projectId = projectId;
        markPresent("projectId");
    }

    public void setEngineerId(Long engineerId) {
        this.engineerId = engineerId;
        markPresent("engineerId");
    }

    public void setSettlementHoursMin(BigDecimal settlementHoursMin) {
        this.settlementHoursMin = settlementHoursMin;
        markPresent("settlementHoursMin");
    }

    public void setSettlementHoursMax(BigDecimal settlementHoursMax) {
        this.settlementHoursMax = settlementHoursMax;
        markPresent("settlementHoursMax");
    }

    public void setValidUntil(LocalDate validUntil) {
        this.validUntil = validUntil;
        markPresent("validUntil");
    }

    public void setRemarks(String remarks) {
        this.remarks = remarks;
        markPresent("remarks");
    }

    private void markPresent(String field) {
        if (presentAlwaysFields == null) {
            presentAlwaysFields = new HashSet<>();
        }
        presentAlwaysFields.add(field);
    }
}
