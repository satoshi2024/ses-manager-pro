package com.ses.service.storage;

import java.nio.file.FileSystemException;
import java.util.Locale;

/**
 * 文書Storageへの書込み失敗（#1247）。
 *
 * <p>従来は素の {@code RuntimeException("Storage書き込み失敗: ...")} で、呼出側は
 * DB失敗と区別できず、画面は汎用の「システムエラーが発生しました。」、ログにも
 * 容量不足（{@code No space left on device}）が残らなかった。本例外で書込み失敗であることと
 * 容量不足かどうかを型として運び、画面文言とログの両方で判別できるようにする。
 * 元の {@link java.io.IOException} は cause として保持する。</p>
 */
public class DocumentStorageException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** 書込み失敗の種別。NO_SPACE は保存先の容量不足（ENOSPC / quota 超過）。 */
    public enum Kind {
        NO_SPACE,
        WRITE_FAILED
    }

    private final Kind kind;

    public DocumentStorageException(String operation, String key, Throwable cause) {
        super("Storage" + operation + "失敗: " + key, cause);
        this.kind = isNoSpace(cause) ? Kind.NO_SPACE : Kind.WRITE_FAILED;
    }

    public Kind getKind() {
        return kind;
    }

    public boolean isNoSpace() {
        return kind == Kind.NO_SPACE;
    }

    /** cause 連鎖のどこかに本例外があれば返す（無ければ null）。 */
    public static DocumentStorageException findInChain(Throwable throwable) {
        Throwable current = throwable;
        for (int depth = 0; current != null && depth < 32; depth++) {
            if (current instanceof DocumentStorageException storage) {
                return storage;
            }
            if (current.getCause() == current) {
                break;
            }
            current = current.getCause();
        }
        return null;
    }

    /**
     * 保存先へ書き込めなかった失敗かどうか。本例外を含む場合に加え、一時ファイル書込みなど
     * Storage 実装を通らない経路の容量不足（cause 連鎖の IOException の文言）も拾う。
     */
    public static boolean isStorageWriteFailure(Throwable throwable) {
        return findInChain(throwable) != null || isNoSpace(throwable);
    }

    /** ログ用の失敗種別名。書込み失敗でなければ null。 */
    public static String failureKindName(Throwable throwable) {
        DocumentStorageException storage = findInChain(throwable);
        if (storage != null) {
            return storage.getKind().name();
        }
        return isNoSpace(throwable) ? Kind.NO_SPACE.name() : null;
    }

    /** cause 連鎖の最深部の文言（ログに元の例外を残すため。秘匿化は呼出側で行う）。 */
    public static String rootCauseMessage(Throwable throwable) {
        Throwable current = throwable;
        for (int depth = 0; current != null && depth < 32; depth++) {
            Throwable cause = current.getCause();
            if (cause == null || cause == current) {
                return current.getMessage();
            }
            current = cause;
        }
        return current == null ? null : current.getMessage();
    }

    /** 容量不足（ENOSPC / quota）を示す例外かどうかを cause 連鎖全体で判定する。 */
    public static boolean isNoSpace(Throwable throwable) {
        Throwable current = throwable;
        for (int depth = 0; current != null && depth < 32; depth++) {
            if (current instanceof DocumentStorageException storage && storage.isNoSpace()) {
                return true;
            }
            String text = current.getMessage();
            if (current instanceof FileSystemException fileSystem && fileSystem.getReason() != null) {
                text = (text == null ? "" : text) + " " + fileSystem.getReason();
            }
            if (text != null) {
                String lower = text.toLowerCase(Locale.ROOT);
                if (lower.contains("no space left")
                        || lower.contains("not enough space")
                        || lower.contains("no space available")
                        || lower.contains("disk quota exceeded")
                        || lower.contains("insufficient storage")
                        || text.contains("容量不足")
                        || text.contains("空き容量")
                        || text.contains("ディスクがいっぱい")) {
                    return true;
                }
            }
            if (current.getCause() == current) {
                break;
            }
            current = current.getCause();
        }
        return false;
    }
}
