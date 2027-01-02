package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PasswordPolicyValidator;
import com.ses.config.LocalPasswordLoginPolicy;
import com.ses.entity.EngineerSales;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerSalesMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.SysUserService;
import com.ses.service.security.AdministratorContinuityGuard;
import com.ses.service.security.epoch.ActorEpochAnchors;
import com.ses.service.security.epoch.AuthorizationEpochFence;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * システムユーザーサービス実装クラス。
 * アカウントCRUDのトランザクション境界をここに置く（Controllerには置かない）。
 *
 * <p>NF01 F1（計画 §4.1、§2.4）: 認可列（role・status・deleted_flag・tenant_id）と権限group割当を変える書込みは、
 * 対象利用者行（actor epochのanchor、lock rank 3）を最初にX lockしてから旧値を読み、値が変わった時だけ
 * actor epochを同じtransactionで1進める。tenantはlockした行の値を使う。入れ子の
 * {@code PermissionGroupManagementService#replaceAssignments} が同じ利用者を進めても、fenceがtransaction内で
 * 重複を除くので増分は1回になる（E-4）。password・email等の非認可列の更新では進めない。</p>
 */
@Service
@RequiredArgsConstructor
public class SysUserServiceImpl extends ServiceImpl<SysUserMapper, SysUser> implements SysUserService {

    /** パスワードの変更で失効させたsessionの理由（{@code t_user_session.revoke_reason}）。 */
    static final String BOOTSTRAP_PASSWORD_CHANGED = "BOOTSTRAP_PASSWORD_CHANGED";
    static final String PASSWORD_CHANGED = "PASSWORD_CHANGED";
    static final String PASSWORD_SET_BY_ADMINISTRATOR = "PASSWORD_SET_BY_ADMINISTRATOR";

    private final PasswordEncoder passwordEncoder;
    private final EngineerSalesMapper engineerSalesMapper;
    private final EngineerAccountLinkService engineerAccountLinkService;
    private final com.ses.service.security.PermissionGroupManagementService permissionGroupManagementService;
    private final AuthorizationEpochFence authorizationEpochFence;

    /** 組織所属のクローズ用。組織機能を配線しないテストスライスでも壊れないよう任意解決にする。 */
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.OrganizationService>
            organizationServiceProvider;

    /** ロール変更はDataScope（営業=isScoped()判定）を変える。既存テストスライス互換のため任意解決。 */
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.security.ScopeChangeInvalidator>
            scopeChangeInvalidatorProvider;

    /** 有効性・削除・パスワードの変更時に対象ユーザーのsessionを失効する。無ければその操作を失敗させる。 */
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.security.PersistentSessionService>
            persistentSessionServiceProvider;

    /**
     * 管理者の継続性guard（RB-ADMIN-GUARD。本番だけ判定する）。手動構築のテストでは未配線で、判定しない。
     * 本番の起動時検査（OIDC管理者・break-glass・privacy-admin）を満たさなくなる更新・状態変更・削除を拒否する。
     */
    private AdministratorContinuityGuard administratorContinuityGuard;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAdministratorContinuityGuard(AdministratorContinuityGuard administratorContinuityGuard) {
        this.administratorContinuityGuard = administratorContinuityGuard;
    }

    /** パスワードがloginに使える利用者か（パスワードの変更・設定でsessionを失効させるか）の判定。手動構築のテストでは未配線。 */
    private LocalPasswordLoginPolicy localPasswordLoginPolicy;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLocalPasswordLoginPolicy(LocalPasswordLoginPolicy localPasswordLoginPolicy) {
        this.localPasswordLoginPolicy = localPasswordLoginPolicy;
    }

    /** 設定コードで管理する local の利用者の判定と、設定コード。手動構築のテストでは未配線で、従来どおり。 */
    private com.ses.service.security.LocalAccountPolicy localAccountPolicy;
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.security.UserActivationService> userActivationService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLocalAccountPolicy(com.ses.service.security.LocalAccountPolicy localAccountPolicy) {
        this.localAccountPolicy = localAccountPolicy;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setUserActivationService(
            org.springframework.beans.factory.ObjectProvider<com.ses.service.security.UserActivationService> userActivationService) {
        this.userActivationService = userActivationService;
    }

    /**
     * 作成は管理者の人数を減らさないが、入れ子の権限group割当（rank 3 の利用者行の後に書く）より前に、guardの
     * lock（全管理者の行、rank 3 の昇順）を取って lock順をほかの利用者writerと揃える（作成した行は最大のidになる）。
     * そのためほかの利用者writerと同じく READ_COMMITTED にする。
     */
    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void createUser(SysUser sysUser, Authentication authentication) {
        com.ses.common.util.EntityProtectUtil.protectForCreate(sysUser);
        sysUser.setVersion(null);
        boolean managedLocal = localAccountPolicy != null && localAccountPolicy.isManaged(sysUser);
        if (managedLocal) {
            // 設定コードで管理する local の利用者は、パスワードを管理者が決めない（初期パスワードを人が運ばない。ENT-AUTH-E A5）
            requireNoPassword(sysUser);
        }
        boolean withoutPassword = managedLocal || isOidcOnly(sysUser) && !StringUtils.hasText(sysUser.getPassword());
        if (!StringUtils.hasText(sysUser.getUsername())
                || !withoutPassword && !StringUtils.hasText(sysUser.getPassword())) {
            throw BusinessException.of("error.user.credentialsRequired");
        }
        AdministratorContinuityGuard.Snapshot continuity = lockAdministratorContinuity("USER_CREATE", null);
        // NF01 F-1（計画 §11）: bodyのtenantIdは使わず、操作者のDB上のtenantで作成する。
        // 操作者を特定できなければtenantを推測せずに拒否する（既定tenantへ落とさない）。
        SysUser operator = currentUser(authentication);
        if (operator == null || !StringUtils.hasText(operator.getTenantId())) {
            throw BusinessException.of(403, "error.accessDenied");
        }
        sysUser.setTenantId(operator.getTenantId());
        long duplicated = baseMapper.countUsernameIncludingDeleted(sysUser.getUsername(), null);
        if (duplicated > 0) {
            throw BusinessException.of("error.user.loginIdDuplicate");
        }
        if (withoutPassword) {
            // 誰も知らない値（login に使えない）。本人は設定コードで、OIDC だけの利用者は IdP で入る
            // BCrypt が読む 72 byte に収める（新しい版の encoder は、超えると例外にする。ENT-AUTH-E2 P3-1）
            sysUser.setPassword(passwordEncoder.encode(com.ses.common.util.TotpUtil.generateActivationCode()));
        } else {
            PasswordPolicyValidator.validate(sysUser.getPassword());
            sysUser.setPassword(passwordEncoder.encode(sysUser.getPassword()));
        }
        // MI-26: 作成時は常に有効（1）に強制する
        sysUser.setStatus(1);
        // 初回パスワード変更要求は配備時の初期adminと本人の変更だけが扱う。入力値は使わず列の既定値(0)にする。
        sysUser.setPasswordChangeRequired(null);
        clearLockState(sysUser);
        boolean saved;
        try {
            saved = save(sysUser);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            // 同時の登録・変更で一意キーに当たった方も、先に確かめた時と同じ「使用済み」で断る（#1874）。
            throw BusinessException.of("error.user.loginIdDuplicate");
        }
        if (!saved) {
            throw BusinessException.of("error.user.saveFailed");
        }
        // 新規ユーザーもrole相当のdefault groupへ割当てる。割当が無いとlegacy fallback
        // 判定になり、group側で権限を編集しても効かないユーザーが増える（V64/V66のbackfillと同じ状態に保つ）。
        // 割当集合が空→既定groupへ変わるため、入れ子の割当置換が新規ユーザーのactor epochを1回進める。
        // 入れ子の割当置換のguardは、同じtransactionのこのguardに任せる。
        permissionGroupManagementService.replaceAssignments(sysUser.getId(), java.util.Set.of(), authentication);
        verifyAdministratorContinuity(continuity);
    }

    /**
     * role・username（break-glass管理者の照合に使う）・password等の更新。role変更は入れ子で権限groupを既定へ戻す
     * （privacy-adminの所属も外れる）。管理者の継続性guardのlock（全管理者と対象の行の昇順）を最初に取るため、
     * lock待ちの間にcommitされた変更をlock後の判定で見るよう READ_COMMITTED にする（E-3）。
     */
    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void updateUser(Long id, SysUser sysUser, Authentication authentication) {
        // RB-ADMIN-GUARD: 本番では全管理者と対象利用者の行を（tenant, id）昇順でX lockしてから変更前の起動時条件を取る。
        AdministratorContinuityGuard.Snapshot continuity = lockAdministratorContinuity("USER_UPDATE", id);
        // E-2: 対象利用者行（actor anchor）をX lockし（guardのlockを兼ねる）、以降の判定はlock後の値で行う。
        // role判定と更新を同一ユーザー行で直列化し、並行更新の古いrole判定も防ぐ。
        SysUser old = baseMapper.selectByIdForUpdate(id);
        if (old == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (sysUser.getExpectedRole() != null && !sysUser.getExpectedRole().equals(old.getRole())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        // #1696: 氏名・メール等の編集は、画面を開いた時の版が必須。未送信は400、
        // lockの下で読んだ今の版と違えば409で先の人の変更を残す（roleだけの比較では足りない）。
        if (sysUser.getVersion() == null || sysUser.getVersion() < 0) {
            throw BusinessException.of(400, "error.common.versionRequired");
        }
        if (!sysUser.getVersion().equals(old.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        sysUser.setId(id);
        // NF01 F-1（計画 §11）: tenantは更新で変えない。bodyのtenantIdがDB上の値と異なれば拒否し、同じ値でも書き込まない。
        if (StringUtils.hasText(sysUser.getTenantId()) && !sysUser.getTenantId().equals(old.getTenantId())) {
            throw BusinessException.of(400, "error.user.tenantImmutable");
        }
        sysUser.setTenantId(null);
        // 有効/無効の切替は専用エンドポイント(/{id}/status)の無効化ガードを経由させる。
        // 汎用 update で status を受け付けると S1-2 の担当残存ガードを迂回できるため無視する。
        sysUser.setStatus(null);
        // 初回パスワード変更要求は汎用updateで変更させない（null は not_null 戦略で更新対象外）。
        sysUser.setPasswordChangeRequired(null);
        // 作成/更新日時・論理削除も入力から書かせない（更新日時は自動で入る）
        com.ses.common.util.EntityProtectUtil.protectForUpdate(sysUser);
        clearLockState(sysUser);
        if (StringUtils.hasText(sysUser.getUsername())) {
            long duplicated = baseMapper.countUsernameIncludingDeleted(sysUser.getUsername(), id);
            if (duplicated > 0) {
                throw BusinessException.of("error.user.loginIdDuplicate");
            }
        }
        // 自分自身のロール変更を禁止（自己降格による管理者権限の喪失・ロックアウトを防ぐ）
        SysUser current = currentUser(authentication);
        if (current != null && current.getId().equals(id)
                && StringUtils.hasText(sysUser.getRole()) && !sysUser.getRole().equals(current.getRole())) {
            throw BusinessException.of("error.user.roleSelfChange");
        }
        // 営業ロールから他ロールへ変更する場合、現任担当が残っていれば拒否（先に付け替えを促す）
        if (StringUtils.hasText(sysUser.getRole()) && StatusConstants.ROLE_SALES.equals(old.getRole())
                && !StatusConstants.ROLE_SALES.equals(sysUser.getRole())) {
            guardNoActiveSalesAssignments(id);
        }
        if (localAccountPolicy != null && localAccountPolicy.isManaged(old)) {
            requireNoPassword(sysUser);
        }
        if (StringUtils.hasText(sysUser.getPassword())) {
            PasswordPolicyValidator.validate(sysUser.getPassword());
            sysUser.setPassword(passwordEncoder.encode(sysUser.getPassword()));
        } else {
            sysUser.setPassword(null);
        }
        boolean roleChanged = StringUtils.hasText(sysUser.getRole())
                && !sysUser.getRole().equals(old.getRole());
        boolean success;
        try {
            success = updateById(sysUser);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            // 同時の登録・変更で一意キーに当たった方も、先に確かめた時と同じ「使用済み」で断る（#1874）。
            throw BusinessException.of("error.user.loginIdDuplicate");
        }
        if (!success) {
            // 行はlock済みで存在するため、0件は版CASの競合（#1696）。
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        // ロール変更は営業のDataScope発動条件・組織scopeの分岐（部門責任者/一般ユーザー）を変える。
        // 進めないと、変更直後もDashboardキャッシュのTTLが切れるまで旧ロールの母集団で集計される
        // （第十四次Review P1-3）。
        if (roleChanged) {
            // 入口のこのメソッドでactor epochを進める。入れ子の割当置換も同じ利用者を進めるが、
            // 同一transactionの重複はfenceが除くため増分は1回になる（計画 §2.4 E-4）。
            authorizationEpochFence.advance(ActorEpochAnchors.of(old));
            if ("要員".equals(sysUser.getRole())) {
                // 社内の行のままでは要員の行へ紐付けられないため外す（#1757）。
                engineerAccountLinkService.releaseInternalRecord(id, java.time.LocalDate.now(clock));
            }
            // V63で既存roleをdefault groupへ移行済みのため、role変更時も旧role groupを残さない。
            // 空集合は対象ユーザーの新roleに対応するdefault groupへのresetを表す。
            permissionGroupManagementService.replaceAssignments(id, java.util.Set.of(), authentication);
            invalidateScope();
            // 前の role の時に発行した設定コードで、新しい role の口座を設定させない
            revokeActivations(id, current, "ROLE_CHANGED");
            // 前の role の時に覚えた端末で、新しい role の口座の確認コードを省略させない（#1527。送信元は忘れない）
            forgetDevices(id);
        }
        // role変更（入れ子の割当置換を含む）・username変更の後の状態で起動時条件を判定し、割るならtransactionごと拒否する。
        verifyAdministratorContinuity(continuity);
        // 管理者がパスワードを設定したら、古いパスワードで入ったsessionを全て失効させる（利用者行のlockの下。変更前・変更後の
        // どちらのusernameでもloginに使えるなら対象）。OIDCだけの環境のパスワードはloginに使えないため、OIDCのsessionは残す。
        // 失効できなければ例外でtransactionごと戻し、パスワードも変えない（本人の変更と同じ。review P3-4）。
        if (sysUser.getPassword() != null && (passwordUsableForLogin(old.getUsername())
                || passwordUsableForLogin(sysUser.getUsername()))) {
            requireSessionService().revokeAllForUser(id, PASSWORD_SET_BY_ADMINISTRATOR);
        }
        if (sysUser.getPassword() != null) {
            forgetTrust(id);
        }
        if (StringUtils.hasText(sysUser.getUsername()) && !sysUser.getUsername().equals(old.getUsername())) {
            recordUsernameChange(id, old.getTenantId(), current);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void updateUserStatus(Long id, Integer status, Authentication authentication) {
        if (status == null || (status != 0 && status != 1)) {
            throw BusinessException.of(400, "error.user.invalidStatus");
        }
        guardNotSelf(id, authentication, status == 0 ? "error.user.selfDisable" : "error.user.selfStatusChange");
        // RB-ADMIN-GUARD: 本番では全管理者と対象利用者の行を（tenant, id）昇順でX lockしてから変更前の起動時条件を取る。
        AdministratorContinuityGuard.Snapshot continuity = lockAdministratorContinuity("USER_STATUS", id);
        // E-2・E-3: 所属close（discoveryを伴う）を内包するためREAD_COMMITTEDで、対象利用者行を先にX lockする
        // （guardのlockを兼ねる）。
        SysUser old = baseMapper.selectByIdForUpdate(id);
        if (old == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // 有効(status=1)以外へ切り替える場合、現任担当が残っていれば拒否
        if (status != 1) {
            guardNoActiveSalesAssignments(id);
        }
        // status列だけを更新する（他列を古い値で書き戻さない）。
        boolean success = update(new UpdateWrapper<SysUser>().eq("id", id).set("status", status));
        if (!success) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        authorizationEpochFence.advanceIfChanged(ActorEpochAnchors.of(old), old.getStatus(), status);
        // 無効化で起動時条件を割るなら、所属のcloseとsessionの失効の前に拒否する（transactionごとrollback）。
        verifyAdministratorContinuity(continuity);
        if (status != 1) {
            closeOrganizationAssignments(id);
            revokeUserSessions(id, "USER_DISABLED");
            revokeActivations(id, currentUser(authentication), "USER_DISABLED");
            forgetTrust(id);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void deleteUser(Long id, Authentication authentication) {
        guardNotSelf(id, authentication, "error.user.selfDelete");
        // RB-ADMIN-GUARD: 本番では全管理者と対象利用者の行を（tenant, id）昇順でX lockしてから変更前の起動時条件を取る。
        AdministratorContinuityGuard.Snapshot continuity = lockAdministratorContinuity("USER_DELETE", id);
        // E-2・E-3: 所属close（discoveryを伴う）を内包するためREAD_COMMITTEDで、対象利用者行を先にX lockする
        // （guardのlockを兼ねる）。
        SysUser old = baseMapper.selectByIdForUpdate(id);
        if (old == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        guardNoActiveSalesAssignments(id);
        // 紐付け中の要員アカウントは削除拒否（先に要員詳細から解除させる）。
        // engineer epochの増分契機に連携ユーザーの削除を加えない前提（計画 §2.2）なので、この拒否を外さないこと。
        // 社内の利用者本人の行（#1757）は、利用者と一緒に外す。
        engineerAccountLinkService.releaseInternalRecord(id, java.time.LocalDate.now(clock));
        if (engineerAccountLinkService.isUserLinked(id)) {
            throw BusinessException.of("error.engineerAccount.linkedUserDelete");
        }
        boolean success = removeById(id);
        if (!success) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // 論理削除は主体の有効性（述語(a)）を変えるため常に進める。
        authorizationEpochFence.advance(ActorEpochAnchors.of(old));
        // 削除で起動時条件を割るなら、所属のcloseとsessionの失効の前に拒否する（transactionごとrollback）。
        verifyAdministratorContinuity(continuity);
        closeOrganizationAssignments(id);
        revokeUserSessions(id, "USER_DELETED");
        revokeActivations(id, currentUser(authentication), "USER_DELETED");
        forgetTrust(id);
    }

    /** 資格情報を変えた・停止した利用者の、それまでの送信元と端末を忘れる（ENT-AUTH-E2 P3-17）。 */
    private void forgetTrust(Long userId) {
        com.ses.service.security.LoginThrottle throttle = loginThrottle == null ? null : loginThrottle.getIfAvailable();
        if (throttle != null) {
            throttle.forgetTrust(userId);
        }
    }

    private void forgetDevices(Long userId) {
        com.ses.service.security.LoginThrottle throttle = loginThrottle == null ? null : loginThrottle.getIfAvailable();
        if (throttle != null) {
            throttle.forgetDevices(userId);
        }
    }

    /** 名前で引く「最近のログイン」に、前にその名前だった人の記録を見せないための境目（ENT-AUTH-E2 P3-15）。 */
    private void recordUsernameChange(Long userId, String tenantId, SysUser operator) {
        com.ses.mapper.AccountSecurityEventMapper events =
                accountSecurityEventMapper == null ? null : accountSecurityEventMapper.getIfAvailable();
        if (events != null) {
            events.insert(tenantId, userId, com.ses.service.security.AccountSecurityEventType.USERNAME_CHANGED.name(),
                    operator == null ? null : operator.getId(), null, 0, java.time.LocalDateTime.now(clock));
        }
        // 出来事の記録を保存期間の後に消しても、監査には残る（ENT-AUTH-E3 P3-11）
        com.ses.service.AuditLogService audits = auditLogService == null ? null : auditLogService.getIfAvailable();
        if (audits != null) {
            audits.recordDomainEventRequired(com.ses.service.security.AccountSecurityAudit.entry("ACCOUNT_USERNAME_CHANGED", userId,
                    operator == null ? null : operator.getId(), operator == null ? null : operator.getUsername(), null, clock));
        }
    }

    private org.springframework.beans.factory.ObjectProvider<com.ses.service.AuditLogService> auditLogService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAuditLogService(org.springframework.beans.factory.ObjectProvider<com.ses.service.AuditLogService> auditLogService) {
        this.auditLogService = auditLogService;
    }

    private org.springframework.beans.factory.ObjectProvider<com.ses.service.security.LoginThrottle> loginThrottle;
    private org.springframework.beans.factory.ObjectProvider<com.ses.mapper.AccountSecurityEventMapper> accountSecurityEventMapper;
    private java.time.Clock clock = java.time.Clock.systemDefaultZone();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLoginTrust(org.springframework.beans.factory.ObjectProvider<com.ses.service.security.LoginThrottle> loginThrottle,
                              org.springframework.beans.factory.ObjectProvider<com.ses.mapper.AccountSecurityEventMapper> events,
                              org.springframework.beans.factory.ObjectProvider<java.time.Clock> clock) {
        this.loginThrottle = loginThrottle;
        this.accountSecurityEventMapper = events;
        this.clock = clock.getIfAvailable(java.time.Clock::systemDefaultZone);
    }

    private void revokeActivations(Long userId, SysUser operator, String reason) {
        com.ses.service.security.UserActivationService activations =
                userActivationService == null ? null : userActivationService.getIfAvailable();
        if (activations != null) {
            activations.revokeAll(operator == null ? null : operator.getId(), operator == null ? null : operator.getUsername(),
                    userId, reason);
        }
    }

    private static void requireNoPassword(SysUser sysUser) {
        if (StringUtils.hasText(sysUser.getPassword())) {
            throw BusinessException.of(400, "error.user.passwordNotAccepted");
        }
    }

    /** パスワードが login に使えない利用者（OIDC だけの構成の、緊急の口座・初期管理者でない利用者）か。 */
    private boolean isOidcOnly(SysUser sysUser) {
        return localPasswordLoginPolicy != null && !localPasswordLoginPolicy.isPasswordUsableForLogin(sysUser.getUsername());
    }

    /** ほかの利用者writerと同じくREAD_COMMITTED（review P3-5。REPEATABLE READ の失効のUPDATEが取るgap lockを広げない）。 */
    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void changeOwnPassword(Long userId, String verifiedPasswordHash, String encodedPassword,
                                  String currentSessionHash, boolean bootstrapSession) {
        if (userId == null || !StringUtils.hasText(encodedPassword)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // 対象の利用者行を先にlockする。loginの永続sessionの登録（PersistentSessionServiceImpl.register）は同じ行をlockしてから
        // sessionの行を書くため、失効とパスワードの更新の間に別のsessionが登録されない。照合を終えて登録の前に居るloginは、
        // 登録がこのcommitの後に行を読んで拒否する（StaleLoginCredentialException）。
        SysUser user = baseMapper.selectByIdForUpdate(userId);
        if (user == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (verifiedPasswordHash == null || !verifiedPasswordHash.equals(user.getPassword())) {
            throw BusinessException.of(409, "error.password.changedConcurrently");
        }
        // 古いパスワードで入った他のsessionを先に失効させる。失効できなければ例外でtransactionごと戻し、パスワードも変えない
        // （bootstrapは初期パスワードで先にloginした別端末等を残さないため、loginに使えるかに依らず常に失効させる。review P3-e）。
        if (bootstrapSession) {
            revokeOtherSessions(userId, currentSessionHash, BOOTSTRAP_PASSWORD_CHANGED);
        } else if (passwordUsableForLogin(user.getUsername())) {
            revokeOtherSessions(userId, currentSessionHash, PASSWORD_CHANGED);
        }
        // password・初回変更要求だけを書く列限定の更新（認可列ではないためepochは進めない。計画 §4.1、§4.4）。
        boolean success = update(new UpdateWrapper<SysUser>()
                .eq("id", userId)
                .set("password", encodedPassword)
                .set("password_change_required", 0));
        if (!success) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        forgetTrust(userId);
    }

    /**
     * 失敗回数・lockの解除日時は {@code AccountLockService} だけが書く。利用者APIの入力は {@code SysUser} をそのまま受けるため、
     * 入力値を消してから保存する（null は not_null 戦略で書かれない）。消さないと、管理者が入力の {@code lockedUntil} で他の管理者を
     * 締め出せる（管理者の継続性guardはlockを見ない）。
     */
    private static void clearLockState(SysUser sysUser) {
        sysUser.setFailedCount(null);
        sysUser.setLockedUntil(null);
    }

    private AdministratorContinuityGuard.Snapshot lockAdministratorContinuity(String operation, Long targetUserId) {
        if (administratorContinuityGuard == null) {
            return AdministratorContinuityGuard.Snapshot.inactive();
        }
        return administratorContinuityGuard.lockAndCapture(operation,
                targetUserId == null ? java.util.List.of() : java.util.List.of(targetUserId));
    }

    private void verifyAdministratorContinuity(AdministratorContinuityGuard.Snapshot continuity) {
        if (administratorContinuityGuard != null) {
            administratorContinuityGuard.verify(continuity);
        }
    }

    private void invalidateScope() {
        com.ses.service.security.ScopeChangeInvalidator invalidator = scopeChangeInvalidatorProvider.getIfAvailable();
        if (invalidator != null) {
            invalidator.invalidate();
        }
    }

    /** {@link LocalPasswordLoginPolicy#isPasswordUsableForLogin}。未配線のsliceでは使えるものとして失効させる側に倒す。 */
    private boolean passwordUsableForLogin(String username) {
        return localPasswordLoginPolicy == null || localPasswordLoginPolicy.isPasswordUsableForLogin(username);
    }

    /** パスワードの変更・設定、利用者の無効化・削除に伴う失効の仕組み。無ければ操作ごと失敗させる。 */
    private com.ses.service.security.PersistentSessionService requireSessionService() {
        com.ses.service.security.PersistentSessionService sessionService =
                persistentSessionServiceProvider.getIfAvailable();
        if (sessionService == null) {
            throw new IllegalStateException("利用者のsessionを失効できないため、操作を中止します");
        }
        return sessionService;
    }

    /**
     * 今のsession以外の永続sessionを失効させる。今のsessionが追跡されていない（hashが無い）場合は、DB上の行は全て他のsessionのもの
     * なので全件を失効させる。失効したsessionは次の要求で {@code PersistentSessionFilter} が401にする。
     */
    private void revokeOtherSessions(Long userId, String currentSessionHash, String reason) {
        com.ses.service.security.PersistentSessionService sessionService = requireSessionService();
        if (StringUtils.hasText(currentSessionHash)) {
            sessionService.revokeOthers(userId, currentSessionHash, reason);
        } else {
            sessionService.revokeAllForUser(userId, reason);
        }
    }

    /** 無効化・削除した利用者のsessionを失効させる。失効の仕組みが無ければ、無効化・削除ごと失敗させる（micro review P3-7）。 */
    private void revokeUserSessions(Long userId, String reason) {
        requireSessionService().revokeAllForUser(userId, reason);
    }

    /**
     * 退職・停止時に有効な組織所属を閉じる。
     *
     * <p>閉じないと {@code valid_to IS NULL} のまま残り、退職者が組織スコープの母集団・
     * 部門損益の帰属・上長候補に居座り続ける。所属行は履歴として残すため論理削除はしない。
     * 組織機能を配線していないテストスライスでは何もしない。
     */
    private void closeOrganizationAssignments(Long userId) {
        com.ses.service.OrganizationService organizationService = organizationServiceProvider.getIfAvailable();
        if (organizationService != null) {
            organizationService.closeAssignmentsForUser(userId, java.time.LocalDate.now());
        }
    }

    /**
     * 当該ユーザーが現任の担当営業割当（released_at IS NULL）を持つ場合は操作を拒否する。
     * 過去実績（released_at 設定済みの履歴、契約の sales_user_id）には影響しない。
     */
    private void guardNoActiveSalesAssignments(Long id) {
        long count = engineerSalesMapper.selectCount(new LambdaQueryWrapper<EngineerSales>()
                .eq(EngineerSales::getSalesUserId, id)
                .isNull(EngineerSales::getReleasedAt));
        if (count > 0) {
            throw BusinessException.of("error.user.hasActiveSalesAssignments", count);
        }
    }

    private void guardNotSelf(Long id, Authentication authentication, String messageKey) {
        SysUser current = currentUser(authentication);
        if (current != null && current.getId().equals(id)) {
            // 生文言を渡すと汎用の「入力内容を確認してください。」に置き換わるため、
            // ロール自己変更（error.user.roleSelfChange）と同じく文言キーで拒む（#1193）。
            throw BusinessException.of(400, messageKey);
        }
    }

    private SysUser currentUser(Authentication authentication) {
        if (authentication == null) {
            return null;
        }
        return getOne(new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, authentication.getName()));
    }
}
