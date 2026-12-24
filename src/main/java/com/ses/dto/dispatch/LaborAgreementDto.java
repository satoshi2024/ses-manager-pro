package com.ses.dto.dispatch;

import com.ses.entity.LaborAgreement;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 労使協定台帳の表示用DTO（#1026）。台帳の行に、派遣元事業所名と
 * 注意表示（期限までの日数・一般賃金の年度が前年度か）を添える。
 * 一般賃金の金額の自動比較はしない。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class LaborAgreementDto extends LaborAgreement {

    /** 派遣元事業所名（未選択・削除済みはnull）。 */
    private String dispatchOfficeName;

    /** 有効期間の末日までの日数（過ぎていれば負）。 */
    private Long daysToExpiry;

    /** 使った一般賃金の年度が今の年度より前か（注意表示）。 */
    private boolean generalWageYearStale;

    /** 有効期間の終わりから3年経ち、削除できるか。 */
    private boolean deletable;

    /** 必須項目がそろっているか（#1095。不足時は一覧で未完成と知らせる）。 */
    private boolean complete;
}
