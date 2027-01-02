package com.ses.common.util;

import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

/**
 * 応答を書いている途中で利用者側の接続が切れたか（画面の移動・再読み込み・通信断）。
 *
 * <p>型だけで見分ける。「Broken pipe」などの文言で見分けると、DBや外部サービスとの通信の失敗まで
 * 利用者側の切断として隠してしまう。</p>
 */
public final class ClientDisconnects {

    private static final int MAX_DEPTH = 20;

    private ClientDisconnects() {
    }

    public static boolean isClientDisconnect(Throwable error) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < MAX_DEPTH; depth++) {
            // Tomcat の型は、別の組み込みサーバーでも動くように名前で見る。
            if (current instanceof AsyncRequestNotUsableException
                    || "ClientAbortException".equals(current.getClass().getSimpleName())) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
