package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 自動仕訳の止まった一覧（#1570〜#1572 が投入、#1569 が締める前に検査）。 */
@Data
@TableName("t_gl_auto_journal_pending")
public class GlAutoJournalPending {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private String workMonth;
    private String sourceType;
    private Long sourceId;
    private String sourceEvent;
    private Long postingRequestId;
    private String reasonCode;
    private String reasonMessage;
    /** PENDING / RESOLVED / IGNORED */
    private String status;
    private String resolutionNote;
    private LocalDateTime resolvedAt;
    private Long resolvedBy;
    private LocalDateTime createdAt;
}
