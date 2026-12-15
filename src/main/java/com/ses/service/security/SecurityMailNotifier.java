package com.ses.service.security;

import com.ses.config.OidcSecurityProperties;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.MailService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * 口座の安全の出来事のメール（ENT-AUTH-F1 裁定10。ENT-AUTH-D B3・B13）。SMTP を設定した構成（{@code spring.mail.host}）だけ、アプリ内の通知と
 * 同じ宛先（本人と、管理者の操作なら有効な管理者）へ、登録されたメールの宛先に送る。
 *
 * <ul>
 *   <li>本文は日本語・英語・韓国語・中国語（簡体）を並べる（受け取る人の言語を server は知らない）。文言は
 *       {@code securityNotice.*} で、secret・コード・利用者名・URL を入れない。画面の通知が対象のログインID・氏名を
 *       出す管理者宛の出来事は、呼出側が対象を名指ししないメール専用の文言（{@code …messageMail}）を渡す。</li>
 *   <li>呼ぶ側（{@link SecurityNotifier}）が commit の後に別の thread で呼ぶ。送れなくても操作の結果は変えない（log だけ）。送信は
 *       {@link MailService}（配信の履歴を残し、非同期に送る）。</li>
 * </ul>
 */
@Slf4j
@Component
public class SecurityMailNotifier {

    /** 本文に並べる言語（同梱の4つの bundle）。 */
    static final List<Locale> LOCALES = List.of(Locale.JAPANESE, Locale.ENGLISH, Locale.KOREAN, Locale.SIMPLIFIED_CHINESE);

    private final ObjectProvider<MailService> mailService;
    private final SysUserMapper sysUserMapper;
    private final MessageSource messageSource;
    private final OidcSecurityProperties oidcProperties;
    private final String host;

    public SecurityMailNotifier(ObjectProvider<MailService> mailService, SysUserMapper sysUserMapper, MessageSource messageSource,
                                OidcSecurityProperties oidcProperties, @Value("${spring.mail.host:}") String host) {
        this.mailService = mailService;
        this.sysUserMapper = sysUserMapper;
        this.messageSource = messageSource;
        this.oidcProperties = oidcProperties;
        this.host = host;
    }

    /** SMTP を設定した構成か。 */
    public boolean enabled() {
        return StringUtils.hasText(host) && mailService.getIfAvailable() != null;
    }

    /** 宛先ごとにメールを送る（メールの宛先の無い利用者には送らない。失敗は log だけ）。 */
    public void deliver(Collection<Long> recipients, String titleKey, String messageKey, Object[] args) {
        MailService mail = mailService.getIfAvailable();
        if (!StringUtils.hasText(host) || mail == null || recipients == null || recipients.isEmpty()) {
            return;
        }
        String subject = subject(titleKey, args);
        String body = body(titleKey, messageKey, args);
        String tenantId = tenantId();
        for (Long userId : new LinkedHashSet<>(recipients)) {
            if (userId == null) {
                continue;
            }
            try {
                AccountingTenantContextHolder.runWithTenant(tenantId, () -> {
                    SysUser user = sysUserMapper.selectByIdAndTenant(userId, tenantId);
                    if (user == null || !StringUtils.hasText(user.getEmail())) {
                        return;
                    }
                    mail.send(user.getEmail().trim(), subject, body, null);
                });
            } catch (RuntimeException e) {
                log.warn("[口座の安全] メールを送れません: event={} exceptionClass={}", titleKey, e.getClass().getSimpleName());
            }
        }
    }

    /** 件名（日本語と英語）。 */
    String subject(String titleKey, Object[] args) {
        return "[SES] " + message(titleKey, args, Locale.JAPANESE) + " / " + message(titleKey, args, Locale.ENGLISH);
    }

    /** 本文（4つの言語を並べ、送信専用の案内を添える）。 */
    String body(String titleKey, String messageKey, Object[] args) {
        StringBuilder body = new StringBuilder();
        for (Locale locale : LOCALES) {
            if (!body.isEmpty()) {
                body.append("\n----------------------------------------\n\n");
            }
            body.append(message(titleKey, args, locale)).append('\n')
                    .append(message(messageKey, args, locale)).append("\n\n")
                    .append(message("securityMail.footer", new Object[0], locale)).append('\n');
        }
        return body.toString();
    }

    private String message(String key, Object[] args, Locale locale) {
        try {
            return messageSource.getMessage(key, args, locale);
        } catch (RuntimeException e) {
            return key;
        }
    }

    private String tenantId() {
        return StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
    }
}
