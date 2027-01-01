package com.ses.service.portal.impl;

import com.ses.common.exception.BusinessException;
import com.ses.service.MailService;
import com.ses.service.SystemConfigService;
import com.ses.service.portal.PortalMailService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * portalメール実装。招待・再設定tokenは本文のリンクにのみ含め、ログには出さない（design §2）。
 * 配信履歴（t_mail_delivery）でもtokenクエリは伏せて保存される（MailService #651）。
 * base URLはm_system_configのportal.base-domainから組み立てる（field-inventory §6.3）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PortalMailServiceImpl implements PortalMailService {

    private static final DateTimeFormatter EXPIRY_FORMAT = DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm");

    private final MailService mailService;
    private final SystemConfigService systemConfigService;
    private final Environment environment;

    @Value("${app.security.require-https:false}")
    private boolean requireHttps;

    @Override
    public void sendInvitation(String to, String token, String inviterCompanyName,
                               String organizationName, LocalDateTime expiresAt) {
        String inviter = displayCompanyName(inviterCompanyName);
        String link = portalBaseUrl() + "/portal/accept-invitation?token=" + token;
        StringBuilder body = new StringBuilder();
        body.append(inviter).append(" から、ポータルへの招待です。\n");
        if (StringUtils.hasText(organizationName)) {
            body.append(organizationName.trim()).append(" 様向けのポータルアカウントの招待です。\n");
        }
        body.append("下記リンクから招待を受諾してください（1回限り）。\n");
        if (expiresAt != null) {
            body.append("有効期限: ").append(EXPIRY_FORMAT.format(expiresAt)).append(" まで\n");
        }
        body.append(link).append("\n");
        body.append("この招待に心当たりがない場合は、このメールを破棄してください。");
        log.info("portal招待メール: to={} (tokenはログへ出さない)", mask(to));
        mailService.send(to, "【" + inviter + "】ポータルへの招待", body.toString(), null);
    }

    @Override
    public void sendPasswordReset(String to, String token, String inviterCompanyName,
                                  String organizationName, LocalDateTime expiresAt) {
        String inviter = displayCompanyName(inviterCompanyName);
        String link = portalBaseUrl() + "/portal/reset-password?token=" + token;
        StringBuilder body = new StringBuilder();
        body.append(inviter).append(" ポータルのパスワード再設定のご案内です。\n");
        if (StringUtils.hasText(organizationName)) {
            body.append(organizationName.trim()).append(" 様のアカウントの再設定です。\n");
        }
        body.append("下記リンクから新しいパスワードを設定してください（1回限り）。\n");
        if (expiresAt != null) {
            body.append("有効期限: ").append(EXPIRY_FORMAT.format(expiresAt)).append(" まで\n");
        }
        body.append(link).append("\n");
        body.append("この再設定に心当たりがない場合は、このメールを破棄してください。"
                + "パスワードは変更されません。");
        log.info("portalパスワード再設定メール: to={} (tokenはログへ出さない)", mask(to));
        mailService.send(to, "【" + inviter + "】ポータルのパスワード再設定", body.toString(), null);
    }

    @Override
    public void sendNotification(String to, String subject, String body, String relativeLink) {
        String text = body + "\n" + portalBaseUrl() + relativeLink;
        mailService.send(to, subject, text, null);
    }

    /** 自社名。未設定（company.name 空）の環境では製品名で代用し、宛先が判別できる形を保つ。 */
    private String displayCompanyName(String inviterCompanyName) {
        return StringUtils.hasText(inviterCompanyName) ? inviterCompanyName.trim() : "SES Manager Pro";
    }

    @Override
    public void assertPublicHostConfigured() {
        throwIfLocalHostInProd(configuredDomain());
    }

    @Override
    public boolean isPublicHostConfigured() {
        return !isLocalHost(configuredDomain());
    }

    private String configuredDomain() {
        // portal.base-domain は host[:port] を含めて設定できる（S13-R1-P2-06: ポート固定を廃止）。
        // 未設定時は開発既定 localhost:8080。
        String domain = systemConfigService.getString("portal.base-domain", "localhost:8080");
        return domain == null ? "" : domain.trim();
    }

    /**
     * 初期値 localhost（V104）のまま招待・再設定・通知リンクを送ると、受信者は
     * 開けないリンクを受け取る（#1705）。本番では送信自体を止め、管理者がシステム設定
     * portal.base-domain を公開hostへ変えるまで気付けるようにする。
     */
    private void throwIfLocalHostInProd(String domain) {
        if (isLocalHost(domain)
                && environment.acceptsProfiles(Profiles.of("prod"))) {
            throw BusinessException.of(503, "error.portal.baseDomainNotConfigured");
        }
    }

    private String portalBaseUrl() {
        String domain = configuredDomain();
        throwIfLocalHostInProd(domain);
        if (isLocalHost(domain)) {
            // 開発環境では警告だけ出して従来どおり送る。
            log.warn("portal.base-domain が初期値（localhost）のままです。"
                    + "本番ではシステム設定で公開hostへ変更してください");
        }
        String scheme = requireHttps ? "https" : "http";
        return scheme + "://" + domain;
    }

    /** 空・localhost・ループバックアドレスかどうか（host[:port] 形式から host 部分だけを見る）。 */
    static boolean isLocalHost(String domain) {
        if (!StringUtils.hasText(domain)) {
            return true;
        }
        String host = domain.trim().toLowerCase(java.util.Locale.ROOT);
        if (host.startsWith("[")) {
            int end = host.indexOf(']');
            host = end > 0 ? host.substring(1, end) : host;
        } else {
            int colon = host.indexOf(':');
            if (colon >= 0) {
                host = host.substring(0, colon);
            }
        }
        return host.isEmpty() || "localhost".equals(host) || host.endsWith(".localhost")
                || "127.0.0.1".equals(host) || "::1".equals(host) || "0.0.0.0".equals(host);
    }

    private String mask(String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        int at = value.indexOf('@');
        if (at <= 1) {
            return "***";
        }
        return value.substring(0, 1) + "***" + value.substring(at);
    }
}
