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

    public AiProviderFailureException(int code, String messageKey, CopilotProviderUsage usage,
                                      Object... args) {
        super(code, messageKey, args);
        this.usage = usage;
    }

    public CopilotProviderUsage usage() {
        return usage;
    }
}
