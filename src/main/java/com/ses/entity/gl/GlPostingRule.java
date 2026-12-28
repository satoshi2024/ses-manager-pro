package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.time.LocalDateTime;

/** 自動仕訳規則（出来事別の科目・税区分・計上日基準）。legalEntityId=0 はテナント既定。 */
@Data
@TableName("m_gl_posting_rule")
public class GlPostingRule {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private String ruleCode;
    private String eventType;
    private String name;
    private String debitAccountCode;
    private String creditAccountCode;
    private String taxCode;
    private String dateBasis;
    private Integer sortOrder;
    private Integer enabled;
    private Long updatedBy;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;
}
