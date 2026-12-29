package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;
import lombok.*;


/**
 * 顧客マスタエンティティ
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("m_customer")
public class Customer extends BaseEntity {

    /** 顧客のtenant所有権。NULLのlegacy行は修復完了まで業務母集団へ入れない。 */
    private String tenantId;

    /** 法人境界。独立DB内で複数法人を混在させる場合も必ず設定する。 */
    private Long legalEntityId;

    /** 登録者（#1599）。登録した本人の閲覧範囲に加えるために使う。更新では変えない。 */
    @com.baomidou.mybatisplus.annotation.TableField(updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.NEVER)
    private Long createdBy;

    /**
     * 会社名
     */
    @NotBlank(message = "会社名は必須です")
    private String companyName;

    /**
     * フリガナ
     */
    private String companyNameKana;

    /**
     * 担当者名
     */
    private String contactPerson;

    /**
     * メール
     */
    @Email(message = "メールアドレスの形式が正しくありません")
    @Size(max = 255, message = "メールアドレスは255文字以内で入力してください")
    private String contactEmail;

    /**
     * 電話番号
     */
    private String contactPhone;

    /**
     * 住所
     */
    private String address;

    /**
     * 商流位置 (元請/一次請/二次請)
     */
    private String commercialFlow;

    /**
     * 信頼度ランク (S, A, B, C)
     */
    private String trustLevel;

    /**
     * 送付方法 (PDF, EMAIL)
     */
    private String deliveryPreference;

    /**
     * 備考
     */
    private String remarks;

    /** 支払サイト締め日（1-31、99=月末。#824。NULLは全体の支払期限ルールを使う） */
    private Integer paymentClosingDay;

    /** 支払サイト支払月（締め月からの月数。1=翌月。#824） */
    private Integer paymentMonthOffset;

    /** 支払サイト支払日（1-31、99=月末。#824） */
    private Integer paymentDay;

    /** 請求書の既定件名（#824。件名既定「{対象月}分 {既定件名 or 業務委託料}」） */
    private String defaultSubject;

    /** 振込先上書き 銀行名（#824。顧客ごとに口座を変える場合。発行法人の既定口座より優先） */
    private String bankNameOverride;

    /** 振込先上書き 支店名 */
    private String branchNameOverride;

    /** 振込先上書き 口座種別 */
    private String accountTypeOverride;

    /** 振込先上書き 口座番号 */
    private String accountNumberOverride;

    /** 振込先上書き 口座名義カナ */
    private String accountHolderKanaOverride;

    /** 基本契約の名称（#826。注文請書の備考既定文に差し込む） */
    private String basicContractName;

    /** 基本契約の締結日（#826） */
    private java.time.LocalDate basicContractDate;

    /** 関係派遣先か（1=関係派遣先。様式第12号-2の割合に使う。#1028） */
    private Integer relatedDispatchClientFlag;

    /** 楽観ロック用バージョン */
    @Version
    private Integer version;
}
