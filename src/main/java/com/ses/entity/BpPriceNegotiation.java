package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * BP価格協議記録エンティティ（#858 項目14）。
 * 取適法観点で、協議日時・相手担当者・協議内容・結果・記録者を辿れるようにする。
 * {@code summary} は協議内容（要請内容）、{@code resultSummary} は結果の内容で、
 * 回答時に協議内容を上書きしない。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("t_bp_price_negotiation")
public class BpPriceNegotiation extends BaseEntity {

    private Long tenantId;
    private Long bpCompanyId;
    /** 要請日（旧列。協議日時は negotiatedAt） */
    private LocalDate requestedAt;
    private LocalDate respondedAt;
    private String status; // REQUESTED / RESPONDED / AGREED / REJECTED
    private BigDecimal requestedAmount;
    private BigDecimal agreedAmount;
    /** 協議内容（要請内容） */
    private String summary;
    private Long documentId;
    /** 協議日時（#858。未設定の旧行は requestedAt で表示する） */
    private LocalDateTime negotiatedAt;
    /** 相手担当者名（#858） */
    private String counterpartName;
    /** 協議前の単価（円。#858） */
    private BigDecimal currentAmount;
    /** 協議結果の内容（#858） */
    private String resultSummary;
    /** 対象契約ID（任意。#858） */
    private Long contractId;
    /** 記録者（ログインID。#858。表示は recordedByName を使う / #998） */
    private String recordedBy;
    /** 回答記録者（ログインID。#858。表示は respondedByName を使う / #998） */
    private String respondedBy;
    /** 記録者の氏名（表示専用。同一tenantの sys_user.real_name から解決し、無ければログインID） */
    @TableField(exist = false)
    private String recordedByName;
    /** 回答記録者の氏名（表示専用。解決規則は recordedByName と同じ） */
    @TableField(exist = false)
    private String respondedByName;
}
