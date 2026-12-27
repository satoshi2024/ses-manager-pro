package com.ses.service.security;

/** session の local の第二要素の証拠を、何で得たか。 */
public enum MfaEvidenceMethod {
    /** 認証アプリの6桁（TOTP）。 */
    TOTP,
    /** 一回限りの回復コード。 */
    RECOVERY_CODE,
    /**
     * 本人が覚えさせた端末（確認コードを省略した。#1527）。この session では第二要素を確かめていないので、権限の高い操作の前には
     * 改めて {@link #TOTP} が要る。
     */
    REMEMBERED_DEVICE
}
