package com.ses.service.portal.impl;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityHashUtil;
import com.ses.dto.portal.PortalTermsAdminDto;
import com.ses.entity.PortalTermsVersion;
import com.ses.mapper.PortalTermsVersionMapper;
import com.ses.service.SystemConfigService;
import com.ses.service.portal.PortalTermsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/**
 * ポータル利用規約の版と本文の実装（#1204）。
 * 本文は版ごとに append-only で保存し、現行版の指針（system config）と同一transactionで更新する。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PortalTermsServiceImpl implements PortalTermsService {

    /** 本文の上限（文字数）。規約本文として十分な長さに留め、巨大入力を弾く。 */
    static final int MAX_BODY_LENGTH = 20_000;

    /**
     * 既定本文（日本語）。messages の portal.terms.body.1〜4 と同じ文面で、
     * 本文未登録の旧版の表示（多言語）と、編集・同意hashの起点に使う。
     */
    static final String DEFAULT_BODY = String.join("\n",
            "本規約は、本ポータルの利用条件を定めるものです。",
            "お客様または協力会社様は、本ポータルを自社の契約・検収・請求等の確認用途に限り利用できます。",
            "本ポータルから取得した情報は、第三者へ開示・提供してはなりません。",
            "セキュリティ上の問題を発見した場合は、直ちに担当営業へご連絡ください。");

    private final PortalTermsVersionMapper termsVersionMapper;
    private final SystemConfigService systemConfigService;
    private final Clock clock;

    @Override
    public String currentVersion() {
        return systemConfigService.getString("portal.terms.current-version", "1");
    }

    @Override
    public String currentBody() {
        PortalTermsVersion current = termsVersionMapper.selectByVersion(currentVersion());
        return current == null ? null : current.getBody();
    }

    @Override
    public String defaultBody() {
        return DEFAULT_BODY;
    }

    @Override
    public String currentBodyHash() {
        String body = currentBody();
        return SecurityHashUtil.sha256(body == null ? DEFAULT_BODY : body);
    }

    @Override
    public PortalTermsAdminDto adminView() {
        String version = currentVersion();
        PortalTermsVersion current = termsVersionMapper.selectByVersion(version);
        List<PortalTermsAdminDto.History> history = history().stream()
                .map(row -> PortalTermsAdminDto.History.builder()
                        .version(row.getVersion())
                        .body(row.getBody())
                        .bodyHash(row.getBodyHash())
                        .publishedAt(row.getPublishedAt())
                        .build())
                .toList();
        return PortalTermsAdminDto.builder()
                .version(version)
                .body(current == null ? null : current.getBody())
                .defaultBody(DEFAULT_BODY)
                .publishedAt(current == null ? null : current.getPublishedAt())
                .history(history)
                .build();
    }

    @Override
    public List<PortalTermsVersion> history() {
        return termsVersionMapper.selectHistory();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PortalTermsVersion publish(String version, String body, Long publishedBy) {
        if (!StringUtils.hasText(version) || !version.trim().matches("[0-9]+")) {
            throw BusinessException.of(400, "error.portal.admin.invalidTermsVersion");
        }
        String normalizedVersion = version.trim();
        if (!StringUtils.hasText(body)) {
            throw BusinessException.of(400, "error.portal.admin.termsBodyRequired");
        }
        String normalizedBody = body.trim();
        if (normalizedBody.length() > MAX_BODY_LENGTH) {
            throw BusinessException.of(400, "error.portal.admin.termsBodyTooLong", MAX_BODY_LENGTH);
        }
        String current = currentVersion();
        try {
            if (Integer.parseInt(normalizedVersion) <= Integer.parseInt(current)) {
                throw BusinessException.of(409, "error.portal.admin.termsVersionNotNewer", current);
            }
        } catch (NumberFormatException e) {
            throw BusinessException.of(400, "error.portal.admin.invalidTermsVersion");
        }
        // 本文が現行と同じまま版だけ上げると、利用者は同じ本文へ再同意させられる（#1204の現象そのもの）。
        String currentBody = currentBody();
        String effectiveCurrentBody = currentBody == null ? DEFAULT_BODY : currentBody;
        if (normalizedBody.equals(effectiveCurrentBody.trim())) {
            throw BusinessException.of(409, "error.portal.admin.termsBodyUnchanged");
        }
        PortalTermsVersion row = new PortalTermsVersion();
        row.setVersion(normalizedVersion);
        row.setBody(normalizedBody);
        row.setBodyHash(SecurityHashUtil.sha256(normalizedBody));
        row.setPublishedBy(publishedBy);
        row.setPublishedAt(LocalDateTime.now(clock));
        try {
            termsVersionMapper.insert(row);
        } catch (DuplicateKeyException duplicate) {
            throw BusinessException.of(409, "error.portal.admin.termsVersionNotNewer", current);
        }
        systemConfigService.put("portal.terms.current-version", normalizedVersion,
                "ポータル利用規約の現在の版（改定時に管理者が更新すると、未同意の利用者に再同意を求めます）");
        log.info("portal利用規約を発行しました: version={} bodyHash={}", normalizedVersion, row.getBodyHash());
        return row;
    }
}
