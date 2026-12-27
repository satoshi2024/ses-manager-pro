package com.ses.dto.document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 文書詳細情報DTO。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DocumentDetailDTO {
    private Long id;
    private String tenantId;
    private String documentType;
    private String documentTypeName;
    private String documentNo;
    private String title;
    private String counterpartyType;
    private Long counterpartyId;
    private String counterpartyNameSnapshot;
    private LocalDate transactionDate;
    private BigDecimal amount;
    private String currency;
    private String direction;
    private String status;
    private LocalDate retentionUntil;
    /** 保存期間の起算ルール（m_document_type.retention_start_rule。確定済みで期限が空のときの案内表示用。#1534）。 */
    private String retentionStartRule;
    /** 保存年数（m_document_type.retention_years。確定済みで期限が空のときの案内表示用。#1534）。 */
    private Integer retentionYears;
    private Integer legalHoldFlag;
    /** サーバーの今日。廃棄申請可否の表示判定用（端末時計に依存しない。#1470）。 */
    private LocalDate serverToday;
    /** 閲覧者が法的ホールド・廃棄申請を操作できるか（#1507）。 */
    private boolean operable;
    /** 最新の廃棄申請とその状態（申請が無ければnull）。 */
    private Long disposalRequestId;
    private String disposalRequestStatus;
    private Long version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    private List<DocumentVersionDTO> versions;
    private List<DocumentLinkDTO> links;
}
