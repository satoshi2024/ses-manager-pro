package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 確定仕訳見出し（追記専用）。 */
@Data
@TableName("t_gl_entry")
public class GlEntry {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private Long periodId;
    private Integer entryNumber;
    private LocalDate transactionDate;
    private LocalDateTime enteredAt;
    private Long enteredBy;
    private String enteredByName;
    private Long confirmedBy;
    private String confirmedByName;
    private String summary;
    /** NORMAL / OPENING / CLOSING_ADJ / CARRY_FORWARD / REVERSAL / CORRECTION */
    private String entryType;
    private String sourceType;
    private Long sourceId;
    private String sourceEvent;
    private Long originalEntryId;
    private Long reversalEntryId;
    /** REVERSAL のみ設定。一意制約で同一仕訳への二重取消をDBレベルで阻止。 */
    private Long reversedTargetId;
    /** OPENING のみ設定。一意制約で期ごと1件に制限。 */
    private Long openingPeriodKey;
    private Integer lateEntryFlag;
    private Integer priorMonthFlag;
    private String reason;
    private Long draftId;
    private BigDecimal totalDebit;
    private BigDecimal totalCredit;
}
