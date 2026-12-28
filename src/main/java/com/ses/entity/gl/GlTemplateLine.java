package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 仕訳ひな形明細。 */
@Data
@TableName("m_gl_template_line")
public class GlTemplateLine {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long templateId;
    private Integer lineNo;
    private String side;
    private String accountCode;
    private String taxCode;
    private String description;
}
