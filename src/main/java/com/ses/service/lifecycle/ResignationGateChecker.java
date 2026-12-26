package com.ses.service.lifecycle;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.engineersales.EngineerSalesDto;
import com.ses.dto.lifecycle.ResignationGateResultDto;
import com.ses.dto.lifecycle.ResignationGateResultDto.GateItemResult;
import com.ses.entity.*;
import com.ses.mapper.*;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.EngineerSalesService;
import com.ses.service.AssetOffboardingService;
import com.ses.service.OrganizationService;
import com.ses.service.expense.ExpenseRequestService;
import com.ses.service.portal.PortalSessionService;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.epoch.ActorEpochAnchors;
import com.ses.service.security.epoch.AuthorizationEpochFence;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 退社ゲート検証コンポーネント
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ResignationGateChecker {

    private final SysUserMapper sysUserMapper;
    private final EngineerAccountLinkService engineerAccountLinkService;
    private final EngineerSalesService engineerSalesService;
    private final com.ses.mapper.EngineerSalesMapper engineerSalesMapper;
    private final com.ses.mapper.PortalUserEngineerLinkMapper portalUserEngineerLinkMapper;
    private final com.ses.mapper.ContractMapper contractMapper;
    private final OrganizationService organizationService;
    private final PersistentSessionService persistentSessionService;
    private final PortalSessionService portalSessionService;
    private final ExpenseRequestMapper expenseRequestMapper;
    private final LifecycleTaskMapper lifecycleTaskMapper;
    private final AssetOffboardingService assetOffboardingService;
    private final EngineerAccountLinkMapper engineerAccountLinkMapper;
    /** 連携ユーザー停止時のactor epoch（NF01 W3-16b、計画 §2.2・§4.2）。 */
    private final AuthorizationEpochFence authorizationEpochFence;

    /**
     * 管理者の継続性guard（RB-ADMIN-GUARD。本番だけ判定する）。手動構築・mock注入のテストでは未配線で、判定しない。
     * 連携ユーザーは要員roleでしか紐付けられないが、後から管理者へrole変更された口座の停止で本番の起動時検査を割らせない。
     */
    private com.ses.service.security.AdministratorContinuityGuard administratorContinuityGuard;

    /**
     * 表示文言の解決（#728）。手動構築・mock注入のテストでは未配線で、その場合は基底bundleと同じ
     * 日本語fallbackを返すため、既存の日本語表示・断言は変わらない。
     */
    private org.springframework.context.MessageSource messageSource;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMessageSource(org.springframework.context.MessageSource messageSource) {
        this.messageSource = messageSource;
    }

    /** ゲート項目名・説明文を表示言語で解決する。未配線・キー欠落時は日本語fallback（{0}等は差し込む）。 */
    private String msg(String key, String fallback, Object... args) {
        if (messageSource != null) {
            try {
                String resolved = messageSource.getMessage(key, args, null,
                        org.springframework.context.i18n.LocaleContextHolder.getLocale());
                if (resolved != null && !resolved.isBlank()) {
                    return resolved;
                }
            } catch (RuntimeException ignored) {
                // 文言解決の失敗でゲート判定自体を止めない（fallbackへ倒す）。
            }
        }
        return args.length == 0 ? fallback : java.text.MessageFormat.format(fallback, args);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAdministratorContinuityGuard(
            com.ses.service.security.AdministratorContinuityGuard administratorContinuityGuard) {
        this.administratorContinuityGuard = administratorContinuityGuard;
    }

    /**
     * 退社ゲートの全項目を検証する。
     */
    public ResignationGateResultDto evaluate(LifecycleCase lcCase, Engineer engineer) {
        List<GateItemResult> items = new ArrayList<>();
        boolean allPassed = true;

        Long engineerId = engineer.getId();
        EngineerAccountLink link = engineerAccountLinkMapper.selectByEngineerIdAndTenant(engineerId, lcCase.getTenantId());
        Long linkedUserId = link != null ? link.getSysUserId() : null;
        SysUser linkedUser = linkedUserId != null ? sysUserMapper.selectById(linkedUserId) : null;

        // 1. 内部アカウント無効化 (USER_DEACTIVATION - 自動実行)
        // アカウント未連携の場合は対象なし（自動実行不要）。連携済みの場合は現状 status==0 かどうかを確認。
        boolean accountDeactivated;
        String accountMsg;
        if (linkedUser == null) {
            // アカウント未連携: 内部ログインアカウントが存在しないため無効化対象なし
            accountDeactivated = true;
            accountMsg = msg("lifecycle.gate.account.noLink", "ログインアカウント未連携のため無効化対象なし");
        } else if (linkedUser.getStatus() != null && linkedUser.getStatus() == 0) {
            accountDeactivated = true;
            accountMsg = msg("lifecycle.gate.account.alreadyDisabled", "ログインアカウントは既に無効化済みです");
        } else {
            // まだ有効(status=1等) — executeAutomaticGateActions で自動実行される
            accountDeactivated = true;
            accountMsg = msg("lifecycle.gate.account.willDisable", "案件完了確定時にログインアカウントを自動的に無効化します（現在：有効）");
        }
        items.add(GateItemResult.builder()
                .code("USER_DEACTIVATION")
                .name(msg("lifecycle.gate.item.userDeactivation", "ログインアカウント無効化"))
                .passed(accountDeactivated)
                .autoExecutable(true)
                .message(accountMsg)
                .build());

        // 2. Webセッション失効 (SESSION_REVOCATION - 自動実行)
        // executeAutomaticGateActions で必ず実行される。未連携の場合はセッションなし。
        // ポータルsessionの失効対象は紐付け済みのポータルユーザーだけ（PORTAL_ACCOUNT_LINK）。
        String sessionMsg = linkedUser != null
                ? msg("lifecycle.gate.session.willRevoke", "案件完了確定時に内部の有効セッションを強制失効します（ポータルは紐付け済みユーザーのみ）")
                : msg("lifecycle.gate.session.noLink", "ログインアカウント未連携のため内部セッション失効対象なし");
        items.add(GateItemResult.builder()
                .code("SESSION_REVOCATION")
                .name(msg("lifecycle.gate.item.sessionRevocation", "全セッション強制失効"))
                .passed(true)
                .autoExecutable(true)
                .message(sessionMsg)
                .build());

        // 3. 要員ポータル連携解除または無効化 (PORTAL_UNLINK - 自動実行)
        // アカウント連携が存在する場合は executeAutomaticGateActions で解除される。
        String portalMsg = link != null
                ? msg("lifecycle.gate.portal.willUnlink", "案件完了確定時に要員ポータル連携を解除します")
                : msg("lifecycle.gate.portal.none", "ポータル連携なし（連携解除対象外）");
        items.add(GateItemResult.builder()
                .code("PORTAL_UNLINK")
                .name(msg("lifecycle.gate.item.portalUnlink", "要員ポータル連携解除・無効化"))
                .passed(true)
                .autoExecutable(true)
                .message(portalMsg)
                .build());

        // 3b. ポータルアカウントの紐付け確認 (PORTAL_ACCOUNT_LINK - 自動実行 / NF01 N1-4・決定 Q-10)
        // 自動処理（ポータルsession失効）の対象は管理者が登録した紐付けだけ。emailが一致しても紐付けの無い
        // ポータルユーザーは自動処理せず「要確認」として列挙する（ブロックはしない）。紐付けのtenant不整合は
        // 誤処理・処理漏れを避けるためFAILとし、完了確定も409で止まる。
        PortalLinkTargets portalTargets = portalLinkTargets(lcCase, engineerId, linkedUser);
        if (portalTargets.mismatchedLinks() > 0) allPassed = false;
        items.add(GateItemResult.builder()
                .code("PORTAL_ACCOUNT_LINK")
                .name(msg("lifecycle.gate.item.portalAccountLink", "ポータルアカウントの紐付け確認"))
                .passed(portalTargets.mismatchedLinks() == 0)
                .autoExecutable(true)
                .pendingConfirmation(!portalTargets.pendingPortalUserIds().isEmpty())
                .pendingPortalUserIds(portalTargets.pendingPortalUserIds())
                .message(portalLinkMessage(portalTargets))
                .build());

        // 4. 担当営業割当の解除・引継ぎ (SALES_RELEASE - 自動実行)
        // executeAutomaticGateActions で有効な割当が全件解除される。
        List<EngineerSales> activeSalesForCheck = engineerSalesMapper.selectList(
                new LambdaQueryWrapper<EngineerSales>()
                        .eq(EngineerSales::getEngineerId, engineerId)
                        .isNull(EngineerSales::getReleasedAt));
        String salesMsg = activeSalesForCheck.isEmpty()
                ? msg("lifecycle.gate.sales.none", "有効な担当営業割当なし（解除対象外）")
                : msg("lifecycle.gate.sales.willRelease", "案件完了確定時に {0} 件の担当営業割当を自動的に解除します",
                        activeSalesForCheck.size());
        items.add(GateItemResult.builder()
                .code("SALES_RELEASE")
                .name(msg("lifecycle.gate.item.salesRelease", "担当営業の引継ぎ・割当解除"))
                .passed(true)
                .autoExecutable(true)
                .message(salesMsg)
                .build());

        // 5. 組織所属の終了 (ORG_ASSIGNMENT_CLOSE - 自動実行)
        // executeAutomaticGateActions で closeAssignmentsForUser が実行される。
        String orgMsg = linkedUser != null
                ? msg("lifecycle.gate.org.willClose", "案件完了確定時に有効な組織所属を自動的に閉鎖します")
                : msg("lifecycle.gate.org.noLink", "ログインアカウント未連携のため組織所属閉鎖対象なし");
        items.add(GateItemResult.builder()
                .code("ORG_ASSIGNMENT_CLOSE")
                .name(msg("lifecycle.gate.item.orgAssignmentClose", "組織所属の終了"))
                .passed(true)
                .autoExecutable(true)
                .message(orgMsg)
                .build());

        // 6. 貸与資産の返却 (ASSET_RETURN)
        LifecycleTask assetTask = findTaskByCode(lcCase.getId(), "RESIGN_ASSET_RETURN");
        com.ses.dto.asset.OffboardingClearanceResultDto offboarding =
                assetOffboardingService.checkOffboardingClearanceForTenant(
                        lcCase.getTenantId(), engineerId, lcCase.getId(), assetTask != null ? assetTask.getId() : null);
        boolean blockersClear = offboarding.getUnreturnedAssetCount() == 0
                && offboarding.getUnregisterableAccountCount() == 0
                && offboarding.getUnreleasedLicenseCount() == 0;
        boolean assetReturned = false;
        boolean assetWaived = false;
        String assetMsg;
        if (assetTask != null) {
            if ("COMPLETED".equals(assetTask.getStatus())) {
                assetReturned = blockersClear;
                assetMsg = blockersClear
                        ? msg("lifecycle.gate.asset.completedClear", "貸与物返却確認済み（完了時に未失効アカウントの失効要求を登録します）")
                        : msg("lifecycle.gate.asset.completedBlockers", "貸与物返却の課題は完了していますが、未返却の資産・未解放のライセンス・失効要求を登録できない外部アカウントが残っています");
            } else if ("WAIVED".equals(assetTask.getStatus()) && offboarding.isWaived()) {
                // 資産・licenseの承認済み免除でも、法人不明の外部アカウントは要求を登録できない。
                assetReturned = offboarding.getUnregisterableAccountCount() == 0;
                assetWaived = assetReturned;
                assetMsg = !assetReturned
                        ? msg("lifecycle.gate.asset.waivedUnregisterable", "所有法人不明・例外保留・空の既存keyを持つ外部アカウントの失効要求を登録できません")
                        : blockersClear
                        ? msg("lifecycle.gate.asset.waivedClear", "例外承認により返却免除済み（未返却の資産・未解放のライセンス・登録できない失効要求はありません）")
                        : msg("lifecycle.gate.asset.waivedRegister", "承認済み例外により資産・ライセンスの条件を免除済み。外部アカウントは完了時に失効要求を登録します");
            } else {
                assetReturned = false;
                assetMsg = msg("lifecycle.gate.asset.taskIncomplete", "貸与資産返却の課題（PC、スマートフォン、入館証等）が未完了です");
            }
        } else if ("RESIGNATION".equals(lcCase.getLifecycleType())) {
            assetReturned = false;
            assetMsg = msg("lifecycle.gate.asset.taskMissing", "退社案件に必須の貸与資産返却タスク(RESIGN_ASSET_RETURN)が定義されていません");
        } else {
            assetReturned = blockersClear;
            assetMsg = blockersClear ? msg("lifecycle.gate.asset.noBlockers", "未返却の資産・未解放のライセンス・登録できない失効要求はありません")
                    : msg("lifecycle.gate.asset.blockersRemain", "未返却の資産・未解放のライセンス・登録できない失効要求が残っています");
        }
        if (!blockersClear) {
            // 何が何件残っているかを具体的に示す（#1161。内部用語の blocker は出さない）。
            java.util.List<String> labels = offboarding.getUnreturnedAssetLabels() == null
                    ? java.util.List.of() : offboarding.getUnreturnedAssetLabels();
            assetMsg += msg("lifecycle.gate.asset.remainingDetail",
                    "（未返却の資産 {0} 件{1}、未解放のライセンス {2} 件、失効要求を登録できない外部アカウント {3} 件）",
                    offboarding.getUnreturnedAssetCount(),
                    labels.isEmpty() ? "" : "（" + String.join("、", labels) + "）",
                    offboarding.getUnreleasedLicenseCount(),
                    offboarding.getUnregisterableAccountCount());
        }
        assetMsg += msg("lifecycle.gate.asset.revocationCounts",
                "（完了時に失効要求を登録: {0}件、失効要求登録済み・確認待ち: {1}件）",
                Math.max(0, offboarding.getUnrevokedAccountCount() - offboarding.getRegisteredAccountCount()
                        - offboarding.getUnregisterableAccountCount()),
                offboarding.getRegisteredAccountCount());
        if (!assetReturned) allPassed = false;
        items.add(GateItemResult.builder()
                .code("ASSET_RETURN")
                .name(msg("lifecycle.gate.item.assetReturn", "貸与資産・セキュリティカード返却"))
                .passed(assetReturned)
                .autoExecutable(false)
                .waived(assetWaived)
                .approvalRequestId(assetTask != null ? assetTask.getApprovalRequestId() : null)
                .message(assetMsg)
                .build());

        // 7. 未精算経費の確認 (UNSETTLED_EXPENSE)
        // #739: 経費の状態は日本語で保存される（V105のCHECK）。英語の値で数えると常に0件になり、
        // 申請中の経費が残っていても退社ゲートを通過していた。状態定数を使い、支払済以外を未精算とする。
        boolean expenseClean = true;
        String expenseMsg = msg("lifecycle.gate.expense.none", "未精算経費なし");
        Long unsettledCount = expenseRequestMapper.selectCount(new LambdaQueryWrapper<ExpenseRequest>()
                .eq(ExpenseRequest::getEngineerId, engineerId)
                .in(ExpenseRequest::getStatus, List.of(
                        ExpenseRequestService.STATUS_DRAFT,
                        ExpenseRequestService.STATUS_APPLIED,
                        ExpenseRequestService.STATUS_APPROVED,
                        ExpenseRequestService.STATUS_ACCOUNTING_SENT)));
        if (unsettledCount != null && unsettledCount > 0) {
            LifecycleTask expTask = findTaskByCode(lcCase.getId(), "RESIGN_EXPENSE_SETTLE");
            boolean expWaived = expTask != null && "WAIVED".equals(expTask.getStatus());
            if (!expWaived) {
                expenseClean = false;
                expenseMsg = msg("lifecycle.gate.expense.remain", "未精算の経費申請が {0} 件残存しています。支払または取消を完了してください。", unsettledCount);
            } else {
                expenseClean = true;
                expenseMsg = msg("lifecycle.gate.expense.waived", "未精算経費について例外承認により免除済み");
            }
        }
        if (!expenseClean) allPassed = false;
        items.add(GateItemResult.builder()
                .code("UNSETTLED_EXPENSE")
                .name(msg("lifecycle.gate.item.unsettledExpense", "未精算経費・立替金の精算確認"))
                .passed(expenseClean)
                .autoExecutable(false)
                .message(expenseMsg)
                .build());

        // 8. 法定文書・誓約書保管確認 (DOCUMENT_RETENTION)
        LifecycleTask docTask = findTaskByCode(lcCase.getId(), "RESIGN_DOC_RETENTION");
        boolean docSaved = true;
        boolean docWaived = false;
        String docMsg = msg("lifecycle.gate.doc.saved", "退社関連文書（退職届・誓約書）保管確認済み");
        if (docTask != null) {
            if ("COMPLETED".equals(docTask.getStatus())) {
                docSaved = true;
            } else if ("WAIVED".equals(docTask.getStatus())) {
                docSaved = true;
                docWaived = true;
                docMsg = msg("lifecycle.gate.doc.waived", "例外承認により文書確認免除済み");
            } else {
                docSaved = false;
                docMsg = msg("lifecycle.gate.doc.taskIncomplete", "退職届・秘密保持誓約書等の保管タスクが未完了です");
            }
        } else if ("RESIGNATION".equals(lcCase.getLifecycleType())) {
            docSaved = false;
            docMsg = msg("lifecycle.gate.doc.taskMissing", "退社案件に必須の文書保管タスク(RESIGN_DOC_RETENTION)が定義されていません");
        }
        if (!docSaved) allPassed = false;
        items.add(GateItemResult.builder()
                .code("DOCUMENT_RETENTION")
                .name(msg("lifecycle.gate.item.documentRetention", "退職関連文書・誓約書の保管確認"))
                .passed(docSaved)
                .autoExecutable(false)
                .waived(docWaived)
                .approvalRequestId(docTask != null ? docTask.getApprovalRequestId() : null)
                .message(docMsg)
                .build());

        // 9. 稼働中契約の終了確認 (ACTIVE_CONTRACT)
        long activeContractCount = contractMapper.selectCountForTenant(new LambdaQueryWrapper<com.ses.entity.Contract>()
                .eq(com.ses.entity.Contract::getEngineerId, engineerId)
                .eq(com.ses.entity.Contract::getStatus, "稼動中"),
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
        boolean noActiveContracts = activeContractCount == 0;
        String contractMsg = noActiveContracts
                ? msg("lifecycle.gate.contract.none", "稼働中の契約なし")
                : msg("lifecycle.gate.contract.remain",
                        "稼働中の契約が {0} 件残存しています。契約を終了または解約してから退社手続きを完了してください。",
                        activeContractCount);
        if (!noActiveContracts) allPassed = false;
        items.add(GateItemResult.builder()
                .code("ACTIVE_CONTRACT")
                .name(msg("lifecycle.gate.item.activeContract", "稼働中契約の終了確認"))
                .passed(noActiveContracts)
                .autoExecutable(false)
                .message(contractMsg)
                .build());

        // 10. 完了阻害タスクの完了確認 (BLOCKING_TASKS - #1503)
        List<LifecycleTask> caseTasks = lcCase.getId() == null ? null
                : lifecycleTaskMapper.selectByCaseId(lcCase.getId());
        List<LifecycleTask> uncompletedBlocking = caseTasks == null ? List.of()
                : caseTasks.stream()
                        .filter(t -> Integer.valueOf(1).equals(t.getIsBlocking()))
                        .filter(t -> !"COMPLETED".equals(t.getStatus()) && !"WAIVED".equals(t.getStatus()))
                        .toList();
        boolean blockingClear = uncompletedBlocking.isEmpty();
        String blockingNames = uncompletedBlocking.stream()
                .map(t -> t.getTaskName() != null && !t.getTaskName().isBlank()
                        ? t.getTaskName() : t.getTaskCode())
                .filter(name -> name != null && !name.isBlank())
                .collect(java.util.stream.Collectors.joining("、"));
        String blockingMsg = blockingClear
                ? msg("lifecycle.gate.blockingTasks.none", "未完了の完了阻害タスクなし")
                : msg("lifecycle.gate.blockingTasks.remain",
                        "未完了の完了阻害タスクが {0} 件残っています（{1}）。完了または免除してから案件を完了してください。",
                        uncompletedBlocking.size(), blockingNames.isEmpty() ? "-" : blockingNames);
        if (!blockingClear) allPassed = false;
        items.add(GateItemResult.builder()
                .code("BLOCKING_TASKS")
                .name(msg("lifecycle.gate.item.blockingTasks", "完了阻害タスクの完了確認"))
                .passed(blockingClear)
                .autoExecutable(false)
                .message(blockingMsg)
                .build());

        return ResignationGateResultDto.builder()
                .passed(allPassed)
                .summary(allPassed
                        ? msg("lifecycle.gate.summary.passed", "退社ゲート全項目PASS。案件を完了可能です。")
                        : msg("lifecycle.gate.summary.blocked", "退社ゲートに未充足の項目が存在します。"))
                .items(items)
                .build();
    }

    /**
     * 案件完了確定時に退社ゲートの自動実行処理（アカウント無効化・組織閉鎖・ポータル連携解除・担当営業解除・セッション強制失効）を
     * 行う。{@link #applyAutomaticScopeActions} と {@link #revokeSessionsAfterScopeActions} をこの順に呼ぶ合成で、案件完了
     * （{@code LifecycleCaseServiceImpl.completeCase}）は間に外部アカウントの失効要求登録（rank 14）を挟むため個別に呼ぶ。
     * Fail-Closed: 例外発生時は例外を送出し、呼び出し元のトランザクションをロールバックする。
     *
     * <p>業務経路からは呼ばない（package-private。W3-16b review P3-7）。この合成は案件完了のlock planを通らないため、
     * 業務経路が直接呼ぶと連携ユーザー（rank 3）を自分でlockし、要員行を保持した呼出元では旧来の 7 → 3 の形に戻る。
     * 退社ゲートの自動処理は必ず案件完了のplanの取得後に {@link #applyAutomaticScopeActions} を呼ぶ。同じpackageの試験だけが
     * 自動処理単体の振舞い（列限定更新・fail-closed）を確かめるために使う。</p>
     */
    void executeAutomaticGateActions(LifecycleCase lcCase, Engineer engineer) {
        revokeSessionsAfterScopeActions(applyAutomaticScopeActions(lcCase, engineer));
    }

    /**
     * 退社ゲートの自動処理のうち、scope述語の読む行を書くもの（rank 3 → 8 → 9 → 10）を行う。session失効（葉）は
     * {@link #revokeSessionsAfterScopeActions} が行う。
     *
     * <p>NF01 batch 0: 連携ユーザーは案件tenant限定でlocking readし、停止は status 列だけを更新する
     * （非ロック読取した全列を updateById で書き戻すと、並行して確定した他列の更新を古い値で上書きする）。
     * 担当営業の解除は更新日時の記録とDataScope invalidationを持つ
     * {@link EngineerSalesService#releaseAllByEngineerId(Long, LocalDate)} を通し、解除日には退社基準日を残す。</p>
     *
     * <p>NF01 W3-16b（細粒度epoch計画 §3.4・§4.2）: 案件完了では、ここで書く行（連携ユーザー・要員・所属・紐付け・担当営業）を
     * 呼出元が1つのlock planで先に取得済みであり、以下のlocking readと書込みは取得済みの行を取り直すだけで新しい待ちを作らない。
     * 書く順は rank の順（3 停止 → 8 所属の終了・上長解除 → 9 紐付け解除 → 10 担当営業の解除）。連携ユーザーの停止は
     * status列が変わった時だけactor epochを1進める（所属の終了による増分とはfenceが重複を除く）。要員のengineer epochは
     * 紐付け解除・担当営業の解除・所属の終了がそれぞれ進め、同じtransactionでは1回になる。</p>
     *
     * <p>NF01 N1-4（決定 B-NF01-8・Q-10）: ポータルsessionを失効させるのは、管理者が登録した紐付け
     * （V188 t_portal_user_engineer_link）があり、紐付け・ポータル組織とも案件tenantに属するポータルユーザーだけ。
     * emailでは照合しない（同じemailの無関係なユーザー・他tenantのユーザーを処理しない）。紐付けの無いポータルユーザーは
     * {@link #evaluate} が「要確認」として列挙する。紐付けにtenant不整合があれば、どの権限取消しより先に409で止める。
     * 紐付けは要員行（rank 7）のX保持下で安定するため、読取だけでlockしない（rank 12、§3.4）。</p>
     *
     * @return session失効の対象（{@link #revokeSessionsAfterScopeActions} へ渡す）
     */
    public AutomaticActionResult applyAutomaticScopeActions(LifecycleCase lcCase, Engineer engineer) {
        Long engineerId = engineer.getId();
        LocalDate anchorDate = lcCase.getAnchorDate() != null ? lcCase.getAnchorDate() : LocalDate.now();
        String tenantId = lcCase.getTenantId() == null || lcCase.getTenantId().isBlank()
                ? null : lcCase.getTenantId().trim();
        if (tenantId == null) {
            throw BusinessException.of(409, "error.lifecycle.resignationGateFailed");
        }
        List<PortalUserEngineerLink> portalLinks = linkedPortalUsersFailClosed(engineerId, tenantId);

        // 1. ユーザーアカウント無効化（rank 3）& 組織所属閉鎖（rank 8）& ポータル連携解除（rank 9）
        Long revokedUserId = null;
        EngineerAccountLink link = engineerAccountLinkMapper.selectByEngineerIdAndTenant(engineerId, lcCase.getTenantId());
        if (link != null && link.getSysUserId() != null) {
            Long userId = link.getSysUserId();
            SysUser user = lockLinkedUserInTenant(userId, tenantId);
            if (user != null && (user.getStatus() == null || user.getStatus() != 0)) {
                // RB-ADMIN-GUARD: 連携ユーザーの行は案件完了のplanでX lock済み。利用者の行のlockを足さずに変更前の起動時条件を取る
                // （管理者でない連携ユーザーでは判定せず、NF07の世代の行も待たない。ENT-FE-C3b の P2-1）。
                com.ses.service.security.AdministratorContinuityGuard.Snapshot continuity =
                        administratorContinuityGuard == null
                                ? com.ses.service.security.AdministratorContinuityGuard.Snapshot.inactive()
                                : administratorContinuityGuard.captureLocked("RESIGNATION_COMPLETE", user);
                int updated = sysUserMapper.update(null, new UpdateWrapper<SysUser>()
                        .eq("id", userId)
                        .eq("tenant_id", tenantId)
                        .set("status", 0)
                        .set("updated_at", LocalDateTime.now()));
                if (updated != 1) {
                    throw BusinessException.of(409, "error.common.optimisticLock");
                }
                // statusは主体の有効性（述語(a)）を変えるため、lockした行のtenantでactor epochを進める（計画 §2.2）。
                authorizationEpochFence.advanceIfChanged(ActorEpochAnchors.of(user), user.getStatus(), 0);
                // 管理者へrole変更された連携ユーザーの停止で起動時条件を割るなら、案件の完了ごと拒否する。
                if (administratorContinuityGuard != null) {
                    administratorContinuityGuard.verify(continuity);
                }
                if (accountCredentials != null) {
                    accountCredentials.onDisabled(userId, "RESIGNATION_COMPLETED");
                }
                log.info("Deactivated user {} due to resignation case completion", userId);
            }

            int closedCount = organizationService.closeAssignmentsForUser(userId, anchorDate);
            log.info("Closed {} organization assignments for user {}", closedCount, userId);

            // ポータル連携解除
            engineerAccountLinkService.unlinkByEngineerId(engineerId);
            log.info("Unlinked engineer account link for engineer {}", engineerId);
            revokedUserId = userId;
        }

        // 2. 主担当営業および割当の解除（rank 10）。解除日は組織所属の終了日と同じ退社基準日とし、
        //    更新日時の記録とDataScope invalidationを持つservice経由で行う。
        engineerSalesService.releaseAllByEngineerId(engineerId, anchorDate);
        log.info("退社案件完了により要員 {} の現任担当営業割当を基準日 {} で解除しました", engineerId, anchorDate);

        List<Long> portalUserIds = new ArrayList<>();
        for (PortalUserEngineerLink portalLink : portalLinks) {
            portalUserIds.add(portalLink.getPortalUserId());
        }
        return new AutomaticActionResult(revokedUserId, List.copyOf(portalUserIds));
    }

    /**
     * 退社ゲートの自動処理のうちsession失効（葉）を行う。rank行の書込み（{@link #applyAutomaticScopeActions}、案件完了では
     * 外部アカウントの失効要求登録も）の後に呼ぶ（計画 §3.5 規則5: 葉の後にrank行を取らない）。Fail-Closed。
     */
    public void revokeSessionsAfterScopeActions(AutomaticActionResult actions) {
        if (actions == null) {
            return;
        }
        // 内部セッション強制失効 (Fail-Closed)
        if (actions.linkedUserId() != null) {
            persistentSessionService.revokeAllForUser(actions.linkedUserId(), "退社案件完了によるセッション強制失効");
            log.info("Revoked all persistent sessions for user {}", actions.linkedUserId());
        }
        // 紐付け済みポータルユーザーのセッション失効 (Fail-Closed)。内部アカウント連携の有無とは独立に行う。
        for (Long portalUserId : actions.portalUserIds()) {
            portalSessionService.revokeAllForUser(portalUserId, "退社案件完了によるポータルセッション強制失効");
            log.info("退社案件完了により紐付け済みポータルユーザー {} のセッションを失効しました", portalUserId);
        }
    }

    /**
     * 自動処理の結果のうち、session失効の対象（連携ユーザーID、紐付け済みポータルユーザーID）。
     *
     * @param linkedUserId  停止・所属終了・紐付け解除を行った連携ユーザー（連携なしは {@code null}）
     * @param portalUserIds 紐付け済みポータルユーザー
     */
    public record AutomaticActionResult(Long linkedUserId, List<Long> portalUserIds) {
        public AutomaticActionResult {
            portalUserIds = portalUserIds == null ? List.of() : List.copyOf(portalUserIds);
        }
    }

    /**
     * 連携ユーザーを案件tenant内でlocking readする。
     * tenant内に無く他tenantには存在する場合は、越境更新も無効化漏れも起こさないようfail-closedにする。
     * どのtenantにも有効行が無い（論理削除済み等）場合は従来どおり無効化対象なしとして扱う。
     */
    private SysUser lockLinkedUserInTenant(Long userId, String tenantId) {
        SysUser user = sysUserMapper.selectByIdAndTenantForUpdate(userId, tenantId);
        if (user == null && sysUserMapper.selectById(userId) != null) {
            throw BusinessException.of(409, "error.lifecycle.resignationGateFailed");
        }
        return user;
    }

    /**
     * 自動処理の対象にする紐付け済みポータルユーザーを返す。tenant不整合の現行紐付けが1件でもあれば、
     * 誤った権限取消し・権限取消し漏れを避けるため409で中断する（NF01 N1-4。batch 0 L6のemail照合を置き換える）。
     */
    private List<PortalUserEngineerLink> linkedPortalUsersFailClosed(Long engineerId, String tenantId) {
        Long mismatched = portalUserEngineerLinkMapper.countActiveScopeMismatchForEngineer(engineerId, tenantId);
        if (mismatched != null && mismatched > 0) {
            throw BusinessException.of(409, "error.lifecycle.resignationGateFailed");
        }
        List<PortalUserEngineerLink> links =
                portalUserEngineerLinkMapper.selectActiveForEngineerInTenant(engineerId, tenantId);
        return links == null ? List.of() : links;
    }

    /**
     * 退社ゲートに表示するポータルアカウントの状況。紐付け済み（自動処理の対象）、要確認（同じtenantで
     * 内部アカウントのemailが一致するが、どの要員とも紐付いていないポータルユーザー）、tenant不整合の紐付けの件数。
     * 要確認の照合は表示のためだけに行い、自動処理には使わない。内部アカウントが案件tenantに無い場合は照合しない。
     */
    private PortalLinkTargets portalLinkTargets(LifecycleCase lcCase, Long engineerId, SysUser linkedUser) {
        String tenantId = lcCase.getTenantId() == null || lcCase.getTenantId().isBlank()
                ? null : lcCase.getTenantId().trim();
        if (tenantId == null) {
            return new PortalLinkTargets(0, List.of(), 1);
        }
        Long mismatched = portalUserEngineerLinkMapper.countActiveScopeMismatchForEngineer(engineerId, tenantId);
        List<PortalUserEngineerLink> linked =
                portalUserEngineerLinkMapper.selectActiveForEngineerInTenant(engineerId, tenantId);
        List<Long> pending = List.of();
        String email = linkedUser == null || linkedUser.getEmail() == null ? null : linkedUser.getEmail().trim();
        if (email != null && !email.isEmpty() && linkedUser.getTenantId() != null
                && tenantId.equals(linkedUser.getTenantId().trim())) {
            List<Long> candidates = portalUserEngineerLinkMapper.selectUnlinkedPortalUserIdsByEmailInTenant(email, tenantId);
            pending = candidates == null ? List.of() : List.copyOf(candidates);
        }
        return new PortalLinkTargets(linked == null ? 0 : linked.size(), pending,
                mismatched == null ? 0 : mismatched);
    }

    private String portalLinkMessage(PortalLinkTargets targets) {
        if (targets.mismatchedLinks() > 0) {
            return msg("lifecycle.gate.portalLink.mismatch",
                    "tenantが一致しないポータルユーザーの紐付けが {0} 件あります。ポータル管理で紐付けを解除・再登録してから完了してください",
                    targets.mismatchedLinks());
        }
        StringBuilder message = new StringBuilder(targets.linkedCount() > 0
                ? msg("lifecycle.gate.portalLink.linked",
                        "案件完了確定時に紐付け済みポータルユーザー {0} 件のセッションを強制失効します", targets.linkedCount())
                : msg("lifecycle.gate.portalLink.none", "紐付け済みのポータルユーザーなし"));
        if (!targets.pendingPortalUserIds().isEmpty()) {
            message.append(msg("lifecycle.gate.portalLink.pending",
                    "。要確認: emailが一致するが紐付けの無いポータルユーザー {0} 件は自動処理の対象外です（ポータル管理で紐付けを登録するか、個別に停止してください）",
                    targets.pendingPortalUserIds().size()));
        }
        return message.toString();
    }

    /** ポータルアカウントの紐付け状況（件数と要確認のポータルユーザーID）。 */
    private record PortalLinkTargets(int linkedCount, List<Long> pendingPortalUserIds, long mismatchedLinks) {
    }

    private LifecycleTask findTaskByCode(Long caseId, String taskCode) {
        if (caseId == null || taskCode == null) return null;
        List<LifecycleTask> tasks = lifecycleTaskMapper.selectByCaseId(caseId);
        if (tasks == null) return null;
        return tasks.stream()
                .filter(t -> taskCode.equals(t.getTaskCode()))
                .findFirst()
                .orElse(null);
    }

    /** 停止した利用者の設定コードと、信頼した送信元・端末の始末。未配線（単体の生成）なら何もしない。 */
    private com.ses.service.security.AccountCredentialCleanup accountCredentials;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAccountCredentials(com.ses.service.security.AccountCredentialCleanup accountCredentials) {
        this.accountCredentials = accountCredentials;
    }
}
