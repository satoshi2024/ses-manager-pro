package com.ses.service.portal.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PageUtils;
import com.ses.common.util.SecurityHashUtil;
import com.ses.entity.PortalAccessLog;
import com.ses.entity.PortalInvitation;
import com.ses.entity.PortalOrganization;
import com.ses.entity.PortalSession;
import com.ses.entity.PortalUser;
import com.ses.entity.PortalUserPermission;
import com.ses.mapper.PortalAccessLogMapper;
import com.ses.mapper.PortalInvitationMapper;
import com.ses.mapper.PortalOrganizationMapper;
import com.ses.mapper.PortalSessionMapper;
import com.ses.mapper.PortalUserMapper;
import com.ses.mapper.PortalUserPermissionMapper;
import com.ses.service.SystemConfigService;
import com.ses.service.portal.PortalAdminService;
import com.ses.service.portal.PortalMailService;
import com.ses.service.portal.PortalPasswordResetService;
import com.ses.service.portal.PortalSessionService;
import com.ses.service.portal.PortalTermsService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * portal管理の実装。営業のDataScope（自担当顧客のportal組織のみ）と管理者全件を分岐する（design §6.2）。
 * 招待tokenは256bit random・DBはSHA-256 hash・72時間有効（G3）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PortalAdminServiceImpl implements PortalAdminService {

    private static final Set<String> ORG_TYPES = Set.of("CUSTOMER", "BP");
    private static final Set<String> ORG_STATUSES = Set.of("ACTIVE", "SUSPENDED");
    private static final Set<String> USER_STATUSES = Set.of("ACTIVE", "SUSPENDED");
    private static final Set<String> INVITE_ROLES = Set.of("MEMBER", "ADMIN");
    private static final long INVITE_TTL_HOURS = 72;

    private final PortalOrganizationMapper organizationMapper;
    private final PortalUserMapper userMapper;
    private final PortalInvitationMapper invitationMapper;
    private final PortalUserPermissionMapper permissionMapper;
    private final PortalAccessLogMapper accessLogMapper;
    private final PortalSessionMapper sessionMapper;
    private final PortalSessionService sessionService;
    private final PortalMailService mailService;
    private final PortalTermsService termsService;
    private final PortalPasswordResetService passwordResetService;
    private final SystemConfigService systemConfigService;
    private final com.ses.service.security.DataScopeService dataScopeService;
    private final com.ses.mapper.CustomerMapper customerMapper;
    private final com.ses.mapper.BpCompanyMapper bpCompanyMapper;
    private final Clock clock;
    private final PortalAccessLogTargetResolver accessLogTargetResolver;
    private final PortalMfaAttemptGuard mfaAttemptGuard;
    private final SecureRandom secureRandom = new SecureRandom();

    /**
     * 組織の可視範囲条件（orgs/orgIds共通）。営業は自担当顧客のCUSTOMER組織のみで
     * BP組織は管理者のみ（design §6.2）。可視件数が確実に0件の場合はnullを返す。
     */
    private LambdaQueryWrapper<PortalOrganization> visibleOrgWrapper(
            Set<Long> allowedCustomerIds, boolean fullAccess) {
        LambdaQueryWrapper<PortalOrganization> wrapper = new LambdaQueryWrapper<PortalOrganization>()
                .orderByDesc(PortalOrganization::getId);
        if (!fullAccess) {
            if (allowedCustomerIds == null) {
                wrapper.eq(PortalOrganization::getType, "CUSTOMER");
            } else if (allowedCustomerIds.isEmpty()) {
                return null;
            } else {
                wrapper.eq(PortalOrganization::getType, "CUSTOMER")
                        .in(PortalOrganization::getCustomerId, allowedCustomerIds);
            }
        }
        return wrapper;
    }

    @Override
    public Set<Long> orgIds(Set<Long> allowedCustomerIds, boolean fullAccess) {
        LambdaQueryWrapper<PortalOrganization> wrapper = visibleOrgWrapper(allowedCustomerIds, fullAccess);
        if (wrapper == null) {
            return Set.of();
        }
        // IDだけを取得する。名称・ユーザー数の一括解決は行わない。
        return organizationMapper.selectList(wrapper.select(PortalOrganization::getId)).stream()
                .map(PortalOrganization::getId)
                .collect(java.util.stream.Collectors.toSet());
    }

    @Override
    public Page<com.ses.dto.portal.PortalOrganizationAdminDto> orgs(
            long current, long size, Set<Long> allowedCustomerIds, boolean fullAccess) {
        LambdaQueryWrapper<PortalOrganization> wrapper = visibleOrgWrapper(allowedCustomerIds, fullAccess);
        if (wrapper == null) {
            Page<PortalOrganization> empty = PageUtils.safePage(current, size);
            return new Page<>(empty.getCurrent(), empty.getSize(), 0);
        }
        Page<PortalOrganization> page = organizationMapper.selectPage(PageUtils.safePage(current, size), wrapper);
        // 可視範囲を通過した組織についてだけ、組織名と所属ユーザー数を一括解決する（#262）。
        // 組織名は顧客名/BP会社名であり、可視範囲外の会社の名前は出さない。
        // 他tenantの顧客/BP会社が組織に混入していても名前を出さないよう、
        // 名称解決の前にtenantの一致を確認する（不一致・未解決は名前なし）。
        java.util.List<PortalOrganization> orgs = page.getRecords();
        java.util.Set<Long> customerIds = orgs.stream().map(PortalOrganization::getCustomerId)
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        java.util.Map<Long, com.ses.entity.Customer> customersById = customerIds.isEmpty() ? java.util.Map.of()
                : customerMapper.selectBatchIds(customerIds).stream()
                        .collect(java.util.stream.Collectors.toMap(
                                com.ses.entity.Customer::getId, c -> c, (a, b) -> a));
        java.util.Set<Long> bpCompanyIds = orgs.stream().map(PortalOrganization::getBpCompanyId)
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        java.util.Map<Long, com.ses.entity.BpCompany> bpCompaniesById = bpCompanyIds.isEmpty() ? java.util.Map.of()
                : bpCompanyMapper.selectBatchIds(bpCompanyIds).stream()
                        .collect(java.util.stream.Collectors.toMap(
                                com.ses.entity.BpCompany::getId, c -> c, (a, b) -> a));
        java.util.Map<Long, Long> userCounts = orgs.isEmpty() ? java.util.Map.of()
                : userMapper.selectList(new LambdaQueryWrapper<PortalUser>()
                                .select(PortalUser::getPortalOrgId)
                                .in(PortalUser::getPortalOrgId,
                                        orgs.stream().map(PortalOrganization::getId).toList()))
                        .stream()
                        .collect(java.util.stream.Collectors.groupingBy(
                                PortalUser::getPortalOrgId, java.util.stream.Collectors.counting()));
        Page<com.ses.dto.portal.PortalOrganizationAdminDto> dtoPage =
                new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        dtoPage.setRecords(orgs.stream().map(org -> com.ses.dto.portal.PortalOrganizationAdminDto.from(
                org,
                organizationName(org, customersById, bpCompaniesById),
                userCounts.getOrDefault(org.getId(), 0L))).toList());
        return dtoPage;
    }

    /** 組織名。組織と顧客/BP会社のtenantが一致する場合だけ解決し、不一致は名前なし（null）。 */
    private String organizationName(PortalOrganization org,
                                    java.util.Map<Long, com.ses.entity.Customer> customersById,
                                    java.util.Map<Long, com.ses.entity.BpCompany> bpCompaniesById) {
        if ("BP".equals(org.getType())) {
            com.ses.entity.BpCompany bpCompany = org.getBpCompanyId() == null
                    ? null : bpCompaniesById.get(org.getBpCompanyId());
            return bpCompany != null && bpTenantMatches(org.getTenantId(), bpCompany.getTenantId())
                    ? bpCompany.getLegalName() : null;
        }
        com.ses.entity.Customer customer = org.getCustomerId() == null
                ? null : customersById.get(org.getCustomerId());
        return customer != null && sameTenant(org.getTenantId(), customer.getTenantId())
                ? customer.getCompanyName() : null;
    }

    /** tenant文字列の一致。null/空は未解決として一致扱いしない。 */
    private boolean sameTenant(String orgTenantId, String otherTenantId) {
        return orgTenantId != null && !orgTenantId.isBlank()
                && otherTenantId != null && orgTenantId.trim().equals(otherTenantId.trim());
    }

    /**
     * BP会社のtenant一致。BpCompany.tenant_idはBIGINTで既定1であり、旧数値tenant 1は
     * V165/V180の規則で現行の'default'へ正規化されるため、組織tenant'default'と
     * BP tenant 1は等価とする（組織側に旧表現'1'/'1.0'が残っていても同様に正規化する）。
     * BP tenant nullは未解決（V180では修復キュー送りで推測補完しない）ため等価扱いせず、
     * 名前を出さない（fail-closed）。
     */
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

    @Override
    public PortalOrganization orgById(Long orgId) {
        return organizationMapper.selectById(orgId);
    }

    @Override
    public PortalUser userById(Long userId) {
        return userMapper.selectById(userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PortalOrganization createOrg(String type, Long customerId, Long bpCompanyId) {
        if (type == null || !ORG_TYPES.contains(type)) {
            throw BusinessException.of(400, "error.portal.admin.invalidOrgType");
        }
        if ("CUSTOMER".equals(type) && customerId == null) {
            throw BusinessException.of(400, "error.portal.admin.customerRequired");
        }
        if ("BP".equals(type) && bpCompanyId == null) {
            throw BusinessException.of(400, "error.portal.admin.bpRequired");
        }
        // 無い番号はFK違反で500になっていた（#1195）。存在とtenantを確認して400で拒む。
        // 種別と無関係な側のIDは受け付けず、組織へ混ぜない。
        String tenantId = com.ses.common.util.SecurityUtils.currentTenantId();
        Long targetCustomerId = "CUSTOMER".equals(type) ? customerId : null;
        Long targetBpCompanyId = "BP".equals(type) ? bpCompanyId : null;
        if (targetCustomerId != null) {
            com.ses.entity.Customer customer = customerMapper.selectById(targetCustomerId);
            if (customer == null || (tenantId != null && !sameTenant(tenantId, customer.getTenantId()))) {
                throw BusinessException.of(400, "error.portal.admin.customerNotFound");
            }
        }
        if (targetBpCompanyId != null) {
            com.ses.entity.BpCompany bpCompany = bpCompanyMapper.selectById(targetBpCompanyId);
            if (bpCompany == null || (tenantId != null && !bpTenantMatches(tenantId, bpCompany.getTenantId()))) {
                throw BusinessException.of(400, "error.portal.admin.bpNotFound");
            }
        }
        if (organizationMapper.selectByCustomerId(targetCustomerId) != null
                || organizationMapper.selectByBpCompanyId(targetBpCompanyId) != null) {
            throw BusinessException.of(409, "error.portal.admin.orgAlreadyExists");
        }
        PortalOrganization org = new PortalOrganization();
        org.setType(type);
        org.setCustomerId(targetCustomerId);
        org.setBpCompanyId(targetBpCompanyId);
        org.setStatus("ACTIVE");
        organizationMapper.insert(org);
        return org;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void setOrgStatus(Long orgId, String status) {
        if (status == null || !ORG_STATUSES.contains(status)) {
            throw BusinessException.of(400, "error.portal.admin.invalidStatus");
        }
        PortalOrganization org = requireOrg(orgId);
        int updated = organizationMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<PortalOrganization>()
                        .eq("id", orgId)
                        .set("status", status));
        if (updated == 0) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if ("SUSPENDED".equals(status)) {
            sessionService.revokeAllForOrg(orgId, "ORG_SUSPEND");
        }
    }

    @Override
    public Page<PortalUser> users(long current, long size, Long orgId) {
        requireOrg(orgId);
        return userMapper.selectPage(PageUtils.safePage(current, size),
                new LambdaQueryWrapper<PortalUser>()
                        .eq(PortalUser::getPortalOrgId, orgId)
                        .orderByDesc(PortalUser::getId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void setUserStatus(Long userId, String status) {
        if (status == null || !USER_STATUSES.contains(status)) {
            throw BusinessException.of(400, "error.portal.admin.invalidStatus");
        }
        PortalUser user = requireUser(userId);
        int updated = userMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<PortalUser>()
                        .eq("id", userId)
                        .set("status", status));
        if (updated == 0) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if ("SUSPENDED".equals(status)) {
            sessionService.revokeAllForUser(userId, "SUSPEND");
            // 停止されたuserの未使用invitationを失効させる（S13-R1-P0-01: 自己復活経路の遮断）
            invitationMapper.expireActiveByEmail(user.getEmail(), LocalDateTime.now(clock));
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void resetUserMfa(Long userId) {
        PortalUser user = requireUser(userId);
        userMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<PortalUser>()
                .eq("id", userId)
                .set("totp_secret_encrypted", null)
                .set("totp_secret_key_version", null)
                .set("mfa_enabled_at", null)
                .set("recovery_code_hash", null)
                .set("recovery_code_used_at", null)
                .set("last_used_step", null));
        // コードの誤りで止まっている利用者も、再設定をすぐ始められるようにする
        mfaAttemptGuard.release(userId);
        sessionService.revokeAllForUser(userId, "MFA_RESET");
        log.info("portal MFA reset: userId={}（操作者: 管理者）", userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void sendPasswordResetLink(Long userId) {
        PortalUser user = requireUser(userId);
        // 停止中user・停止中組織へは送らない（再設定できてもログインできないため。理由は管理者へ明示する）。
        if (!passwordResetService.issueAndSend(user, "ADMIN")) {
            if (!"ACTIVE".equals(user.getStatus())) {
                throw BusinessException.of(403, "error.portal.user.suspended");
            }
            throw BusinessException.of(409, "error.portal.org.suspended");
        }
        log.info("portalパスワード再設定リンクを管理者が送信しました: userId={}", userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void setUserOrgAdmin(Long userId, boolean orgAdmin) {
        PortalUser user = requireUser(userId);
        PortalUserPermission existing = permissionMapper.selectOne(new LambdaQueryWrapper<PortalUserPermission>()
                .eq(PortalUserPermission::getUserId, userId)
                .eq(PortalUserPermission::getPermissionKey, PortalSessionServiceImpl.PERMISSION_ORG_ADMIN));
        if (orgAdmin && existing == null) {
            PortalUserPermission permission = new PortalUserPermission();
            permission.setUserId(userId);
            permission.setPermissionKey(PortalSessionServiceImpl.PERMISSION_ORG_ADMIN);
            permissionMapper.insert(permission);
        } else if (!orgAdmin && existing != null) {
            permissionMapper.deleteById(existing.getId());
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PortalInvitation createInvitation(Long orgId, String email, String role, HttpServletRequest request) {
        if (orgId == null || !StringUtils.hasText(email) || role == null || !INVITE_ROLES.contains(role)) {
            throw BusinessException.of(400, "error.portal.admin.invalidInvitation");
        }
        PortalOrganization org = requireOrg(orgId);
        if (!"ACTIVE".equals(org.getStatus())) {
            throw BusinessException.of(409, "error.portal.org.suspended");
        }
        // G3: 初回組織管理者は内部管理者が発行する。既にACTIVEな組織管理者が存在する組織への
        // ADMIN招待は、組織管理者の承認（現行運用: 内部管理者経由の手続き）を必要とするため
        // 直接発行を拒否する（S13-R1-P2-09）。ADMIN招待は受諾時にorg.adminを付与し、その時点でも組織行をlockして
        // 組織管理者の不在を確かめ直す（PortalAuthServiceImpl.acceptInvitation。RB-PRERUN 3）。
        if ("ADMIN".equals(role) && hasActiveOrgAdmin(orgId)) {
            throw BusinessException.of(409, "error.portal.admin.orgAdminExists");
        }
        String normalizedEmail = email.trim().toLowerCase(java.util.Locale.ROOT);
        if (invitationMapper.countActiveInvitation(orgId, normalizedEmail, LocalDateTime.now(clock)) > 0) {
            throw BusinessException.of(409, "error.portal.admin.invitationExists");
        }
        // 公開host未設定のまま招待を作ると、送信時の503をsendInvitationMailが握って
        // 画面は成功・メールは未送信になる（#1705）。作成前に503で止め、招待を作らない。
        mailService.assertPublicHostConfigured();
        PortalInvitation invitation = new PortalInvitation();
        invitation.setPortalOrgId(orgId);
        invitation.setEmail(normalizedEmail);
        invitation.setRole(role);
        String rawToken = randomToken();
        invitation.setTokenHash(SecurityHashUtil.sha256(rawToken));
        invitation.setExpiresAt(LocalDateTime.now(clock).plusHours(INVITE_TTL_HOURS));
        invitationMapper.insert(invitation);
        sendInvitationMail(org, normalizedEmail, rawToken, invitation.getExpiresAt());
        return invitation;
    }

    @Override
    public PortalInvitation invitationById(Long invitationId) {
        return invitationId == null ? null : invitationMapper.selectById(invitationId);
    }

    @Override
    public Page<com.ses.dto.portal.PortalInvitationAdminDto> invitations(
            long current, long size, Long orgId, Set<Long> allowedOrgIds) {
        if (orgId != null) {
            requireOrg(orgId);
        }
        LambdaQueryWrapper<PortalInvitation> wrapper = new LambdaQueryWrapper<PortalInvitation>()
                .eq(orgId != null, PortalInvitation::getPortalOrgId, orgId)
                .orderByDesc(PortalInvitation::getId);
        applyOrgScope(wrapper, allowedOrgIds, PortalInvitation::getPortalOrgId);
        Page<PortalInvitation> page = invitationMapper.selectPage(PageUtils.safePage(current, size), wrapper);
        // 可視範囲を通過した招待についてだけ会社名を解決する（#1200。一覧に会社列を出す）。
        // entityをそのまま返すとtokenHashが漏れるため、DTOへ変換して返す（S13-P2-03）。
        java.util.List<PortalInvitation> invitations = page.getRecords();
        java.util.Set<Long> orgIds = invitations.stream().map(PortalInvitation::getPortalOrgId)
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        java.util.Map<Long, PortalOrganization> orgsById = orgIds.isEmpty() ? java.util.Map.of()
                : organizationMapper.selectBatchIds(orgIds).stream()
                        .collect(java.util.stream.Collectors.toMap(PortalOrganization::getId, o -> o, (a, b) -> a));
        java.util.Map<Long, String> orgNames = organizationNames(orgsById.values());
        LocalDateTime now = LocalDateTime.now(clock);
        Page<com.ses.dto.portal.PortalInvitationAdminDto> dtoPage =
                new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        dtoPage.setRecords(invitations.stream().map(invitation -> {
            PortalOrganization org = orgsById.get(invitation.getPortalOrgId());
            return com.ses.dto.portal.PortalInvitationAdminDto.from(invitation,
                    orgNames.get(invitation.getPortalOrgId()),
                    org == null ? null : org.getType(), now);
        }).toList());
        return dtoPage;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public com.ses.dto.portal.PortalInvitationAdminDto cancelInvitation(Long invitationId) {
        PortalInvitation invitation = requireInvitation(invitationId);
        int cancelled = invitationMapper.cancelIfUnused(invitationId, LocalDateTime.now(clock));
        if (cancelled == 0) {
            throw invitationStateConflict(invitationMapper.selectById(invitationId));
        }
        log.info("portal招待を取り消しました: invitationId={} orgId={} email={}",
                invitationId, invitation.getPortalOrgId(),
                com.ses.common.util.LogRedaction.maskEmail(invitation.getEmail()));
        return invitationDto(invitationMapper.selectById(invitationId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public com.ses.dto.portal.PortalInvitationAdminDto resendInvitation(Long invitationId) {
        PortalInvitation invitation = requireInvitation(invitationId);
        PortalOrganization org = requireOrg(invitation.getPortalOrgId());
        if (!"ACTIVE".equals(org.getStatus())) {
            throw BusinessException.of(409, "error.portal.org.suspended");
        }
        // ADMIN招待は、既に組織管理者が居る組織へ送り直しても受諾時に拒否されるため、ここで止める。
        if ("ADMIN".equals(invitation.getRole()) && hasActiveOrgAdmin(org.getId())) {
            throw BusinessException.of(409, "error.portal.admin.orgAdminExists");
        }
        // 公開host未設定のままtokenを差し替えると、送信時の503をsendInvitationMailが握って
        // 旧リンクだけ失効し新リンクも届かない（#1705）。差し替え前に503で止め、tokenを変えない。
        mailService.assertPublicHostConfigured();
        String rawToken = randomToken();
        LocalDateTime expiresAt = LocalDateTime.now(clock).plusHours(INVITE_TTL_HOURS);
        int rotated = invitationMapper.rotateTokenIfUnused(invitationId,
                SecurityHashUtil.sha256(rawToken), expiresAt);
        if (rotated == 0) {
            throw invitationStateConflict(invitationMapper.selectById(invitationId));
        }
        // token差し替え後は旧リンクが無効。メール送信に失敗しても招待は有効のまま再送できる。
        sendInvitationMail(org, invitation.getEmail(), rawToken, expiresAt);
        log.info("portal招待を送り直しました: invitationId={} orgId={} email={} (tokenはログへ出さない)",
                invitationId, org.getId(),
                com.ses.common.util.LogRedaction.maskEmail(invitation.getEmail()));
        return invitationDto(invitationMapper.selectById(invitationId));
    }

    /**
     * 招待メール送信。送信失敗（SMTP等）でも招待自体は有効のまま残し、再送で回復できるようにする。
     * ただし公開host未設定の503（#1705）は設定を直すまで再送しても届かず、成功に見せると
     * 管理者が気付けないため握らない。事前確認後に設定が戻された場合も、呼出元の
     * transactionをrollbackさせて招待作成・token差し替え自体を取り消す。
     */
    private void sendInvitationMail(PortalOrganization org, String email, String rawToken,
                                    LocalDateTime expiresAt) {
        try {
            mailService.sendInvitation(email, rawToken,
                    systemConfigService.getString("company.name", ""),
                    organizationNames(List.of(org)).get(org.getId()), expiresAt);
        } catch (BusinessException e) {
            if (e.getCode() == 503 && "error.portal.baseDomainNotConfigured".equals(e.getMessageKey())) {
                throw e;
            }
            log.warn("招待メール送信に失敗しました: orgId={} email={}（招待は有効のまま再送可能） errorType={}",
                    org.getId(), com.ses.common.util.LogRedaction.maskEmail(email),
                    com.ses.common.util.LogRedaction.exceptionType(e));
        } catch (RuntimeException e) {
            log.warn("招待メール送信に失敗しました: orgId={} email={}（招待は有効のまま再送可能） errorType={}",
                    org.getId(), com.ses.common.util.LogRedaction.maskEmail(email),
                    com.ses.common.util.LogRedaction.exceptionType(e));
        }
    }

    private PortalInvitation requireInvitation(Long invitationId) {
        PortalInvitation invitation = invitationId == null ? null : invitationMapper.selectById(invitationId);
        if (invitation == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return invitation;
    }

    /** 取消・再送できない招待の理由（使用済み／取消済み）を409で返す。 */
    private BusinessException invitationStateConflict(PortalInvitation invitation) {
        if (invitation != null && invitation.getUsedAt() != null) {
            return BusinessException.of(409, "error.portal.admin.invitationUsed");
        }
        return BusinessException.of(409, "error.portal.admin.invitationCancelled");
    }

    @Override
    public com.ses.dto.portal.PortalInvitationAdminDto invitationDto(PortalInvitation invitation) {
        PortalOrganization org = organizationMapper.selectById(invitation.getPortalOrgId());
        String orgName = org == null ? null : organizationNames(List.of(org)).get(org.getId());
        return com.ses.dto.portal.PortalInvitationAdminDto.from(invitation, orgName,
                org == null ? null : org.getType(), LocalDateTime.now(clock));
    }

    @Override
    public List<PortalSession> sessions(Long userId) {
        requireUser(userId);
        return sessionService.listActive(userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void revokeSession(Long sessionId, Long userId) {
        PortalSession session = sessionMapper.selectById(sessionId);
        if (session == null || !session.getUserId().equals(userId)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        sessionService.revokeAllForUser(userId, "ADMIN");
    }

    @Override
    public Page<com.ses.dto.portal.PortalAccessLogAdminDto> accessLogs(long current, long size, Long orgId,
                                                                       String action, Set<Long> allowedOrgIds) {
        LambdaQueryWrapper<PortalAccessLog> wrapper = new LambdaQueryWrapper<PortalAccessLog>()
                .eq(orgId != null, PortalAccessLog::getPortalOrgId, orgId)
                .eq(StringUtils.hasText(action), PortalAccessLog::getAction, action)
                .orderByDesc(PortalAccessLog::getId);
        applyOrgScope(wrapper, allowedOrgIds, PortalAccessLog::getPortalOrgId);
        Page<PortalAccessLog> page = accessLogMapper.selectPage(PageUtils.safePage(current, size), wrapper);
        // 可視範囲を通過したログについてだけ、組織名と対象の業務番号を一括解決する（#536）。
        // 組織名は組織一覧と同じtenant一致規則で解決し、番号は対象が当該組織に属する場合だけ出す。
        java.util.List<PortalAccessLog> logs = page.getRecords();
        java.util.Set<Long> orgIds = logs.stream().map(PortalAccessLog::getPortalOrgId)
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        java.util.Map<Long, PortalOrganization> orgsById = orgIds.isEmpty() ? java.util.Map.of()
                : organizationMapper.selectBatchIds(orgIds).stream()
                        .collect(java.util.stream.Collectors.toMap(PortalOrganization::getId, o -> o, (a, b) -> a));
        java.util.Map<Long, String> orgNames = organizationNames(orgsById.values());
        java.util.Map<Long, String> targetNumbers = accessLogTargetResolver.targetNumbers(logs, orgsById);
        Page<com.ses.dto.portal.PortalAccessLogAdminDto> dtoPage =
                new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        dtoPage.setRecords(logs.stream().map(log -> com.ses.dto.portal.PortalAccessLogAdminDto.from(
                log,
                log.getPortalOrgId() == null ? null : orgNames.get(log.getPortalOrgId()),
                targetNumbers.get(log.getId()))).toList());
        return dtoPage;
    }

    /** 組織ID→組織名（顧客名/BP会社名）。tenant不一致・未解決の組織は含めない。 */
    private java.util.Map<Long, String> organizationNames(java.util.Collection<PortalOrganization> orgs) {
        java.util.Set<Long> customerIds = orgs.stream().map(PortalOrganization::getCustomerId)
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        java.util.Map<Long, com.ses.entity.Customer> customersById = customerIds.isEmpty() ? java.util.Map.of()
                : customerMapper.selectBatchIds(customerIds).stream()
                        .collect(java.util.stream.Collectors.toMap(
                                com.ses.entity.Customer::getId, c -> c, (a, b) -> a));
        java.util.Set<Long> bpCompanyIds = orgs.stream().map(PortalOrganization::getBpCompanyId)
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        java.util.Map<Long, com.ses.entity.BpCompany> bpCompaniesById = bpCompanyIds.isEmpty() ? java.util.Map.of()
                : bpCompanyMapper.selectBatchIds(bpCompanyIds).stream()
                        .collect(java.util.stream.Collectors.toMap(
                                com.ses.entity.BpCompany::getId, c -> c, (a, b) -> a));
        java.util.Map<Long, String> names = new java.util.HashMap<>();
        for (PortalOrganization org : orgs) {
            String name = organizationName(org, customersById, bpCompaniesById);
            if (name != null) {
                names.put(org.getId(), name);
            }
        }
        return names;
    }

    /** 営業scope: 可視組織ID集合（null=全件、空集合=0件）をSQL条件へ適用する。 */
    private <T> void applyOrgScope(LambdaQueryWrapper<T> wrapper, Set<Long> allowedOrgIds,
                                   com.baomidou.mybatisplus.core.toolkit.support.SFunction<T, ?> orgIdGetter) {
        if (allowedOrgIds == null) {
            return;
        }
        if (allowedOrgIds.isEmpty()) {
            wrapper.eq(orgIdGetter, -1L);
            return;
        }
        wrapper.in(orgIdGetter, allowedOrgIds);
    }

    @Override
    public String currentTermsVersion() {
        return termsService.currentVersion();
    }

    @Override
    public com.ses.dto.portal.PortalTermsAdminDto currentTerms() {
        return termsService.adminView();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void publishTerms(String version, String body) {
        termsService.publish(version, body, com.ses.common.util.SecurityUtils.currentUserId());
    }

    private PortalOrganization requireOrg(Long orgId) {
        PortalOrganization org = orgId == null ? null : organizationMapper.selectById(orgId);
        if (org == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return org;
    }

    /** 組織にACTIVEな組織管理者（org.admin権限を持つACTIVE user）が存在するか。 */
    private boolean hasActiveOrgAdmin(Long orgId) {
        List<Long> userIds = userMapper.selectList(new LambdaQueryWrapper<PortalUser>()
                        .eq(PortalUser::getPortalOrgId, orgId)
                        .eq(PortalUser::getStatus, "ACTIVE"))
                .stream().map(PortalUser::getId).toList();
        if (userIds.isEmpty()) {
            return false;
        }
        return permissionMapper.selectCount(new LambdaQueryWrapper<PortalUserPermission>()
                .in(PortalUserPermission::getUserId, userIds)
                .eq(PortalUserPermission::getPermissionKey, PortalSessionServiceImpl.PERMISSION_ORG_ADMIN)) > 0;
    }

    private PortalUser requireUser(Long userId) {
        PortalUser user = userId == null ? null : userMapper.selectById(userId);
        if (user == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return user;
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
