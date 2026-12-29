package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;
import java.time.LocalDateTime;

/** freee 科目と自社科目（m_gl_account）の対応表。 */
@Data
@TableName("m_gl_freee_account_mapping")
public class GlFreeeAccountMapping {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private Long freeeAccountItemId;
    private String freeeAccountName;
    private Long glAccountId;
    private Long createdBy;
    private LocalDateTime createdAt;
    private Long updatedBy;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;
}
