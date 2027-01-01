package com.ses.service.expense.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PageUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.document.DocumentRegisterRequest;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.Customer;
import com.ses.entity.Project;
import com.ses.entity.Document;
import com.ses.entity.DocumentVersion;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.ExpenseRequest;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.service.DocumentService;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.NotificationService;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.approval.ApprovalTargetAdapterRegistry;
import com.ses.service.document.DocumentLinkCommandService;
import com.ses.service.expense.ExpenseRequestService;
import com.ses.service.impl.ExpenseRequestApprovalAdapter;
import com.ses.service.security.OrganizationScopeService;
import com.ses.service.security.DataScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 経費申請サービス実装（T091 / engineer-self-service-portal-v2 B1）。
 * 状態機械: 下書き→申請中→承認済→会計連携済→支払済（design §6.3）。
 * 状態遷移はstatus+versionの複合CASで実行し、承認後の変更（R3.3）をfail-closedにする。
 */
@Service
@RequiredArgsConstructor
public class ExpenseRequestServiceImpl implements ExpenseRequestService {

    private static final String LINK_MENU_KEY = "myExpenses";
    private static final int MAX_DESCRIPTION_LENGTH = 1000;
    /** 領収書として許可する拡張子とContent-Typeの組（画面のacceptと一致させる。#474）。 */
    private static final Map<String, String> RECEIPT_CONTENT_TYPES = Map.of(
            "pdf", "application/pdf",
            "png", "image/png",
            "jpg", "image/jpeg",
            "jpeg", "image/jpeg");
    // 金額上限（1,000万円）と日付・由来の規則は ExpenseRequestRules（承認adapterと共通、#640）。

    private final ExpenseRequestMapper expenseRequestMapper;
    private final EngineerMapper engineerMapper;
    private final ApprovalRequestMapper approvalRequestMapper;
    private final DocumentVersionMapper documentVersionMapper;
    private final CustomerMapper customerMapper;
    private final ProjectMapper projectMapper;
    private final DocumentLinkCommandService documentLinkCommandService;
    private final ApprovalTargetAdapterRegistry approvalTargetAdapterRegistry;
    private final ApprovalEngineService approvalEngineService;
    private final DocumentService documentService;
    private final EngineerAccountLinkService engineerAccountLinkService;
    private final NotificationService notificationService;
    private final OrganizationScopeService organizationScopeService;
    private final DataScopeService dataScopeService;
    private final java.time.Clock clock;

    /** 締め済み月の経費変更を全write pathで拒否する共通guard。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.MonthlyClosingService monthlyClosingService;

    /** 振込元口座の法人所属検証（スイッチON時のみ使用）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.IssuerBankAccountMapper issuerBankAccountMapper;

    /** 学習計画費用の由来判定（計画側の expense_request_id 参照、#645）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.LearningPlanMapper learningPlanMapper;

    /** 却下・差戻し理由の取得（#734）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.ApprovalActionMapper approvalActionMapper;

    /** 承認者の氏名の取得（#1593）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.SysUserMapper sysUserMapper;

    /** 承認詳細へのリンクを出せるかの判定（#1506）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.approval.ApprovalViewService approvalViewService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.MenuAccessService menuAccessService;

    /** 代行申請（#1757）のHR法人scope判定。テストslice互換のため任意注入（未配線時はHRをfail-closed）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.attendance.AttendanceScopeResolver attendanceScopeResolver;

    /** 自社向け会計帳簿（#1572）。スイッチOFF時は従来カテゴリー・従来動作のまま。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.config.gl.GeneralLedgerProperties generalLedgerProperties;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlPeriodClosingService glPeriodClosingService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlAutoPostingService glAutoPostingService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.gl.GlExpenseCategoryMapper glExpenseCategoryMapper;

    // ----------------------------------------------------------------
    // 本人
    // ----------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public Page<ExpenseRequestDto> pageForEngineer(Long engineerId, String status, long current, long size) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        if (engineerId == null) {
            throw BusinessException.of(404, "error.expense.notFound");
        }
        // 差戻し・競合・却下・取下げは経費本体のstatusではなく承認申請のstatusで絞り込む（#477・#645）。
        String requested = trimToNull(status);
        String approvalStatus = Set.of("returned", "conflict", "rejected", "withdrawn").contains(
                requested == null ? "" : requested) ? requested : null;
        Page<ExpenseRequest> page = expenseRequestMapper.selectPageForEngineerTenant(
                PageUtils.safePage(current, size), engineerId,
                approvalStatus == null ? requested : null, approvalStatus, tenantId);
        return toDtoPage(page, false);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseRequestDto createDraft(Long engineerId, ExpenseDraftCommand command) {
        return createDraft(engineerId, command, false);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseRequestDto createPlannedDraft(Long engineerId, ExpenseDraftCommand command) {
        return createDraft(engineerId, command, true);
    }

    private ExpenseRequestDto createDraft(Long engineerId, ExpenseDraftCommand command, boolean planned) {
        return createDraft(engineerId, command, planned, null);
    }

    private ExpenseRequestDto createDraft(Long engineerId, ExpenseDraftCommand command, boolean planned,
                                          Long proxyUserId) {
        validateDraft(engineerId, command, planned);
        assertOpenForExpenseDate(command.expenseDate());
        String ledgerReason = trimToNull(command.ledgerOnlyReason());
        if (ledgerReason == null && CATEGORY_TRANSPORT.equals(command.category())) {
            ledgerReason = com.ses.service.gl.GlExpenseTaxResolver.REASON_PUBLIC_TRANSIT;
        }
        ExpenseRequest expense = ExpenseRequest.builder()
                .engineerId(engineerId)
                .expenseDate(command.expenseDate())
                .category(command.category())
                .amount(command.amount())
                .customerId(command.customerId())
                .projectId(command.projectId())
                .description(trimToNull(command.description()))
                .counterpartyName(trimToNull(command.counterpartyName()))
                .invoiceRegNo(normalizeRegNo(command.invoiceRegNo()))
                .hasInvoiceReg(command.hasInvoiceReg())
                .ledgerOnlyReason(ledgerReason)
                .proxyUserId(proxyUserId)
                .status(STATUS_DRAFT)
                .version(0)
                .build();
        expenseRequestMapper.insert(expense);
        return toDto(expense, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseRequestDto updateDraft(Long engineerId, Long id, ExpenseDraftCommand command) {
        return updateDraft(requireOwned(engineerId, id), command);
    }

    /** 本人編集・代行者編集（差戻し修正。PR #1785 review 高3）の共通経路。所有判定は呼出元で済ませる。 */
    private ExpenseRequestDto updateDraft(ExpenseRequest expense, ExpenseDraftCommand command) {
        Long engineerId = expense.getEngineerId();
        Long id = expense.getId();
        validateDraft(engineerId, command, false);
        // #645: 学習計画の費用は計画が正本。却下・取下げ後も本人編集で下書きへ戻すと
        // 計画金額と脱同期し、計画の再提出（新しい計画）と二重に申請できてしまう。
        assertNotLearningPlanExpense(expense);
        // #645: 却下・取下げは承認の行だけが終端になり経費の行は申請中のままだったため、
        // 直して出し直す経路が無かった。その2状態だけ編集で下書きへ戻す（古い承認申請との
        // 紐付けは切り、再申請で新しい承認申請を作る。冪等キーは終端時に engine が消している）。
        String approvalStatus = STATUS_APPLIED.equals(expense.getStatus()) ? approvalStatusOf(expense) : null;
        boolean terminalApproval = approvalStatus != null
                && Set.of("rejected", "withdrawn").contains(approvalStatus);
        // #1136: 差戻しは直して再申請できるよう編集を許す。申請中と承認申請の紐付けは
        // 保ち（差戻し理由・履歴を失わない）、versionを進めることで再申請時に
        // approval engineが現在値からsnapshotを再生成する。競合（conflict）は対象外。
        boolean returnedApproval = "returned".equals(approvalStatus);
        if (!STATUS_DRAFT.equals(expense.getStatus()) && !terminalApproval && !returnedApproval) {
            throw BusinessException.of(400, "error.expense.invalidTransition", expense.getStatus(), STATUS_DRAFT);
        }
        assertOpenForExpenseDate(expense.getExpenseDate());
        assertOpenForExpenseDate(command.expenseDate());
        int version = value(expense.getVersion());
        String ledgerReason = trimToNull(command.ledgerOnlyReason());
        if (ledgerReason == null && CATEGORY_TRANSPORT.equals(command.category())) {
            ledgerReason = com.ses.service.gl.GlExpenseTaxResolver.REASON_PUBLIC_TRANSIT;
        }
        UpdateWrapper<ExpenseRequest> update = new UpdateWrapper<ExpenseRequest>()
                .eq("id", id)
                .eq("status", expense.getStatus())
                .eq("version", version)
                .set("status", returnedApproval ? STATUS_APPLIED : STATUS_DRAFT)
                .set("expense_date", command.expenseDate())
                .set("category", command.category())
                .set("amount", command.amount())
                .set("customer_id", command.customerId())
                .set("project_id", command.projectId())
                .set("description", trimToNull(command.description()))
                .set("counterparty_name", trimToNull(command.counterpartyName()))
                .set("invoice_reg_no", normalizeRegNo(command.invoiceRegNo()))
                .set("has_invoice_reg", command.hasInvoiceReg())
                .set("ledger_only_reason", ledgerReason)
                .set("version", version + 1)
                .set("updated_at", LocalDateTime.now(clock));
        if (terminalApproval) {
            update.set("approval_request_id", null);
        }
        int updated = expenseRequestMapper.update(null, update);
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        return toDto(require(id), null);
    }

    /** 経費に紐付く承認申請のstatus（無ければnull）。 */
    private String approvalStatusOf(ExpenseRequest expense) {
        if (expense.getApprovalRequestId() == null) {
            return null;
        }
        ApprovalRequest approval = approvalRequestMapper.selectByIdAndTenant(expense.getApprovalRequestId(),
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
        return approval == null ? null : approval.getStatus();
    }

    /** 取り消されていない仕訳がある行を消させない（#1579）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlSourceDeletionGuard glSourceDeletionGuard;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteDraft(Long engineerId, Long id) {
        ExpenseRequest expense = requireOwned(engineerId, id);
        assertNotLearningPlanExpense(expense);
        if (!STATUS_DRAFT.equals(expense.getStatus())) {
            throw BusinessException.of(400, "error.expense.invalidTransition", expense.getStatus(), STATUS_DRAFT);
        }
        assertOpenForExpenseDate(expense.getExpenseDate());
        // 論理削除。添付済み領収書は文書台帳（t_document）の資産のため削除しない。
        if (glSourceDeletionGuard != null) {
            glSourceDeletionGuard.assertExpenseDeletable(id);
        }
        expenseRequestMapper.deleteById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseRequestDto submit(Long engineerId, Long id) {
        return submit(engineerId, id, false);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseRequestDto submitPlanned(Long engineerId, Long id) {
        return submit(engineerId, id, true);
    }

    private ExpenseRequestDto submit(Long engineerId, Long id, boolean planned) {
        return submit(requireOwned(engineerId, id), planned);
    }

    private ExpenseRequestDto submit(ExpenseRequest expense, boolean planned) {
        Long engineerId = expense.getEngineerId();
        Long id = expense.getId();
        if (!planned) {
            // 計画費用の通常申請は受けない（提出は学習計画側の submit / 再提出から。#645）。
            assertNotLearningPlanExpense(expense);
        }
        if (!STATUS_DRAFT.equals(expense.getStatus())) {
            throw BusinessException.of(400, "error.expense.invalidTransition", expense.getStatus(), STATUS_DRAFT);
        }
        // #640: 上限・未来日チェック前に保存された下書きも、そのまま申請できないよう申請時にも検証する。
        validateDateAndAmount(expense.getExpenseDate(), expense.getAmount(), planned);
        // #735: 領収書は全科目必須（仕様判断。科目例外なし）。学習計画の予定費用だけは
        // 申請時点で領収書が存在し得ないため対象外（submitPlanned経由のplanned=true）。
        if (!planned && expense.getReceiptDocumentId() == null) {
            throw BusinessException.of(400, "error.expense.receiptRequiredForSubmit");
        }
        assertOpenForExpenseDate(expense.getExpenseDate());
        // 申請受付（snapshot内で下書き遷移を検証。engine.requestは冪等キーで二重申請を返す）。
        // 代行申請（#1757）は申請者を対象者本人（連携アカウント、無ければ代行者）とし、
        // 代行者を別に渡して履歴と自己承認禁止に使う。本人申請は従来どおり操作者。
        Long proxyUserId = expense.getProxyUserId();
        Long applicantId = proxyUserId == null ? SecurityUtils.currentUserId()
                : java.util.Objects.requireNonNullElse(applicantUserId(expense), proxyUserId);
        ApprovalRequest approval = approvalTargetAdapterRegistry.request(
                ExpenseRequestApprovalAdapter.REQUEST_TYPE, "EXPENSE_REQUEST", id,
                Map.of("action", "submit"), applicantId, proxyUserId);

        int version = value(expense.getVersion());
        int updated = expenseRequestMapper.update(null, new UpdateWrapper<ExpenseRequest>()
                .eq("id", id)
                .eq("status", STATUS_DRAFT)
                .eq("version", version)
                .set("status", STATUS_APPLIED)
                .set("approval_request_id", approval.getId())
                .set("updated_at", LocalDateTime.now(clock)));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }

        // 経費番号採番 EX-{id}（null時のみ。UNIQUE衝突は409）。
        ExpenseRequest current = requireOwned(engineerId, id);
        if (current.getExpenseNo() == null || current.getExpenseNo().isBlank()) {
            try {
                int numbered = expenseRequestMapper.update(null, new UpdateWrapper<ExpenseRequest>()
                        .eq("id", id)
                        .set("expense_no", "EX-" + id)
                        .set("updated_at", LocalDateTime.now(clock)));
                if (numbered != 1) {
                    throw BusinessException.of(409, "error.common.optimisticLock");
                }
            } catch (DuplicateKeyException e) {
                throw BusinessException.of(409, "error.expense.duplicateNo");
            }
        }
        return toDto(requireOwned(engineerId, id), null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseRequestDto resubmit(Long engineerId, Long id) {
        ExpenseRequest expense = requireOwnedOrProxy(engineerId, id);
        if (!STATUS_APPLIED.equals(expense.getStatus())) {
            throw BusinessException.of(400, "error.expense.invalidTransition", expense.getStatus(), STATUS_APPLIED);
        }
        // #640: 差戻し・競合からの再申請も申請時と同じ検証を通す（上限・未来日チェック前に
        // 保存された行が、再申請だけ素通りしていた）。内容は変えられない再申請なので
        // 計画費用もここでは止めず、予定費用として未来日だけ許す（編集・通常申請は計画側へ誘導）。
        boolean plannedExpense = isLearningPlanExpense(expense);
        validateDateAndAmount(expense.getExpenseDate(), expense.getAmount(), plannedExpense);
        // #735: 差戻しからの再申請でも領収書必須を素通りさせない（予定費用は対象外）。
        if (!plannedExpense && expense.getReceiptDocumentId() == null) {
            throw BusinessException.of(400, "error.expense.receiptRequiredForSubmit");
        }
        assertOpenForExpenseDate(expense.getExpenseDate());
        if (expense.getApprovalRequestId() == null) {
            throw BusinessException.of(400, "error.expense.notReturned");
        }
        ApprovalRequest approval = approvalRequestMapper.selectByIdAndTenant(expense.getApprovalRequestId(),
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
        if (approval == null
                || (!"returned".equals(approval.getStatus()) && !"conflict".equals(approval.getStatus()))) {
            throw BusinessException.of(400, "error.expense.notReturned");
        }
        // 操作者（本人または代行者）を渡し、履歴に実際の操作者を残す（#1757、PR #1785 review 高3）。
        approvalEngineService.resubmit(approval.getId(), SecurityUtils.currentUserId(), null, null, null);
        return toDto(require(id), null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseRequestDto withdraw(Long engineerId, Long id, String comment) {
        ExpenseRequest expense = requireOwnedOrProxy(engineerId, id);
        // #852: 学習計画費用は計画が正本。経費だけ取り下げると計画と脱同期するため計画側へ誘導する。
        assertNotLearningPlanExpense(expense);
        if (comment != null && comment.trim().length() > 500) {
            throw BusinessException.of(400, "error.expense.commentTooLong");
        }
        if (!STATUS_APPLIED.equals(expense.getStatus()) || expense.getApprovalRequestId() == null) {
            throw BusinessException.of(400, "error.expense.notWithdrawable");
        }
        ApprovalRequest approval = approvalRequestMapper.selectByIdAndTenant(expense.getApprovalRequestId(),
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
        if (approval == null) {
            throw BusinessException.of(400, "error.expense.notWithdrawable");
        }
        if ("withdrawn".equals(approval.getStatus())) {
            // 二重取下げは競合として409（画面の再読込で取下げ済み表示へ収束させる）。
            throw BusinessException.of(409, "error.expense.alreadyWithdrawn");
        }
        if (!"in_review".equals(approval.getStatus()) && !"returned".equals(approval.getStatus())) {
            throw BusinessException.of(400, "error.expense.notWithdrawable");
        }
        // engine側でも操作者（本人または代行者）・終端状態を再検証し、履歴へWITHDRAWを
        // 操作者名義で記録する（#1757、PR #1785 review 高3）。
        // 並行取下げはengineの行ロック＋CASで片方だけが通り、もう片方は終端状態で拒否される。
        approvalEngineService.withdraw(approval.getId(), SecurityUtils.currentUserId(),
                comment == null || comment.isBlank() ? null : comment.trim());
        return toDto(require(id), null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseRequestDto attachReceipt(Long engineerId, Long id, String originalName, String contentType,
                                           InputStream content) {
        return attachReceipt(requireOwned(engineerId, id), originalName, contentType, content);
    }

    private ExpenseRequestDto attachReceipt(ExpenseRequest expense, String originalName,
                                            String contentType, InputStream content) {
        Long id = expense.getId();
        assertReceiptChangeable(expense);
        assertOpenForExpenseDate(expense.getExpenseDate());
        if (originalName == null || originalName.isBlank()
                || contentType == null || contentType.isBlank()) {
            throw BusinessException.of(400, "error.expense.receiptRequired");
        }
        if (content == null) {
            throw BusinessException.of(400, "error.file.empty");
        }
        byte[] bytes;
        try {
            bytes = content.readAllBytes();
        } catch (java.io.IOException e) {
            throw BusinessException.of(500, "error.file.readFailed");
        }
        if (bytes.length == 0) {
            throw BusinessException.of(400, "error.file.empty");
        }
        validateReceiptFileType(originalName, contentType, bytes);
        // 文書台帳へ登録（scan fail-closed: CLEAN以外はregisterReceivedが拒否）。
        // 内容のSHA-256をversionDiscriminatorに含めることで、楽観ロック409や二重送信による
        // 同一ファイル再送を冪等に収束させ、孤児文書の増殖を防ぐ（#411と同様）。
        // ※ リンクはDocumentLinkCommandServiceで作る（文書行のX lock → insert（一意keyの重複は既存linkとして照合）→ 証跡利用可否epochの増分。
        //   一意keyの既存linkは再作成しないため冪等。NF01 F3）。
        Document document;
        try (java.io.InputStream is = new java.io.ByteArrayInputStream(bytes)) {
            document = documentService.registerReceived(DocumentRegisterRequest.builder()
                    .documentType("RECEIPT")
                    .title("経費領収書 EX-" + id)
                    .sourceType("RECEIVED")
                    .direction("INCOMING")
                    .counterpartyType("INTERNAL")
                    .transactionDate(expense.getExpenseDate())
                    .amount(expense.getAmount())
                    .businessKey("EXPENSE_RECEIPT:" + id)
                    .versionDiscriminator("1:" + com.ses.service.impl.DocumentServiceImpl.computeSha256(bytes))
                    .originalName(originalName)
                    .contentType(contentType)
                    .build(), is);
        } catch (java.io.IOException e) {
            throw BusinessException.of(500, "error.file.saveFailed");
        }
        // FileScopeValidationServiceのRECEIPT規則（本人/管理者/マネージャー配下のみ）は
        // ENGINEERリンクから要員を解決するため、領収書には必ずENGINEERリンクを付ける。
        insertDocumentLink(document, "ENGINEER", expense.getEngineerId());
        insertDocumentLink(document, "EXPENSE_REQUEST", id);

        int version = value(expense.getVersion());
        int updated = expenseRequestMapper.update(null, new UpdateWrapper<ExpenseRequest>()
                .eq("id", id)
                .eq("status", expense.getStatus())
                .eq("version", version)
                .set("receipt_document_id", document.getId())
                .set("version", version + 1)
                .set("updated_at", LocalDateTime.now(clock)));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        return toDto(require(id), null);
    }

    /**
     * 拡張子・Content-Type・実体の組を検証する（#474）。
     * 資格証憑（#586）・検収書（#595）と同型のため、改名＋宣言MIME偽装も実体検証で400で拒否する。
     * 実体は証憑専用の {@code FileKind.isEvidenceContentAllowed}（先頭シグネチャ＋PDFの%%EOF有無＋
     * 画像headerの寸法）で見る。PHOTO等の完全デコード＋末尾一致を課すと、末尾に付加データを持つ
     * スマホの領収書写真や末尾に余分なバイトがあるPDFまで拒否してしまうため、そちらは借りない。
     */
    private void validateReceiptFileType(String originalName, String contentType, byte[] bytes) {
        String name = originalName.trim();
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
        String expected = RECEIPT_CONTENT_TYPES.get(extension);
        String actual = contentType.split(";", 2)[0].trim().toLowerCase(java.util.Locale.ROOT);
        if (expected == null || !expected.equals(actual)
                || !com.ses.common.enums.FileKind.isEvidenceContentAllowed(extension, bytes)) {
            throw BusinessException.of(400, "error.file.extensionInvalid",
                    com.ses.common.exception.SafeErrorPolicy.RECEIPT_EXTENSIONS_LABEL);
        }
    }

    /**
     * 領収書文書へlinkを作る（冪等）。linkのtenantは文書行のtenantにする（F-3）。同じtransactionで2件作っても
     * 証跡利用可否epochの増分は1回だけ（NF01 E-4）。
     */
    private void insertDocumentLink(Document document, String targetType, Long targetId) {
        if (document == null || document.getId() == null || targetType == null || targetId == null) {
            return;
        }
        documentLinkCommandService.link(document.getTenantId(), document.getId(), targetType, targetId);
    }

    @Override
    // DocumentService.downloadはアクセスログ（t_document_access_log）をINSERTするため、
    // readOnlyトランザクションにするとMySQLで「Connection is read-only」となり500になる（#473）。
    // 書込み可能なトランザクションで開き、ログ記録の失敗時は業務ごとロールバックする。
    @Transactional(rollbackFor = Exception.class)
    public ReceiptDownload downloadReceipt(Long engineerId, Long id) {
        ExpenseRequest expense = requireOwned(engineerId, id);
        if (expense.getReceiptDocumentId() == null) {
            throw BusinessException.of(404, "error.expense.receiptNotFound");
        }
        // scan=CLEANの最新版のcontentType/元ファイル名を解決する（fail-closed: CLEAN以外は拒否）。
        DocumentVersion version = documentVersionMapper.findLatestByTenantAndDocumentId(
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext(),
                expense.getReceiptDocumentId());
        if (version == null || version.getScanStatus() == null || !"CLEAN".equals(version.getScanStatus())) {
            throw BusinessException.of(403, "error.file.scanNotReady");
        }
        InputStream stream = documentService.download(expense.getReceiptDocumentId(), null);
        return new ReceiptDownload(stream,
                version.getContentType() == null ? "application/octet-stream" : version.getContentType(),
                version.getOriginalName() == null ? "receipt.pdf" : version.getOriginalName());
    }

    // ----------------------------------------------------------------
    // 代行申請（#1757）
    // ----------------------------------------------------------------

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseRequestDto createDraftOnBehalf(Long engineerId, ExpenseDraftCommand command) {
        Long proxyUserId = com.ses.service.proxy.ProxyApplicationGuard.requireProxyOperator();
        if (command == null || command.expenseDate() == null) {
            throw BusinessException.of(400, "error.expense.dateRequired");
        }
        com.ses.service.proxy.ProxyApplicationGuard.assertTargetInScope(
                attendanceScopeResolver, engineerId, command.expenseDate());
        // 対象要員の存在はtenant境界で確認する（管理者はscope判定を素通りするため）。
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        if (engineerMapper.selectByIdForTenant(engineerId, tenantId) == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return createDraft(engineerId, command, false, proxyUserId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseRequestDto submitOnBehalf(Long id) {
        return submit(requireProxyOwned(id), false);
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.List<ExpenseRequestDto> listMyProxyDrafts() {
        Long proxyUserId = com.ses.service.proxy.ProxyApplicationGuard.requireProxyOperator();
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        java.util.List<ExpenseRequest> drafts =
                expenseRequestMapper.selectMyProxyDrafts(proxyUserId, tenantId);
        if (drafts == null || drafts.isEmpty()) {
            return java.util.List.of();
        }
        Map<Long, String> engineerNames = engineerNameOf(drafts.stream()
                .map(ExpenseRequest::getEngineerId).collect(Collectors.toSet()));
        return drafts.stream()
                .map(draft -> toDto(draft, engineerNames.get(draft.getEngineerId())))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.List<ExpenseRequestDto> listMyProxyApplications() {
        Long proxyUserId = com.ses.service.proxy.ProxyApplicationGuard.requireProxyOperator();
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        java.util.List<ExpenseRequest> rows =
                expenseRequestMapper.selectMyProxyApplications(proxyUserId, tenantId);
        if (rows == null || rows.isEmpty()) {
            return java.util.List.of();
        }
        Map<Long, String> engineerNames = engineerNameOf(rows.stream()
                .map(ExpenseRequest::getEngineerId).collect(Collectors.toSet()));
        return rows.stream()
                .map(row -> toDto(row, engineerNames.get(row.getEngineerId())))
                .toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseRequestDto attachReceiptOnBehalf(Long id, String originalName, String contentType,
                                                   InputStream content) {
        return attachReceipt(requireProxyOwned(id), originalName, contentType, content);
    }

    /**
     * 代行した経費の修正（PR #1785 review 高3）。代行者本人だけが、下書き・差戻し・
     * 却下・取下げ後の内容を本人編集と同じ規則で直せる。対象要員は変更できない。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseRequestDto updateDraftOnBehalf(Long id, Long engineerId, ExpenseDraftCommand command) {
        ExpenseRequest expense = requireProxyOwned(id);
        // 再レビュー高3: 画面で選び直した別の要員の内容を、下書きの要員の名義で
        // 上書き・提出させない。対象要員は下書き作成時に固定され、変更できない。
        if (engineerId != null && !java.util.Objects.equals(expense.getEngineerId(), engineerId)) {
            throw BusinessException.of(400, "error.proxy.engineerMismatch");
        }
        return updateDraft(expense, command);
    }

    /** 代行した経費の取下げ（PR #1785 review 高3）。代行者本人だけが行える。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseRequestDto withdrawOnBehalf(Long id, String comment) {
        ExpenseRequest expense = requireProxyOwned(id);
        return withdraw(expense.getEngineerId(), id, comment);
    }

    /** 代行した経費の差戻し再申請（PR #1785 review 高3）。代行者本人だけが行える。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseRequestDto resubmitOnBehalf(Long id) {
        ExpenseRequest expense = requireProxyOwned(id);
        return resubmit(expense.getEngineerId(), id);
    }

    /** 代行下書きは代行者本人だけが領収書添付・提出できる（責任の所在を曖昧にしない）。 */
    private ExpenseRequest requireProxyOwned(Long id) {
        Long proxyUserId = com.ses.service.proxy.ProxyApplicationGuard.requireProxyOperator();
        ExpenseRequest expense = require(id);
        if (!java.util.Objects.equals(expense.getProxyUserId(), proxyUserId)) {
            // 代行者本人以外（第三者の管理者・HR含む）は403。画面の一覧も本人分だけを返す。
            throw BusinessException.of(403, "error.proxy.notProxyOwner");
        }
        return expense;
    }

    /** 本人所有か、この経費の代行者本人なら返す（差戻し再申請・取下げ用。#1757）。 */
    private ExpenseRequest requireOwnedOrProxy(Long engineerId, Long id) {
        ExpenseRequest expense = require(id);
        boolean owned = engineerId != null && java.util.Objects.equals(expense.getEngineerId(), engineerId);
        boolean proxy = SecurityUtils.currentUserId() != null
                && java.util.Objects.equals(expense.getProxyUserId(), SecurityUtils.currentUserId());
        if (!owned && !proxy) {
            throw BusinessException.of(404, "error.expense.notFound");
        }
        return expense;
    }

    // ----------------------------------------------------------------
    // 管理
    // ----------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public Page<ExpenseRequestDto> pageManagement(String engineerName, String status, long current, long size) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        Set<Long> scopeIds = managementScopeEngineerIds();
        if (scopeIds != null && scopeIds.isEmpty()) {
            return new Page<>(current <= 0 ? 1 : current, size <= 0 ? PageUtils.DEFAULT_PAGE_SIZE : size);
        }
        Page<ExpenseRequest> page = expenseRequestMapper.selectManagementPage(
                PageUtils.safePage(current, size), tenantId,
                scopeIds == null ? null : new java.util.ArrayList<>(scopeIds),
                trimToNull(engineerName), trimToNull(status));
        return toDtoPage(page, true);
    }

    @Override
    @Transactional(readOnly = true)
    public ExpenseRequestDto detailManagement(Long id) {
        ExpenseRequest expense = require(id);
        assertManagementScope(expense.getEngineerId());
        return toManagementDto(expense);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseRequestDto markPaid(Long id) {
        return markPaid(id, null, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseRequestDto markPaid(Long id, LocalDate paidDate, Long bankAccountId) {
        ExpenseRequest expense = require(id);
        assertManagementScope(expense.getEngineerId());
        if (!STATUS_ACCOUNTING_SENT.equals(expense.getStatus())) {
            throw BusinessException.of(400, "error.expense.invalidTransition",
                    expense.getStatus(), STATUS_PAID);
        }
        boolean glEnabled = generalLedgerProperties != null && generalLedgerProperties.isEnabled();
        LocalDate effectivePaidDate = paidDate != null ? paidDate : LocalDate.now(clock);
        if (glEnabled) {
            com.ses.common.util.DateUtils.assertDateNotFuture(effectivePaidDate, LocalDate.now(clock),
                    "error.invoice.paymentDateFuture");
            assertOpenForExpenseDate(effectivePaidDate);
            if (glPeriodClosingService != null) {
                String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
                Engineer eng = expense.getEngineerId() == null ? null : engineerMapper.selectByIdForTenant(expense.getEngineerId(), tenantId);
                Long entityId = eng == null ? null : eng.getLegalEntityId();
                glPeriodClosingService.assertMonthOpenIfEnabled(tenantId, entityId, effectivePaidDate);
                if (bankAccountId != null && issuerBankAccountMapper != null) {
                    com.ses.entity.IssuerBankAccount ba = issuerBankAccountMapper.selectById(bankAccountId);
                    if (ba == null || !Objects.equals(entityId, ba.getLegalEntityId())) {
                        throw BusinessException.of(400, "error.gl.bankAccount.invalid");
                    }
                }
            }
        } else {
            assertOpenForExpenseDate(expense.getExpenseDate());
        }
        int version = value(expense.getVersion());
        UpdateWrapper<ExpenseRequest> uw = new UpdateWrapper<ExpenseRequest>()
                .eq("id", id)
                .eq("status", STATUS_ACCOUNTING_SENT)
                .eq("version", version)
                .set("status", STATUS_PAID)
                .set("paid_at", LocalDateTime.now(clock))
                .set("paid_date", effectivePaidDate)
                .set("version", version + 1)
                .set("updated_at", LocalDateTime.now(clock));
        if (bankAccountId != null) {
            uw.set("paid_bank_account_id", bankAccountId);
        }
        int updated = expenseRequestMapper.update(null, uw);
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if (glEnabled && glAutoPostingService != null) {
            String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
            Engineer eng = expense.getEngineerId() == null ? null : engineerMapper.selectByIdForTenant(expense.getEngineerId(), tenantId);
            glAutoPostingService.enqueue(tenantId, eng == null ? null : eng.getLegalEntityId(),
                    com.ses.service.gl.GlAutoPostingService.SRC_EXPENSE_REQUEST, id,
                    com.ses.service.gl.GlAutoPostingService.EVT_EXPENSE_PAID,
                    effectivePaidDate, null, SecurityUtils.currentUserId());
        }
        notifyPaid(expense);
        return toManagementDto(require(id));
    }

    // ----------------------------------------------------------------
    // 内部
    // ----------------------------------------------------------------

    private void validateDraft(Long engineerId, ExpenseDraftCommand command, boolean planned) {
        if (command == null || command.expenseDate() == null) {
            throw BusinessException.of(400, "error.expense.dateRequired");
        }
        if (command.category() == null || !isAllowedCategory(engineerId, command.category())) {
            throw BusinessException.of(400, "error.expense.invalidCategory");
        }
        String regNo = normalizeRegNo(command.invoiceRegNo());
        if (regNo != null && !regNo.matches("^T[0-9]{13}$")) {
            throw BusinessException.of(400, "error.bpCompany.validation.invoiceRegistrationNumberInvalid");
        }
        validateDateAndAmount(command.expenseDate(), command.amount(), planned);
        if (command.description() != null && command.description().length() > MAX_DESCRIPTION_LENGTH) {
            throw BusinessException.of(400, "error.expense.descriptionTooLong");
        }
    }

    private boolean isAllowedCategory(Long engineerId, String category) {
        if (CATEGORIES.contains(category)) {
            return true;
        }
        if (generalLedgerProperties == null || !generalLedgerProperties.isEnabled() || glExpenseCategoryMapper == null) {
            return false;
        }
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        Long entityId = 0L;
        if (engineerId != null) {
            Engineer eng = engineerMapper.selectByIdForTenant(engineerId, tenantId);
            if (eng != null && eng.getLegalEntityId() != null) {
                entityId = eng.getLegalEntityId();
            }
        }
        return glExpenseCategoryMapper.resolve(tenantId, entityId, category) != null;
    }

    private static String normalizeRegNo(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
                .trim().toUpperCase(java.util.Locale.ROOT);
        return normalized.isEmpty() ? null : normalized;
    }

    private void validateDateAndAmount(LocalDate expenseDate, BigDecimal amount, boolean planned) {
        com.ses.service.expense.ExpenseRequestRules.validateDateAndAmount(expenseDate, amount, planned, clock);
    }

    private boolean isLearningPlanExpense(ExpenseRequest expense) {
        return com.ses.service.expense.ExpenseRequestRules.isLearningPlanExpense(learningPlanMapper,
                expense.getId(),
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
    }

    private void assertNotLearningPlanExpense(ExpenseRequest expense) {
        if (isLearningPlanExpense(expense)) {
            throw BusinessException.of(400, "error.expense.learningPlanManaged");
        }
    }

    private void assertOpenForExpenseDate(LocalDate expenseDate) {
        if (monthlyClosingService != null && expenseDate != null) {
            monthlyClosingService.assertOpenForUpdate(java.time.YearMonth.from(expenseDate).toString());
        }
    }

    /** 承認済以降の領収書差替え・内容変更を拒否する（R3.3）。 */
    private void assertReceiptChangeable(ExpenseRequest expense) {
        if (!STATUS_DRAFT.equals(expense.getStatus()) && !STATUS_APPLIED.equals(expense.getStatus())) {
            throw BusinessException.of(400, "error.expense.receiptLocked");
        }
    }

    private ExpenseRequest requireOwned(Long engineerId, Long id) {
        if (id == null || engineerId == null) {
            throw BusinessException.of(404, "error.expense.notFound");
        }
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        ExpenseRequest expense = expenseRequestMapper.selectByIdForTenant(id, tenantId);
        if (expense != null && !Objects.equals(expense.getEngineerId(), engineerId)) {
            expense = null;
        }
        if (expense == null) {
            throw BusinessException.of(404, "error.expense.notFound");
        }
        return expense;
    }

    private ExpenseRequest require(Long id) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        ExpenseRequest expense = id == null ? null : expenseRequestMapper.selectByIdForTenant(id, tenantId);
        if (expense == null) {
            throw BusinessException.of(404, "error.expense.notFound");
        }
        return expense;
    }

    @Override
    @Transactional(readOnly = true)
    public ExpenseRequest getEntity(Long id) {
        return require(id);
    }

    /** 管理画面の母集団: 管理者=現在tenant内全組織、マネージャー=組織scope∩DataScope。 */
    private Set<Long> managementScopeEngineerIds() {
        String role = SecurityUtils.currentRole();
        if (!"管理者".equals(role) && !"マネージャー".equals(role)) {
            // controllerの@PreAuthorizeに加えてservice層でも明示的に拒否する（fail-closed）。
            throw BusinessException.of(403, "error.accessDenied");
        }
        if ("管理者".equals(role)) {
            return null;
        }
        Set<Long> organizationIds = organizationScopeService.hasFullAccess()
                ? null : new HashSet<>(organizationScopeService.allowedEngineerIds(LocalDate.now(clock)));
        Set<Long> dataScopeIds = dataScopeService.isScoped()
                ? new HashSet<>(dataScopeService.allowedEngineerIds()) : null;
        if (organizationIds == null) {
            return dataScopeIds;
        }
        if (dataScopeIds == null) {
            return organizationIds;
        }
        organizationIds.retainAll(dataScopeIds);
        return organizationIds;
    }

    private void assertManagementScope(Long engineerId) {
        Set<Long> scopeIds = managementScopeEngineerIds();
        if (scopeIds == null) {
            return;
        }
        if (engineerId == null || !scopeIds.contains(engineerId)) {
            throw BusinessException.of(404, "error.organization.scope.notFound");
        }
    }

    private Page<ExpenseRequestDto> toDtoPage(Page<ExpenseRequest> page, boolean withEngineerName) {
        Set<Long> approvalIds = page.getRecords().stream()
                .map(ExpenseRequest::getApprovalRequestId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, ApprovalRequest> approvals = approvalIds.isEmpty() ? Map.of()
                : approvalRequestMapper.selectList(new LambdaQueryWrapper<ApprovalRequest>()
                        .in(ApprovalRequest::getId, approvalIds)
                        .eq(ApprovalRequest::getTenantId,
                                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext())).stream()
                .collect(Collectors.toMap(ApprovalRequest::getId, Function.identity()));
        Map<Long, Integer> receiptVersions = latestReceiptVersionNos(page.getRecords().stream()
                .map(ExpenseRequest::getReceiptDocumentId).filter(Objects::nonNull).collect(Collectors.toSet()));
        Map<Long, String> engineerNames = withEngineerName
                ? engineerNameOf(page.getRecords().stream()
                        .map(ExpenseRequest::getEngineerId).collect(Collectors.toSet()))
                : Map.of();
        RelatedNames related = relatedNamesOf(page.getRecords());
        Map<Long, String> approvalComments = approvalCommentsOf(approvals.values());
        Map<Long, ApprovalDecision> decisions = approvalDecisionsOf(approvals.values());
        Set<Long> learningPlanExpenseIds = learningPlanExpenseIdsOf(page.getRecords());
        // 本人画面は承認詳細へのリンクを出さないため判定しない。
        Set<Long> viewableApprovalIds = withEngineerName ? viewableApprovalIds(approvals.keySet()) : Set.of();
        List<ExpenseRequestDto> dtos = page.getRecords().stream()
                .map(expense -> {
                    ApprovalRequest approval = expense.getApprovalRequestId() == null
                            ? null : approvals.get(expense.getApprovalRequestId());
                    return toDto(expense, engineerNames.get(expense.getEngineerId()), approval,
                            receiptVersions.get(expense.getReceiptDocumentId()),
                            related.customerNames().get(expense.getCustomerId()),
                            related.projectNames().get(expense.getProjectId()),
                            approval == null ? null : approvalComments.get(approval.getId()),
                            approval == null ? null : decisions.get(approval.getId()),
                            learningPlanExpenseIds.contains(expense.getId()),
                            receiptDuplicateCount(expense),
                            approval != null && viewableApprovalIds.contains(approval.getId()));
                })
                .toList();
        Page<ExpenseRequestDto> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(dtos);
        return result;
    }

    /** 領収書文書の最新版番号（管理画面の/api/documentsダウンロード用）。 */
    private Map<Long, Integer> latestReceiptVersionNos(Set<Long> documentIds) {
        if (documentIds.isEmpty()) {
            // Map.of()はnullキーのgetでNPEを投げるため、HashMapを返す
            // （receipt_document_id=NULLの下書き行からもtoDtoPageが呼ばれる）。
            return new java.util.HashMap<>();
        }
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        List<DocumentVersion> versions = documentVersionMapper.selectList(
                new LambdaQueryWrapper<DocumentVersion>()
                        .in(DocumentVersion::getDocumentId, documentIds)
                        .eq(DocumentVersion::getTenantId, tenantId)
                        .orderByDesc(DocumentVersion::getVersionNo));
        Map<Long, Integer> latest = new java.util.HashMap<>();
        for (DocumentVersion version : versions) {
            latest.putIfAbsent(version.getDocumentId(), version.getVersionNo());
        }
        return latest;
    }

    /** 管理画面の1件（氏名と、承認詳細を開けるかの判定付き）。 */
    private ExpenseRequestDto toManagementDto(ExpenseRequest expense) {
        Long approvalId = expense.getApprovalRequestId();
        return toDto(expense, engineerNameOf(expense.getEngineerId()),
                approvalId != null && viewableApprovalIds(Set.of(approvalId)).contains(approvalId));
    }

    /**
     * 今の閲覧者が承認詳細を開ける申請のID（#1506）。申請自体の閲覧範囲（詳細APIと同じ基準）と、
     * 承認画面のメニュー・権限の両方を満たすものだけ。判定できないときは空（リンクを出さない）。
     */
    private Set<Long> viewableApprovalIds(Set<Long> approvalIds) {
        if (approvalIds.isEmpty() || approvalViewService == null || menuAccessService == null) {
            return Set.of();
        }
        // メニューの可否は申請IDに依らないため、代表の1件で判定する。
        if (!menuAccessService.canCurrentUserOpenPath("/approval/requests/" + approvalIds.iterator().next())) {
            return Set.of();
        }
        return approvalViewService.visibleRequestIds(approvalIds,
                SecurityUtils.currentUserId(), SecurityUtils.currentRole());
    }

    private ExpenseRequestDto toDto(ExpenseRequest expense, String engineerName) {
        return toDto(expense, engineerName, false);
    }

    private ExpenseRequestDto toDto(ExpenseRequest expense, String engineerName, boolean approvalViewable) {
        ApprovalRequest approval = expense.getApprovalRequestId() == null
                ? null : approvalRequestMapper.selectByIdAndTenant(expense.getApprovalRequestId(),
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
        RelatedNames related = relatedNamesOf(List.of(expense));
        Map<Long, String> approvalComments = approval == null
                ? Map.of() : approvalCommentsOf(List.of(approval));
        return toDto(expense, engineerName, approval,
                latestReceiptVersionNo(expense.getReceiptDocumentId()),
                related.customerNames().get(expense.getCustomerId()),
                related.projectNames().get(expense.getProjectId()),
                approval == null ? null : approvalComments.get(approval.getId()),
                approval == null ? null : approvalDecisionsOf(List.of(approval)).get(approval.getId()),
                isLearningPlanExpense(expense), receiptDuplicateCount(expense), approvalViewable);
    }

    /** ページ内の学習計画費用ID集合（行ごとの照会にしない。#852）。 */
    private Set<Long> learningPlanExpenseIdsOf(List<ExpenseRequest> expenses) {
        if (learningPlanMapper == null || expenses.isEmpty()) {
            return Set.of();
        }
        Set<Long> expenseIds = expenses.stream().map(ExpenseRequest::getId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        if (expenseIds.isEmpty()) {
            return Set.of();
        }
        List<com.ses.entity.LearningPlan> plans = learningPlanMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.LearningPlan>()
                        .select(com.ses.entity.LearningPlan::getExpenseRequestId)
                        .eq(com.ses.entity.LearningPlan::getTenantId,
                                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext())
                        .in(com.ses.entity.LearningPlan::getExpenseRequestId, expenseIds));
        return plans == null ? Set.of() : plans.stream()
                .map(com.ses.entity.LearningPlan::getExpenseRequestId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
    }

    /** 却下・差戻しの理由（#734）。再申請後に古い理由が残らないよう、その2状態のときだけ出す。 */
    private Map<Long, String> approvalCommentsOf(java.util.Collection<ApprovalRequest> approvals) {
        List<Long> ids = approvals.stream()
                .filter(a -> "rejected".equals(a.getStatus()) || "returned".equals(a.getStatus()))
                .map(ApprovalRequest::getId)
                .toList();
        return com.ses.service.approval.ApprovalActionComments.latestRejectOrReturnComments(
                approvalActionMapper,
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext(), ids);
    }

    /** 承認・却下・差戻しをした人と日時（#1593）。承認画面を開けない要員が、自分の経費の結果を読めるようにする。 */
    private Map<Long, ApprovalDecision> approvalDecisionsOf(java.util.Collection<ApprovalRequest> approvals) {
        List<Long> ids = approvals.stream()
                .filter(a -> "approved".equals(a.getStatus()) || "rejected".equals(a.getStatus())
                        || "returned".equals(a.getStatus()))
                .map(ApprovalRequest::getId)
                .toList();
        Map<Long, com.ses.entity.ApprovalAction> actions =
                com.ses.service.approval.ApprovalActionComments.latestDecisions(approvalActionMapper,
                        com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext(), ids);
        if (actions.isEmpty()) {
            return Map.of();
        }
        Set<Long> approverIds = actions.values().stream()
                .map(com.ses.entity.ApprovalAction::getApproverUserId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> names = new java.util.HashMap<>();
        if (sysUserMapper != null && !approverIds.isEmpty()) {
            sysUserMapper.selectBatchIds(approverIds)
                    .forEach(user -> names.put(user.getId(), user.getRealName()));
        }
        Map<Long, ApprovalDecision> result = new java.util.HashMap<>();
        actions.forEach((id, action) -> result.put(id, new ApprovalDecision(action.getAction(),
                names.get(action.getApproverUserId()), action.getActedAt(), action.getComment())));
        return result;
    }

    /** 関連顧客・案件の表示名（自tenantの顧客に紐付くものだけ。他tenantの名称は出さない）。 */
    private record RelatedNames(Map<Long, String> customerNames, Map<Long, String> projectNames) {
    }

    private RelatedNames relatedNamesOf(List<ExpenseRequest> expenses) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        Set<Long> customerIds = expenses.stream().map(ExpenseRequest::getCustomerId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Set<Long> projectIds = expenses.stream().map(ExpenseRequest::getProjectId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, Project> projects = projectIds.isEmpty() ? Map.of()
                : projectMapper.selectList(new LambdaQueryWrapper<Project>()
                        .in(Project::getId, projectIds)).stream()
                        .collect(Collectors.toMap(Project::getId, Function.identity()));
        // 案件のtenantは紐付く顧客で判定するため、案件側の顧客IDも解決対象に含める
        projects.values().stream().map(Project::getCustomerId).filter(Objects::nonNull)
                .forEach(customerIds::add);
        Map<Long, String> customerNames = customerIds.isEmpty() ? new java.util.HashMap<>()
                : customerMapper.selectList(new LambdaQueryWrapper<Customer>()
                        .in(Customer::getId, customerIds)
                        .eq(Customer::getTenantId, tenantId)).stream()
                        .collect(Collectors.toMap(Customer::getId,
                                c -> c.getCompanyName() == null ? "" : c.getCompanyName()));
        Map<Long, String> projectNames = new java.util.HashMap<>();
        projects.forEach((id, project) -> {
            if (project.getCustomerId() != null && customerNames.containsKey(project.getCustomerId())) {
                projectNames.put(id, project.getProjectName() == null ? "" : project.getProjectName());
            }
        });
        return new RelatedNames(customerNames, projectNames);
    }

    private ExpenseRequestDto toDto(ExpenseRequest expense, String engineerName, ApprovalRequest approval,
                                    Integer receiptVersionNo, String customerName, String projectName,
                                    String approvalComment, ApprovalDecision approvalDecision,
                                    boolean learningPlanManaged,
                                    int receiptDuplicateCount, boolean approvalViewable) {
        return new ExpenseRequestDto(
                expense.getId(), expense.getExpenseNo(), expense.getExpenseDate(), expense.getCategory(),
                expense.getAmount(), expense.getCustomerId(), expense.getProjectId(), expense.getDescription(),
                expense.getReceiptDocumentId(), receiptVersionNo, expense.getVersion(), expense.getStatus(),
                expense.getApprovalRequestId(),
                approval == null ? null : approval.getStatus(), expense.getPaidAt(),
                expense.getCreatedAt(), expense.getEngineerId(), engineerName, customerName, projectName,
                approvalComment, learningPlanManaged, receiptDuplicateCount, approvalViewable,
                expense.getCounterpartyName(), expense.getInvoiceRegNo(), expense.getHasInvoiceReg(),
                expense.getTaxCode(), expense.getTaxAmount(), expense.getLedgerOnlyReason(),
                expense.getExpenseAccountCode(), expense.getPaidDate(), expense.getPaidBankAccountId(),
                approvalDecision, expense.getProxyUserId(), proxyUserName(expense.getProxyUserId()));
    }

    /**
     * 同じ領収書ファイルが使われている他の経費の件数（#1137）。領収書文書の最新版の
     * SHA-256で照合する。警告表示用であり、申請・承認を止める判定には使わない。
     */
    private int receiptDuplicateCount(ExpenseRequest expense) {
        if (expense.getReceiptDocumentId() == null) {
            return 0;
        }
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        DocumentVersion version = documentVersionMapper.findLatestByTenantAndDocumentId(
                tenantId, expense.getReceiptDocumentId());
        if (version == null || version.getSha256() == null || version.getSha256().isBlank()) {
            return 0;
        }
        return expenseRequestMapper.countDuplicateReceiptExpenses(
                tenantId, expense.getId(), version.getSha256());
    }

    private Integer latestReceiptVersionNo(Long documentId) {
        if (documentId == null) {
            return null;
        }
        DocumentVersion version = documentVersionMapper.findLatestByTenantAndDocumentId(
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext(), documentId);
        return version == null ? null : version.getVersionNo();
    }

    private Map<Long, String> engineerNameOf(Set<Long> engineerIds) {
        if (engineerIds.isEmpty()) {
            return new java.util.HashMap<>();
        }
        return engineerMapper.selectByIdsForOwnerTenant(engineerIds,
                        com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext()).stream()
                .collect(Collectors.toMap(Engineer::getId,
                        e -> e.getFullName() == null ? "" : e.getFullName()));
    }

    private String engineerNameOf(Long engineerId) {
        if (engineerId == null) {
            return null;
        }
        Engineer engineer = engineerMapper.selectByIdForOwnerTenant(engineerId,
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
        return engineer == null ? null
                : (engineer.getFullName() == null ? "" : engineer.getFullName());
    }

    private void notifyPaid(ExpenseRequest expense) {
        Long userId = applicantUserId(expense);
        if (userId == null) {
            return;
        }
        String expenseNo = expense.getExpenseNo() == null || expense.getExpenseNo().isBlank()
                ? "EX-" + expense.getId() : expense.getExpenseNo();
        String message = "[\"notification.msg.EXPENSE_PAID\", \"" + expenseNo + "\"]";
        notificationService.publishToUser(userId, "EXPENSE_PAID", "経費の支払いを確認しました",
                message, com.ses.common.constant.NotificationLinks.myExpense(expense.getId()), "expense-paid:" + expense.getId(), LINK_MENU_KEY);
    }

    private String proxyUserName(Long proxyUserId) {
        if (proxyUserId == null || sysUserMapper == null) {
            return null;
        }
        com.ses.entity.SysUser user = sysUserMapper.selectById(proxyUserId);
        return user == null ? null : user.getRealName();
    }

    private Long applicantUserId(ExpenseRequest expense) {
        if (expense == null || expense.getEngineerId() == null) {
            return null;
        }
        EngineerAccountLink link = engineerAccountLinkService.findByEngineerId(expense.getEngineerId());
        return link == null ? null : link.getSysUserId();
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private int value(Integer version) {
        return version == null ? 0 : version;
    }
}
