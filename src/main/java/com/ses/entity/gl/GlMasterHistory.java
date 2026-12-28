package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 会計マスタ変更履歴（追記専用・電帳法一問一答 問18）。 */
@Data
@TableName("m_gl_master_history")
public class GlMasterHistory {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    /** SETTING / PERIOD / ACCOUNT / TAX_CODE / TEMPLATE */
    private String masterType;
    private Long masterId;
    /** CREATE / UPDATE / DISABLE / INIT */
    private String operation;
    private String beforeJson;
    private String afterJson;
    private Long changedBy;
    private String changedByName;
    private LocalDateTime changedAt;
    private String reason;
}
