package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 仕訳下書き（編集・論理削除可能。帳簿・試算表には出ない）。 */
@Data
@TableName("t_gl_draft")
public class GlDraft {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private LocalDate transactionDate;
    /** NORMAL / OPENING / CLOSING_ADJ / CARRY_FORWARD */
    private String entryType;
    private String summary;
    private Integer priorMonthFlag;
    private Long templateId;
    private String sourceType;
    private Long sourceId;
    private String sourceEvent;
    private Long createdBy;
    private LocalDateTime createdAt;
    private Long updatedBy;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;

    private Integer deletedFlag;
}
