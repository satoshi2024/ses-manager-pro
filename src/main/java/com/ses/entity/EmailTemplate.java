package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * メールテンプレートエンティティ
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("m_email_template")
public class EmailTemplate extends BaseEntity {

    /** テンプレート種別: 請求督促（#1217。督促画面にはこの種別だけを並べる）。 */
    public static final String TYPE_INVOICE_REMINDER = "請求督促";

    /** V40でシードした督促雛形の名前（種別が「その他」の旧行も督促雛形として扱う互換判定用）。 */
    public static final String NAME_INVOICE_REMINDER_SEED = "請求督促メール";

    /** 督促に使える雛形か（種別が請求督促、または旧シード名）。 */
    public boolean hasInvoiceReminderType() {
        return TYPE_INVOICE_REMINDER.equals(templateType)
                || NAME_INVOICE_REMINDER_SEED.equals(templateName);
    }

    /**
     * m_email_template には deleted_flag 列が存在しない（論理削除の対象外）ため、
     * BaseEntity 由来の論理削除カラムをマッピング対象外にする。
     * これを無効化しないと一覧取得・保存・削除の全てが SQL エラーになる。
     */
    @TableField(exist = false)
    private Integer deletedFlag;

    /** テンプレート名 */
    private String templateName;

    /** 件名テンプレート */
    private String subjectTemplate;

    /** 本文テンプレート */
    private String bodyTemplate;

    /** テンプレート種別: '提案','面接依頼','お礼','フォローアップ','請求督促','その他' */
    private String templateType;

    /** 楽観ロック（#1696）。編集画面が開いた時の版を送り、古ければ409にする。 */
    @Version
    private Integer version;
}
