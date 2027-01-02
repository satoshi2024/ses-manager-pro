package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.constant.StatusConstants;
import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.Proposal;
import com.ses.entity.SysUser;
import com.ses.common.exception.BusinessException;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProposalMapper;
import com.ses.service.EngineerSalesService;
import com.ses.service.EngineerService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.AdministratorContinuityGuard;
import com.ses.service.security.ScopeChangeInvalidator;
import com.ses.service.security.TenantOwnershipResolver;
import com.ses.service.security.epoch.ActorEpochAnchors;
import com.ses.service.security.epoch.AuthorizationEpochAnchor;
import com.ses.service.security.epoch.AuthorizationEpochFence;
import com.ses.service.security.epoch.EngineerEpochAnchors;
import com.ses.service.security.epoch.OrganizationShareLock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.io.Serializable;
import java.util.List;
import java.util.Objects;

/**
 * エンジニアサービス実装クラス
 *
 * <p>NF01 F2（細粒度epoch計画 §4.2、§2.2）: 要員行は engineer epoch のanchor（lock rank 7）である。所属組織・
 * 会計履歴・論理削除（述語(e)(f)が読む値）を変える書込みは、要員行を最初にX lockしてから旧値を読み、値が変わった時だけ
 * 同じtransactionでengineer epochを1進める。tenantはlockした行の値を使う。入れ子の営業解除・紐付け解除が同じ要員を
 * 進めても、fenceがtransaction内で重複を除くので増分は1回になる（E-4）。status・skill等の述語外の列だけの変更では
 * 進めない（UPDATEのX lockでreaderのS lockと直列化されるだけ）。</p>
 */
@Service
@RequiredArgsConstructor
public class EngineerServiceImpl extends ServiceImpl<EngineerMapper, Engineer> implements EngineerService {

    private final ContractMapper contractMapper;
    private final ProposalMapper proposalMapper;
    private final EngineerSalesService engineerSalesService;
    private final com.ses.service.EngineerAccountLinkService engineerAccountLinkService;
    private final com.ses.mapper.SysUserMapper sysUserMapper;
    private final TenantOwnershipResolver tenantOwnershipResolver;
    private final AuthorizationEpochFence authorizationEpochFence;
    /** 所属組織を書く更新の外部キー参照先（rank 6）を要員行より先に共有lockする（NF01 W3-16b）。 */
    private final OrganizationShareLock organizationShareLock;

    /** 要員アカウント無効化時のsession失効。未配線のテストsliceでは何もしない。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.PersistentSessionService persistentSessionService;

    /** 会計属性の版を記録する。既存テストスライス互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.EngineerAccountingHistoryMapper engineerAccountingHistoryMapper;

    /** DataScope invalidation。既存テストスライス互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ScopeChangeInvalidator scopeChangeInvalidator;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    /** 管理者の継続性guard（RB-ADMIN-GUARD。本番だけ判定する）。手動構築のテストでは未配線で、判定しない。 */
    private AdministratorContinuityGuard administratorContinuityGuard;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAdministratorContinuityGuard(AdministratorContinuityGuard administratorContinuityGuard) {
        this.administratorContinuityGuard = administratorContinuityGuard;
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public boolean removeById(Serializable id) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Long engineerId = Long.valueOf(id.toString());
        Engineer current = tenantOwnershipResolver.selectEngineer(tenantId, engineerId);
        if (current == null) {
            return false;
        }
        if (legalEntityContextService == null || current.getLegalEntityId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        legalEntityContextService.assertCurrent(current.getLegalEntityId());
        return removeById(id, current.getVersion() == null ? 0 : current.getVersion());
    }

    /**
     * 要員を論理削除し、現任の担当営業割当・紐付けを解除して連携ユーザーを無効化する。
     *
     * <p>discovery（連携ユーザー）を伴うため READ_COMMITTED（E-3）。lock順は計画 §4.2 の
     * discovery{連携ユーザー} → 3 X{連携ユーザー} → 7 X{要員} → 9（紐付け）→ 10（担当営業）。連携ユーザーは status列だけを更新する
     * （非lockで読んだ行を {@code updateById} で全列書き戻すと、並行して確定した無効化・role変更を古い値へ戻す。§11 F-5）。</p>
     */
    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public boolean removeById(Serializable id, Integer expectedVersion) {
        if (id == null || expectedVersion == null) {
            throw BusinessException.of(400, "error.common.optimisticLock");
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Long engineerId = Long.valueOf(id.toString());
        Engineer current = tenantOwnershipResolver.selectEngineer(tenantId, engineerId);
        if (current == null) {
            return false;
        }
        if (legalEntityContextService == null || current.getLegalEntityId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        legalEntityContextService.assertCurrent(current.getLegalEntityId());

        // discovery: 連携ユーザー（rank 3）は要員行（rank 7）より前にlockする。
        EngineerAccountLink discoveredLink = engineerAccountLinkService.findByEngineerId(engineerId);
        SysUser linkedUser = discoveredLink == null || discoveredLink.getSysUserId() == null ? null
                : sysUserMapper.selectByIdAndTenantForUpdate(discoveredLink.getSysUserId(), tenantId);
        Engineer locked = baseMapper.selectByIdForUpdateForTenant(engineerId, tenantId);
        if (locked == null) {
            return false; // discoveryからlockまでの間に並行して削除された
        }
        assertNotInternalRecord(locked, null);
        AuthorizationEpochAnchor.Engineer anchor = EngineerEpochAnchors.of(locked);
        // 紐付けは要員行のX lock下で安定する（紐付けのwriterは要員行をX lockする）。discoveryと違えば依存集合が
        // 変わったため、lockしていない利用者を無効化しないよう409で止める。
        EngineerAccountLink link = engineerAccountLinkService.findByEngineerId(engineerId);
        if (!Objects.equals(linkedUserIdOf(discoveredLink), linkedUserIdOf(link))) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }

        long active = contractMapper.selectCountForTenant(new LambdaQueryWrapper<Contract>()
                .eq(Contract::getEngineerId, engineerId)
                .eq(Contract::getStatus, StatusConstants.CONTRACT_ACTIVE), tenantId);
        if (active > 0) {
            throw BusinessException.of("error.engineer.delete.activeContract");
        }
        long openProposals = proposalMapper.selectCount(new LambdaQueryWrapper<Proposal>()
                .eq(Proposal::getEngineerId, engineerId)
                .notIn(Proposal::getStatus, List.of("成約", "見送り")));
        if (openProposals > 0) {
            throw BusinessException.of("error.engineer.delete.activeProposal");
        }
        boolean removed = baseMapper.deleteByIdForTenant(engineerId, tenantId, expectedVersion) == 1;
        // 削除が成功したときだけ現任の担当営業割当を解除する（released_at 設定。履歴保全のため
        // 論理削除はしない）。削除失敗(false)時に解除だけがコミットされるのを防ぐ（review-fixes G3）。
        if (removed) {
            // 論理削除は要員の有効性（述語(e)(f)）を変えるため常に進める。入れ子の紐付け解除・営業解除の増分は重複除去される。
            authorizationEpochFence.advance(anchor);
            // 子行はrank順（9 紐付け → 10 担当営業。計画 §3.1・§3.5 規則1、ResignationGateChecker と同じ順）に書く。
            // 削除成功後にのみ、要員アカウントの紐付けを解除し当該ユーザーを無効化する（G3規約）。
            if (link != null) {
                engineerAccountLinkService.unlinkByEngineerId(engineerId);
            }
            engineerSalesService.releaseAllByEngineerId(engineerId);
            if (link != null && linkedUser != null) {
                // 連携ユーザー行（rank 3）は冒頭でX lock済みのため、新しいlockは取らない。
                disableLinkedUser(linkedUser, tenantId);
            }
        }
        return removed;
    }

    /**
     * 連携ユーザーの status列だけを0にし、変化した時だけactor epochを進める（lock済みの行を使う）。
     *
     * <p>RB-ADMIN-GUARD: 連携ユーザーは要員roleでしか紐付けられないが、後から管理者へrole変更された口座を無効化すると
     * 本番の起動時検査（OIDC管理者・break-glass・privacy-admin）を割り得る。本番では、lock済みの連携ユーザーの行のまま
     * （NF01のlock計画を変えずに）変更の前後で起動時条件を判定し、割るなら要員の削除ごと拒否する。</p>
     */
    private void disableLinkedUser(SysUser lockedUser, String tenantId) {
        AdministratorContinuityGuard.Snapshot continuity = administratorContinuityGuard == null
                ? AdministratorContinuityGuard.Snapshot.inactive()
                : administratorContinuityGuard.captureLocked("ENGINEER_DELETE", lockedUser);
        int updated = sysUserMapper.update(null, new UpdateWrapper<SysUser>()
                .eq("id", lockedUser.getId())
                .eq("tenant_id", tenantId)
                .set("status", 0));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        authorizationEpochFence.advanceIfChanged(ActorEpochAnchors.of(lockedUser), lockedUser.getStatus(), 0);
        if (administratorContinuityGuard != null) {
            administratorContinuityGuard.verify(continuity);
        }
        if (persistentSessionService != null) {
            persistentSessionService.revokeAllForUser(lockedUser.getId(), "ENGINEER_DELETED");
        }
        if (accountCredentials != null) {
            accountCredentials.onDisabled(lockedUser.getId(), "ENGINEER_DELETED");
        }
    }

    /** 社内の利用者本人の行（#1757）は要員の画面から作成・変更・削除しない。要員を「社内」へ変えることもしない。 */
    private static void assertNotInternalRecord(Engineer current, String requestedStatus) {
        if (StatusConstants.ENGINEER_INTERNAL.equals(requestedStatus)
                || current != null && StatusConstants.ENGINEER_INTERNAL.equals(current.getStatus())) {
            throw BusinessException.of(400, "error.engineer.internalRecord");
        }
    }

    private static Long linkedUserIdOf(EngineerAccountLink link) {
        return link == null ? null : link.getSysUserId();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateWithStatusGuard(Engineer engineer) {
        if (engineer == null || engineer.getId() == null || engineer.getVersion() == null) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        // 計画 §3.5 規則1（W3-16a後半 review P3-1）: 所属組織を書く更新は、外部キー検査が参照先の組織行（rank 6）に付ける
        // 共有lockを、要員行（rank 7）のX lockより前に取る（7 X → 6 S と組織統合・所属writerの 6 X → 7 X の循環を作らない）。
        // 部分更新で組織が未送信の場合は既存値を書き戻すため、discovery で現在値を読んで先にlockする。
        Long peekedOrganizationId = lockOrganizationForUpdate(engineer, tenantId);
        // E-2: anchor（rank 7）をX lockし、旧値はlock後の行で比べる（計画 §4.2）。
        Engineer old = baseMapper.selectByIdForUpdateForTenant(engineer.getId(), tenantId);
        if (old == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        assertNotInternalRecord(old, engineer.getStatus());
        if (legalEntityContextService == null || old.getLegalEntityId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        legalEntityContextService.assertCurrent(old.getLegalEntityId());
        if (engineer.getLegalEntityId() != null) {
            legalEntityContextService.assertSame(old.getLegalEntityId(), engineer.getLegalEntityId());
        }
        engineer.setLegalEntityId(old.getLegalEntityId());
        fillUnsentAlwaysFields(engineer, old, peekedOrganizationId);
        if (engineer.getStatus() != null && !engineer.getStatus().equals(old.getStatus())) {
            long active = contractMapper.selectCountForTenant(new LambdaQueryWrapper<Contract>()
                    .eq(Contract::getEngineerId, engineer.getId())
                    .eq(Contract::getStatus, StatusConstants.CONTRACT_ACTIVE), tenantId);
            if (StatusConstants.ENGINEER_ACTIVE.equals(engineer.getStatus()) && active == 0) {
                throw BusinessException.of("error.engineer.statusActiveNoContract");
            }
            if (StatusConstants.ENGINEER_BENCH.equals(engineer.getStatus()) && active > 0) {
                throw BusinessException.of("error.engineer.statusBenchHasContract");
            }
        }
        // OptimisticLockerInnerInterceptor が version を検査し、成功時に +1 する。
        // 競合は 409。存在しない行との区別を保つため false 返却や 404 へ落とさない。
        if (baseMapper.updateByIdForTenant(engineer, tenantId,
                engineer.getVersion()) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        boolean historyChanged = recordAccountingHistory(engineer.getId());
        // 要員自身の所属組織（organizationId）はscope派生SQLの一次情報。変更後もTTLが切れる
        // まで旧scopeの母集団が返らないよう進める（第十四次Review P1-3）。
        // organizationIdは空にしたらNULL保存される（#268）ため、nullへの変更も
        // 所属変更としてepoch前進・scope無効化の対象にする。
        boolean organizationChanged = !Objects.equals(old.getOrganizationId(), engineer.getOrganizationId());
        if (organizationChanged || historyChanged) {
            authorizationEpochFence.advance(EngineerEpochAnchors.of(old));
        }
        if (organizationChanged && scopeChangeInvalidator != null) {
            scopeChangeInvalidator.invalidate();
        }
        return true;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean save(Engineer entity) {
        if (entity == null || legalEntityContextService == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        assertNotInternalRecord(null, entity.getStatus());
        entity.setTenantId(tenantId);
        entity.setLegalEntityId(legalEntityContextService.requireCurrentLegalEntityId());
        boolean saved = super.save(entity);
        if (saved) {
            // insert後に自行を rank 7 X で取ってから会計履歴（rank 11）を記録する。新規行のepochはDEFAULT 0のまま
            // 進めない（提出がまだ存在しないため。計画 §4.2）。
            baseMapper.selectScopeAnchorForUpdate(entity.getId());
            recordAccountingHistory(entity.getId());
        }
        return saved;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateById(Engineer entity) {
        if (entity == null || entity.getId() == null || legalEntityContextService == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        // 計画 §3.5 規則1（W3-16a後半 review P3-1）: 外部キー検査の参照先の組織行（rank 6）を要員行（rank 7）より先に共有lockする。
        Long peekedOrganizationId = lockOrganizationForUpdate(entity, tenantId);
        // E-2: anchor（rank 7）をX lockし、旧値はlock後の行で比べる（計画 §4.2）。
        Engineer current = baseMapper.selectByIdForUpdateForTenant(entity.getId(), tenantId);
        if (current == null || current.getLegalEntityId() == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        assertNotInternalRecord(current, entity.getStatus());
        legalEntityContextService.assertCurrent(current.getLegalEntityId());
        if (entity.getLegalEntityId() != null) {
            legalEntityContextService.assertSame(entity.getLegalEntityId(), current.getLegalEntityId());
        }
        entity.setLegalEntityId(current.getLegalEntityId());
        fillUnsentAlwaysFields(entity, current, peekedOrganizationId);
        // tenantの補正は修復経路（OwnershipRepair）だけが行う。entityの全体更新でtenantを書き換えさせない。
        entity.setTenantId(current.getTenantId());
        boolean updated = super.updateById(entity);
        if (updated) {
            boolean historyChanged = recordAccountingHistory(entity.getId());
            boolean organizationChanged = !Objects.equals(current.getOrganizationId(), entity.getOrganizationId());
            if (organizationChanged || historyChanged) {
                authorizationEpochFence.advance(EngineerEpochAnchors.of(current));
            }
        }
        return updated;
    }

    /**
     * 更新で書き込む所属組織（rank 6）を要員行（rank 7）より先に共有lockする。
     * 組織が明示送信されている場合はその値を、未送信（部分更新）の場合は
     * discovery で読んだ現在値をlockする（書き戻しで外部キー検査が付ける共有lockと順序を揃えるため）。
     *
     * @return discovery で読んだ所属組織ID。明示送信時・行が無い場合は null
     */
    private Long lockOrganizationForUpdate(Engineer engineer, String tenantId) {
        if (engineer.getOrganizationId() != null
                || engineer.getPresentAlwaysFields().contains("organizationId")) {
            organizationShareLock.lockReferenced(engineer.getOrganizationId());
            return null;
        }
        Engineer peeked = baseMapper.selectByIdForTenant(engineer.getId(), tenantId);
        Long peekedOrganizationId = peeked == null ? null : peeked.getOrganizationId();
        organizationShareLock.lockReferenced(peekedOrganizationId);
        return peekedOrganizationId;
    }

    /**
     * ALWAYS 項目のうち「未送信かつ null」のものを既存値で補完する（#268 再レビュー）。
     * 明示的に出現して null の項目は「編集で空にした」として NULL 保存を維持し、
     * 未送信の部分更新では希望単価・所属組織等が黙って消えない。
     * discovery 時と lock 後で所属組織が変わっていた場合は、lock していない組織行へ
     * 書き戻す形になるため 409 で止める（再試行で discovery からやり直せる）。
     */
    private void fillUnsentAlwaysFields(Engineer engineer, Engineer old, Long peekedOrganizationId) {
        java.util.Set<String> present = engineer.getPresentAlwaysFields();
        if (engineer.getGender() == null && !present.contains("gender")) {
            engineer.setGender(old.getGender());
        }
        if (engineer.getBirthDate() == null && !present.contains("birthDate")) {
            engineer.setBirthDate(old.getBirthDate());
        }
        if (engineer.getNationality() == null && !present.contains("nationality")) {
            engineer.setNationality(old.getNationality());
        }
        if (engineer.getPrefecture() == null && !present.contains("prefecture")) {
            engineer.setPrefecture(old.getPrefecture());
        }
        if (engineer.getRailwayCompany() == null && !present.contains("railwayCompany")) {
            engineer.setRailwayCompany(old.getRailwayCompany());
        }
        if (engineer.getExpectedUnitPrice() == null && !present.contains("expectedUnitPrice")) {
            engineer.setExpectedUnitPrice(old.getExpectedUnitPrice());
        }
        if (engineer.getCostCenterId() == null && !present.contains("costCenterId")) {
            engineer.setCostCenterId(old.getCostCenterId());
        }
        if (engineer.getOrganizationId() == null && !present.contains("organizationId")) {
            if (peekedOrganizationId != null && !peekedOrganizationId.equals(old.getOrganizationId())) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            engineer.setOrganizationId(old.getOrganizationId());
        }
        if (engineer.getExperienceYears() == null && !present.contains("experienceYears")) {
            engineer.setExperienceYears(old.getExperienceYears());
        }
        if (engineer.getResumeSummary() == null && !present.contains("resumeSummary")) {
            engineer.setResumeSummary(old.getResumeSummary());
        }
        if (engineer.getCareerSummary() == null && !present.contains("careerSummary")) {
            engineer.setCareerSummary(old.getCareerSummary());
        }
        if (engineer.getSelfPr() == null && !present.contains("selfPr")) {
            engineer.setSelfPr(old.getSelfPr());
        }
        if (engineer.getRemarks() == null && !present.contains("remarks")) {
            engineer.setRemarks(old.getRemarks());
        }
    }

    /**
     * 原価部門・想定単価の版を記録する。呼出元が要員行（rank 7）をX lock済みであること（会計履歴は rank 11）。
     *
     * <p>Bench待機原価の月次snapshotは対象月時点の版を読む。ここで記録しないと、
     * 締めが遅れている間の異動・単価改定が過去月へ焼き付く（第十三次Review P1-5）。
     * 更新後の値をDBから読み直すのは、部分更新（{@code update-strategy: not_null}）で
     * 引数側がnullでも実際の現在値を版にするため。
     *
     * @return 会計履歴の行を書き換えた場合 true（engineer epochの増分契機。計画 §2.2）
     */
    private boolean recordAccountingHistory(Long engineerId) {
        if (engineerAccountingHistoryMapper == null || engineerId == null) {
            return false;
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Engineer saved = tenantOwnershipResolver.selectEngineer(tenantId, engineerId);
        if (saved == null) {
            return false;
        }
        com.ses.entity.EngineerAccountingHistory currentRow =
                engineerAccountingHistoryMapper.selectCurrent(engineerId);
        if (currentRow != null
                && java.util.Objects.equals(currentRow.getOrganizationId(), saved.getOrganizationId())
                && java.util.Objects.equals(currentRow.getCostCenterId(), saved.getCostCenterId())
                && numericEquals(currentRow.getExpectedUnitPrice(), saved.getExpectedUnitPrice())) {
            return false;
        }
        if (legalEntityContextService == null) {
            throw BusinessException.of(503, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        java.time.LocalDate today = legalEntityContextService.requireCurrentDate();
        if (currentRow != null) {
            if (!currentRow.getValidFrom().isBefore(today)) {
                // 同日中の複数回変更は版を増やさず最後の値で上書きする。
                currentRow.setOrganizationId(saved.getOrganizationId());
                currentRow.setCostCenterId(saved.getCostCenterId());
                currentRow.setExpectedUnitPrice(saved.getExpectedUnitPrice());
                engineerAccountingHistoryMapper.updateById(currentRow);
                return true;
            }
            engineerAccountingHistoryMapper.closeCurrent(engineerId, today.minusDays(1));
        }
        engineerAccountingHistoryMapper.insert(com.ses.entity.EngineerAccountingHistory.builder()
                .engineerId(engineerId)
                .organizationId(saved.getOrganizationId())
                .costCenterId(saved.getCostCenterId())
                .expectedUnitPrice(saved.getExpectedUnitPrice())
                .validFrom(today).validTo(null).build());
        return true;
    }

    private boolean numericEquals(java.math.BigDecimal left, java.math.BigDecimal right) {
        if (left == null || right == null) {
            return left == right;
        }
        return left.compareTo(right) == 0;
    }

    /** 停止した利用者の設定コードと、信頼した送信元・端末の始末。未配線（単体の生成）なら何もしない。 */
    private com.ses.service.security.AccountCredentialCleanup accountCredentials;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAccountCredentials(com.ses.service.security.AccountCredentialCleanup accountCredentials) {
        this.accountCredentials = accountCredentials;
    }
}
