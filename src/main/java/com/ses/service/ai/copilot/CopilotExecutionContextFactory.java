package com.ses.service.ai.copilot;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.config.OidcSecurityProperties;
import com.ses.service.security.LegalEntityContextService;
import com.ses.service.ai.copilot.scope.EffectiveScopeSnapshot;
import com.ses.service.ai.copilot.scope.EffectiveScopeSnapshotFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

/** query開始時に1回だけ、security/org contextから法人を確定する。 */
@Component
public class CopilotExecutionContextFactory {
    /** 案件を社内で共有する範囲で扱う用途（#1505）。 */
    private static final java.util.Set<String> PROJECT_SHARING_USE_CASES = java.util.Set.of(
            com.ses.service.ai.AiGatewayRequest.USE_MATCHING, com.ses.service.ai.AiGatewayRequest.USE_PROPOSAL_DRAFT);

    private final Clock clock;
    private final LegalEntityContextService legalEntityContextService;
    private final com.ses.service.security.LegalEntityReadinessService legalEntityReadinessService;
    @Autowired
    private EffectiveScopeSnapshotFactory effectiveScopeSnapshotFactory;

    @Autowired
    public CopilotExecutionContextFactory(Clock clock, LegalEntityContextService legalEntityContextService,
                                          com.ses.service.security.LegalEntityReadinessService legalEntityReadinessService) {
        this.clock = clock;
        this.legalEntityContextService = legalEntityContextService;
        this.legalEntityReadinessService = legalEntityReadinessService;
    }

    /** テストでsnapshot計算器を明示的に差し替えるためのconstructor。 */
    CopilotExecutionContextFactory(Clock clock, LegalEntityContextService legalEntityContextService,
                                   com.ses.service.security.LegalEntityReadinessService readiness,
                                   EffectiveScopeSnapshotFactory snapshotFactory) {
        this(clock, legalEntityContextService, readiness);
        this.effectiveScopeSnapshotFactory = snapshotFactory;
    }

    /** 既存の単体テスト/adapter構築用。通常実行はSpring注入のcontext serviceを使う。 */
    CopilotExecutionContextFactory(Clock clock, com.ses.mapper.AttendanceScopeMapper attendanceScopeMapper,
                                          OidcSecurityProperties oidcSecurityProperties,
                                          com.ses.service.accounting.AccountingTimezoneResolver timezoneResolver) {
        this(clock, new LegalEntityContextService(clock, attendanceScopeMapper, timezoneResolver,
                oidcSecurityProperties), null);
    }

    CopilotExecutionContextFactory(Clock clock, com.ses.mapper.AttendanceScopeMapper attendanceScopeMapper,
                                   OidcSecurityProperties oidcSecurityProperties,
                                   com.ses.service.accounting.AccountingTimezoneResolver timezoneResolver,
                                   com.ses.service.security.LegalEntityReadinessService legalEntityReadinessService) {
        this(clock, new LegalEntityContextService(clock, attendanceScopeMapper, timezoneResolver,
                oidcSecurityProperties), legalEntityReadinessService);
    }

    public CopilotExecutionContext create() {
        return create(true, false);
    }

    /**
     * legacy AI（マッチング・提案文・チャット）用 context（#1184）。
     *
     * <p>経営Copilotの集計は法人未設定行を混ぜ得るため {@link #create()} の readiness
     * （全表の法人backfill完了）を維持する。一方 legacy 入口は対象・候補の全てを
     * context 法人との完全一致で絞る（{@code LegacyAiEndpointBoundary} の対象検査、
     * {@code RuleMatchingEngine} の候補 {@code legal_entity_id =} 条件）ため、法人未設定
     * （NULL）や他法人の行は候補から外れるだけで混入しない。見本データ等の法人未設定行が
     * 1件残るだけで全員のマッチング・提案文が503になるのを避けるため、ここでは
     * 全表 readiness を要求しない。利用者自身の法人context（tenant・法人・scope snapshot）は
     * {@link #create()} と同じく必須であり、法人分離・権限は緩めない。</p>
     *
     * <p>マッチングと提案文の生成では、案件の範囲だけを社内で共有する範囲にする（#1505）。それ以外の用途
     * （用途不明を含む）は通常の範囲のまま。</p>
     */
    public CopilotExecutionContext createForLegacyAi(String useCase) {
        return create(false, PROJECT_SHARING_USE_CASES.contains(useCase == null ? "" : useCase));
    }

    private CopilotExecutionContext create(boolean requireLegalEntityReady, boolean shareProjects) {
        if (requireLegalEntityReady) {
            assertLegalEntityReady();
        }
        java.time.Instant asOf = clock.instant();
        String configuredTenantId = legalEntityContextService.requireTenantId();
        if (configuredTenantId == null || configuredTenantId.isBlank() || SecurityUtils.currentRole() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        // queryごとに一度だけ解決し、以降はcontext.zoneIdを正本として使う。
        ZoneId tenantZone = legalEntityContextService.resolveTenantZone(configuredTenantId);
        Long legalEntityId = legalEntityContextService.requireCurrentLegalEntityId(asOf, tenantZone);
        CopilotExecutionContext context = new CopilotExecutionContext(configuredTenantId, legalEntityId, asOf, tenantZone);
        if (effectiveScopeSnapshotFactory != null) {
            java.time.LocalDate asOfDate = asOf.atZone(tenantZone).toLocalDate();
            EffectiveScopeSnapshot snapshot = shareProjects
                    ? effectiveScopeSnapshotFactory.createWithSharedProjects(configuredTenantId, legalEntityId, asOfDate)
                    : effectiveScopeSnapshotFactory.create(configuredTenantId, legalEntityId, asOfDate);
            context.bindSnapshot(snapshot);
        }
        return context;
    }

    /**
     * 法人backfill未完了は利用者へ原因が分かる503にする（#836）。
     * 内部コードのままでは汎用文言に化け、legacy入口では404に隠蔽されていた。
     */
    private void assertLegalEntityReady() {
        if (legalEntityReadinessService == null) {
            throw BusinessException.of(503, "error.legalEntity.readinessUnavailable");
        }
        try {
            legalEntityReadinessService.assertReady();
        } catch (BusinessException e) {
            if (com.ses.service.security.LegalEntityReadinessService.BACKFILL_INCOMPLETE
                    .equals(e.getMessageKey())) {
                throw BusinessException.of(503, "error.legalEntity.backfillIncomplete");
            }
            throw e;
        }
    }

    /**
     * response直前の再認可用contextを作る。新しい現在時刻は生成せず、元queryのasOf/tenant/legal
     * entity/timezoneを再利用したうえで、権限サービスだけを現在値で再評価する。
     */
    public CopilotExecutionContext createReauthorization(CopilotExecutionContext original) {
        if (original == null || original.effectiveScopeSnapshot() == null) {
            throw BusinessException.of(403, "EXECUTION_CONTEXT_REQUIRED");
        }
        if (original.scope() != original.effectiveScopeSnapshot().scope()
                || !original.effectiveScopeSnapshot().scopeHash().equals(original.scopeHash())) {
            throw BusinessException.of(403, "EXECUTION_CONTEXT_SCOPE_MISMATCH");
        }
        assertLegalEntityReady();

        String currentTenantId = legalEntityContextService.requireTenantId();
        ZoneId currentZone = legalEntityContextService.resolveTenantZone(currentTenantId);
        Long currentLegalEntityId = legalEntityContextService.requireCurrentLegalEntityId(
                original.asOf(), original.zoneId());
        if (!original.tenantId().equals(currentTenantId)
                || !original.zoneId().equals(currentZone)
                || !original.legalEntityId().equals(currentLegalEntityId)) {
            throw BusinessException.of(403, "EXECUTION_CONTEXT_REAUTHORIZATION_MISMATCH");
        }

        EffectiveScopeSnapshot currentSnapshot = effectiveScopeSnapshotFactory == null ? null
                : effectiveScopeSnapshotFactory.create(original.tenantId(), original.legalEntityId(),
                original.asOfDate());
        if (currentSnapshot == null) {
            throw BusinessException.of(403, "EXECUTION_CONTEXT_REQUIRED");
        }
        CopilotExecutionContext reauthorization = new CopilotExecutionContext(
                original.tenantId(), original.legalEntityId(), original.asOf(), original.zoneId());
        reauthorization.bindSnapshot(currentSnapshot);
        return reauthorization;
    }
}
