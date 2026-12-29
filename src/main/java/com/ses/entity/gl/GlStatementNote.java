package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.time.LocalDateTime;

/** 個別注記表の編集内容（AC-12 #1576）。 */
@Data
@TableName("t_gl_statement_note")
public class GlStatementNote {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private Long periodId;
    private String notesJson;
    private Long updatedBy;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;
}
