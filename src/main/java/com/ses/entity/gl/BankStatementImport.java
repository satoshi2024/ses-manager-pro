package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 銀行明細CSVの取込記録（#1573）。元fileは文書保管に元のまま保存する。 */
@Data
@TableName("t_bank_statement_import")
public class BankStatementImport {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String tenantId;
    private Long legalEntityId;
    private Long bankAccountId;
    private String formatCode;
    private String fileName;
    private String fileSha256;
    private String storedName;
    private Long fileSize;
    private LocalDate periodFrom;
    private LocalDate periodTo;
    private BigDecimal openingBalance;
    private BigDecimal closingBalance;
    private Integer lineCount;
    private Integer importedLineCount;
    private Integer duplicateLineCount;
    private Long importedBy;
    private LocalDateTime importedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
