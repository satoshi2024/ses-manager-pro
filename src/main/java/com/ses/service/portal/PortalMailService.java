package com.ses.service.portal;

import java.time.LocalDateTime;

/**
 * portal向けメール送信（招待・通知・パスワード再設定）。既存MailService（t_mail_delivery + DRY_RUN）を利用する。
 * リンクは相対URL（return URL等）を組み立てる際に安全な形だけを使う（design §5）。
 * token入りURLはログにも配信履歴にも残さない（MailServiceがtokenクエリを伏せて保存する: #651）。
 */
public interface PortalMailService {

    /**
     * リンク付きメールを送れる公開host設定か、招待・tokenを作り替える前に確かめる（#1705）。
     * 本番で {@code portal.base-domain} が初期値（localhost・ループバック・空）のままなら
     * 503（{@code error.portal.baseDomainNotConfigured}）で止める。送信失敗を握る入口
     * （招待作成・再送）でも、画面成功・メール未送信・旧token失効を防ぐための事前確認。
     * 開発環境（prod以外）では何もしない。
     */
    void assertPublicHostConfigured();

    /**
     * 招待メールを送信する（#1200）。本文に招いた会社名・相手の会社名・期限の日時を書く
     * （迷惑メールと区別できるように）。tokenは本文のリンクにのみ含め、ログへ出さない。
     *
     * @param inviterCompanyName 招いた会社（自社）の名前。未設定時はnull可
     * @param organizationName   招待先の会社名（顧客名/BP会社名）。未解決時はnull可
     * @param expiresAt          招待の有効期限
     */
    void sendInvitation(String to, String token, String inviterCompanyName,
                        String organizationName, LocalDateTime expiresAt);

    /**
     * パスワード再設定メールを送信する（#1202）。本文に会社名・相手の会社名・期限の日時を書く。
     * tokenは本文のリンクにのみ含め、ログへ出さない。
     */
    void sendPasswordReset(String to, String token, String inviterCompanyName,
                           String organizationName, LocalDateTime expiresAt);

    /**
     * portal通知メールを送信する（R4.1）。relativeLinkはportal内の相対パスのみ。
     */
    void sendNotification(String to, String subject, String body, String relativeLink);

    /** 公開hostが設定済みか（初期値の localhost・ループバック・空でないか）。初期設定のチェックリスト（#1602）で使う。 */
    default boolean isPublicHostConfigured() {
        return true;
    }
}
