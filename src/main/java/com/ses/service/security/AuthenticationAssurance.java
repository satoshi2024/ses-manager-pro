package com.ses.service.security;

import java.time.Duration;
import java.time.Instant;

/**
 * 主体と session から決まる、認証の強さ（ENT-AUTH-D A1）。
 *
 * @param level      強さ
 * @param provedAt   その強さを確かめた時刻（{@link Level#NONE} なら null。IdP の保証では ID token の発行時刻で、無ければ null）
 * @param breakGlass 緊急の口座の session（incident に束縛された session）か
 * @param bootstrap  本番初回の期限付き bootstrap の session か
 * @param restrictedUntil 回復コードから登録し直した認証アプリで、権限の高い操作に使えるようになる時刻（制限が無ければ null）
 */
public record AuthenticationAssurance(Level level, Instant provedAt, boolean breakGlass, boolean bootstrap,
                                      Instant restrictedUntil) {

    public AuthenticationAssurance(Level level, Instant provedAt, boolean breakGlass, boolean bootstrap) {
        this(level, provedAt, breakGlass, bootstrap, null);
    }

    public enum Level {
        /** 第二要素の証拠が無い。 */
        NONE,
        /** 回復コードで確かめた（権限の高い操作には使えない）。 */
        LOCAL_RECOVERY_CODE,
        /** 覚えた端末で、確認コードを省略した（login と業務には使えるが、権限の高い操作の前には TOTP が要る。#1527）。 */
        LOCAL_REMEMBERED_DEVICE,
        /** 認証アプリ（TOTP）で確かめた。 */
        LOCAL_TOTP,
        /** IdP が多要素を保証した login。 */
        IDP_MFA
    }

    /** local の第二要素（TOTP・回復コード・覚えた端末）が済んでいるか。IdP の保証は数えない。 */
    public boolean localSecondFactorCompleted() {
        return level == Level.LOCAL_TOTP || level == Level.LOCAL_RECOVERY_CODE || level == Level.LOCAL_REMEMBERED_DEVICE;
    }

    /** 今の強さを {@code within} 以内に確かめたか（時刻が無い・未来の時刻は数えない）。 */
    public boolean provedWithin(Duration within, Instant now) {
        return provedAt != null && !provedAt.isAfter(now) && !provedAt.isBefore(now.minus(within));
    }

    /**
     * TOTP を {@code within} 以内に確かめたか（回復コード・覚えた端末・IdP の保証は数えない）。回復コードから登録し直した認証アプリの制限の間は、
     * どの使い手も別に確かめなくて済むよう、ここで false にする（ENT-AUTH-E N11）。
     */
    public boolean totpProvedWithin(Duration within, Instant now) {
        return level == Level.LOCAL_TOTP && !restricted(now) && provedWithin(within, now);
    }

    /** 回復コードから登録し直した認証アプリの制限の間か。 */
    public boolean restricted(Instant now) {
        return restrictedUntil != null && restrictedUntil.isAfter(now);
    }
}
