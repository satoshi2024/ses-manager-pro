package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 切り替え確認・切り替え・戻しの履歴（追記専用・AC-10 #1574）。 */
@Data
@TableName("t_gl_switch_event")
public class GlSwitchEvent {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long switchId;
    private String tenantId;
    private Long legalEntityId;
    /** CHECK / SWITCH / REVERT */
    private String eventType;
    private String itemKey;
    private String detail;
    private Long actorId;
    private LocalDateTime createdAt;
}
