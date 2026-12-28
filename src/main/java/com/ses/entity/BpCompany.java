package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * BP会社マスタエンティティ
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("m_bp_company")
public class BpCompany extends BaseEntity {

    private Long tenantId;
    private String legalName;
    private String nameKana;
    /** 仮BP冪等生成用の正規化名称。 */
    private String normalizedName;
    private String entityType; // CORPORATE / INDIVIDUAL / FREELANCE / PROVISIONAL
    private String corporateNumber;
    private String invoiceRegistrationNumber;
    /** 適格請求書発行事業者の登録日（#1571）。 */
    private LocalDate invoiceRegDate;
    /** 適格請求書発行事業者の登録取消日（当日以後を未登録扱い、#1571）。 */
    private LocalDate invoiceCancelDate;
    private String capitalBand;
    private String employeeBand;
    private String address;
    private String representative;
    private String status; // ACTIVE / INACTIVE / SUSPENDED / MERGED
    private String suspensionReason;
    private LocalDate suspensionStartDate;
    private LocalDate suspensionEndDate;
    private Long suspensionApprovedBy;
    private Integer rating;
    private Long primarySalesUserId;
    private String complianceApplicability; // FREELANCE_ACT / SUBCOMMITTEE_ACT / EXEMPT / NULL(UNCHECKED)
    private Long applicabilityCheckedBy;
    private LocalDateTime applicabilityCheckedAt;
    private String applicabilityNote;
    /** 基本契約の名称（#858 項目7。BP注文書の基本契約行に差し込む） */
    private String basicContractName;
    /** 基本契約の締結日（#858 項目7） */
    private LocalDate basicContractDate;

    @Version
    private Integer version;

    @TableField(fill = FieldFill.INSERT)
    private Long createdBy;
}
