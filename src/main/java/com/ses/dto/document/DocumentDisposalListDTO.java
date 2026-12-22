package com.ses.dto.document;

import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 文書の廃棄申請の一覧の1行（#986）。 */
@Data
public class DocumentDisposalListDTO {
    private Long id;
    private Long documentId;
    private String documentTitle;
    private String documentNo;
    private String documentType;
    private String documentTypeName;
    private LocalDate retentionUntil;
    private Long requestedBy;
    private String requesterName;
    /** 保存期限の夜間ジョブが作った申請。 */
    private boolean systemRequest;
    /** 閲覧者自身の申請（本人は承認できない）。 */
    private boolean requestedByMe;
    private String reason;
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime approvedAt;
    private LocalDateTime disposedAt;
}
