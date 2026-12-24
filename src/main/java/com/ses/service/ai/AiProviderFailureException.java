package com.ses.service.ai;

import com.ses.common.exception.BusinessException;

/**
 * provider応答を受け取った後の失敗（解析失敗・打ち切り等）で、
 * 応答に含まれていたtoken usageを外部送信監査へ運ぶための例外（#833）。
 *
 * <p>provider側では課金済みでも、本文の解析に失敗すると従来はusageが捨てられ、
 * 監査RESULTのtokenが「-」になって請求と突き合わなかった。
 * 利用者向けのcode・文言キーは通常の {@link BusinessException} と同じで、
 * usageは監査記録にだけ使う（応答本文・promptは保持しない）。</p>
 */
public class AiProviderFailureException extends BusinessException {

    private static final long serialVersionUID = 1L;

    /** providerが返したtoken usage。応答に無ければnull（推定で埋めない）。 */
    private final CopilotProviderUsage usage;

    /**
     * providerから受け取ったHTTP状態コード（#878）。応答を受け取った証拠として
     * 外部送信監査のoutcome/reason区分にだけ使う。応答の有無が分からない失敗
     * （通信失敗・タイムアウト）ではnullのままにし、推定で埋めない。
     */
    private final Integer providerHttpStatus;

    /**
     * 送信前の設定検査で止まり、providerへ1byteも送っていないことが確定しているか（#1189）。
     * true の場合、外部送信監査は MAY_HAVE_BEEN_SENT ではなく NOT_STARTED とし、
     * 利用上限も消費しない。
     */
    private final boolean notStarted;

    public AiProviderFailureException(int code, String messageKey, CopilotProviderUsage usage,
                                      Object... args) {
        this(false, code, messageKey, usage, null, args);
    }

    public AiProviderFailureException(int code, String messageKey, CopilotProviderUsage usage,
                                      Integer providerHttpStatus, Object... args) {
        this(false, code, messageKey, usage, providerHttpStatus, args);
    }

    // notStarted を先頭に置き、public コンストラクタ（先頭 int）との曖昧さを避ける。
    private AiProviderFailureException(boolean notStarted, int code, String messageKey,
                                       CopilotProviderUsage usage, Integer providerHttpStatus,
                                       Object... args) {
        super(code, messageKey, args);
        this.usage = usage;
        this.providerHttpStatus = providerHttpStatus;
        this.notStarted = notStarted;
    }

    /** 送信前の設定検査（APIキー未設定・許可host不一致等）で止めた失敗（#1189）。 */
    public static AiProviderFailureException notStarted(int code, String messageKey) {
        return new AiProviderFailureException(true, code, messageKey, null, null);
    }

    /** providerへ送っていないことが確定しているか（#1189）。 */
    public boolean notStarted() {
        return notStarted;
    }

    public CopilotProviderUsage usage() {
        return usage;
    }

    /** providerから受け取ったHTTP状態コード。未受領・不明ならnull。 */
    public Integer providerHttpStatus() {
        return providerHttpStatus;
    }
}
