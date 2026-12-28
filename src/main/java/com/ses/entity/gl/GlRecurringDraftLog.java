package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 毎月下書き生成の重複防止ログ（確定・削除・日付移動後も二重作成を防ぐ）。 */
@Data
@TableName("t_gl_recurring_draft_log")
public class GlRecurringDraftLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private Long templateId;
    private String workMonth;
    private Long draftId;
    private LocalDateTime createdAt;
}
