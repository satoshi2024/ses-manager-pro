package com.ses.service.security;

/** ファイルscannerの判定結果。感染内容やsecretはreasonへ含めない。 */
public record FileScanResult(Status status, String scannerVersion, String reason) {

    public enum Status {
        CLEAN,
        INFECTED,
        UNAVAILABLE
    }

    /** file の側の問題で検査できない理由（検査の engine は動いている）。再検査の画面が、残りを続けるかの判断に使う。 */
    public static final String REASON_FILE_SIZE = "file size is outside the allowed range";
    public static final String REASON_FILE_SIGNATURE = "file signature does not match the extension";
    public static final String REASON_FILE_UNREADABLE = "file validation failed";

    /** 理由が file の側の問題か（それ以外の UNAVAILABLE は、検査の engine が使えない）。 */
    public static boolean isFileReason(String reason) {
        return REASON_FILE_SIZE.equals(reason) || REASON_FILE_SIGNATURE.equals(reason)
                || REASON_FILE_UNREADABLE.equals(reason);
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
