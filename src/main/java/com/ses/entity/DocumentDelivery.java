package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 法定帳票の交付・受領確認履歴。交付ごとに行を追加し、過去のsnapshotを上書きしない。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_document_delivery")
public class DocumentDelivery extends BaseEntity {

    private String tenantId;
    private Long contractId;
    /** 交付先の派遣労働者（雇入れ時の明示書は契約なしでも作るため、#1026）。 */
    private Long engineerId;
    /** 交付先の候補者（内定時の労働条件通知書、#1258。要員へ結び付けると engineer_id も入る）。 */
    private Long candidateId;
    /** 労働条件通知書の元になった台帳の版（#1258）。 */
    private Long laborConditionId;
    /** 労働条件通知書の用紙（GENERAL / DISPATCH、#1258）。 */
    private String noticeForm;
    private Long documentId;
    private String documentType;
    private String templateVersion;
    private LocalDate effectiveFrom;
    private LocalDate effectiveTo;
    private String snapshotHash;
    private Long recipientContactId;
    private String recipientNameSnapshot;
    private String recipientEmailSnapshot;
    private String deliveryMethod;
    /** 就業条件明示書をFAX・メールで渡すときの本人希望の確認（#1024。1=確認済み）。 */
    private Integer recipientWishConfirmedFlag;
    /** 本人の希望を確認した日（#1024）。 */
    private LocalDate recipientWishConfirmedDate;
    private String deliveryStatus;
    private LocalDateTime deliveredAt;
    private LocalDateTime confirmedAt;
    private String confirmationNote;
    private String idempotencyKey;
    private Long mappingVersionId;
    private String mappingVersion;
    private String mappingHash;
    private String reviewPolicyHash;
    private LocalDateTime gateEvaluatedAt;
    private String gateSnapshotHash;
    private Long profileSnapshotId;
    private String profileSnapshotHash;
    private Long workerSnapshotId;
    private String workerSnapshotHash;
    private Long workplaceId;
    private String renderInputHash;
    private String recipientDisplaySnapshotHash;
    private String companyConfigSnapshotHash;
    private String fieldMaskPolicyHash;
    private String renderEngineVersion;
    private String renditionGroupId;
    private Long fullDocumentVersionId;
    private String fullDocumentSha256;
    private Long maskDocumentVersionId;
    private String maskDocumentSha256;
    private Long limitedDocumentVersionId;
    private String limitedDocumentSha256;
    private String deliveryBusinessKey;
    private String generationState;
    /** 台帳の有効な記録と就業実績の内容hash（#1023。台帳以外はNULL）。 */
    private String ledgerContentHash;
    /** 台帳の保存期限（確定して保管した時点の計算値、#1023）。 */
    private java.time.LocalDate ledgerRetentionDueDate;

    @Version
    private Integer version;
}
