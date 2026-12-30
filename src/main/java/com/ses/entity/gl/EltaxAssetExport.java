package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 償却資産の種類別明細書CSVを出した記録（追記専用、AC-16 #1580）。 */
@Data
@TableName("t_eltax_asset_export")
public class EltaxAssetExport {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String tenantId;
    private Long legalEntityId;
    /** 申告年度（1月1日現在の年） */
    private Integer reportYear;
    private String submissionGroupCode;
    private String submissionOfficeCode;
    private String submissionName;
    private String ownerCode;
    private String fileName;
    private String sha256;
    private Long fileSize;
    private Integer lineCount;
    private Long exportedBy;
    private String exportedByName;
    private LocalDateTime exportedAt;
    private LocalDateTime createdAt;
}
