package com.ses.service.portal;

import java.time.LocalDateTime;

/**
 * portal向けメール送信（招待・通知・パスワード再設定）。既存MailService（t_mail_delivery + DRY_RUN）を利用する。
 * リンクは相対URL（return URL等）を組み立てる際に安全な形だけを使う（design §5）。
 * token入りURLはログにも配信履歴にも残さない（MailServiceがtokenクエリを伏せて保存する: #651）。
 */
public interface PortalMailService {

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
}
