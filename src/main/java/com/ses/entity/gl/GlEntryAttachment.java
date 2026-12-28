package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 仕訳証憑ファイル。 */
@Data
@TableName("t_gl_entry_attachment")
public class GlEntryAttachment {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private Long draftId;
    private Long entryId;
    private String storedName;
    private String originalName;
    private String contentType;
    private Long fileSize;
    private Long uploadedBy;
    private LocalDateTime uploadedAt;
}
