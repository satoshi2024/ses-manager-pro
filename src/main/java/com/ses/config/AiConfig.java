package com.ses.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import jakarta.annotation.PostConstruct;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * AI連携設定クラス
 * 将来のAI API統合のためのプレースホルダー設定
 * application.ymlの ai.* プレフィックスで設定可能
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "ai")
public class AiConfig {

    /**
     * AI機能の有効/無効フラグ
     */
    private boolean enabled = false;

    /**
     * 経営コパイロット専用feature flag。既定は無効。
     */
    private boolean managementCopilotEnabled = false;

    /**
     * 運用者の確認チェックリスト（補助項目）。全項目の明示trueが必要だが、これだけでは外部送信を許可しない。
     * 外部送信の正本は {@link #externalSendApproval}（署名済み決定IDに束縛した承認設定）である。
     */
    private ProductionGates productionGates = new ProductionGates();

    /**
     * NF08 外部送信の承認設定。署名済み決定ID・モデル・用途・宛先・費用上限が完全かつ一致する場合だけ
     * 外部送信を許可する。既定は全項目未設定であり、未設定・不一致はfail-closedとする。
     */
    private ExternalSendApproval externalSendApproval = new ExternalSendApproval();

    /** NF08 外部送信承認の有効期間監視（失効前警告の時期）。承認内容ではないためdigestに含めない。 */
    private ExternalSendMonitor externalSendMonitor = new ExternalSendMonitor();

    /**
     * AIプロバイダー名（例: openai, gemini, claude）
     */
    private String provider;

    /**
     * AI APIキー
     */
    private String apiKey;

    /**
     * AI APIエンドポイントURL
     */
    private String apiUrl;

    /**
     * OpenAI互換providerの許可ホスト（{@code ai.allowed-host}、完全一致）。
     * {@code ai.api-url} から導出しない: URLと独立に明示され、一致しない場合は送信しない（fail-closed、#657）。
     */
    private String allowedHost;

    /**
     * 使用するAIモデル名
     */
    private String model;

    /**
     * 最大トークン数（全用途共通の上限。用途別上限 {@link #maxTokensByUseCase} と
     * 小さい方を実際に使う。0以下は共通上限なし）
     */
    private int maxTokens = 4096;

    /** 用途ごとの出力トークン上限（{@code ai.max-tokens-by-use-case.*}、#724 AI-06）。 */
    private MaxTokensByUseCase maxTokensByUseCase = new MaxTokensByUseCase();

    /**
     * thinking無効化（{@code ai.thinking-disabled}、#815/#818）。通常用途は短いJSON・
     * 構造化解析が中心でthinkingの恩恵より、出力上限をthinkingが食って本文が切れる
     * （提案文1024で実測）・遅延・token浪費の害が大きいため既定で無効化する。
     * ただし {@code "thinking":{"type":"disabled"}} はDeepSeek系の指定であり、
     * 未知パラメータを拒否するproviderへ送らないよう、送信はmodel名または
     * 許可ホストがDeepSeek系の場合だけに限る（OpenAiCompatibleTextServiceImpl）。
     */
    private boolean thinkingDisabled = true;

    /** マッチングAI説明の締切り・件数・cache（{@code ai.matching-explanation.*}、#724 AI-06）。 */
    private MatchingExplanation matchingExplanation = new MatchingExplanation();

    /** 通常用途の外部送信の利用上限（{@code ai.usage-limit.*}、#724 AI-06）。 */
    private UsageLimit usageLimit = new UsageLimit();

    /**
     * 用途の出力トークン上限。共通 {@link #maxTokens} と用途別上限の小さい方を返す。
     * どちらも0以下なら0（providerへ上限を付けない）。経営Copilotは承認snapshot側の
     * 上限（{@link #maxTokens}）で束縛されるため、ここでは共通値だけを返す。
     */
    public int maxOutputTokensFor(String useCase) {
        int perUseCase = maxTokensByUseCase == null ? 0 : maxTokensByUseCase.forUseCase(useCase);
        if (maxTokens <= 0) {
            return Math.max(0, perUseCase);
        }
        if (perUseCase <= 0) {
            return maxTokens;
        }
        return Math.min(maxTokens, perUseCase);
    }

    /**
     * 用途ごとの出力トークン上限（#724 AI-06）。短いJSONで足りるマッチング説明に
     * 取込解析と同じ4096を許すと、暴走・長文応答の費用上限が用途の必要量と無関係になる。
     * 0以下はその用途の個別上限なし（共通 {@link #maxTokens} のみ）。
     */
    @Data
    public static class MaxTokensByUseCase {
        /** マッチング説明（短いJSON＋thinking分）。 */
        private int matching = 2048;
        /** チャット。 */
        private int chat = 1024;
        /** 提案文の下書き。 */
        private int proposalDraft = 1024;
        /** スキルシート取込解析（構造化出力が大きい）。 */
        private int ingestResume = 4096;
        /** 案件メール取込解析。 */
        private int ingestProject = 4096;
        /** BP要員空き取込解析。 */
        private int ingestBpAvailability = 4096;
        /** 学習候補。 */
        private int learningCandidate = 512;

        int forUseCase(String useCase) {
            if (useCase == null) {
                return 0;
            }
            return switch (useCase) {
                case "MATCHING" -> matching;
                case "CHAT" -> chat;
                case "PROPOSAL_DRAFT" -> proposalDraft;
                case "INGEST_RESUME" -> ingestResume;
                case "INGEST_PROJECT" -> ingestProject;
                case "INGEST_BP_AVAILABILITY" -> ingestBpAvailability;
                case "LEARNING_CANDIDATE" -> learningCandidate;
                default -> 0;
            };
        }
    }

    /**
     * マッチングAI説明の遅延・呼出回数の上限（#724 AI-06）。
     * 全体締切りを過ぎた候補はAIを待たず規則の理由で返す。
     */
    @Data
    public static class MatchingExplanation {
        /** 説明全体の締切り（ms）。既定15秒。0以下は締切りなし（非推奨）。 */
        private long deadlineMs = 15_000;
        /** AI説明を付ける上位件数。既定5件。0以下はAI説明なし（全件規則の理由）。 */
        private int maxExplanations = 5;
        /** 説明cacheのTTL（秒）。既定1時間。0以下はcache無効。 */
        private long cacheTtlSeconds = 3600;
        /** 説明cacheの最大保持件数（プロセス内）。 */
        private int cacheMaxEntries = 1000;
        /**
         * 締切り・失敗で説明が付かなかった候補を再送しない期間（秒、#817）。
         * 同じ画面を開き直すたびに未説明候補だけ送り直してtokenを消費しないため。
         * 成功した説明のcacheが入ればそちらを優先する。0以下は再送抑止なし。
         */
        private long retrySuppressionSeconds = 600;
    }

    /**
     * 通常用途（#657）の外部送信の利用上限（#724 AI-06）。
     * <p>経営Copilotの費用ledgerは円建てだが、通常用途には承認済み単価が無いため
     * token建てで数える（provider応答のusageを監査へ記録し、それを集計する）。
     * 0以下はその上限なし。既定は暴走を止めるための有限値であり、
     * 利用量が増えたら運用で引き上げる。</p>
     */
    @Data
    public static class UsageLimit {
        /** tenantごとのJST暦日あたり総token上限（入力+出力）。 */
        private long tenantDailyTokens = 2_000_000;
        /** tenantごとのJST暦月あたり総token上限（入力+出力）。 */
        private long tenantMonthlyTokens = 20_000_000;
        /** 利用者ごとのJST暦日あたり外部送信回数上限（全通常用途合計）。 */
        private int userDailyRequests = 500;
    }

    /**
     * 実providerへの外部送信。G10 既定は false。true は GATE-S17-G10-PROD 後のみ。
     * prodでtrueにする場合は {@link #externalSendApproval} が完全でなければ起動を拒否する。
     */
    private boolean externalSendEnabled = false;

    /**
     * 通常のAI機能（チャット・マッチング・提案文・取込解析）の外部送信許可
     * （{@code ai.ordinary-external-send.*}、#657）。NF08 経営Copilotの
     * {@link #externalSendEnabled}（{@code ai.external-send-enabled}）とは別の設定であり、
     * どちらか一方を有効にしても他方は開かない。既定は全て無効で、
     * {@code enabled} と用途ごとの許可がそろった場合だけ外部providerへ送信する。
     */
    private OrdinaryExternalSend ordinaryExternalSend = new OrdinaryExternalSend();

    /** {@link #externalSendCostLedger} の値: DBの永続費用ledger（本番で唯一許可する方式）。 */
    public static final String COST_LEDGER_PERSISTENT = "persistent";
    /** {@link #externalSendCostLedger} の値: プロセス内の計数（test/local専用。再起動で0に戻る）。 */
    public static final String COST_LEDGER_MEMORY = "memory";

    /**
     * NF08 外部送信の費用上限ledger（{@code ai.external-send-cost-ledger}）。既定は {@code persistent}。
     * prodで external-send=true の場合、{@code persistent} と完全一致しない値（{@code memory}・空白付き・大文字等）は
     * 起動を拒否する（B2c-2でgatewayを永続ledgerへ接続した後も {@code memory} は拒否のまま）。
     */
    private String externalSendCostLedger = COST_LEDGER_PERSISTENT;

    /**
     * 通常機能の外部送信許可（#657）。用途ごとに分けるのは、取込解析は原文に個人情報を
     * 含むためである。チャット等の許可で取込解析は開かず、逆も同じ。
     * 学習候補（LEARNING_CANDIDATE）と経営Copilotはこの設定の対象外（許可項目を持たない）。
     */
    @Data
    public static class OrdinaryExternalSend {
        /** 通常機能の外部送信そのものの明示有効化。用途許可だけでは送信しない。 */
        private boolean enabled = false;
        /** チャット（CHAT）。構造化fieldのallow-listと自由文の連絡先の伏せ字を通す。自由文中の氏名・会社名は確実には除去できない。 */
        private boolean chat = false;
        /** マッチング（MATCHING）。同上。 */
        private boolean matching = false;
        /** 提案文（PROPOSAL_DRAFT）。同上。 */
        private boolean proposalDraft = false;
        /** スキルシート取込解析（INGEST_RESUME）。原文に個人情報を含む。 */
        private boolean ingestResume = false;
        /** 案件メール取込解析（INGEST_PROJECT）。原文に個人情報を含み得る。 */
        private boolean ingestProject = false;
        /** 要員空き取込解析（INGEST_BP_AVAILABILITY）。原文に個人情報を含み得る。 */
        private boolean ingestBpAvailability = false;
    }

    /** skill learning candidateのprovider timeout。gapのrule計算を待たせない。 */
    private long learningCandidateTimeoutMs = 2000;

    /** AI候補を人が判断できる有効期間（分）。期限後のaccept/rejectは拒否する。 */
    private long learningCandidateTtlMinutes = 60;

    private Retention retention = new Retention();
    private Evaluation evaluation = new Evaluation();

    @PostConstruct
    void validateRetentionBoundary() {
        if (retention == null || retention.rawPromptDays != 0
                || retention.purgeBatchSize < 1 || retention.purgeBatchSize > 1000
                || retention.purgeFixedDelayMs < 1000 || retention.purgeFixedDelayMs > 86_400_000L) {
            throw new IllegalStateException("AI raw prompt retentionは0、purge設定はboundedである必要があります");
        }
    }

    @Data
    public static class Retention {
        private int redactedDays = 730;
        private int rawPromptDays = 0;
        private int purgeBatchSize = 100;
        private long purgeFixedDelayMs = 86_400_000L;
    }

    @Data
    public static class Evaluation {
        private int minSegmentCount = 5;
        private int maxRegressionPp = 5;
        private double maxLatencyP95Multiplier = 2.0;
    }

    /**
     * 運用者確認チェックリスト（補助項目）。各項目は対応する承認設定の証跡と組で確認する。
     * 対応関係は {@code .kiro/specs/ai-management-copilot/external-send-approval-gate.md} を正とする。
     */
    @Data
    public static class ProductionGates {
        private boolean ownerApproved;
        private boolean approvedCatalog;
        private boolean allowedRoles;
        private boolean providerContract;
        private boolean nf07Approved;
        private boolean dg08Approved;
        private boolean existingAiProductionGate;
        private boolean retentionApproved;
        private boolean costLimitApproved;
        private boolean humanEscalation;
    }

    /**
     * 外部送信承認設定（ai.external-send-approval.*）。値は署名済み決定書の転記であり、
     * 秘密値を含めない。日付はISO-8601（JST業務日）で指定する。
     */
    @Data
    public static class ExternalSendApproval {
        /** モデル・用途・宛先・費用上限を束ねる署名済み決定ID。 */
        private String decisionId;
        /** DG-08（provider/DPA/越境/role/retention/cost/escalation）決定ID。 */
        private String dg08DecisionId;
        /** NF07 privacy policy（PII inventory/retention）承認ID。 */
        private String nf07PolicyId;
        /** provider DPA締結の参照ID。 */
        private String dpaReference;
        /** 署名日（yyyy-MM-dd）。未来日は拒否する。 */
        private String signedOn;
        /** 失効日（yyyy-MM-dd）。当日以降は拒否する。 */
        private String expiresOn;
        /** 承認済みprovider。ai.providerと一致しなければならない。 */
        private String provider;
        /** 承認済みmodel ID。ai.modelと完全一致しなければならない。 */
        private String model;
        /** 承認済み用途。現時点で受理するのは MANAGEMENT_COPILOT のみ。 */
        private List<String> purposes = new ArrayList<>();
        /**
         * 承認済みdata category（送信してよいfield id）。管理Copilotの最小field
         * （catalog.queryId / catalog.catalogVersion / summary.claimKeys）の部分集合に限る。
         */
        private List<String> dataCategories = new ArrayList<>();
        /** 承認済み送信先host。ai.api-urlの宛先と一致しなければならない。 */
        private String destinationHost;
        private CostLimit costLimit = new CostLimit();
        /**
         * 決定書に記載された承認内容のdigest（SHA-256、小文字hex 64桁）。現行設定から再計算した値と一致しなければ
         * 承認しない。同じ決定IDのまま上限・用途・期限等を書き換えた設定を検出するためである。
         */
        private String approvalDigest;
    }

    /** 外部送信承認の有効期間監視。 */
    @Data
    public static class ExternalSendMonitor {
        /** 失効の何日前から警告（WARN log・監視metricのEXPIRING）とするか。1〜366日。 */
        private Integer expiryWarningDays = 30;
    }

    /** 署名済み決定に記載された費用上限と料金単価（円換算済み、安全余裕込み）。 */
    @Data
    public static class CostLimit {
        /** 1回の外部送信の費用上限見積りの上限（円）。 */
        private Integer perRequestYen;
        /** JST暦日あたりの累計上限（円）。 */
        private Integer dailyYen;
        /** JST暦月あたりの累計上限（円）。 */
        private Integer monthlyYen;
        /** 入力1,000 tokenあたりの単価（円）。 */
        private BigDecimal inputYenPerThousandTokens;
        /** 出力（thinking含む）1,000 tokenあたりの単価（円）。 */
        private BigDecimal outputYenPerThousandTokens;
        /** 1回の外部送信で許可するprompt最大byte数（UTF-8）。 */
        private Integer maxRequestBytes;
        /** thinking token上限。thinkingを使わないmodelは0。 */
        private Integer maxThinkingTokens = 0;
    }
}
