package com.ses.common.exception;

import lombok.Getter;

/**
 * 業務例外クラス
 * ビジネスロジック上のエラーを表現する実行時例外
 */
@Getter
public class BusinessException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * エラーコード
     */
    private final int code;
    private final String messageKey;
    private final Object[] args;
    /** 429のRetry-After（秒）。裏ジョブが残りを止めて再開する時刻の算出に使う（#1715）。 */
    private final Integer retryAfterSeconds;

    /**
     * エラーメッセージのみ指定するコンストラクタ
     * デフォルトのエラーコード500を使用
     *
     * @param message エラーメッセージ
     */
    public BusinessException(String message) {
        super(message);
        this.code = 400;
        this.messageKey = null;
        this.args = null;
        this.retryAfterSeconds = null;
    }

    /**
     * エラーコードとメッセージを指定するコンストラクタ
     *
     * @param code    エラーコード
     * @param message エラーメッセージ
     */
    public BusinessException(int code, String message) {
        super(message);
        this.code = code;
        this.messageKey = null;
        this.args = null;
        this.retryAfterSeconds = null;
    }

    /** 安全な外向き文言を維持しつつ、内部診断用の原因例外を保持する。 */
    public BusinessException(int code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.messageKey = null;
        this.args = null;
        this.retryAfterSeconds = null;
    }

    /** 文言キー付きの派生例外（監査用の追加情報を運ぶ等）のためのコンストラクタ。 */
    protected BusinessException(int code, String messageKey, Object[] args) {
        super(messageKey); // For stacktrace
        this.code = code;
        this.messageKey = messageKey;
        this.args = args;
        this.retryAfterSeconds = null;
    }

    protected BusinessException(int code, String messageKey, Integer retryAfterSeconds) {
        super(messageKey);
        this.code = code;
        this.messageKey = messageKey;
        this.args = null;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    /** 文言キー付きで、内部診断用の原因例外も保持する（#1247。画面文言はキーの解決結果だけ）。 */
    protected BusinessException(int code, String messageKey, Object[] args, Throwable cause) {
        super(messageKey, cause);
        this.code = code;
        this.messageKey = messageKey;
        this.args = args;
        this.retryAfterSeconds = null;
    }

    public static BusinessException of(String messageKey, Object... args) {
        return new BusinessException(400, messageKey, args);
    }

    public static BusinessException of(int code, String messageKey, Object... args) {
        return new BusinessException(code, messageKey, args);
    }

    /** 429（呼び出し制限）。Retry-After秒数を運び、呼び出し側が残りを止めて待てるようにする。 */
    public static BusinessException rateLimited(String messageKey, Integer retryAfterSeconds) {
        return new BusinessException(429, messageKey, retryAfterSeconds);
    }

    /** 文言キー付き業務例外に元の例外を cause として残す（ログ・診断用。画面には出さない）。 */
    public static BusinessException withCause(int code, String messageKey, Throwable cause) {
        return new BusinessException(code, messageKey, null, cause);
    }
}
