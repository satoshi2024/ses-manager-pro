package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 電子申告用のファイルを出した記録（追記専用、AC-13/AC-14 #1577 #1578）。 */
@Data
@TableName("t_gl_etax_export")
public class GlEtaxExport {

    public static final String KIND_STATEMENT = "STATEMENT";
    public static final String KIND_DETAIL = "DETAIL";

    @TableId(type = IdType.AUTO)
    private Long id;
    private String tenantId;
    private Long legalEntityId;
    private Long periodId;
    private Long statementId;
    private String exportKind;
    /** BS / PL / SS / NT / ALL、または様式の番号 */
    private String targetCode;
    private String formatVersion;
    private String fileName;
    private String fileSha256;
    private Long fileSize;
    /** 財務諸表を作ったときの会社名と科目の対応 */
    private String inputJson;
    private Long exportedBy;
    private String exportedByName;
    private LocalDateTime exportedAt;
}
