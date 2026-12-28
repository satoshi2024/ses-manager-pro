package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 自動仕訳依頼（業務更新と同一トランザクションで記録し、非同期/コミット後処理で冪等に仕訳化する）。 */
@Data
@TableName("t_gl_posting_request")
public class GlPostingRequest {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private String sourceType;
    private Long sourceId;
    private String sourceEvent;
    private Integer eventSeq;
    private String workMonth;
    private LocalDate transactionDate;
    private String payloadJson;
    /** PENDING / PROCESSING / POSTED / STOPPED / SKIPPED */
    private String status;
    private Long entryId;
    private String reasonCode;
    private String reasonMessage;
    private Integer attemptCount;
    private LocalDateTime nextAttemptAt;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
