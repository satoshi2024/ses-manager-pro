package com.ses.service.security;

import java.time.LocalDate;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 組織scopeとDataScopeの実効母集団を解決する共通部品（#625・#638）。
 *
 * <p>ダッシュボード・契約一覧が個別に持っていた結合規則
 * （{@link OrganizationScopeService} の「組織スコープ ∩ DataScope、拡張には使わない」）を、
 * 後からscopeを適用する集計・一覧でも同じ規則で使えるよう1か所へ置く。
 * 戻り値 {@code null} は「制限なし」、空集合は「該当なし」を表す。
 * 呼び出し側は空集合を全件扱いせず、SQLへ条件として渡すか即座に空を返すこと。
 *
 * <p>テストslice等で部品が未配線（{@code null}）の場合は、その部品の制限だけを外す。
 * 本番では両beanが常に存在する。
 */
public final class EffectiveScopeIds {

    private EffectiveScopeIds() {
    }

    /** 組織scope・DataScopeのどちらかが効いているか。 */
    public static boolean isScoped(DataScopeService dataScope, OrganizationScopeService organizationScope) {
        return (dataScope != null && dataScope.isScoped())
                || (organizationScope != null && !organizationScope.hasFullAccess());
    }

    /** 組織scopeだけが効いているか（請求書IDのように組織導出しか持たない母集団用）。 */
    public static boolean isOrganizationScoped(OrganizationScopeService organizationScope) {
        return organizationScope != null && !organizationScope.hasFullAccess();
    }

    public static Set<Long> contractIds(DataScopeService dataScope,
                                        OrganizationScopeService organizationScope, LocalDate asOf) {
        return intersect(dataScope, organizationScope,
                () -> dataScope.allowedContractIds(asOf),
                () -> organizationScope.allowedContractIds(asOf));
    }

    public static Set<Long> engineerIds(DataScopeService dataScope,
                                        OrganizationScopeService organizationScope, LocalDate asOf) {
        return intersect(dataScope, organizationScope,
                () -> dataScope.allowedEngineerIds(asOf),
                () -> organizationScope.allowedEngineerIds(asOf));
    }

    public static Set<Long> customerIds(DataScopeService dataScope,
                                        OrganizationScopeService organizationScope, LocalDate asOf) {
        return intersect(dataScope, organizationScope,
                () -> dataScope.allowedCustomerIds(asOf),
                () -> organizationScope.allowedCustomerIds(asOf));
    }

    public static Set<Long> proposalIds(DataScopeService dataScope,
                                        OrganizationScopeService organizationScope, LocalDate asOf) {
        return intersect(dataScope, organizationScope,
                () -> dataScope.allowedProposalIds(asOf),
                () -> organizationScope.allowedProposalIds(asOf));
    }

    // ===== 集計の数字の母集団（#1770）。一覧の母集団に「営業は本人の担当分だけ」を重ねる =====

    /** 集計の数字が絞られているか。 */
    public static boolean isFigureScoped(DataScopeService dataScope, OrganizationScopeService organizationScope) {
        return isScoped(dataScope, organizationScope) || isSalesFigureScoped(dataScope);
    }

    public static Set<Long> figureContractIds(DataScopeService dataScope,
                                              OrganizationScopeService organizationScope, LocalDate asOf) {
        return narrowToOwn(dataScope, contractIds(dataScope, organizationScope, asOf),
                () -> dataScope.ownFigureContractIds());
    }

    public static Set<Long> figureEngineerIds(DataScopeService dataScope,
                                              OrganizationScopeService organizationScope, LocalDate asOf) {
        return narrowToOwn(dataScope, engineerIds(dataScope, organizationScope, asOf),
                () -> dataScope.ownFigureEngineerIds());
    }

    public static Set<Long> figureProposalIds(DataScopeService dataScope,
                                              OrganizationScopeService organizationScope, LocalDate asOf) {
        return narrowToOwn(dataScope, proposalIds(dataScope, organizationScope, asOf),
                () -> dataScope.ownFigureProposalIds());
    }

    private static boolean isSalesFigureScoped(DataScopeService dataScope) {
        return dataScope != null && dataScope.isSalesFigureScoped();
    }

    private static Set<Long> narrowToOwn(DataScopeService dataScope, Set<Long> visible, Supplier<Set<Long>> ownIds) {
        if (!isSalesFigureScoped(dataScope)) {
            return visible;
        }
        Set<Long> own = new java.util.HashSet<>(ownIds.get());
        if (visible != null) {
            own.retainAll(visible);
        }
        return own;
    }

    private static Set<Long> intersect(DataScopeService dataScope,
                                       OrganizationScopeService organizationScope,
                                       Supplier<Set<Long>> dataIds, Supplier<Set<Long>> organizationIds) {
        Set<Long> data = dataScope != null && dataScope.isScoped() ? dataIds.get() : null;
        if (!isOrganizationScoped(organizationScope)) {
            return data;
        }
        if (dataScope == null) {
            // DataScope未配線のsliceでは intersectWithDataScope が「scope中なのに母集団不明」として
            // 空集合へ倒れるため、組織母集団そのものを使う。
            return organizationIds.get();
        }
        return organizationScope.intersectWithDataScope(organizationIds.get(), data);
    }
}
