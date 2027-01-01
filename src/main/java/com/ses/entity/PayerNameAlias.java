package com.ses.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 入金消込で人が対応づけた振込名義の学習（#1712）。
 * 手動で消し込んだ振込名義を顧客ごとに覚え、次からその顧客の候補にする。
 * alias_key は法人格・略号・「振込」等の前置きを除去した正規化名義。
 */
@Data
@TableName("t_payer_name_alias")
public class PayerNameAlias {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String tenantId;
    private Long customerId;
    private String aliasKey;
    /** 学習元の振込名義（表示・確認用） */
    private String payerName;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
