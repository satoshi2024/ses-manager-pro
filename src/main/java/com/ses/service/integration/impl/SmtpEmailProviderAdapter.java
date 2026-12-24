package com.ses.service.integration.impl;

import com.ses.service.integration.EmailProviderAdapter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/** 現行SMTP実装。将来の外部プロバイダは同じ境界を実装する。 */
@Component
public class SmtpEmailProviderAdapter implements EmailProviderAdapter {
    private final ObjectProvider<JavaMailSender> senderProvider;
    private final String from;
    /** 差出人の表示名の供給元（company.name）。未配線sliceではnull（#1231）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.SystemConfigService systemConfigService;
    /** 差出人の表示名の明示設定（app.mail.from-name / MAIL_FROM_NAME）。空なら会社名設定を使う（#1231）。 */
    @Value("${app.mail.from-name:}")
    private String fromName;

    public SmtpEmailProviderAdapter(ObjectProvider<JavaMailSender> senderProvider,
                                    @Value("${app.mail.from:noreply@example.com}") String from) {
        this.senderProvider = senderProvider;
        this.from = from;
    }

    @Override
    public void send(String recipient, String subject, String body) {
        JavaMailSender sender = senderProvider.getIfAvailable();
        if (sender == null) throw new IllegalStateException("メールプロバイダが未設定です");
        SimpleMailMessage message = new SimpleMailMessage();
        // #1231: 差出人に会社名の表示名を付ける（MailServiceImplと同じ規則）。
        message.setFrom(com.ses.common.util.MailFromAddress.format(from, displayName()));
        message.setTo(recipient);
        message.setSubject(subject);
        message.setText(body);
        sender.send(message);
    }

    @Override
    public void sendWithAttachment(String recipient, String subject, String body,
                                   com.ses.dto.mail.MailAttachment attachment) {
        JavaMailSender sender = senderProvider.getIfAvailable();
        if (sender == null) throw new IllegalStateException("メールプロバイダが未設定です");
        if (attachment == null || attachment.isEmpty()) {
            throw new IllegalStateException("添付ファイルが空です");
        }
        try {
            jakarta.mail.internet.MimeMessage message = sender.createMimeMessage();
            org.springframework.mail.javamail.MimeMessageHelper helper =
                    new org.springframework.mail.javamail.MimeMessageHelper(
                            message, true, java.nio.charset.StandardCharsets.UTF_8.name());
            if (from != null && from.contains("<")) {
                helper.setFrom(from);
            } else {
                helper.setFrom(from == null ? "" : from.trim(), displayName());
            }
            helper.setTo(recipient);
            helper.setSubject(subject);
            helper.setText(body == null ? "" : body);
            helper.addAttachment(attachment.fileName(),
                    new org.springframework.core.io.ByteArrayResource(attachment.content()),
                    attachment.contentType() == null || attachment.contentType().isBlank()
                            ? "application/octet-stream" : attachment.contentType());
            sender.send(message);
        } catch (jakarta.mail.MessagingException | java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException("添付付きメールの組み立てに失敗しました", e);
        }
    }

    /** 差出人の表示名。明示設定 → 会社名設定 company.name → 製品名（#1231）。 */
    private String displayName() {
        String name = com.ses.common.util.MailFromAddress.sanitizeDisplayName(fromName);
        if (!name.isEmpty()) {
            return name;
        }
        if (systemConfigService != null) {
            try {
                name = com.ses.common.util.MailFromAddress.sanitizeDisplayName(
                        systemConfigService.getString("company.name", ""));
            } catch (RuntimeException e) {
                name = "";
            }
        }
        return name.isEmpty() ? com.ses.common.util.MailFromAddress.FALLBACK_DISPLAY_NAME : name;
    }
}
