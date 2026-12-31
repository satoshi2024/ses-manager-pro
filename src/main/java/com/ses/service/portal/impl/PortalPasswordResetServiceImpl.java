package com.ses.service.portal.impl;

import com.ses.common.util.SecurityHashUtil;
import com.ses.entity.PortalOrganization;
import com.ses.entity.PortalPasswordReset;
import com.ses.entity.PortalUser;
import com.ses.mapper.PortalOrganizationMapper;
import com.ses.mapper.PortalPasswordResetMapper;
import com.ses.service.SystemConfigService;
import com.ses.service.portal.PortalMailService;
import com.ses.service.portal.PortalPasswordResetService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HexFormat;

/**
 * ポータルパスワード再設定token発行の実装（#1202）。
 * tokenは256bit random・DBはSHA-256 hash・1時間有効（招待tokenと同じ方式）。
 * 発行のたびに未使用の旧tokenを失効させ、使えるリンクを常に最新1本にする。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PortalPasswordResetServiceImpl implements PortalPasswordResetService {

    static final long RESET_TTL_HOURS = 1;

    private final PortalPasswordResetMapper passwordResetMapper;
    private final PortalOrganizationMapper organizationMapper;
    private final com.ses.mapper.CustomerMapper customerMapper;
    private final com.ses.mapper.BpCompanyMapper bpCompanyMapper;
    private final PortalMailService mailService;
    private final SystemConfigService systemConfigService;
    private final Clock clock;
    private final SecureRandom secureRandom = new SecureRandom();

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean issueAndSend(PortalUser user, String requestedBy) {
        if (user == null || !"ACTIVE".equals(user.getStatus())) {
            return false;
        }
        PortalOrganization org = organizationMapper.selectById(user.getPortalOrgId());
        if (org == null || !"ACTIVE".equals(org.getStatus())) {
            return false;
        }
        // 公開host未設定（#1705）は旧tokenを失効させる前に503で止める。管理者送信では
        // そのまま画面へ返し、利用者本人の申請では呼出元が列挙防止のため握る（従来どおり）。
        mailService.assertPublicHostConfigured();
        LocalDateTime now = LocalDateTime.now(clock);
        // 旧リンクを失効させてから新しいtokenを発行する（同時に使えるリンクを増やさない）。
        passwordResetMapper.expireActiveByUser(user.getId(), now);
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        String rawToken = HexFormat.of().formatHex(bytes);
        PortalPasswordReset reset = new PortalPasswordReset();
        reset.setUserId(user.getId());
        reset.setTokenHash(SecurityHashUtil.sha256(rawToken));
        reset.setExpiresAt(now.plusHours(RESET_TTL_HOURS));
        reset.setRequestedBy(requestedBy);
        passwordResetMapper.insert(reset);
        mailService.sendPasswordReset(user.getEmail(), rawToken,
                systemConfigService.getString("company.name", ""),
                organizationName(org), reset.getExpiresAt());
        log.info("portalパスワード再設定リンクを発行しました: userId={} requestedBy={} (tokenはログへ出さない)",
                user.getId(), requestedBy);
        return true;
    }

    /**
     * 組織名（顧客名/BP会社名）。tenantが一致する場合だけ解決する
     * （PortalAdminServiceImpl の組織名解決と同じ規則。不一致・未解決は名前なし）。
     */
    private String organizationName(PortalOrganization org) {
        if ("BP".equals(org.getType())) {
            if (org.getBpCompanyId() == null) {
                return null;
            }
            com.ses.entity.BpCompany bpCompany = bpCompanyMapper.selectById(org.getBpCompanyId());
            return bpCompany != null && bpTenantMatches(org.getTenantId(), bpCompany.getTenantId())
                    ? bpCompany.getLegalName() : null;
        }
        if (org.getCustomerId() == null) {
            return null;
        }
        com.ses.entity.Customer customer = customerMapper.selectById(org.getCustomerId());
        return customer != null && sameTenant(org.getTenantId(), customer.getTenantId())
                ? customer.getCompanyName() : null;
    }

    private boolean sameTenant(String orgTenantId, String otherTenantId) {
        return orgTenantId != null && !orgTenantId.isBlank()
                && otherTenantId != null && orgTenantId.trim().equals(otherTenantId.trim());
    }

    /** BP会社のtenant一致（旧数値tenant 1は現行の'default'と等価。PortalAdminServiceImplと同じ規則）。 */
    private boolean bpTenantMatches(String orgTenantId, Long bpTenantId) {
        if (bpTenantId == null) {
            return false;
        }
        String normalizedBpTenant = bpTenantId == 1L ? "default" : String.valueOf(bpTenantId);
        String normalizedOrgTenant = orgTenantId == null ? null : orgTenantId.trim();
        if ("1".equals(normalizedOrgTenant) || "1.0".equals(normalizedOrgTenant)) {
            normalizedOrgTenant = "default";
        }
        return sameTenant(normalizedOrgTenant, normalizedBpTenant);
    }
}
