package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.time.LocalDateTime;

/** 切り替え確認表の手動項目のチェック（自動項目は保存しない。AC-10 #1574）。 */
@Data
@TableName("t_gl_switch_check")
public class GlSwitchCheck {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long switchId;
    private String tenantId;
    private Long legalEntityId;
    private String itemKey;
    private Integer doneFlag;
    private LocalDateTime doneAt;
    private Long doneBy;
    private String note;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;
}
