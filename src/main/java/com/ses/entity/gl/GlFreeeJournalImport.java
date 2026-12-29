package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/** freee 仕訳帳CSVの取込（月ごと）。 */
@Data
@TableName("t_gl_freee_journal_import")
public class GlFreeeJournalImport {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private String targetMonth;
    private String source;
    private LocalDateTime fetchedAt;
    private Long fetchedBy;
    private LocalDateTime createdAt;
}
