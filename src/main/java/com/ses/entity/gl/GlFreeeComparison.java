package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;
import java.time.LocalDateTime;

/** freee との月次比較の状態（法人×月、一致の記録と再確認）。 */
@Data
@TableName("t_gl_freee_comparison")
public class GlFreeeComparison {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private String targetMonth;
    private String status;
    private LocalDateTime agreedAt;
    private Long agreedBy;
    private Long agreedSnapshotId;
    private String agreedFingerprint;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;
}
