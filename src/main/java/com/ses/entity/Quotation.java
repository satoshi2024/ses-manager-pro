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

    // ===== #825 見積書の取引条件・宛名・担当（V233） =====
    // 発行日・宛名snapshotは固定後に編集しない項目のため ALWAYS にしない
    // （部分更新で null が来ても消えない。設定は提出済遷移／PDF生成の専用経路のみ）。
    /** 発行日（PDF生成時／提出済遷移で未設定なら当日を固定。以後不変） */
    private LocalDate issuedDate;
    /** 提出時点の宛名snapshot（AddresseeSnapshot JSON。提出済遷移で凍結） */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String customerContactSnapshotJson;

    // 以下は任意項目。編集で空にしたら NULL 保存できるよう ALWAYS とし、
    // 未送信は presentAlwaysFields で区別して既存値を保持する（#180 と同じ方式）。
    /** 宛名の顧客担当者ID（任意） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long contactId;
    /** 契約形態（準委任契約（SES）等） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String contractType;
    /** 作業期間開始日 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate workPeriodFrom;
    /** 作業期間終了日 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate workPeriodTo;
    /** 更新条件（以降3か月ごと更新等） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String renewalNote;
    /** 作業場所 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String workLocation;
    /** リモート条件（週2日リモート可等） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String remoteNote;
    /** 支払条件（月末締め翌月末払い等） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String paymentTerms;
    /** 精算単位（分。15等。NULLは未設定） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer settlementUnitMinutes;
    /** 自社担当者（sys_user ID。未設定は発行者profileの担当名） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long salesUserId;

    /** 精算方式（上下割／中間割／直接指定。他値は保存時に400。#858） */
    private String settlementMethod;
    /** 年齢・性別を印字するか（1=出す。既定0=出さない） */
    private Integer showAgeGender;
    /** 期間全体額を印字するか（1=出す。既定0=月額のみ） */
    private Integer showPeriodTotal;

    /**
     * 明細（t_quotation_line。#825）。保存時は送信された明細が正で、親の
     * engineerId/unitPrice/settlementHoursMin/Max は先頭行の写しになる。
     * 未送信（null）の旧クライアント更新は親項目から1行を再生成する。
     */
    @TableField(exist = false)
    private java.util.List<QuotationLine> lines;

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

    public void setContactId(Long contactId) {
        this.contactId = contactId;
        markPresent("contactId");
    }

    public void setContractType(String contractType) {
        this.contractType = contractType;
        markPresent("contractType");
    }

    public void setWorkPeriodFrom(LocalDate workPeriodFrom) {
        this.workPeriodFrom = workPeriodFrom;
        markPresent("workPeriodFrom");
    }

    public void setWorkPeriodTo(LocalDate workPeriodTo) {
        this.workPeriodTo = workPeriodTo;
        markPresent("workPeriodTo");
    }

    public void setRenewalNote(String renewalNote) {
        this.renewalNote = renewalNote;
        markPresent("renewalNote");
    }

    public void setWorkLocation(String workLocation) {
        this.workLocation = workLocation;
        markPresent("workLocation");
    }

    public void setRemoteNote(String remoteNote) {
        this.remoteNote = remoteNote;
        markPresent("remoteNote");
    }

    public void setPaymentTerms(String paymentTerms) {
        this.paymentTerms = paymentTerms;
        markPresent("paymentTerms");
    }

    public void setSettlementUnitMinutes(Integer settlementUnitMinutes) {
        this.settlementUnitMinutes = settlementUnitMinutes;
        markPresent("settlementUnitMinutes");
    }

    public void setSalesUserId(Long salesUserId) {
        this.salesUserId = salesUserId;
        markPresent("salesUserId");
    }

    private void markPresent(String field) {
        if (presentAlwaysFields == null) {
            presentAlwaysFields = new HashSet<>();
        }
        presentAlwaysFields.add(field);
    }
}
