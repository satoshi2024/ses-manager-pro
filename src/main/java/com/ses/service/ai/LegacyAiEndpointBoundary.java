package com.ses.service.ai;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.service.EngineerService;
import com.ses.service.ProjectService;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import com.ses.service.ai.copilot.CopilotExecutionContext;
import com.ses.service.ai.copilot.CopilotExecutionContextFactory;
import com.ses.service.ai.copilot.CopilotFeatureGate;
import com.ses.service.ai.copilot.scope.EffectiveScopeSnapshot;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.Set;

/**
 * 既存 /api/ai/match と /api/ai/chat はNF08 management-copilot入口とは別のlegacy local-only入口。
 * ただし本番provider・組織・営業・法人scopeを迂回することは許さない。
 */
@Component
public class LegacyAiEndpointBoundary {
    private final EngineerService engineerService;
    private final ProjectService projectService;
    private final DataScopeService dataScopeService;
    private final OrganizationScopeService organizationScopeService;
    private final CopilotExecutionContextFactory contextFactory;
    private final LegacyAiExecutionContextBinder contextBinder;
    private final CopilotFeatureGate featureGate;

    public LegacyAiEndpointBoundary(EngineerService engineerService, ProjectService projectService,
                                    DataScopeService dataScopeService,
                                    OrganizationScopeService organizationScopeService,
                                    CopilotExecutionContextFactory contextFactory,
                                    LegacyAiExecutionContextBinder contextBinder,
                                    CopilotFeatureGate featureGate) {
        this.engineerService = engineerService;
        this.projectService = projectService;
        this.dataScopeService = dataScopeService;
        this.organizationScopeService = organizationScopeService;
        this.contextFactory = contextFactory;
        this.contextBinder = contextBinder;
        this.featureGate = featureGate;
    }

    public Long requireLegalEntityId() {
        return createContext().legalEntityId();
    }

    public Engineer assertEngineer(Long id) {
        return assertEngineer(id, createContext());
    }

    /** 同一リクエストの認可判定で共有するExecutionContextを明示的に受け取る。 */
    public Engineer assertEngineer(Long id, CopilotExecutionContext context) {
        if (id == null || context == null) throw denied();
        EffectiveScopeSnapshot snapshot = context.effectiveScopeSnapshot();
        if (snapshot != null) {
            if (context.scope() != snapshot.scope() || !snapshot.allowsEngineer(id)) {
                throw denied();
            }
        } else {
            LocalDate asOf = context.asOfDate();
            if (dataScopeService != null && dataScopeService.isScoped()) {
                Set<Long> allowed = dataScopeService.allowedEngineerIds(asOf);
                if (allowed != null && !allowed.contains(id)) throw denied();
            }
            if (organizationScopeService != null && !organizationScopeService.hasFullAccess()) {
                Set<Long> allowed = organizationScopeService.allowedEngineerIds(asOf);
                if (allowed != null && !allowed.contains(id)) throw denied();
            }
        }
        Engineer engineer = engineerService.getById(id);
        Long expectedLegalEntityId = snapshot != null ? snapshot.legalEntityId() : context.legalEntityId();
        if (engineer == null || engineer.getLegalEntityId() == null
                || !expectedLegalEntityId.equals(engineer.getLegalEntityId())) throw denied();
        return engineer;
    }

    public Project assertProject(Long id) {
        return assertProject(id, createContext());
    }

    /** 同一リクエストの認可判定で共有するExecutionContextを明示的に受け取る。 */
    public Project assertProject(Long id, CopilotExecutionContext context) {
        if (id == null || context == null) throw denied();
        EffectiveScopeSnapshot snapshot = context.effectiveScopeSnapshot();
        if (snapshot != null) {
            if (context.scope() != snapshot.scope() || !snapshot.allowsProject(id)) {
                throw denied();
            }
        } else {
            LocalDate asOf = context.asOfDate();
            if (dataScopeService != null && dataScopeService.isScoped()) {
                Set<Long> allowed = dataScopeService.allowedProjectIds(asOf);
                if (allowed != null && !allowed.contains(id)) throw denied();
            }
            if (organizationScopeService != null && !organizationScopeService.hasFullAccess()) {
                Set<Long> allowed = organizationScopeService.allowedProjectIds(asOf);
                if (allowed != null && !allowed.contains(id)) throw denied();
            }
        }
        Project project = projectService.getById(id);
        Long expectedLegalEntityId = snapshot != null ? snapshot.legalEntityId() : context.legalEntityId();
        if (project == null || project.getLegalEntityId() == null
                || !expectedLegalEntityId.equals(project.getLegalEntityId())) throw denied();
        return project;
    }

    /** proposal-draftのような複合入力は、両方を同じ法人・組織scopeで再認可する。 */
    public void assertSameLegalEntity(Long engineerId, Long projectId) {
        assertSameLegalEntity(engineerId, projectId, createContext());
    }

    public void assertSameLegalEntity(Long engineerId, Long projectId, CopilotExecutionContext context) {
        if (context == null) throw denied();
        Engineer engineer = assertEngineer(engineerId, context);
        Project project = assertProject(projectId, context);
        if (!engineer.getLegalEntityId().equals(project.getLegalEntityId())) {
            throw denied();
        }
    }

    /** resource無しchat等でもmatch/proposalと同じai.enabled・provider境界を通す。 */
    public void assertEndpointAllowed() {
        assertEndpointAllowed(null);
    }

    /** 用途を特定した入口gate（#657）。用途不明の呼出しは外部providerを通さない。 */
    public void assertEndpointAllowed(String useCase) {
        if (featureGate == null) {
            throw new BusinessException(503, "AI機能は現在無効化されています。");
        }
        featureGate.assertLegacyEndpointAllowed(useCase);
    }

    public CopilotExecutionContext createContext() {
        return createContext(null);
    }

    /** 用途を特定して入口gateを通し、ExecutionContextを作る（#657）。 */
    public CopilotExecutionContext createContext(String useCase) {
        // feature gate → tenant/legal entity/scope の順。controllerへgate複製を置かない。
        assertEndpointAllowed(useCase);
        if (contextBinder == null || contextFactory == null) throw denied();
        try {
            // #1184 対象・候補は法人完全一致で絞るため、法人未設定行は外れるだけ。
            // 全表readiness（法人backfill完了）はlegacy入口では要求しない。
            return contextBinder.bind(contextFactory.createForLegacyAi(useCase));
        } catch (BusinessException e) {
            // #836 システム側503を、権限不足・対象なしの404に隠蔽しない。
            // 対象の存在を伏せる必要があるのはscope・法人contextの403系だけ。
            // 法人が1つも割り当てられていない設定漏れも、対象の有無とは関係がないため理由を返す。
            if (e.getCode() >= 500 || com.ses.service.security.LegalEntityContextService.NOT_ASSIGNED_KEY
                    .equals(e.getMessageKey())) {
                throw e;
            }
            throw denied();
        }
    }

    private BusinessException denied() {
        return BusinessException.of(404, "error.scope.notFound");
    }
}
