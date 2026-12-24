package com.ses.service.integration;

import com.ses.dto.mail.MailAttachment;

/** 外部メールプロバイダの境界。CRM/請求側はSMTP SDKへ直接依存しない。 */
public interface EmailProviderAdapter {
    void send(String recipient, String subject, String body);

    /** 添付ファイル1件を付けて送る（請求書の送付など）。添付を落として本文だけ送ってはならない。 */
    void sendWithAttachment(String recipient, String subject, String body, MailAttachment attachment);
}
