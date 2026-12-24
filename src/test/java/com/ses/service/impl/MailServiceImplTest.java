package com.ses.service.impl;

import com.ses.entity.EmailTemplate;
import com.ses.service.EmailTemplateService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * メール送信サービスの単体テスト（P8 Task5）。
 * SMTP未設定時はドライラン（送信呼び出しなし・例外なし）、
 * 設定済み時はJavaMailSenderへ送信されることを検証する。
 */
class MailServiceImplTest {

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @SuppressWarnings("unchecked")
    private ObjectProvider<JavaMailSender> senderProvider(JavaMailSender sender) {
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(sender);
        return provider;
    }

    @SuppressWarnings("unchecked")
    private ObjectProvider<com.ses.service.NotificationService> noNotification() {
        return mock(ObjectProvider.class);
    }

    @Test
    void send_SMTP未設定ならドライランで送信呼び出しは行われない() {
        JavaMailSender sender = mock(JavaMailSender.class);
        MailServiceImpl service = new MailServiceImpl(
                mock(EmailTemplateService.class),
                senderProvider(null),        // JavaMailSender未生成
                noNotification(),
                "",                          // host空
                "noreply@example.com");

        // 例外なく完了すること
        service.send("to@example.com", "件名", "本文");

        verifyNoInteractions(sender);
    }

    @Test
    void send_SMTP設定済みならJavaMailSenderへ送信する() {
        JavaMailSender sender = mock(JavaMailSender.class);
        MailServiceImpl service = new MailServiceImpl(
                mock(EmailTemplateService.class),
                senderProvider(sender),
                noNotification(),
                "smtp.example.com",
                "noreply@example.com");

        service.send("to@example.com", "件名", "本文");

        // #1231: 差出人はアドレスだけでなく表示名付き（会社名未設定時は製品名）
        verify(sender, times(1)).send(argThat((SimpleMailMessage m) ->
                m.getFrom() != null && m.getFrom().contains("SES Manager Pro")
                        && m.getFrom().contains("noreply@example.com")));
    }

    /**
     * RB-PRERUN 追加 P2-1: send() は受付結果（QUEUED）を返す。送信を同期で終えた場合（Springを使わない構成）でも
     * 返却値は変わらず、送信の結果（DRY_RUN）は配信履歴の複製へ書く。
     */
    @Test
    void send_返却値は受付結果QUEUEDで送信結果は配信履歴へ書く() {
        com.ses.mapper.MailDeliveryMapper mapper = mock(com.ses.mapper.MailDeliveryMapper.class);
        java.util.List<com.ses.entity.MailDelivery> inserted = new java.util.ArrayList<>();
        java.util.List<String> updatedStatuses = new java.util.ArrayList<>();
        java.util.List<com.ses.entity.MailDelivery> updated = new java.util.ArrayList<>();
        when(mapper.insert(any(com.ses.entity.MailDelivery.class))).thenAnswer(invocation -> {
            com.ses.entity.MailDelivery delivery = invocation.getArgument(0);
            delivery.setId(501L);
            inserted.add(delivery);
            return 1;
        });
        when(mapper.updateById(any(com.ses.entity.MailDelivery.class))).thenAnswer(invocation -> {
            com.ses.entity.MailDelivery delivery = invocation.getArgument(0);
            updated.add(delivery);
            updatedStatuses.add(delivery.getStatus());
            return 1;
        });
        MailServiceImpl service = new MailServiceImpl(mock(EmailTemplateService.class), senderProvider(null),
                noNotification(), mapper, "", "noreply@example.com");

        com.ses.dto.mail.MailDispatchResult result = service.send("to@example.com", "件名", "本文", 12L);

        org.junit.jupiter.api.Assertions.assertEquals("QUEUED", result.getStatus());
        org.junit.jupiter.api.Assertions.assertEquals(501L, result.getDeliveryId());
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of("DRY_RUN"), updatedStatuses);
        org.junit.jupiter.api.Assertions.assertNotSame(inserted.get(0), updated.get(0), "送信側は複製を更新する");
        org.junit.jupiter.api.Assertions.assertEquals("QUEUED", inserted.get(0).getStatus(), "呼出元の配信履歴は書き換えない");
        org.junit.jupiter.api.Assertions.assertEquals(12L, updated.get(0).getInvoiceId());
    }

    @Test
    void sendWithTemplate_テンプレートの変数を置換して送信する() {
        EmailTemplate template = new EmailTemplate();
        template.setSubjectTemplate("{{engineerName}}のご提案");
        template.setBodyTemplate("{{projectName}}の件です");

        EmailTemplateService templateService = mock(EmailTemplateService.class);
        when(templateService.getById(1L)).thenReturn(template);

        JavaMailSender sender = mock(JavaMailSender.class);
        MailServiceImpl service = new MailServiceImpl(
                templateService, senderProvider(sender), noNotification(),
                "smtp.example.com", "noreply@example.com");

        service.sendWithTemplate(1L, Map.of("engineerName", "山田", "projectName", "金融PJ"), "to@example.com");

        verify(sender).send(argThat((SimpleMailMessage m) ->
                "山田のご提案".equals(m.getSubject())
                        && m.getText() != null && m.getText().contains("金融PJ")));
    }


    @Test
    void sendWithTemplate_未解決変数が残れば送信せず400_1172() {
        EmailTemplate template = new EmailTemplate();
        template.setSubjectTemplate("【ご提案】{engineer_initial}様");
        template.setBodyTemplate("{company_name}の{sender_name}でございます。TEL: {sender_phone}");
        EmailTemplateService templateService = mock(EmailTemplateService.class);
        when(templateService.getById(1L)).thenReturn(template);
        JavaMailSender sender = mock(JavaMailSender.class);
        MailServiceImpl service = new MailServiceImpl(
                templateService, senderProvider(sender), noNotification(),
                "smtp.example.com", "noreply@example.com");

        com.ses.common.exception.BusinessException e = org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.sendWithTemplate(1L, Map.of("engineerInitial", "A."), "to@example.com"));
        org.junit.jupiter.api.Assertions.assertEquals("error.mail.unresolvedVariables", e.getMessageKey());
        verify(sender, never()).send(any(SimpleMailMessage.class));
    }

    /** #651: 招待tokenは実送信の本文にだけ載せ、配信履歴（insert・送信結果のupdateとも）には平文で残さない。 */
    @Test
    void send_招待tokenは配信履歴へ平文で残さず実送信にだけ載せる() {
        com.ses.mapper.MailDeliveryMapper mapper = mock(com.ses.mapper.MailDeliveryMapper.class);
        java.util.List<String> storedBodies = new java.util.ArrayList<>();
        when(mapper.insert(any(com.ses.entity.MailDelivery.class))).thenAnswer(invocation -> {
            com.ses.entity.MailDelivery delivery = invocation.getArgument(0);
            delivery.setId(651L);
            storedBodies.add(delivery.getBody());
            return 1;
        });
        when(mapper.updateById(any(com.ses.entity.MailDelivery.class))).thenAnswer(invocation -> {
            storedBodies.add(((com.ses.entity.MailDelivery) invocation.getArgument(0)).getBody());
            return 1;
        });
        JavaMailSender sender = mock(JavaMailSender.class);
        MailServiceImpl service = new MailServiceImpl(mock(EmailTemplateService.class), senderProvider(sender),
                noNotification(), mapper, "smtp.example.com", "noreply@example.com");
        String rawToken = "invitation-token-for-test-651";

        service.send("to@example.com", "招待",
                "下記リンクから受諾してください。\nhttp://localhost:8080/portal/accept-invitation?token=" + rawToken + "\n以上", null);

        // 実送信には受諾できる原文が載る
        verify(sender).send(argThat((SimpleMailMessage m) ->
                m.getText() != null && m.getText().contains("?token=" + rawToken)));
        // insert と送信結果 update のどちらにも生tokenが無い（updateで原文を書き戻さない）
        org.junit.jupiter.api.Assertions.assertEquals(2, storedBodies.size());
        for (String stored : storedBodies) {
            org.junit.jupiter.api.Assertions.assertFalse(stored.contains(rawToken), "配信履歴に生tokenを残さない");
            org.junit.jupiter.api.Assertions.assertTrue(stored.contains("?token=***"), "伏せた形で履歴は残る");
            org.junit.jupiter.api.Assertions.assertTrue(stored.contains("下記リンクから受諾してください。"));
        }
    }

    /** #1125: 添付付き送信は MimeMessage（multipart）で、添付ファイル名と本文が載る。 */
    @Test
    void sendWithAttachment_PDF添付のMimeMessageを送る() throws Exception {
        JavaMailSender sender = mock(JavaMailSender.class);
        jakarta.mail.internet.MimeMessage mime = new jakarta.mail.internet.MimeMessage(
                jakarta.mail.Session.getInstance(new java.util.Properties()));
        when(sender.createMimeMessage()).thenReturn(mime);
        MailServiceImpl service = new MailServiceImpl(
                mock(EmailTemplateService.class), senderProvider(sender),
                noNotification(), "smtp.example.com", "noreply@example.com");

        service.sendWithAttachment("to@example.com", "請求書送付のお知らせ（INV-1）",
                "請求書番号: INV-1", 12L,
                new com.ses.dto.mail.MailAttachment("INV-1.pdf", "application/pdf",
                        new byte[]{37, 80, 68, 70}));

        verify(sender, times(1)).send(any(jakarta.mail.internet.MimeMessage.class));
        org.junit.jupiter.api.Assertions.assertEquals("請求書送付のお知らせ（INV-1）", mime.getSubject());
        // #1231: 添付付きでも差出人に表示名が付く
        jakarta.mail.internet.InternetAddress from =
                (jakarta.mail.internet.InternetAddress) mime.getFrom()[0];
        org.junit.jupiter.api.Assertions.assertEquals("noreply@example.com", from.getAddress());
        org.junit.jupiter.api.Assertions.assertEquals("SES Manager Pro", from.getPersonal());
        jakarta.mail.Multipart multipart = (jakarta.mail.Multipart) mime.getContent();
        org.junit.jupiter.api.Assertions.assertEquals(2, multipart.getCount());
        boolean attachmentFound = false;
        for (int i = 0; i < multipart.getCount(); i++) {
            if ("INV-1.pdf".equals(multipart.getBodyPart(i).getFileName())) {
                attachmentFound = true;
            }
        }
        org.junit.jupiter.api.Assertions.assertTrue(attachmentFound, "PDF添付が載ること");
    }

    /** #1125: 空の添付ではメール自体を作らない（fail closed）。 */
    @Test
    void sendWithAttachment_空の添付は拒否する() {
        JavaMailSender sender = mock(JavaMailSender.class);
        MailServiceImpl service = new MailServiceImpl(
                mock(EmailTemplateService.class), senderProvider(sender),
                noNotification(), "smtp.example.com", "noreply@example.com");

        org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> service.sendWithAttachment("to@example.com", "件名", "本文", 12L,
                        new com.ses.dto.mail.MailAttachment("INV-1.pdf", "application/pdf",
                                new byte[0])));
        verifyNoInteractions(sender);
    }
}
