package com.ses.service.security;

/** ファイルscannerの判定結果。感染内容やsecretはreasonへ含めない。 */
public record FileScanResult(Status status, String scannerVersion, String reason) {

    public enum Status {
        CLEAN,
        INFECTED,
        UNAVAILABLE
    }

    /** file の側の問題で検査できない理由（検査の engine は動いている）。 */
    public static final String REASON_FILE_SIZE = "file size is outside the allowed range";
    public static final String REASON_FILE_SIGNATURE = "file signature does not match the extension";
    public static final String REASON_FILE_UNREADABLE = "file validation failed";
    /** engine がその file だけを検査できないと答えた（大きさの超過）。 */
    public static final String REASON_FILE_NOT_SCANNABLE = "scanner could not scan this file";
    /**
     * engine が error か知らない応答を返した（一時 file を書けない・memory 不足など）。その file の側か engine の側かは1件では決められない
     * （続いた時は engine の側とみなす）。
     */
    public static final String REASON_SCAN_ERROR = "scanner returned an error";

    /** 検査の engine が使えない理由（接続の失敗・timeout、応答せずに切られた、engine の設定が無い）。 */
    public static final String REASON_ENGINE_CONNECTION = "scanner connection failed";
    public static final String REASON_ENGINE_NO_RESPONSE = "scanner did not respond";
    public static final String REASON_ENGINE_NOT_CONFIGURED = "scanner is not configured";

    /**
     * 理由が、検査の engine が使えないことか。再検査の画面が残りを止めるかの判断に使う。これ以外の UNAVAILABLE は、その file だけが検査
     * できない（残りは検査できる）ものとして扱う。
     */
    public static boolean isEngineReason(String reason) {
        return REASON_ENGINE_CONNECTION.equals(reason) || REASON_ENGINE_NO_RESPONSE.equals(reason)
                || REASON_ENGINE_NOT_CONFIGURED.equals(reason);
    }

    public static FileScanResult clean(String version) {
        return new FileScanResult(Status.CLEAN, version, null);
    }

    public static FileScanResult infected(String version) {
        return new FileScanResult(Status.INFECTED, version, "malware signature detected");
    }

    public static FileScanResult unavailable(String reason) {
        return new FileScanResult(Status.UNAVAILABLE, null, reason);
    }
}
