package com.ses.service.ai;

/**
 * AIテキスト生成サービスインターフェース。
 * プロバイダ（Gemini / Mock 等）に依存しない共通API。
 */
public interface AiTextService {

    /** registryで設定providerと実装beanを照合するための固定ID。test doubleはnullでもよい。 */
    default String providerId() {
        return null;
    }

    /**
     * プロンプトを送信してテキスト応答を得る。
     *
     * @param prompt 送信するプロンプト
     * @return 生成されたテキスト
     * @throws com.ses.common.exception.BusinessException AI呼び出し失敗時（4xx=設定/入力起因、5xx=外部障害）
     */
    String generate(String prompt);

    /**
     * 用途別の出力token上限を付けて生成し、providerのtoken usageも返す（#724 AI-06）。
     * {@code maxOutputTokens} が0以下の場合は上限を付けない。既定実装は上限・usageなしで
     * {@link #generate} へ委譲する（local provider・test double用）。外部providerは
     * 上限をrequestへ反映し、応答のusage（Gemini {@code usageMetadata}／OpenAI互換
     * {@code usage}）を返すこと。
     */
    default AiGenerationResult generateWithUsage(String prompt, int maxOutputTokens) {
        return new AiGenerationResult(generate(prompt), null);
    }

    /**
     * 次の {@link #generate} が実際に使うmodel（#657）。既定値の補完やURL内嵌のmodelは
     * provider実装だけが知るため、外部送信監査は設定値（{@code ai.model}。空のことがある）ではなく
     * ここから取る。分からない実装（local・test double）はnullで、呼出側が設定値へ戻す。
     */
    default String effectiveModel() {
        return null;
    }

    /** 次の {@link #generate} の実際の宛先host。{@link #effectiveModel} と同じ扱い。 */
    default String effectiveDestinationHost() {
        return null;
    }

    /**
     * 送信前の設定検査（#1189）。外部providerはAPIキー・宛先URL・許可host等の
     * 設定不備をここで検出し、{@link AiProviderFailureException#notStarted} で止めること。
     * gatewayは利用上限の予約・送信前監査より前にこれを呼ぶため、設定違いでは
     * 監査が「送信したかもしれない」にならず、上限も消費しない。
     * {@link #generate} 側の同じ検査は二重防御として残す。
     * local provider・test doubleは既定で何もしない。
     */
    default void assertSendConfiguration() {
    }
}
