package com.ses.service.integration;

/** 外部メールプロバイダの境界。CRM/請求側はSMTP SDKへ直接依存しない。 */
public interface EmailProviderAdapter {
    void send(String recipient, String subject, String body);

    /**
     * 添付付き送信（#1255 .ics）。添付を落として本文だけ送る実装は許さない。
     * 対応しない provider は例外にし、配信履歴へ失敗として残す。
     */
    default void sendWithAttachment(String recipient, String subject, String body,
                                    com.ses.dto.mail.MailAttachment attachment) {
        throw new IllegalStateException("添付付きメールは外部provider経由では送れません");
    }
}
