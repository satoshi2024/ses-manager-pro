package com.ses.dto.dispatch;

import com.ses.entity.LaborAgreement;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 労使協定台帳の表示用DTO（#1026）。台帳の行に、派遣元事業所名と
 * 注意表示（期限までの日数・一般賃金の年度ごとの確認）を添える。
 * 一般賃金の金額の自動比較はしない。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class LaborAgreementDto extends LaborAgreement {

    /** 派遣元事業所名（未選択・削除済みはnull）。 */
    private String dispatchOfficeName;

    /** 有効期間の末日までの日数（過ぎていれば負）。 */
    private Long daysToExpiry;

    /** 今の年度の一般賃金の確認が済んでいないか、下回ると記録されているか（注意表示。#1519）。 */
    private boolean generalWageYearStale;

    /** 今の年度の一般賃金の確認の状態（LaborAgreementWageYear.Status）。有効期間の外ならnull。 */
    private String currentWageStatus;

    /** 次の4月1日をまたぐ協定の、次の年度（またがなければnull）。 */
    private Integer nextWageFiscalYear;

    /** 次の年度の一般賃金の確認の状態。 */
    private String nextWageStatus;

    /** 年度ごとの確認の記録（新しい順。#1519）。 */
    private java.util.List<LaborAgreementWageCheckDto> wageChecks = java.util.List.of();

    /** 有効期間の終わりから3年経ち、削除できるか。 */
    private boolean deletable;

    /** 必須項目がそろっているか（#1095。不足時は一覧で未完成と知らせる）。 */
    private boolean complete;
}
