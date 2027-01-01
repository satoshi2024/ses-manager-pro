package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.Engineer;
import com.ses.entity.ExpenseRequest;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.approval.ApprovalTargetAdapter;
import com.ses.service.expense.ExpenseRequestService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 経費申請を既存approval engineへ接続するadapter（T091 / design §6.3）。
 * requestType=expense.request、targetType=EXPENSE_REQUEST。
 * 金額なしrouteはamountBand無しで解決される（RouteResolverServiceImpl）。
 * 最終承認時だけ状態CAS（申請中→承認済）と楽観ロックversion検証を実行する。
 * 既に会計連携済の経費への適用はno-opでなくエラーにする（二重連携のfail-closed）。
 */
@Component
@RequiredArgsConstructor
public class ExpenseRequestApprovalAdapter implements ApprovalTargetAdapter {

    public static final String REQUEST_TYPE = "expense.request";

    private static final String APPLIED = ExpenseRequestService.STATUS_APPLIED;

    private final ExpenseRequestMapper expenseRequestMapper;
    private final EngineerMapper engineerMapper;

    /** 学習計画費用の由来判定（#645）。既存の手動構築テスト互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.LearningPlanMapper learningPlanMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private java.time.Clock clock = java.time.Clock.system(java.time.ZoneId.of("Asia/Tokyo"));

    /** 同じ領収書の重複照合（#1137）。既存の手動構築テスト互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.DocumentVersionMapper documentVersionMapper;

    /** 自動仕訳エンジン（#1572）。スイッチOFF時は何もしない。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.config.gl.GeneralLedgerProperties generalLedgerProperties;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlAutoPostingService glAutoPostingService;

    @Override
    public String requestType() {
        return REQUEST_TYPE;
    }

    @Override
    public ApprovalSnapshot snapshot(Long targetId, Map<String, Object> command) {
        ExpenseRequest expense = require(targetId);
        if (!ExpenseRequestService.STATUS_DRAFT.equals(expense.getStatus())
                && !APPLIED.equals(expense.getStatus())) {
            throw BusinessException.of(400, "error.expense.invalidTransition",
                    expense.getStatus(), APPLIED);
        }
        // #640: 汎用承認画面からの申請・再申請も本人画面と同じ上限・未来日検証を通す
        // （学習計画の予定費用だけ未来日を許す）。
        validateDateAndAmount(expense);
        // #735: 領収書は全科目必須。汎用承認画面からの申請・再申請でも素通りさせない
        // （学習計画の予定費用は申請時点で領収書が存在し得ないため対象外）。
        if (expense.getReceiptDocumentId() == null
                && !com.ses.service.expense.ExpenseRequestRules.isLearningPlanExpense(
                        learningPlanMapper, expense.getId(),
                        AccountingTenantContextHolder.requireTenantContext())) {
            throw BusinessException.of(400, "error.expense.receiptRequiredForSubmit");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("expenseNo", expense.getExpenseNo());
        payload.put("category", expense.getCategory());
        payload.put("amount", expense.getAmount());
        payload.put("expenseDate", expense.getExpenseDate() == null ? null : expense.getExpenseDate().toString());
        payload.put("customerId", expense.getCustomerId());
        payload.put("projectId", expense.getProjectId());
        payload.put("description", expense.getDescription());
        payload.put("receiptDocumentId", expense.getReceiptDocumentId());
        payload.put("engineerId", expense.getEngineerId());
        if (expense.getProxyUserId() != null) {
            // 代行申請（#1757）: 承認詳細でも代行者が分かるようsnapshotへ残す。
            payload.put("proxyApplicantId", expense.getProxyUserId());
        }
        // 平らな beforeStatus/afterStatus は内部キーのまま2行に出る（#618）。
        // 他adapterと同じ {項目: {label, before, after}} 形にし、承認の判断に要る
        // 金額・科目・内容も載せる（承認で変わらない項目は変更前後とも同じ値）。
        Map<String, Object> diff = new LinkedHashMap<>();
        diff.put("status", com.ses.service.approval.ApprovalPayloads.diff("経費申請の状態",
                expense.getStatus(), ExpenseRequestService.STATUS_APPROVED));
        diff.put("expenseDate", com.ses.service.approval.ApprovalPayloads.diff("発生日",
                payload.get("expenseDate"), payload.get("expenseDate")));
        diff.put("category", com.ses.service.approval.ApprovalPayloads.diff("科目",
                expense.getCategory(), expense.getCategory()));
        diff.put("amount", com.ses.service.approval.ApprovalPayloads.diff("金額",
                expense.getAmount(), expense.getAmount()));
        diff.put("description", com.ses.service.approval.ApprovalPayloads.diff("内容",
                expense.getDescription(), expense.getDescription()));
        // #1137: 同じ領収書ファイルが他の経費でも使われていれば承認詳細で注意する
        // （二重払いの気づき用。承認を止める判定にはしない）。
        int receiptDuplicateCount = receiptDuplicateCount(expense);
        payload.put("receiptDuplicateCount", receiptDuplicateCount);
        String receipt = expense.getReceiptDocumentId() == null ? "なし"
                : receiptDuplicateCount > 0
                        ? "あり（同じ領収書が他の経費 " + receiptDuplicateCount + " 件でも使われています）"
                        : "あり";
        diff.put("receipt", com.ses.service.approval.ApprovalPayloads.diff("領収書", receipt, receipt));
        return new ApprovalSnapshot(version(expense), expense.getAmount(), organizationId(expense),
                payload, diff);
    }

    @Override
    public long currentVersion(Long targetId) {
        return version(require(targetId));
    }

    /**
     * 差戻しでも現在値からsnapshotを再生成させる（#640）。これが無いと、対象versionが
     * 進んでいない汎用承認の再申請は保存済みsnapshotをそのまま使い、上限・未来日の
     * 検証を一度も通らなかった。申請insert直前のversion再検証も兼ねる。
     */
    @Override
    public boolean revalidateVersionOnRequest() {
        return true;
    }

    @Override
    public void validateBeforeRequest(ApprovalSnapshot snapshot) {
        if (snapshot == null || snapshot.targetVersion() == null) {
            throw BusinessException.of(409, "error.attendance.concurrent");
        }
        com.ses.service.expense.ExpenseRequestRules.validateAmount(snapshot.amountSnapshot());
    }

    /** 同じ領収書（最新版SHA-256一致）が使われている他の経費の件数（#1137）。 */
    private int receiptDuplicateCount(ExpenseRequest expense) {
        if (documentVersionMapper == null || expense.getReceiptDocumentId() == null) {
            return 0;
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        com.ses.entity.DocumentVersion version = documentVersionMapper
                .findLatestByTenantAndDocumentId(tenantId, expense.getReceiptDocumentId());
        if (version == null || version.getSha256() == null || version.getSha256().isBlank()) {
            return 0;
        }
        return expenseRequestMapper.countDuplicateReceiptExpenses(
                tenantId, expense.getId(), version.getSha256());
    }

    private void validateDateAndAmount(ExpenseRequest expense) {
        com.ses.service.expense.ExpenseRequestRules.validateDateAndAmount(
                expense.getExpenseDate(), expense.getAmount(),
                com.ses.service.expense.ExpenseRequestRules.isLearningPlanExpense(learningPlanMapper,
                        expense.getId(), AccountingTenantContextHolder.requireTenantContext()),
                clock);
    }

    @Override
    public void applyApproved(ApprovalRequest request) {
        // engine経由以外（直接呼出）の互換。起票者は実行者とし、申請者で代用しない（#1661）。
        applyApproved(request, com.ses.common.util.SecurityUtils.currentUserId());
    }

    @Override
    public void applyApproved(ApprovalRequest request, Long actingUserId) {
        if (request == null || request.getTargetId() == null || request.getTargetVersion() == null) {
            throw BusinessException.of(409, "error.attendance.concurrent");
        }
        ExpenseRequest expense = require(request.getTargetId());
        requireVersion(request, expense);
        // #640: 最終承認でも再検証する（検証導入前に申請された上限超過・未来日の行を承認で通さない）。
        validateForFinalApproval(expense);
        if (!APPLIED.equals(expense.getStatus())) {
            // 既に会計連携済・支払済の経費への適用はno-opでなくエラー（二重連携のfail-closed）。
            throw BusinessException.of(400, "error.expense.invalidTransition",
                    expense.getStatus(), ExpenseRequestService.STATUS_APPROVED);
        }
        int version = expense.getVersion() == null ? 0 : expense.getVersion();
        int updated = expenseRequestMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ExpenseRequest>()
                .eq("id", expense.getId())
                .eq("status", APPLIED)
                .eq("version", version)
                .set("status", ExpenseRequestService.STATUS_APPROVED)
                .set("version", version + 1)
                .set("updated_at", java.time.LocalDateTime.now()));
        if (updated != 1) {
            throw BusinessException.of(409, "error.attendance.concurrent");
        }
        // #1572: 承認完了時に自動仕訳依頼を記録（freee並行稼働時も動く。スイッチOFF時はno-op）
        if (generalLedgerProperties != null && generalLedgerProperties.isEnabled() && glAutoPostingService != null) {
            String tenantId = AccountingTenantContextHolder.requireTenantContext();
            Engineer eng = expense.getEngineerId() == null ? null
                    : engineerMapper.selectByIdForTenant(expense.getEngineerId(), tenantId);
            // #1661: 仕訳の入力者・確定者は最終承認者（請求書仕訳が送付承認者なのと同型）。
            // 申請要員を起票者にすると、要員が自分の経費を確定した形になってしまう。
            // 止まった依頼の再実行でもこの起票者が引き継がれる（retryはcreatedByを書き換えない）。
            Long actorId = actingUserId != null ? actingUserId
                    : com.ses.common.util.SecurityUtils.currentUserId();
            glAutoPostingService.enqueue(tenantId, eng == null ? null : eng.getLegalEntityId(),
                    com.ses.service.gl.GlAutoPostingService.SRC_EXPENSE_REQUEST, expense.getId(),
                    com.ses.service.gl.GlAutoPostingService.EVT_EXPENSE_APPROVED,
                    expense.getExpenseDate(), null, actorId);
        }
    }

    /**
     * 最終承認の再検証（#640）。判定は申請時と同じで緩めないが、文言だけ承認者向けにする:
     * 検証導入前に申請された上限超過・未来日の経費はここで400になり、承認の transaction ごと
     * rollback されて審査中のまま残るため、承認者ができるのは差戻し（修正の依頼）か却下だけである。
     * 申請者向けの「入力してください」のままだと、承認者が次に何をすればよいか分からない。
     */
    private void validateForFinalApproval(ExpenseRequest expense) {
        try {
            validateDateAndAmount(expense);
        } catch (BusinessException e) {
            String key = e.getMessageKey();
            if ("error.expense.amountTooLarge".equals(key)) {
                throw BusinessException.of(400, "error.expense.approvalAmountTooLarge");
            }
            if ("error.expense.futureDate".equals(key)) {
                throw BusinessException.of(400, "error.expense.approvalFutureDate");
            }
            throw e;
        }
    }

    private ExpenseRequest require(Long targetId) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        ExpenseRequest expense = targetId == null ? null : expenseRequestMapper.selectByIdForTenant(targetId, tenantId);
        if (expense == null) {
            throw BusinessException.of(404, "error.expense.notFound");
        }
        return expense;
    }

    private void requireVersion(ApprovalRequest request, ExpenseRequest expense) {
        if (!java.util.Objects.equals(request.getTargetVersion(), version(expense))) {
            throw BusinessException.of(409, "error.attendance.concurrent");
        }
    }

    private long version(ExpenseRequest expense) {
        return expense.getVersion() == null ? 0L : expense.getVersion().longValue();
    }

    /** 経費の所属要員の組織ID（route解決用。所属不明はnull）。 */
    private Long organizationId(ExpenseRequest expense) {
        if (expense.getEngineerId() == null) {
            return null;
        }
        Engineer engineer = engineerMapper.selectByIdForTenant(expense.getEngineerId(),
                AccountingTenantContextHolder.requireTenantContext());
        return engineer == null ? null : engineer.getOrganizationId();
    }
}
