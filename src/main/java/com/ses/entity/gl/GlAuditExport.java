package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 調査用ZIPの出力・期ごとの保存の記録（追記専用、AC-15 #1579）。 */
@Data
@TableName("t_gl_audit_export")
public class GlAuditExport {

    public static final String KIND_MANUAL = "MANUAL";
    public static final String KIND_PERIOD_ARCHIVE = "PERIOD_ARCHIVE";

    @TableId(type = IdType.AUTO)
    private Long id;
    private String tenantId;
    private Long legalEntityId;
    private String exportKind;
    private Long periodId;
    private Long finalizeEventId;
    private LocalDate dateFrom;
    private LocalDate dateTo;
    private String fileName;
    private String fileSha256;
    private Long fileSize;
    private Long entryCount;
    private Long lineCount;
    private BigDecimal totalDebit;
    private BigDecimal totalCredit;
    private Long documentId;
    private String manualVersion;
    private Long exportedBy;
    private String exportedByName;
    private LocalDateTime exportedAt;
}
