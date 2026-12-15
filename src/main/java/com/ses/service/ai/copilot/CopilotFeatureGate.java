package com.ses.service.ai.copilot;

import com.ses.common.exception.BusinessException;
import com.ses.config.AiConfig;
import com.ses.service.ai.AiProductionApprovalGate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Set;

/** Copilotのquery/citation/evaluation/export/scheduler共通fail-closed gate。 */
@Component
public class CopilotFeatureGate {
    private final AiConfig aiConfig;
    private final AiProductionApprovalGate productionApprovalGate;

    @Autowired
    public CopilotFeatureGate(AiConfig aiConfig, AiProductionApprovalGate productionApprovalGate) {
        this.aiConfig = aiConfig;
        this.productionApprovalGate = productionApprovalGate;
    }

    /** 手動構築テスト用。実運用のSpring beanは独立gateを注入する。 */
    public CopilotFeatureGate(AiConfig aiConfig) {
        this(aiConfig, new AiProductionApprovalGate(aiConfig));
    }

    public void assertQueryAllowed() { assertInferenceAllowed(); }
    public void assertCitationAllowed() { assertInferenceAllowed(); }
    public void assertEvaluationAllowed() { assertInferenceAllowed(); }
    public void assertExportAllowed() { assertInferenceAllowed(); }

    /**
     * legacy match/proposal-draft/chat入口の共通feature gate。
     * management-copilot専用flagは要求せず、ai.enabledとproduction provider境界だけを見る。
     */
    public void assertLegacyEndpointAllowed() {
        assertLegacyEndpointAllowed(null);
    }

    /**
     * 用途を特定したlegacy入口gate（#657）。最終gate（AiExecutionGatewayImpl）と同じ
     * {@link com.ses.service.ai.AiOrdinaryExternalSendPolicy} で判定し、通常機能の明示許可が
     * そろった用途だけ非local providerを通す。用途不明（null）・取込用途・許可不足は従来どおり
     * NF08のproduction境界で拒否する（NF08の承認設定でlegacyは開かない）。
     */
    public void assertLegacyEndpointAllowed(String useCase) {
        if (!aiConfig.isEnabled()) {
            throw new BusinessException(503, "AI機能は現在無効化されています。");
        }
        if (useCase != null
                && com.ses.service.ai.AiOrdinaryExternalSendPolicy.MASKED_USE_CASES.contains(useCase)
                && com.ses.service.ai.AiOrdinaryExternalSendPolicy.permits(aiConfig, useCase)) {
            return;
        }
        productionApprovalGate.assertProviderAllowed(aiConfig.getProvider(),
                AiProductionApprovalGate.PURPOSE_LEGACY_ENDPOINT);
    }

    /**
     * retention purgeは推論/外部送信ではなく安全なmaintenanceであり、flag OFFでも実行可能。
     * external-sendが有効でも署名済み承認設定が完全なら保存期間の遵守を優先して止めない。
     * 承認が失効日経過・署名日前だけで無効な場合も、外部送信は停止したまま保存期間の遵守を優先して止めない
     * （失効しても起動は継続するため、purgeまで止めると保存期間を超えてデータが残る）。
     * 承認設定に構造的な不足があるexternal-send有効化は設定誤りとしてfail-closedにする。
     */
    public void assertRetentionMaintenanceAllowed() {
        if (aiConfig.isExternalSendEnabled()) {
            AiProductionApprovalGate.AiExternalSendGateStatus decision = productionApprovalGate.externalSendStatus();
            if (decision == null || !(decision.approved() || decision.onlyTemporalViolations())) {
                throw new BusinessException(503, "コパイロットの外部provider送信は許可されていません。");
            }
        }
    }

    private void assertInferenceAllowed() {
        if (!aiConfig.isEnabled()) {
            throw new BusinessException(503, "AI機能は現在無効化されています。");
        }
        if (!aiConfig.isManagementCopilotEnabled()) {
            throw new BusinessException(503, "経営コパイロットは現在無効化されています。");
        }
        // providerの空/未知値、外部送信、承認設定、用途を一箇所でfail-closed判定する。
        productionApprovalGate.assertProviderAllowed(aiConfig.getProvider(),
                com.ses.service.ai.AiGatewayRequest.USE_COPILOT);
    }
}
