package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 発行法人の振込先口座（t_issuer_bank_account、#823）。
 * 法人ごとに複数可・既定は1件（既定の担保は IssuerProfileService の保存時検証）。
 * 任意項目は編集で空にしたらNULL保存できるよう ALWAYS にする。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_issuer_bank_account")
public class IssuerBankAccount extends BaseEntity {

    /** 法人ID */
    private Long legalEntityId;

    /** 銀行名 */
    private String bankName;

    /** 支店名 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String branchName;

    /** 口座種別（普通/当座等） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String accountType;

    /** 口座番号 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String accountNumber;

    /** 店番号（銀行CSVの口座一致確認用、#1573） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String branchNumber;

    /** 入金消込の取込元（FREEE/CSV、#1573。口座ごとにどちらか1つ） */
    private String depositSource;

    /** freeeの銀行口座ID（walletable_id。口座ごとのfreee取得で他口座を混ぜないため、#1573） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long freeeWalletableId;

    /** 口座名義カナ */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String accountHolderKana;

    /** 既定口座フラグ（法人ごとに1件） */
    private Integer defaultFlag;

    /** 表示順 */
    private Integer sortOrder;
}
