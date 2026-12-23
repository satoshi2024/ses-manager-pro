package com.ses.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ses.common.exception.BusinessException;
import com.ses.entity.Contract;
import com.ses.entity.Quotation;

import java.time.LocalDate;

/**
 * 見積サービス。
 */
public interface QuotationService extends IService<Quotation> {

    /** 見積番号採番（Q-YYYYMM-NNNN）。 */
    String generateQuotationNo(LocalDate baseDate);

    /** 採番リトライ＋検証つき保存（R1）。 */
    void saveWithBusinessRules(Quotation q);

    /** 受注/失注後は編集拒否（備考のみ許可）つき更新。 */
    void updateWithBusinessRules(Quotation q);

    /** 状態機械にもとづくステータス遷移。 */
    void changeStatus(Long id, String newStatus);

    /**
     * 承認申請の受付時点で、承認適用時（changeStatus／契約ドラフト生成）と同じ前提を検証する（#994）。
     * 案件未指定・要員未指定・遷移不可のまま申請を受け付けると、承認の時点で初めて失敗して
     * 申請が承認待ちのまま残り、見積も編集できなくなるため、申請者にその場で知らせて止める。
     * {@code newStatus} が空の場合は契約ドラフト生成だけの申請として検証する。
     */
    void validateStatusChange(Long id, String newStatus, boolean createDraft);

    /** 備考追記（行ロック内で最新値へ追加。終端状態でも許可）。 */
    void appendRemark(Long id, String additional);

    /**
     * 有効期限切れの見積の提出・受注を拒否する（#634）。失注は期限切れでも許可する。
     * 状態遷移の実体（changeStatus）と承認申請の入口（adapter snapshot）の両方で同じ判定を使う。
     */
    static void assertNotExpired(Quotation quotation, String newStatus) {
        if (quotation != null && ("提出済".equals(newStatus) || "受注".equals(newStatus))
                && quotation.getValidUntil() != null
                && quotation.getValidUntil().isBefore(LocalDate.now())) {
            throw BusinessException.of(409, "error.quotation.expired");
        }
    }

    /** 受注した見積から契約ドラフトを生成する（冪等・要員必須）。 */
    Contract createDraftFromQuotation(Long quotationId);

    /** 見積明細を明細番号順に返す（#825。詳細取得・PDF・契約生成の共通入口）。 */
    default java.util.List<com.ses.entity.QuotationLine> listLines(Long quotationId) {
        return java.util.List.of();
    }

    /** 見積ごとの月額税抜合計（明細合計。一覧表示用 / #825）。 */
    default java.util.Map<Long, java.math.BigDecimal> monthlyTotals(
            java.util.Collection<Long> quotationIds) {
        return java.util.Map.of();
    }

    /**
     * 指定した見積のうち、同じ見積から作成した契約（ドラフト含む）が既にある見積IDを返す（#762）。
     * 一覧で「契約ドラフト生成を申請」ボタンを出すかの判定に使う。
     */
    default java.util.Set<Long> quotationIdsWithContract(java.util.Collection<Long> quotationIds) {
        return java.util.Set.of();
    }
}
