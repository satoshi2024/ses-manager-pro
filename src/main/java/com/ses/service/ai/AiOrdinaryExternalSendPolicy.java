package com.ses.service.ai;

import com.ses.config.AiConfig;

import java.util.Set;

/**
 * 通常のAI機能（チャット・マッチング・提案文・取込解析）の外部送信許可（#657）。
 *
 * <p>入口gate（{@code CopilotFeatureGate#assertLegacyEndpointAllowed(String)}）・
 * 最終gate（{@code AiExecutionGatewayImpl#assertFinalProviderBoundary}）・画面のモック表示が
 * 同じ判定を使うための正本。判定を複製すると、入口だけ開いて最終gateで落ちる等の解釈差が生じる。</p>
 *
 * <p>許可条件は全て必須（fail-closed）: {@code ai.enabled} ∧ 登録済みの非local provider ∧
 * {@code ai.ordinary-external-send.enabled} ∧ 用途ごとの許可。設定が欠ければ送らない。
 * 取込解析は原文に個人情報を含むため用途ごとに分け、チャット等の許可では開かない。</p>
 *
 * <p>NF08（経営Copilot）とは分離する。{@code ai.external-send-enabled}・署名済み承認設定は
 * ここでは一切見ず、この設定で経営Copilotや学習候補（LEARNING_CANDIDATE）は開かない
 * （許可項目自体を持たない）。prodがNF08の {@code external-send=true} を起動拒否する挙動も変わらない。</p>
 */
public final class AiOrdinaryExternalSendPolicy {

    /** 構造化fieldのallow-list＋自由文の連絡先の伏せ字を通して送る通常用途。自由文中の氏名・会社名までは除去できない（{@code AiPiiMasker#maskContacts}）。 */
    public static final Set<String> MASKED_USE_CASES = Set.of(
            AiGatewayRequest.USE_CHAT,
            AiGatewayRequest.USE_MATCHING,
            AiGatewayRequest.USE_PROPOSAL_DRAFT);

    /** 原文に個人情報を含むため用途ごとに許可を分ける取込用途。 */
    public static final Set<String> INGEST_USE_CASES = Set.of(
            AiGatewayRequest.USE_INGEST_RESUME,
            AiGatewayRequest.USE_INGEST_PROJECT,
            AiGatewayRequest.USE_INGEST_BP);

    private AiOrdinaryExternalSendPolicy() {
    }

    /** この用途を外部providerへ送ってよいか。local provider・未登録値・対象外用途は全てfalse。 */
    public static boolean permits(AiConfig config, String useCase) {
        if (config == null || useCase == null || !config.isEnabled()) {
            return false;
        }
        AiConfig.OrdinaryExternalSend ordinary = config.getOrdinaryExternalSend();
        if (ordinary == null || !ordinary.isEnabled() || !isExternalProvider(config)) {
            return false;
        }
        return switch (useCase) {
            case AiGatewayRequest.USE_CHAT -> ordinary.isChat();
            case AiGatewayRequest.USE_MATCHING -> ordinary.isMatching();
            case AiGatewayRequest.USE_PROPOSAL_DRAFT -> ordinary.isProposalDraft();
            case AiGatewayRequest.USE_INGEST_RESUME -> ordinary.isIngestResume();
            case AiGatewayRequest.USE_INGEST_PROJECT -> ordinary.isIngestProject();
            case AiGatewayRequest.USE_INGEST_BP -> ordinary.isIngestBpAvailability();
            // MANAGEMENT_COPILOT（NF08）・LEARNING_CANDIDATE・未知用途はこの設定では開かない。
            default -> false;
        };
    }

    /** 設定providerが登録済みの非local providerか。未登録値は外部ともみなさない（最終gateが拒否する）。 */
    public static boolean isExternalProvider(AiConfig config) {
        if (config == null) {
            return false;
        }
        try {
            return !new AiProviderRegistry().requireRegistered(config.getProvider()).localOnly();
        } catch (RuntimeException ex) {
            return false;
        }
    }
}
