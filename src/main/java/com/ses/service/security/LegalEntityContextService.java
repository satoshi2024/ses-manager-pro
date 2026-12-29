package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.config.LoginUser;
import com.ses.config.OidcLoginUser;
import com.ses.config.OidcSecurityProperties;
import com.ses.mapper.AttendanceScopeMapper;
import com.ses.portal.PortalLoginUser;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.accounting.AccountingTimezoneResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;

/**
 * 書込み境界で利用する権威法人コンテキスト。
 * クライアントpayloadの法人値は参照せず、現在ユーザーの有効組織からのみ解決する。
 */
@Service
public class LegalEntityContextService {

    /** 組織に法人が1つも割り当てられていない（導入直後の設定漏れ）ことを示す文言キー。 */
    public static final String NOT_ASSIGNED_KEY = "error.legalEntity.notAssigned";
    /** 同じ状態を画面が見分けるための {@code X-SES-Error-Code} の値。 */
    public static final String NOT_ASSIGNED_CODE = "LEGAL_ENTITY_NOT_ASSIGNED";

    /** 利用者がどの組織にも所属していない（所属の登録漏れ）ことを示す文言キー（#1589）。 */
    public static final String NOT_AFFILIATED_KEY = "error.legalEntity.userNotAffiliated";
    /** 同じ状態を画面が見分けるための {@code X-SES-Error-Code} の値。 */
    public static final String NOT_AFFILIATED_CODE = "USER_ORGANIZATION_NOT_ASSIGNED";

    private final Clock clock;
    private final AttendanceScopeMapper attendanceScopeMapper;
    private final AccountingTimezoneResolver timezoneResolver;
    private final OidcSecurityProperties oidcSecurityProperties;

    @Autowired
    public LegalEntityContextService(Clock clock, AttendanceScopeMapper attendanceScopeMapper,
                                     AccountingTimezoneResolver timezoneResolver,
                                     OidcSecurityProperties oidcSecurityProperties) {
        this.clock = clock;
        this.attendanceScopeMapper = attendanceScopeMapper;
        this.timezoneResolver = timezoneResolver;
        this.oidcSecurityProperties = oidcSecurityProperties;
    }

    /**
     * 現在のsecurity-bound tenantを返す。
     * 受け入れるprincipalは LoginUser / OidcLoginUser / PortalLoginUser。
     * AccountingTenantContextHolder や default 推測には依存しない。
     */
    public String requireTenantId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getPrincipal() == null) {
            throw BusinessException.of(403, "TENANT_CONTEXT_REQUIRED");
        }
        Object principal = auth.getPrincipal();
        if (!(principal instanceof LoginUser)
                && !(principal instanceof OidcLoginUser)
                && !(principal instanceof PortalLoginUser)) {
            throw BusinessException.of(403, "TENANT_CONTEXT_REQUIRED");
        }
        String tenantId = SecurityUtils.currentTenantId();
        if (tenantId == null || tenantId.isBlank()) {
            throw BusinessException.of(403, "TENANT_CONTEXT_REQUIRED");
        }
        String configuredTenant = oidcSecurityProperties == null ? null : oidcSecurityProperties.getTenantId();
        if (configuredTenant != null && !configuredTenant.isBlank()
                && !configuredTenant.trim().equals(tenantId.trim())) {
            throw BusinessException.of(403, "TENANT_CONTEXT_MISMATCH");
        }
        return tenantId.trim();
    }

    /** 同一リクエストで共有する会計タイムゾーン。呼び出し側は結果をcontextへ保持する。 */
    public ZoneId resolveTenantZone(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw BusinessException.of(403, "TENANT_CONTEXT_REQUIRED");
        }
        return timezoneResolver.resolve(tenantId);
    }

    /** 現在ユーザーに一意に束縛された法人を返す。曖昧または不明ならfail-closed。 */
    public Long requireCurrentLegalEntityId() {
        String tenantId = requireTenantId();
        ZoneId zone = resolveTenantZone(tenantId);
        return requireCurrentLegalEntityId(clock.instant(), zone);
    }

    /** 通常のwriteで使う業務日付。CopilotExecutionContextと同じtenant timezone/asOf規則で解釈する。 */
    public LocalDate requireCurrentDate() {
        String tenantId = requireTenantId();
        ZoneId zone = resolveTenantZone(tenantId);
        return clock.instant().atZone(zone).toLocalDate();
    }

    /** Factoryと通常writeが同じasOf/zone規則を使うための明示的なoverload。 */
    public Long requireCurrentLegalEntityId(java.time.Instant asOfInstant, ZoneId zone) {
        if (attendanceScopeMapper == null) {
            throw BusinessException.of(503, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        if (asOfInstant == null || zone == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        requireTenantId();

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        Object principal = auth == null ? null : auth.getPrincipal();
        // portal は内部組織scopeを持たない。一意の法人だけを権威として刻印し、曖昧なら拒否する。
        if (principal instanceof PortalLoginUser) {
            return requireUniqueLegalEntity(attendanceScopeMapper.selectAllLegalEntityIds());
        }

        Long userId = SecurityUtils.currentUserId();
        String role = SecurityUtils.currentRole();
        if (role == null || role.isBlank()) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        if (userId == null && !"管理者".equals(role)) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }

        LocalDate asOf = asOfInstant.atZone(zone).toLocalDate();
        List<Long> ids = "管理者".equals(role)
                ? attendanceScopeMapper.selectAllLegalEntityIds()
                : attendanceScopeMapper.selectLegalEntityIdsByUser(userId, asOf);
        if (!"管理者".equals(role) && (ids == null || ids.stream().noneMatch(Objects::nonNull))
                && attendanceScopeMapper.isUserWithoutOrganization(userId, asOf)) {
            // #1589: 組織に法人があっても、本人の所属が無ければ法人は決まらない。
            // 「組織に法人が無い」と伝えると管理者が別の設定を直してしまうため、原因を分ける。
            throw BusinessException.of(403, NOT_AFFILIATED_KEY);
        }
        return requireUniqueLegalEntity(ids);
    }

    /** 導入時の設定漏れ（法人の未割当・所属の未登録）で法人が決まらなかったことを表すキーか。 */
    public static boolean isSetupMissing(String messageKey) {
        return NOT_ASSIGNED_KEY.equals(messageKey) || NOT_AFFILIATED_KEY.equals(messageKey);
    }

    /**
     * 新規登録の画面を開いた時点で知らせる、足りない設定の文言キー（#1589）。設定が足りていれば null。
     * 設定漏れ以外の理由の失敗は、画面の表示を妨げないよう null にする（保存時の判定は変わらない）。
     */
    public String missingSetupNoticeKey() {
        try {
            requireCurrentLegalEntityId();
            return null;
        } catch (BusinessException e) {
            return isSetupMissing(e.getMessageKey()) ? e.getMessageKey() : null;
        }
    }

    private Long requireUniqueLegalEntity(List<Long> ids) {
        List<Long> distinct = ids == null ? List.of()
                : ids.stream().filter(Objects::nonNull).distinct().toList();
        if (distinct.isEmpty()) {
            // #1062: 導入直後（法人未割当）に管理者へ「アクセス権限がありません」だけを
            // 出すと直し方が分からない。足りない設定と直す画面を示す文言キーにする。
            throw BusinessException.of(403, NOT_ASSIGNED_KEY);
        }
        if (distinct.size() != 1) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        return distinct.get(0);
    }

    /** 既存行・関連行・現在ユーザーの法人を同一値へ束縛する。 */
    public void assertSame(Long expected, Long actual) {
        if (expected == null || actual == null || !Objects.equals(expected, actual)) {
            throw BusinessException.of(403, "LEGAL_ENTITY_MISMATCH");
        }
    }

    /**
     * 一覧・集計など複数行を読む経路で絞る法人を返す（#1537）。
     * ログイン中の利用者は詳細（assertCurrent）と同じく一意の法人に束縛し、
     * 法人が2種類以上あって一意に決まらない場合は403で止める。
     * 明示tenantだけの定時・内部batch文脈には利用者の法人が無いため null
     * （tenant全体）を返し、定期レポート等の従来の母集団を変えない。
     */
    public Long resolveLegalEntityIdForRead() {
        if (isBatchTenantContext()) {
            return null;
        }
        return requireCurrentLegalEntityId();
    }

    /**
     * 現在環境が単一法人だけか（法人列を持たない共有テーブルの境界判定用。#1537）。
     * 組織マスタの法人IDが1種類だけと確認できた場合のみ true。
     * 0件・2件以上・未配線は false（安全側）を返す。
     */
    public boolean isSingleLegalEntityTenant() {
        if (attendanceScopeMapper == null) {
            return false;
        }
        List<Long> ids = attendanceScopeMapper.selectAllLegalEntityIds();
        if (ids == null) {
            return false;
        }
        return ids.stream().filter(Objects::nonNull).distinct().count() == 1;
    }

    public void assertCurrent(Long legalEntityId) {
        if (isBatchTenantContext()) {
            // #1007: 夜間定時処理（TenantAwareBatchRunner）にはログイン中の利用者が居らず、
            // 「現在ユーザーの法人」は存在しない。tenantはinventoryで明示された値が権威であり、
            // 対象行・関連行がそのtenantに属することは呼出側のtenant条件SQL
            // （例: ContractServiceImpl#validateReferencesForTenant）で検証済みである。
            // ここでは法人値そのものが欠けていないことだけをfail-closedで確認する。
            // 認証principalが存在する経路（匿名・非security-bound含む）は従来どおり
            // requireCurrentLegalEntityId() で厳密に判定し、Holder値で補完しない。
            if (legalEntityId == null) {
                throw BusinessException.of(403, "LEGAL_ENTITY_MISMATCH");
            }
            return;
        }
        assertSame(requireCurrentLegalEntityId(), legalEntityId);
    }

    /**
     * ログイン中の利用者が居らず、明示tenantだけで動く定時・内部batch文脈か。
     * 認証情報が一切無いことと、明示tenant（inventory由来）が設定されていることの両方を要する。
     * deployment binding（oidc tenant）が設定されている場合は明示tenantとの一致も要する。
     */
    private boolean isBatchTenantContext() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() != null) {
            return false;
        }
        String explicitTenant = AccountingTenantContextHolder.getExplicitTenantId();
        if (explicitTenant == null || explicitTenant.isBlank()) {
            return false;
        }
        String configuredTenant = oidcSecurityProperties == null ? null : oidcSecurityProperties.getTenantId();
        if (configuredTenant != null && !configuredTenant.isBlank()
                && !configuredTenant.trim().equals(explicitTenant.trim())) {
            throw BusinessException.of(403, "TENANT_CONTEXT_MISMATCH");
        }
        return true;
    }
}
