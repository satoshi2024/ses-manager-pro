package com.ses.dto.compliance;

import lombok.Data;

import java.time.LocalDate;
import java.util.List;

/**
 * 抵触日の計算結果と理由（#1025 HK-06）。契約詳細に計算日付・起点・数えた契約を出すための形。
 * 事業所単位は派遣先の通知が正で、通知が無いときは参考値として区別する。
 * 対象外のときは日付の代わりに理由を出す。
 */
@Data
public class LimitationAssessmentDto {

    /** 派遣契約か。 */
    private boolean dispatch;
    /** 期間制限の対象外か。 */
    private boolean exempt;
    /** 対象外の理由コード（LimitationExemptionType）。 */
    private String exemptionType;
    /** 対象外の理由（日本語）。 */
    private String exemptionLabel;
    /** 対象外の根拠（自動判定の場合は判定の出どころ）。 */
    private String exemptionBasis;
    /** 無期・60歳以上として自動で対象外になったか。 */
    private boolean exemptionAutomatic;
    /** 自動判定で対象外が始まった日（#1518。派遣開始日より前からなら派遣開始日）。 */
    private LocalDate exemptFrom;
    /** 派遣の途中で今の理由の対象外になったか（#1518）。 */
    private boolean exemptDuringDispatch;

    /** 事業所単位の抵触日（通知があれば通知の日付、無ければ参考値）。 */
    private LocalDate workplaceDate;
    /** NOTICE（派遣先の通知）／REFERENCE（参考値）／NONE。 */
    private String workplaceSource;
    /** 参考値か（派遣先の通知が無い）。 */
    private boolean workplaceReference;
    /** 通知の受領日（通知がある場合）。 */
    private LocalDate workplaceNoticeReceivedDate;
    /** 延長の通知か。 */
    private boolean workplaceNoticeExtension;
    /** 参考値の起点契約ID・開始日・数えた契約ID。 */
    private Long workplaceOriginContractId;
    private LocalDate workplaceOriginStart;
    private List<Long> workplaceCountedContractIds = List.of();

    /** 個人単位（組織単位）の計算した抵触日。 */
    private LocalDate organizationDate;
    private Long organizationOriginContractId;
    private LocalDate organizationOriginStart;
    private List<Long> organizationCountedContractIds = List.of();

    /** 手入力の事業所単位・個人単位抵触日。 */
    private LocalDate manualWorkplaceDate;
    private LocalDate manualOrganizationDate;
    /** 手入力が計算より遅いか（LIMITATION_DATE_MISMATCH の根拠）。 */
    private boolean workplaceMismatch;
    private boolean organizationMismatch;

    /** 派遣終了日（profile優先、無ければ契約終了日）。 */
    private LocalDate dispatchEndDate;
    /** 派遣終了が抵触日以後になるか（保存時の警告）。 */
    private boolean dispatchEndOnOrAfterLimitation;
}
