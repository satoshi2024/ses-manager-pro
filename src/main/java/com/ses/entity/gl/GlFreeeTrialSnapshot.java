package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/** freee 試算表の取込スナップショット（取込値と取込日時を残す）。 */
@Data
@TableName("t_gl_freee_trial_snapshot")
public class GlFreeeTrialSnapshot {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private String targetMonth;
    private String source;
    private Integer upToDate;
    private String upToDateReasons;
    /** この取込が対象にした区分（BS / PL / BS,PL。NULL時はAPIなら両方・CSVなら行のある区分）。 */
    private String includedReportTypes;
    private Long freeeCompanyId;
    private LocalDateTime fetchedAt;
    private Long fetchedBy;
    private LocalDateTime createdAt;
}
