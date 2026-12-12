package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 見積エンティティ。
 */
@Data
@TableName("t_quotation")
public class Quotation {
    @TableId(type = IdType.AUTO)
    private Long id;

    private String quotationNo;

    @NotNull(message = "顧客は必須です")
    private Long customerId;

    // 任意項目は編集で空にした場合にNULLで保存できるようALWAYSにする（#180。部分更新経路は全行を読み込んでから更新すること）。
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long projectId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long engineerId;
    /** 任意紐付け（参照のみ）。 */
    private Long proposalId;

    @NotBlank(message = "件名は必須です")
    private String title;

    @NotNull(message = "単価は必須です")
    @PositiveOrZero(message = "単価は0以上で入力してください")
    private BigDecimal unitPrice;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private BigDecimal settlementHoursMin;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private BigDecimal settlementHoursMax;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate validUntil;

    /** '下書き','提出済','受注','失注' */
    private String status;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String remarks;

    /** 商機からの変換元ID */
    private Long sourceOpportunityId;

    @TableField(fill = FieldFill.INSERT)
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;

    @TableLogic
    private Integer deletedFlag;
}
