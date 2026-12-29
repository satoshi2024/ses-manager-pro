package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDate;

/** freee 仕訳帳CSVの明細行。 */
@Data
@TableName("t_gl_freee_journal_line")
public class GlFreeeJournalLine {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long importId;
    private Integer lineNo;
    private LocalDate transactionDate;
    private String side;
    private Long freeeAccountItemId;
    private String freeeAccountName;
    private BigDecimal amount;
    private String summary;
}
