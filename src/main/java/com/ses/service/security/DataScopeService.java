package com.ses.service.security;

import java.util.Set;

/**
 * データスコープ（行レベル可視性）解決サービス。
 * 発動条件は「config scope.sales-own-data-only=true かつ 現在ユーザーが営業ロール」または
 * 「組織scopeが有効なマネージャー」。管理者・一般ロールは既存の全件/DataScope規則を維持する。
 *
 * <p>適用パターンは2種に限定する（散在防止）:
 * <ul>
 *   <li>一覧/検索: ページングクエリに {@code in("id", allowedIds)} を追加。空集合なら空ページを返す。</li>
 *   <li>詳細/ID直指定: 取得後に {@code if (isScoped() && !allowed.contains(id)) throw 404}。</li>
 * </ul>
 * ID 集合は数百件規模を想定（大規模化時は EXISTS サブクエリ化を検討）。
 */
public interface DataScopeService {

    /** スコープ発動中か（営業のDataScopeまたはマネージャーの組織scope）。 */
    boolean isScoped();

    /** 営業ロール固有のDataScopeが発動中か。組織scopeは含めない。 */
    boolean isSalesDataScoped();

    /**
     * 営業ロールの集計の数字（ダッシュボード・営業成績・月次売上Excel）を本人の担当分だけにするか
     * （#1770。config scope.sales-own-figures-only。既定 true）。一覧・詳細の可視範囲は変えない。
     * 集計側は {@link EffectiveScopeIds} の figure 系メソッドを通して使う。
     */
    default boolean isSalesFigureScoped() { return false; }

    /** 集計の対象にする本人の契約（sales_user_id=自分だけ。未帰属は誰の担当でもないため含めない）。 */
    default Set<Long> ownFigureContractIds() { return Set.of(); }

    /** 集計の対象にする本人の現任担当要員。 */
    default Set<Long> ownFigureEngineerIds() { return Set.of(); }

    /** 集計の対象にする本人の提案（本人の提案と担当要員の提案）。 */
    default Set<Long> ownFigureProposalIds() { return Set.of(); }

    /** 現任担当（t_engineer_sales.released_at IS NULL）の要員ID集合。 */
    Set<Long> allowedEngineerIds();
    default Set<Long> allowedEngineerIds(java.time.LocalDate asOf) { return allowedEngineerIds(); }

    /** sales_user_id=自分 ∪ sales_user_id IS NULL（未帰属は可視）の契約ID集合。 */
    Set<Long> allowedContractIds();
    default Set<Long> allowedContractIds(java.time.LocalDate asOf) { return allowedContractIds(); }
    default Set<Long> allowedCustomerIds(java.time.LocalDate asOf) { return allowedCustomerIds(); }
    default Set<Long> allowedProjectIds(java.time.LocalDate asOf) { return allowedProjectIds(); }
    default Set<Long> allowedProposalIds(java.time.LocalDate asOf) { return allowedProposalIds(); }

    /** 担当契約・担当要員の提案の顧客ID集合。 */
    Set<Long> allowedCustomerIds();

    /** proposed_by=自分 ∪ engineer_id ∈ allowedEngineerIds の提案ID集合。 */
    Set<Long> allowedProposalIds();

    /** 担当案件のID集合。 */
    Set<Long> allowedProjectIds();

    /** 担当契約から導出した組織ID。組織scopeとの積集合にのみ利用する。 */
    default Set<Long> allowedOrganizationIds() { return Set.of(); }
    default Set<Long> allowedOrganizationIds(java.time.LocalDate asOf) { return allowedOrganizationIds(); }

    /**
     * asOf時点の許可契約ID集合（order-acceptance-workflow R09-P1-04対応）。
     * マネージャーの組織scopeはasOf時点の所属で解決し、異動前後の過去月でも母集団を一致させる。
     * 営業のDataScopeは契約の現行sales_user_id帰属（時変でない）のためasOfは影響しない。
     */
    default Set<Long> allowedContractIdsAsOf(java.time.LocalDate asOf) { return allowedContractIds(); }

    void assertAllowedCustomer(Long customerId);
    void assertAllowedEngineer(Long engineerId);
    void assertAllowedContract(Long contractId);

    /**
     * asOf時点の許可契約ID集合で契約へのアクセスを検証する（order-acceptance-workflow R09-P1-04）。
     * マネージャーの組織scopeはasOf時点の所属で解決するため、異動前後の過去月でも
     * 検収のlist/detail/count/submit/通知が同一母集団になる。営業のDataScopeは契約の
     * 現行sales_user_id帰属（時変でない）のためasOfは影響しない。
     */
    default void assertAllowedContractAsOf(Long contractId, java.time.LocalDate asOf) {
        if (isScoped() && !allowedContractIdsAsOf(asOf).contains(contractId)) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
    }
    void assertAllowedProject(Long projectId);
    void assertAllowedProposal(Long proposalId);
}
