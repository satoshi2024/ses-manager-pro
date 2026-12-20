package com.ses.service.impl;

import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PageUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.security.ExternalIdentityCandidateDto;
import com.ses.dto.security.ExternalIdentityLinkDto;
import com.ses.dto.security.ExternalIdentityProvisionRequest;
import com.ses.entity.IdentityProvider;
import com.ses.entity.SysUser;
import com.ses.entity.UserExternalIdentity;
import com.ses.mapper.IdentityProviderMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserExternalIdentityMapper;
import com.ses.service.AuditLogService;
import com.ses.service.ExternalIdentityProvisioningService;
import com.ses.service.security.AdministratorContinuityGuard;
import com.ses.service.security.PersistentSessionService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * emailだけの自動linkを禁止し、管理者が対象userとsubjectを明示して承認する。
 * 承認は追責可能な reviewer と、失敗時にロールバックする追加監査を必須とする。
 *
 * <p>解除（ENT-AUTH-F2）は行を消さず状態を {@value #REVOKED} にする（subject の一意制約は論理削除した行も含む）。解除した subject は、同じ
 * 利用者へも、誤って登録した時の訂正として別の利用者へも登録し直せる。解除は管理者の継続性 guard（本番だけ）を通し、必須監査と（承認済みの
 * 登録なら）利用者の session の失効を同じ transaction で行う。登録先の利用者は接続先と同じ tenant に限る。</p>
 */
@Service
@RequiredArgsConstructor
public class ExternalIdentityProvisioningServiceImpl implements ExternalIdentityProvisioningService {

    private final IdentityProviderMapper identityProviderMapper;
    private final UserExternalIdentityMapper externalIdentityMapper;
    private final SysUserMapper sysUserMapper;
    private final com.ses.config.OidcSecurityProperties properties;
    private final AuditLogService auditLogService;

    /** 解除した状態。OIDC の login は APPROVED だけを通す（{@code OidcLoginUserService}）。 */
    static final String REVOKED = "REVOKED";
    private static final String APPROVED = "APPROVED";
    /** 解除に伴う session の失効の理由（{@code t_user_session.revoke_reason} は VARCHAR(100)）。 */
    static final String SESSION_REVOKE_REASON = "OIDC_BINDING_REVOKED";
    /** 解除の必須監査の method（{@code t_audit_log.method} は VARCHAR(10)）。 */
    static final String REVOKE_AUDIT_METHOD = "REVOKE";
    private static final int CANDIDATE_LIMIT = 20;
    private static final long MAX_PAGE_SIZE = 100L;

    /** 管理者の継続性 guard（本番だけ判定する）。手で組み立てる試験では未配線で、判定しない。 */
    private AdministratorContinuityGuard administratorContinuityGuard;
    /** 解除した利用者の session の失効。無ければ解除ごと失敗させる（fail-closed）。 */
    private PersistentSessionService persistentSessionService;

    @Autowired(required = false)
    public void setAdministratorContinuityGuard(AdministratorContinuityGuard administratorContinuityGuard) {
        this.administratorContinuityGuard = administratorContinuityGuard;
    }

    @Autowired(required = false)
    public void setPersistentSessionService(PersistentSessionService persistentSessionService) {
        this.persistentSessionService = persistentSessionService;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserExternalIdentity provision(Long providerId, ExternalIdentityProvisionRequest request) {
        return provisionReporting(providerId, request).link();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Provisioned provisionReporting(Long providerId, ExternalIdentityProvisionRequest request) {
        if (!StatusConstants.ROLE_ADMIN.equals(SecurityUtils.currentRole())) {
            throw BusinessException.of(403, "error.forbidden");
        }
        IdentityProvider provider = identityProviderMapper.selectById(providerId);
        if (provider == null || provider.getEnabled() == null || provider.getEnabled() != 1
                || !"OIDC".equalsIgnoreCase(provider.getProviderType())
                || !properties.getTenantId().equals(provider.getTenantId())) {
            throw BusinessException.of(403, "error.identity.providerNotAllowed");
        }

        // 登録先は接続先と同じ tenant の利用者だけ（別 tenant の利用者は、管理者でも isAdministrator が管理者と見ず、確認・理由・記録の
        // 無い経路を通ってしまう。review P2-1）。行を lock してから登録の行を lock する（解除・login の session の登録と同じ、利用者行 →
        // 登録の行の順。解除済みの subject を別の利用者へ登録し直す時も、外部キーの照合で新しい利用者行を後から待たない。review P3-1）
        SysUser target = request.getUserId() == null ? null
                : sysUserMapper.selectByIdAndTenantForUpdate(request.getUserId(), provider.getTenantId());
        if (target == null) {
            throw BusinessException.of(404, "error.identity.userNotFound");
        }
        if (target.getStatus() == null || target.getStatus() != 1) {
            throw BusinessException.of(400, "error.identity.userInactive");
        }

        String subject = request.getSubject().trim();
        UserExternalIdentity existing = externalIdentityMapper.selectByTenantProviderAndSubject(
                provider.getTenantId(), provider.getId(), subject);
        String email = StringUtils.hasText(request.getEmailSnapshot())
                ? request.getEmailSnapshot().trim() : null;
        if (existing != null) {
            if (!target.getId().equals(existing.getUserId())) {
                if (!REVOKED.equals(existing.getReviewStatus())) {
                    throw BusinessException.of(409, "error.identity.subjectAlreadyLinked");
                }
                // 解除済みの subject を別の利用者へ登録し直す（誤った利用者へ登録した時の訂正）
                return relinkRevoked(existing, target, email);
            }
            return markApproved(existing);
        }

        validateEmailCollision(target, email);

        UserExternalIdentity link = new UserExternalIdentity();
        link.setTenantId(provider.getTenantId());
        link.setUserId(target.getId());
        link.setProviderId(provider.getId());
        link.setSubject(subject);
        link.setEmailSnapshot(email);
        link.setLinkedAt(LocalDateTime.now());
        applyApprovedFields(link, requireReviewerId());
        // DuplicateKey は binding insert の競合だけを扱う。監査の DuplicateKey を
        // 誤って競合正規化すると APPROVED かつ必須監査欠落のまま commit しうる。
        try {
            if (externalIdentityMapper.insert(link) != 1) {
                throw BusinessException.of(409, "error.identity.linkConflict");
            }
        } catch (DuplicateKeyException e) {
            // 別node/transactionが同じsubjectを先に確定した場合は再読して結果を正規化する。
            // MySQL REPEATABLE READ では非ロック SELECT が snapshot のまま null を返しうるため FOR UPDATE で current read する。
            UserExternalIdentity concurrent = externalIdentityMapper.selectByTenantProviderAndSubjectForUpdate(
                    provider.getTenantId(), provider.getId(), subject);
            if (concurrent != null && target.getId().equals(concurrent.getUserId())) {
                return markApproved(concurrent);
            }
            throw BusinessException.of(409, "error.identity.subjectAlreadyLinked");
        }
        // insert後にbinding IDが確定してから追加監査を書く（失敗時は同一txでロールバック）。
        recordApprovalAudit(link, "NEW");
        return new Provisioned(link, true);
    }

    private Provisioned markApproved(UserExternalIdentity link) {
        if (link.getId() == null) {
            throw BusinessException.of(409, "error.identity.linkConflict");
        }
        Long reviewerId = requireReviewerId();
        UserExternalIdentity locked = externalIdentityMapper.selectByIdForUpdate(link.getId());
        if (locked == null) {
            throw BusinessException.of(409, "error.identity.linkConflict");
        }
        if (!link.getUserId().equals(locked.getUserId())) {
            throw BusinessException.of(409, "error.identity.subjectAlreadyLinked");
        }
        if ("APPROVED".equals(locked.getReviewStatus())) {
            // 先行承認済み。reviewer/時刻は上書きせず、追加監査も書かない。
            return new Provisioned(locked, false);
        }
        String beforeStatus = StringUtils.hasText(locked.getReviewStatus())
                ? locked.getReviewStatus() : "UNKNOWN";
        LocalDateTime reviewedAt = LocalDateTime.now();
        if (externalIdentityMapper.approveIfNotApproved(locked.getId(), reviewerId, reviewedAt) != 1) {
            UserExternalIdentity raced = externalIdentityMapper.selectById(locked.getId());
            if (raced != null && "APPROVED".equals(raced.getReviewStatus())
                    && link.getUserId().equals(raced.getUserId())) {
                return new Provisioned(raced, false);
            }
            throw BusinessException.of(409, "error.identity.linkConflict");
        }
        applyApprovedFields(locked, reviewerId);
        locked.setReviewedAt(reviewedAt);
        recordApprovalAudit(locked, beforeStatus);
        return new Provisioned(locked, true);
    }

    /**
     * 解除済みの登録を、別の利用者へ登録し直す。登録の行を lock して読み直し、解除済みのままの時だけ書き換える（並んだ再承認・訂正とは
     * 行の lock で直列化する）。新しい利用者の行は呼出側（{@link #provisionReporting}）が先に lock 済みで、lock の順は利用者行 → 登録の行
     * （書換えの外部キーの照合も、その行の lock の中で済む）。元の利用者の session は、承認済みの登録を解除した時に失効済み。
     */
    private Provisioned relinkRevoked(UserExternalIdentity existing, SysUser target, String email) {
        validateEmailCollision(target, email);
        Long reviewerId = requireReviewerId();
        UserExternalIdentity locked = externalIdentityMapper.selectByIdForUpdate(existing.getId());
        if (locked == null) {
            throw BusinessException.of(409, "error.identity.linkConflict");
        }
        if (target.getId().equals(locked.getUserId())) {
            // 並んだ別の訂正が、先に同じ利用者へ登録し直した
            return markApproved(locked);
        }
        if (!REVOKED.equals(locked.getReviewStatus())) {
            throw BusinessException.of(409, "error.identity.subjectAlreadyLinked");
        }
        Long previousUserId = locked.getUserId();
        LocalDateTime linkedAt = LocalDateTime.now();
        if (externalIdentityMapper.relinkRevoked(locked.getId(), previousUserId, target.getId(), email, reviewerId,
                linkedAt) != 1) {
            throw BusinessException.of(409, "error.identity.linkConflict");
        }
        locked.setUserId(target.getId());
        locked.setEmailSnapshot(email);
        locked.setLinkedAt(linkedAt);
        locked.setReviewStatus("APPROVED");
        locked.setReviewedAt(linkedAt);
        locked.setReviewedBy(reviewerId);
        recordApprovalAudit(locked, REVOKED, previousUserId);
        return new Provisioned(locked, true);
    }

    @Override
    public IPage<ExternalIdentityLinkDto> page(Long providerId, Long userId, long current, long size) {
        requireAdministrator();
        IdentityProvider provider = requireTenantProvider(providerId);
        LambdaQueryWrapper<UserExternalIdentity> query = new LambdaQueryWrapper<UserExternalIdentity>()
                .eq(UserExternalIdentity::getTenantId, provider.getTenantId())
                .eq(UserExternalIdentity::getProviderId, provider.getId())
                .eq(userId != null, UserExternalIdentity::getUserId, userId)
                .orderByDesc(UserExternalIdentity::getLinkedAt)
                .orderByDesc(UserExternalIdentity::getId);
        Page<UserExternalIdentity> links = externalIdentityMapper.selectPage(
                PageUtils.safePage(current, size, 20L, MAX_PAGE_SIZE), query);
        Set<Long> userIds = new HashSet<>();
        for (UserExternalIdentity link : links.getRecords()) {
            if (link.getUserId() != null) {
                userIds.add(link.getUserId());
            }
            if (link.getReviewedBy() != null) {
                userIds.add(link.getReviewedBy());
            }
        }
        // 削除済みの利用者・承認者も名前を出す（誰の登録が残っているかを、解除の判断に使う）
        Map<Long, SysUser> users = userIds.isEmpty() ? Map.of()
                : sysUserMapper.selectByIdsIncludingDeleted(userIds).stream()
                        .filter(user -> user != null && user.getId() != null
                                && provider.getTenantId().equals(user.getTenantId()))
                        .collect(Collectors.toMap(SysUser::getId, Function.identity(), (left, right) -> left));
        Long actorId = SecurityUtils.currentUserId();
        Page<ExternalIdentityLinkDto> result = new Page<>(links.getCurrent(), links.getSize(), links.getTotal());
        result.setRecords(links.getRecords().stream().map(link -> {
            SysUser user = users.get(link.getUserId());
            SysUser reviewer = link.getReviewedBy() == null ? null : users.get(link.getReviewedBy());
            return new ExternalIdentityLinkDto(link.getId(), link.getUserId(),
                    user == null ? null : user.getUsername(), user == null ? null : user.getRealName(),
                    user == null ? null : user.getRole(), user == null ? null : user.getStatus(),
                    user == null || Integer.valueOf(1).equals(user.getDeletedFlag()),
                    link.getSubject(), link.getEmailSnapshot(), link.getReviewStatus(), link.getLinkedAt(),
                    link.getReviewedAt(), reviewer == null ? null : reviewer.getUsername(),
                    reviewer == null ? null : reviewer.getRealName(),
                    link.getUserId() != null && link.getUserId().equals(actorId));
        }).toList());
        return result;
    }

    @Override
    public List<ExternalIdentityCandidateDto> candidates(Long providerId, String keyword) {
        requireAdministrator();
        IdentityProvider provider = requireTenantProvider(providerId);
        LambdaQueryWrapper<SysUser> query = new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getTenantId, provider.getTenantId())
                .eq(SysUser::getStatus, 1);
        if (StringUtils.hasText(keyword)) {
            String value = keyword.trim();
            query.and(w -> w.like(SysUser::getUsername, LikeEscape.escape(value)).or().like(SysUser::getRealName, LikeEscape.escape(value)));
        }
        query.orderByAsc(SysUser::getUsername).orderByAsc(SysUser::getId).last("LIMIT " + CANDIDATE_LIMIT);
        return sysUserMapper.selectList(query).stream()
                .map(user -> new ExternalIdentityCandidateDto(user.getId(), user.getUsername(), user.getRealName(),
                        user.getRole()))
                .toList();
    }

    @Override
    public Long revocationTarget(Long providerId, Long linkId) {
        requireAdministrator();
        IdentityProvider provider = requireTenantProvider(providerId);
        UserExternalIdentity link = linkId == null ? null : externalIdentityMapper.selectById(linkId);
        if (!belongsTo(link, provider)) {
            throw BusinessException.of(404, "error.identity.linkNotFound");
        }
        if (link.getUserId().equals(SecurityUtils.currentUserId())) {
            throw BusinessException.of(400, "error.identity.revokeSelf");
        }
        return link.getUserId();
    }

    /**
     * lock の順: 管理者の継続性 guard（本番。全管理者と対象の利用者行）→ 対象の利用者行 → 登録の行。login の session の登録
     * （{@code PersistentSessionServiceImpl}）も利用者行 → 登録の行の順で lock して登録の状態を確かめるため、解除の commit の前に照合を
     * 終えた login も、session を残せない。
     */
    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public Revoked revoke(Long providerId, Long linkId, Long expectedUserId) {
        requireAdministrator();
        Long revokerId = requireReviewerId();
        IdentityProvider provider = requireTenantProvider(providerId);
        if (expectedUserId == null) {
            throw BusinessException.of(404, "error.identity.linkNotFound");
        }
        if (expectedUserId.equals(revokerId)) {
            throw BusinessException.of(400, "error.identity.revokeSelf");
        }
        AdministratorContinuityGuard.Snapshot continuity = administratorContinuityGuard == null
                ? AdministratorContinuityGuard.Snapshot.inactive()
                : administratorContinuityGuard.lockAndCapture("OIDC_BINDING_REVOKE", List.of(expectedUserId));
        // 削除済みの利用者の登録も解除できる（subject を別の利用者へ登録し直す前に要る）
        sysUserMapper.selectByIdForUpdateIncludingDeleted(expectedUserId);
        UserExternalIdentity locked = linkId == null ? null : externalIdentityMapper.selectByIdForUpdate(linkId);
        if (!belongsTo(locked, provider)) {
            throw BusinessException.of(404, "error.identity.linkNotFound");
        }
        if (!expectedUserId.equals(locked.getUserId())) {
            // 解除を決めてから、登録が別の利用者へ登録し直された
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if (REVOKED.equals(locked.getReviewStatus())) {
            verifyContinuity(continuity);
            return new Revoked(locked, false);
        }
        String beforeStatus = StringUtils.hasText(locked.getReviewStatus()) ? locked.getReviewStatus() : "UNKNOWN";
        LocalDateTime revokedAt = LocalDateTime.now();
        if (externalIdentityMapper.revokeIfNotRevoked(locked.getId(), expectedUserId, revokedAt) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        locked.setReviewStatus(REVOKED);
        locked.setUpdatedAt(revokedAt);
        recordRevocationAudit(locked, beforeStatus, revokerId);
        // OIDC でログインできる管理者の人数を割る解除は、ここで拒否して戻す（本番だけ）
        verifyContinuity(continuity);
        if (APPROVED.equals(beforeStatus)) {
            // 承認済みの登録だけが、その外部 ID でのログインを許していた。保留中・確認待ちの登録の解除では、誰の session も切らない
            // （誤った利用者に紐付いた保留中の行を解除する時に、その利用者を巻き込まない。review P3-2）
            if (persistentSessionService == null) {
                throw new IllegalStateException("利用者のsessionを失効できないため、外部IDの登録の解除を中止します");
            }
            persistentSessionService.revokeAllForUser(expectedUserId, SESSION_REVOKE_REASON);
        }
        return new Revoked(locked, true);
    }

    private void verifyContinuity(AdministratorContinuityGuard.Snapshot continuity) {
        if (administratorContinuityGuard != null) {
            administratorContinuityGuard.verify(continuity);
        }
    }

    private static boolean belongsTo(UserExternalIdentity link, IdentityProvider provider) {
        return link != null && link.getUserId() != null && provider.getId().equals(link.getProviderId())
                && provider.getTenantId().equals(link.getTenantId());
    }

    private static void requireAdministrator() {
        if (!StatusConstants.ROLE_ADMIN.equals(SecurityUtils.currentRole())) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    /** 設定の tenant の OIDC provider（一覧・解除は、無効にした provider の登録も扱う）。 */
    private IdentityProvider requireTenantProvider(Long providerId) {
        IdentityProvider provider = providerId == null ? null : identityProviderMapper.selectById(providerId);
        if (provider == null || provider.getId() == null || !"OIDC".equalsIgnoreCase(provider.getProviderType())
                || !properties.getTenantId().equals(provider.getTenantId())) {
            throw BusinessException.of(403, "error.identity.providerNotAllowed");
        }
        return provider;
    }

    private Long requireReviewerId() {
        Long reviewerId = SecurityUtils.currentUserId();
        if (reviewerId == null) {
            // 再承認の追責ができない状態では APPROVED にしない（fail-closed）。
            throw BusinessException.of(403, "error.identity.reviewerRequired");
        }
        return reviewerId;
    }

    private void applyApprovedFields(UserExternalIdentity link, Long reviewerId) {
        link.setReviewStatus("APPROVED");
        link.setReviewedAt(LocalDateTime.now());
        link.setReviewedBy(reviewerId);
    }

    /**
     * binding単位の追加監査。ApiAuditFilterのbest-effort記録とは独立し、失敗時は承認をロールバックする。
     */
    private void recordApprovalAudit(UserExternalIdentity link, String beforeStatus) {
        recordApprovalAudit(link, beforeStatus, null);
    }

    /** @param previousUserId 解除済みの登録を別の利用者へ登録し直した時の、元の利用者（それ以外は null） */
    private void recordApprovalAudit(UserExternalIdentity link, String beforeStatus, Long previousUserId) {
        String uri = "/internal/oidc-bindings/" + link.getId()
                + "/approve?from=" + beforeStatus
                + "&to=APPROVED"
                + "&subjectSha256=" + sha256Hex(link.getSubject())
                + "&reviewerId=" + link.getReviewedBy()
                + "&userId=" + link.getUserId()
                + (previousUserId == null ? "" : "&previousUserId=" + previousUserId);
        auditLogService.recordRequired(
                SecurityUtils.currentUsername(),
                "APPROVE",
                uri,
                200,
                "OIDC_BINDING_APPROVED",
                true);
    }

    /**
     * 解除の必須監査（binding 単位）。失敗したら解除ごと戻す。解除した人は {@code revokerId}、理由は口座の記録
     * （{@code ACCOUNT_EXTERNAL_IDENTITY_REVOKED}）に残る。
     */
    private void recordRevocationAudit(UserExternalIdentity link, String beforeStatus, Long revokerId) {
        String uri = "/internal/oidc-bindings/" + link.getId()
                + "/revoke?from=" + beforeStatus
                + "&to=" + REVOKED
                + "&subjectSha256=" + sha256Hex(link.getSubject())
                + "&revokerId=" + revokerId
                + "&userId=" + link.getUserId();
        auditLogService.recordRequired(
                SecurityUtils.currentUsername(),
                REVOKE_AUDIT_METHOD,
                uri,
                200,
                "OIDC_BINDING_REVOKED",
                true);
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required", e);
        }
    }

    private void validateEmailCollision(SysUser target, String email) {
        if (!StringUtils.hasText(email)) {
            return;
        }
        Collection<SysUser> matches = sysUserMapper.selectByEmail(email);
        if (matches != null && matches.size() > 1) {
            throw BusinessException.of(409, "error.identity.emailAmbiguous");
        }
        if (matches != null && !matches.isEmpty()) {
            SysUser matched = matches.iterator().next();
            if (!target.getId().equals(matched.getId())) {
                throw BusinessException.of(409, "error.identity.emailConflict");
            }
        }
        if (StringUtils.hasText(target.getEmail()) && !target.getEmail().equalsIgnoreCase(email)) {
            throw BusinessException.of(409, "error.identity.emailConflict");
        }
    }
}
