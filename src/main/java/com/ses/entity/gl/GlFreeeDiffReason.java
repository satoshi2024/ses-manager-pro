package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/** freee との差の理由とメモ（差の指紋つき）。 */
@Data
@TableName("t_gl_freee_diff_reason")
public class GlFreeeDiffReason {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private String targetMonth;
    private String targetType;
    private String targetKey;
    private String reasonCode;
    /** 空欄で保存したら消えるよう、null でも更新する（全体設定は not_null）。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String memo;
    private String diffFingerprint;
    private Long createdBy;
    private LocalDateTime createdAt;
    private Long updatedBy;
    private LocalDateTime updatedAt;
}
