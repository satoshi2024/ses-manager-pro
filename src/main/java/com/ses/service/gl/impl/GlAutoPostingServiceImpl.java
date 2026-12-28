package com.ses.service.gl.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.dto.gl.GlAutoPostingDtos.BackfillResult;
import com.ses.dto.gl.GlAutoPostingDtos.FreeeSalesDateDiffView;
import com.ses.dto.gl.GlAutoPostingDtos.PostingRequestView;
import com.ses.dto.gl.GlAutoPostingDtos.PostingRuleUpdateRequest;
import com.ses.dto.gl.GlAutoPostingDtos.PostingRuleView;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.entity.BpCompany;
import com.ses.entity.BpPayment;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.IntegrationJob;
import com.ses.entity.Invoice;
import com.ses.entity.InvoicePayment;
import com.ses.entity.IssuerBankAccount;
import com.ses.entity.WorkRecord;
import com.ses.entity.gl.GlAccount;
import com.ses.entity.gl.GlAutoJournalPending;
import com.ses.entity.gl.GlEntry;
import com.ses.entity.gl.GlExpenseCategory;
import com.ses.entity.gl.GlPostingRequest;
import com.ses.entity.gl.GlPostingRule;
import com.ses.entity.gl.GlSetting;
import com.ses.entity.gl.GlTaxCode;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.IntegrationJobMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.InvoicePaymentMapper;
import com.ses.mapper.IssuerBankAccountMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.mapper.gl.GlAccountMapper;
import com.ses.mapper.gl.GlAutoJournalPendingMapper;
import com.ses.mapper.gl.GlExpenseCategoryMapper;
import com.ses.mapper.gl.GlPostingRequestMapper;
import com.ses.mapper.gl.GlPostingRuleMapper;
import com.ses.mapper.gl.GlSettingMapper;
import com.ses.service.gl.GlAutoPostingService;
import com.ses.service.gl.GlBpTaxCalculator;
import com.ses.service.gl.GlDefaultAccounts;
import com.ses.service.gl.GlEntryService;
import com.ses.service.gl.GlExpenseTaxResolver;
import com.ses.service.gl.GlFoundationService;
import com.ses.service.gl.GlMasterHistoryService;
import com.ses.service.gl.GlRevenueDateResolver;
import com.ses.service.gl.GlScopeService;
import com.ses.service.gl.GlTaxCalculator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 自動仕訳（#1570 / #1571 / #1572）の共通エンジン実装。
 *
 * <p>不変条件:
 * <ul>
 *   <li>業務更新と同一トランザクションで {@code t_gl_posting_request} を記録し、業務巻き戻し時は依頼も消える。</li>
 *   <li>実際の仕訳作成は {@code afterCommit} 後の {@code REQUIRES_NEW} で実行するため、自動仕訳の失敗で業務を止めない。</li>
 *   <li>科目不足・法人欠落・円未満・税未確認・月締め済・作業月混在は推測で埋めず、{@code STOPPED} と「止まった一覧」へ記録する。</li>
 *   <li>機能スイッチ OFF 時、および自動仕訳開始日より前の取引では何もしない。</li>
 * </ul></p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GlAutoPostingServiceImpl implements GlAutoPostingService {

    private final GeneralLedgerProperties properties;
    private final GlScopeService scopeService;
    private final GlFoundationService foundationService;
    private final GlEntryService entryService;
    private final GlRevenueDateResolver revenueDateResolver;
    private final GlMasterHistoryService historyService;
    private final GlSettingMapper settingMapper;
    private final GlAccountMapper accountMapper;
    private final GlPostingRuleMapper ruleMapper;
    private final GlPostingRequestMapper requestMapper;
    private final GlAutoJournalPendingMapper pendingMapper;
    private final GlExpenseCategoryMapper expenseCategoryMapper;
    private final InvoiceMapper invoiceMapper;
    private final InvoicePaymentMapper invoicePaymentMapper;
    private final CustomerMapper customerMapper;
    private final BpPaymentMapper bpPaymentMapper;
    private final BpCompanyMapper bpCompanyMapper;
    private final WorkRecordMapper workRecordMapper;
    private final ContractMapper contractMapper;
    private final ExpenseRequestMapper expenseRequestMapper;
    private final EngineerMapper engineerMapper;
    private final IssuerBankAccountMapper bankAccountMapper;
    private final IntegrationJobMapper integrationJobMapper;
    private final PlatformTransactionManager transactionManager;
    private final ObjectMapper objectMapper;
    private final MessageSource messageSource;
    private final Clock clock;

    private TransactionTemplate requiresNewTx() {
        TransactionTemplate tt = new TransactionTemplate(transactionManager);
        tt.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return tt;
    }

    @Override
    public Long enqueue(String tenantId, Long legalEntityId,
                        String sourceType, Long sourceId, String sourceEvent,
                        LocalDate dateHint, String payloadJson, Long actorId) {
        if (!properties.isEnabled() || tenantId == null || sourceType == null || sourceId == null || sourceEvent == null) {
            return null;
        }
        try {
            Long entityId = legalEntityId != null ? legalEntityId : resolveLegalEntityForSource(tenantId, sourceType, sourceId);
            if (entityId == null) {
                log.warn("[自動仕訳] 法人が未確定のため依頼を保留記録します: type={} id={} event={}",
                        sourceType, sourceId, sourceEvent);
                return null;
            }
            LocalDate refDate = dateHint != null ? dateHint : LocalDate.now(clock);
            if (isBeforeAutoPostingStart(tenantId, entityId, refDate)) {
                return null;
            }
            int nextSeq = requestMapper.selectMaxSeq(tenantId, sourceType, sourceId, sourceEvent) + 1;
            GlPostingRequest req = new GlPostingRequest();
            req.setTenantId(tenantId);
            req.setLegalEntityId(entityId);
            req.setSourceType(sourceType);
            req.setSourceId(sourceId);
            req.setSourceEvent(sourceEvent);
            req.setEventSeq(nextSeq);
            req.setWorkMonth(YearMonth.from(refDate).toString());
            req.setTransactionDate(dateHint);
            req.setPayloadJson(payloadJson);
            req.setStatus("PENDING");
            req.setAttemptCount(0);
            req.setCreatedBy(actorId);
            req.setCreatedAt(LocalDateTime.now(clock));
            req.setUpdatedAt(LocalDateTime.now(clock));
            try {
                requestMapper.insert(req);
            } catch (DuplicateKeyException dup) {
                return requestMapper.findIdByKey(tenantId, sourceType, sourceId, sourceEvent, nextSeq);
            }

            Long reqId = req.getId();
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        try {
                            dispatchRequest(reqId);
                        } catch (RuntimeException ex) {
                            log.warn("[自動仕訳] commit後の即時作成に失敗（スケジューラが再試行します）: reqId={} err={}",
                                    reqId, ex.getMessage());
                        }
                    }
                });
            }
            return reqId;
        } catch (RuntimeException ex) {
            // 自動仕訳の依頼作成の失敗で業務処理を絶対に失敗させない
            log.warn("[自動仕訳] 依頼登録に失敗しました（業務処理は継続）: type={} id={} event={} err={}",
                    sourceType, sourceId, sourceEvent, ex.getMessage());
            return null;
        }
    }

    @Override
    public GlPostingRequest dispatchRequest(Long requestId) {
        if (requestId == null || !properties.isEnabled()) {
            return null;
        }
        GlPostingRequest claimed = requiresNewTx().execute(st -> {
            GlPostingRequest req = requestMapper.selectByIdForUpdate(requestId);
            if (req == null) {
                return null;
            }
            if (!"PENDING".equals(req.getStatus()) && !"STOPPED".equals(req.getStatus())) {
                return null;
            }
            int attempts = (req.getAttemptCount() == null ? 0 : req.getAttemptCount()) + 1;
            requestMapper.update(null, new UpdateWrapper<GlPostingRequest>()
                    .eq("id", requestId)
                    .in("status", "PENDING", "STOPPED")
                    .set("status", "PROCESSING")
                    .set("attempt_count", attempts)
                    .set("updated_at", LocalDateTime.now(clock)));
            req.setStatus("PROCESSING");
            req.setAttemptCount(attempts);
            return req;
        });
        if (claimed == null) {
            return requestMapper.selectById(requestId);
        }

        try {
            PostOutcome outcome = requiresNewTx().execute(st -> executePosting(claimed));
            if (outcome == null) {
                outcome = PostOutcome.skipped("NO_ACTION", "仕訳作成対象なし");
            }
            PostOutcome finalOutcome = outcome;
            requiresNewTx().executeWithoutResult(st -> applyOutcome(claimed, finalOutcome));
        } catch (PostingStopException stop) {
            requiresNewTx().executeWithoutResult(st -> applyStopped(claimed, stop.code, stop.message));
        } catch (BusinessException be) {
            String msg = resolveSafeMessage(be);
            String code = be.getMessageKey() != null && !be.getMessageKey().isBlank()
                    ? be.getMessageKey() : "GL_BUSINESS_ERROR";
            requiresNewTx().executeWithoutResult(st -> applyStopped(claimed, code, msg));
        } catch (Exception ex) {
            log.warn("[自動仕訳] 仕訳作成中に予期しない例外: reqId={} type={} id={} event={} err={}",
                    claimed.getId(), claimed.getSourceType(), claimed.getSourceId(),
                    claimed.getSourceEvent(), ex.getMessage());
            requiresNewTx().executeWithoutResult(st -> applyStopped(claimed,
                    "GL_POSTING_EXCEPTION", "自動仕訳の作成に失敗しました。設定・勘定科目・締め状態を確認して再実行してください"));
        }
        return requestMapper.selectById(requestId);
    }

    @Override
    public int processPendingForTenant(String tenantId, int limit) {
        if (!properties.isEnabled()) {
            return 0;
        }
        List<GlPostingRequest> due = requestMapper.selectDuePending(
                tenantId, LocalDateTime.now(clock), Math.min(Math.max(limit, 1), 200));
        int processed = 0;
        for (GlPostingRequest req : due) {
            GlPostingRequest after = dispatchRequest(req.getId());
            if (after != null && !"PROCESSING".equals(after.getStatus())) {
                processed++;
            }
        }
        return processed;
    }

    @Override
    public PostingRequestView retryRequest(Long requestId) {
        String tenantId = scopeService.requireTenantId();
        GlPostingRequest req = requestMapper.selectById(requestId);
        if (req == null || !Objects.equals(tenantId, req.getTenantId())) {
            throw BusinessException.of(404, "error.gl.postingRequest.notFound");
        }
        scopeService.assertEntityAccess(req.getTenantId(), req.getLegalEntityId());
        GlPostingRequest after = dispatchRequest(requestId);
        return toRequestView(after == null ? req : after);
    }

    @Override
    public PostingRequestView retryPendingItem(Long pendingId) {
        String tenantId = scopeService.requireTenantId();
        GlAutoJournalPending pending = pendingMapper.selectById(pendingId);
        if (pending == null || !Objects.equals(tenantId, pending.getTenantId())) {
            throw BusinessException.of(404, "error.gl.pending.notFound");
        }
        scopeService.assertEntityAccess(pending.getTenantId(), pending.getLegalEntityId());
        if (pending.getPostingRequestId() == null) {
            throw BusinessException.of(400, "error.gl.pending.notRetryable");
        }
        return retryRequest(pending.getPostingRequestId());
    }

    @Override
    public List<PostingRequestView> listRecentRequests(Long legalEntityId, int limit) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        int capped = Math.min(Math.max(limit, 1), 500);
        return requestMapper.selectRecentByEntity(tenantId, entityId, capped)
                .stream().map(this::toRequestView).toList();
    }

    @Override
    public List<PostingRuleView> listPostingRules(Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        List<GlPostingRule> rows = ruleMapper.selectEffectiveForEntity(tenantId, entityId);
        Map<String, GlPostingRule> effective = new LinkedHashMap<>();
        for (GlPostingRule row : rows) {
            effective.putIfAbsent(row.getRuleCode(), row);
        }
        return effective.values().stream()
                .sorted(Comparator.comparingInt(r -> r.getSortOrder() == null ? 0 : r.getSortOrder()))
                .map(r -> {
                    PostingRuleView v = new PostingRuleView();
                    v.setId(r.getId());
                    v.setLegalEntityId(r.getLegalEntityId());
                    v.setRuleCode(r.getRuleCode());
                    v.setEventType(r.getEventType());
                    v.setName(r.getName());
                    v.setDebitAccountCode(r.getDebitAccountCode());
                    v.setCreditAccountCode(r.getCreditAccountCode());
                    v.setTaxCode(r.getTaxCode());
                    v.setDateBasis(r.getDateBasis());
                    v.setEnabled(r.getEnabled());
                    v.setOverridden(Objects.equals(r.getLegalEntityId(), entityId) && entityId > 0);
                    v.setVersion(r.getVersion());
                    return v;
                }).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PostingRuleView updatePostingRule(String ruleCode, PostingRuleUpdateRequest request) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(request.getLegalEntityId());
        GlPostingRule base = ruleMapper.selectExact(tenantId, 0L, ruleCode);
        GlPostingRule existing = ruleMapper.selectExact(tenantId, entityId, ruleCode);
        if (existing == null && base == null) {
            throw BusinessException.of(404, "error.gl.postingRule.notFound");
        }
        String debitCode = blankToNull(request.getDebitAccountCode());
        String creditCode = blankToNull(request.getCreditAccountCode());
        if (debitCode != null) {
            requireAccountExists(tenantId, entityId, debitCode);
        }
        if (creditCode != null) {
            requireAccountExists(tenantId, entityId, creditCode);
        }
        Long actorId = scopeService.currentUserId();
        String actorName = scopeService.currentUserName();
        if (existing == null) {
            GlPostingRule created = new GlPostingRule();
            created.setTenantId(tenantId);
            created.setLegalEntityId(entityId);
            created.setRuleCode(base.getRuleCode());
            created.setEventType(base.getEventType());
            created.setName(base.getName());
            created.setDebitAccountCode(debitCode != null ? debitCode : base.getDebitAccountCode());
            created.setCreditAccountCode(creditCode != null ? creditCode : base.getCreditAccountCode());
            created.setTaxCode(base.getTaxCode());
            created.setDateBasis(base.getDateBasis());
            created.setSortOrder(base.getSortOrder());
            created.setEnabled(1);
            created.setUpdatedBy(actorId);
            created.setVersion(0);
            ruleMapper.insert(created);
            historyService.record(tenantId, entityId, "SETTING", created.getId(), "CREATE",
                    null, created, actorId, actorName, request.getReason());
        } else {
            GlPostingRule before = copyRule(existing);
            String newDebit = debitCode != null ? debitCode : existing.getDebitAccountCode();
            String newCredit = creditCode != null ? creditCode : existing.getCreditAccountCode();
            ruleMapper.update(null, new UpdateWrapper<GlPostingRule>()
                    .eq("id", existing.getId())
                    .set("debit_account_code", newDebit)
                    .set("credit_account_code", newCredit)
                    .set("updated_by", actorId)
                    .setSql("version = version + 1"));
            existing.setDebitAccountCode(newDebit);
            existing.setCreditAccountCode(newCredit);
            historyService.record(tenantId, entityId, "SETTING", existing.getId(), "UPDATE",
                    before, existing, actorId, actorName, request.getReason());
        }
        return listPostingRules(entityId).stream()
                .filter(r -> ruleCode.equals(r.getRuleCode()))
                .findFirst().orElseThrow();
    }

    @Override
    public BackfillResult backfill(Long legalEntityId, LocalDate fromDate, LocalDate toDate) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        GlSetting setting = settingMapper.selectLatest(tenantId, entityId);
        if (setting == null) {
            throw BusinessException.of(400, "error.gl.setting.notConfigured");
        }
        LocalDate start = fromDate != null ? fromDate
                : (setting.getAutoPostingStartDate() != null ? setting.getAutoPostingStartDate() : setting.getBookkeepingStartDate());
        LocalDate end = toDate != null ? toDate : LocalDate.now(clock);
        Long actorId = scopeService.currentUserId();

        record Candidate(LocalDate sortDate, String sourceType, Long sourceId, String event) {}
        List<Candidate> candidates = new ArrayList<>();

        // 1. 確定済の通常請求書・返還請求書
        List<Invoice> invoices = invoiceMapper.selectList(new LambdaQueryWrapper<Invoice>()
                .eq(Invoice::getLegalEntityId, entityId)
                .eq(Invoice::getDeletedFlag, 0)
                .in(Invoice::getStatus, "送付済", "一部入金", "入金済", "一部返還", "返還済"));
        for (Invoice inv : invoices) {
            GlRevenueDateResolver.Resolution res = revenueDateResolver.resolveInvoiceDate(inv, tenantId);
            LocalDate d = res.ok() ? res.date() : inv.getIssuedDate();
            if (d == null || d.isBefore(start) || d.isAfter(end)) {
                continue;
            }
            if ("RETURN".equals(inv.getInvoiceType())) {
                candidates.add(new Candidate(d, SRC_INVOICE_RETURN, inv.getId(), EVT_INVOICE_RETURN_SENT));
            } else {
                candidates.add(new Candidate(d, SRC_INVOICE, inv.getId(), EVT_INVOICE_SENT));
            }
        }

        // 2. 有効な入金
        if (!invoices.isEmpty()) {
            List<Long> invIds = invoices.stream().map(Invoice::getId).toList();
            List<InvoicePayment> payments = invoicePaymentMapper.selectList(new LambdaQueryWrapper<InvoicePayment>()
                    .in(InvoicePayment::getInvoiceId, invIds)
                    .eq(InvoicePayment::getCancelledFlag, 0)
                    .ge(InvoicePayment::getPaidDate, start)
                    .le(InvoicePayment::getPaidDate, end));
            for (InvoicePayment p : payments) {
                candidates.add(new Candidate(p.getPaidDate(), SRC_INVOICE_PAYMENT, p.getId(), EVT_INVOICE_PAYMENT_RECEIVED));
            }
        }

        // 3. BP支払（計上・支払済）
        List<BpPayment> bps = bpPaymentMapper.selectList(new LambdaQueryWrapper<BpPayment>()
                .eq(BpPayment::getDeletedFlag, 0)
                .eq(BpPayment::getCompanyBearsPaymentFlag, 1));
        for (BpPayment bp : bps) {
            Long bpEntity = resolveLegalEntityForSource(tenantId, SRC_BP_PAYMENT, bp.getId());
            if (!Objects.equals(entityId, bpEntity)) {
                continue;
            }
            LocalDate accrualDate = bp.getServiceEndDate() != null ? bp.getServiceEndDate()
                    : revenueDateResolver.resolveFromWorkRecord(bp.getWorkRecordId(), tenantId);
            if (accrualDate != null && !accrualDate.isBefore(start) && !accrualDate.isAfter(end)) {
                candidates.add(new Candidate(accrualDate, SRC_BP_PAYMENT, bp.getId(), EVT_BP_ACCRUED));
            }
            if ("支払済".equals(bp.getStatus()) && bp.getPaidDate() != null
                    && !bp.getPaidDate().isBefore(start) && !bp.getPaidDate().isAfter(end)) {
                candidates.add(new Candidate(bp.getPaidDate(), SRC_BP_PAYMENT, bp.getId(), EVT_BP_PAID));
            }
        }

        // 4. 承認済以上の経費
        List<ExpenseRequest> expenses = expenseRequestMapper.selectList(new LambdaQueryWrapper<ExpenseRequest>()
                .eq(ExpenseRequest::getDeletedFlag, 0)
                .in(ExpenseRequest::getStatus, "承認済", "会計連携済", "支払済")
                .ge(ExpenseRequest::getExpenseDate, start)
                .le(ExpenseRequest::getExpenseDate, end));
        for (ExpenseRequest ex : expenses) {
            Long exEntity = resolveLegalEntityForSource(tenantId, SRC_EXPENSE_REQUEST, ex.getId());
            if (!Objects.equals(entityId, exEntity)) {
                continue;
            }
            candidates.add(new Candidate(ex.getExpenseDate(), SRC_EXPENSE_REQUEST, ex.getId(), EVT_EXPENSE_APPROVED));
            LocalDate pDate = ex.getPaidDate() != null ? ex.getPaidDate()
                    : (ex.getPaidAt() != null ? ex.getPaidAt().toLocalDate() : null);
            if ("支払済".equals(ex.getStatus()) && pDate != null && !pDate.isBefore(start) && !pDate.isAfter(end)) {
                candidates.add(new Candidate(pDate, SRC_EXPENSE_REQUEST, ex.getId(), EVT_EXPENSE_PAID));
            }
        }

        candidates.sort(Comparator.comparing(Candidate::sortDate)
                .thenComparing(Candidate::sourceType)
                .thenComparing(Candidate::sourceId));

        BackfillResult result = new BackfillResult();
        for (Candidate c : candidates) {
            // 既に仕訳作成済・待機中のイベントはスキップ（何回実行しても増えない）
            if (requestMapper.countActiveOrPosted(tenantId, c.sourceType(), c.sourceId(), c.event()) > 0) {
                result.setSkipped(result.getSkipped() + 1);
                continue;
            }
            Long reqId = enqueueDeterministic(tenantId, entityId, c.sourceType(), c.sourceId(), c.event(),
                    c.sortDate(), actorId);
            if (reqId == null) {
                result.setSkipped(result.getSkipped() + 1);
                continue;
            }
            result.setEnqueued(result.getEnqueued() + 1);
            GlPostingRequest done = dispatchRequest(reqId);
            if (done != null) {
                switch (done.getStatus()) {
                    case "POSTED" -> result.setPosted(result.getPosted() + 1);
                    case "STOPPED" -> result.setStopped(result.getStopped() + 1);
                    default -> result.setSkipped(result.getSkipped() + 1);
                }
            }
        }
        return result;
    }

    private Long enqueueDeterministic(String tenantId, Long entityId, String sourceType, Long sourceId,
                                      String sourceEvent, LocalDate dateHint, Long actorId) {
        if (isBeforeAutoPostingStart(tenantId, entityId, dateHint)) {
            return null;
        }
        GlPostingRequest existing = requestMapper.selectOne(new LambdaQueryWrapper<GlPostingRequest>()
                .eq(GlPostingRequest::getTenantId, tenantId)
                .eq(GlPostingRequest::getSourceType, sourceType)
                .eq(GlPostingRequest::getSourceId, sourceId)
                .eq(GlPostingRequest::getSourceEvent, sourceEvent)
                .eq(GlPostingRequest::getEventSeq, 1));
        if (existing != null) {
            return "STOPPED".equals(existing.getStatus()) ? existing.getId() : null;
        }
        GlPostingRequest req = new GlPostingRequest();
        req.setTenantId(tenantId);
        req.setLegalEntityId(entityId);
        req.setSourceType(sourceType);
        req.setSourceId(sourceId);
        req.setSourceEvent(sourceEvent);
        req.setEventSeq(1);
        req.setWorkMonth(YearMonth.from(dateHint).toString());
        req.setTransactionDate(dateHint);
        req.setStatus("PENDING");
        req.setAttemptCount(0);
        req.setCreatedBy(actorId);
        req.setCreatedAt(LocalDateTime.now(clock));
        req.setUpdatedAt(LocalDateTime.now(clock));
        try {
            requestMapper.insert(req);
            return req.getId();
        } catch (DuplicateKeyException dup) {
            return null;
        }
    }

    @Override
    public List<FreeeSalesDateDiffView> findFreeeSalesDateDiffs(Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        List<IntegrationJob> jobs = integrationJobMapper.selectList(new LambdaQueryWrapper<IntegrationJob>()
                .eq(IntegrationJob::getTenantId, tenantId)
                .eq(IntegrationJob::getLegalEntityId, entityId)
                .eq(IntegrationJob::getJobType, "SALES_INVOICE_SYNC")
                .eq(IntegrationJob::getStatus, "SUCCEEDED")
                .eq(IntegrationJob::getDeletedFlag, 0)
                .orderByDesc(IntegrationJob::getId));
        if (jobs == null || jobs.isEmpty()) {
            return List.of();
        }
        List<FreeeSalesDateDiffView> diffs = new ArrayList<>();
        for (IntegrationJob job : jobs) {
            Invoice inv = invoiceMapper.selectById(job.getTargetId());
            if (inv == null) {
                continue;
            }
            LocalDate sentDate = null;
            if (job.getPayloadSnapshot() != null && !job.getPayloadSnapshot().isBlank()) {
                try {
                    JsonNode node = objectMapper.readTree(job.getPayloadSnapshot());
                    if (node.hasNonNull("issueDate")) {
                        sentDate = LocalDate.parse(node.get("issueDate").asText());
                    }
                } catch (Exception ignored) {
                    continue;
                }
            }
            GlRevenueDateResolver.Resolution res = revenueDateResolver.resolveInvoiceDate(inv, tenantId);
            if (!res.ok()) {
                FreeeSalesDateDiffView v = new FreeeSalesDateDiffView();
                v.setInvoiceId(inv.getId());
                v.setInvoiceNo(inv.getInvoiceNo());
                v.setBillingMonth(inv.getBillingMonth());
                v.setExternalDealId(job.getExternalId());
                v.setSentIssueDate(sentDate);
                v.setReason(res.errorMessage());
                diffs.add(v);
                continue;
            }
            if (sentDate != null && !sentDate.equals(res.date())) {
                FreeeSalesDateDiffView v = new FreeeSalesDateDiffView();
                v.setInvoiceId(inv.getId());
                v.setInvoiceNo(inv.getInvoiceNo());
                v.setBillingMonth(inv.getBillingMonth());
                v.setExternalDealId(job.getExternalId());
                v.setSentIssueDate(sentDate);
                v.setExpectedRevenueDate(res.date());
                v.setReason("送信済みissueDateと役務提供基準の売上計上日が異なります（手動確認）");
                diffs.add(v);
            }
        }
        return diffs;
    }

    @Override
    public LocalDate resolveFreeeSalesIssueDateIfEnabled(Invoice invoice) {
        if (!properties.isEnabled() || invoice == null) {
            return null;
        }
        try {
            String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
            GlRevenueDateResolver.Resolution res = revenueDateResolver.resolveInvoiceDate(invoice, tenantId);
            return res.ok() ? res.date() : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    // ----------------------------------------------------------------
    // イベント別仕訳組み立て
    // ----------------------------------------------------------------

    private PostOutcome executePosting(GlPostingRequest req) {
        return switch (req.getSourceEvent()) {
            case EVT_INVOICE_SENT -> postInvoiceSent(req);
            case EVT_INVOICE_UNSENT -> {
                if (SRC_INVOICE_RETURN.equals(req.getSourceType())) {
                    Invoice ret = invoiceMapper.selectById(req.getSourceId());
                    Long arSourceId = (ret != null && ret.getOriginalInvoiceId() != null)
                            ? ret.getOriginalInvoiceId() : req.getSourceId();
                    yield reverseSourceEvents(req, SRC_INVOICE_RETURN, arSourceId,
                            List.of("RETURN:" + req.getSourceId()), "返還請求書の送付取り下げに伴う自動取消");
                }
                yield reverseSourceEvents(req, SRC_INVOICE, req.getSourceId(),
                        List.of(EVT_INVOICE_SENT), "請求書の送付取り下げに伴う自動取消");
            }
            case EVT_INVOICE_RETURN_SENT -> postInvoiceReturnSent(req);
            case EVT_INVOICE_PAYMENT_RECEIVED -> postInvoicePaymentReceived(req);
            case EVT_INVOICE_PAYMENT_CANCELLED -> reverseInvoicePayment(req);
            case EVT_BP_ACCRUED -> postBpAccrued(req);
            case EVT_BP_ACCRUAL_CANCELLED -> reverseSourceEvents(req, SRC_BP_PAYMENT, req.getSourceId(),
                    List.of(EVT_BP_ACCRUED), "BP実績解除・金額変更に伴う自動取消");
            case EVT_BP_PAID -> postBpPaid(req);
            case EVT_BP_PAID_CANCELLED -> reverseSourceEvents(req, SRC_BP_PAYMENT, req.getSourceId(),
                    List.of(EVT_BP_PAID), "BP支払の未払戻しに伴う自動取消");
            case EVT_EXPENSE_APPROVED -> postExpenseApproved(req);
            case EVT_EXPENSE_APPROVAL_CANCELLED -> reverseSourceEvents(req, SRC_EXPENSE_REQUEST, req.getSourceId(),
                    List.of(EVT_EXPENSE_APPROVED), "経費承認取消・差戻しに伴う自動取消");
            case EVT_EXPENSE_PAID -> postExpensePaid(req);
            case EVT_EXPENSE_PAID_CANCELLED -> reverseSourceEvents(req, SRC_EXPENSE_REQUEST, req.getSourceId(),
                    List.of(EVT_EXPENSE_PAID), "経費支払取消に伴う自動取消");
            default -> PostOutcome.skipped("UNKNOWN_EVENT", "未対応イベント: " + req.getSourceEvent());
        };
    }

    private PostOutcome postInvoiceSent(GlPostingRequest req) {
        Invoice inv = invoiceMapper.selectById(req.getSourceId());
        if (inv == null || Integer.valueOf(1).equals(inv.getDeletedFlag())) {
            return PostOutcome.skipped("INVOICE_DELETED", "請求書が削除済みのためスキップ");
        }
        if ("RETURN".equals(inv.getInvoiceType())) {
            return postInvoiceReturnSent(req);
        }
        GlRevenueDateResolver.Resolution dateRes = revenueDateResolver.resolveInvoiceDate(inv, req.getTenantId());
        if (!dateRes.ok()) {
            throw new PostingStopException(dateRes.errorCode(), dateRes.errorMessage());
        }
        LocalDate txDate = dateRes.date();
        if (isBeforeAutoPostingStart(req.getTenantId(), req.getLegalEntityId(), txDate)) {
            return PostOutcome.skipped("BEFORE_START_DATE", "自動仕訳開始日より前のためスキップ");
        }
        BigDecimal total = safe(inv.getTotal());
        requireWholeYen(total, "請求合計");
        if (total.signum() == 0) {
            return PostOutcome.skipped("ZERO_AMOUNT", "合計0円の請求書のためスキップ");
        }

        GlSetting setting = requireSetting(req.getTenantId(), req.getLegalEntityId(), txDate);
        boolean exclusive = isExclusiveAndTaxable(setting);
        Map<String, GlPostingRule> rules = loadRules(req.getTenantId(), req.getLegalEntityId());

        String arCode = ruleDebit(rules, "AR_REVENUE_10", GlDefaultAccounts.CODE_AR);
        String salesCode = ruleCredit(rules, "AR_REVENUE_10", GlDefaultAccounts.CODE_SALES);
        String outTaxCode = ruleCredit(rules, "AR_OUTPUT_TAX", GlDefaultAccounts.CODE_OUTPUT_TAX);
        GlAccount arAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), arCode, txDate);
        GlAccount salesAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), salesCode, txDate);
        GlAccount outTaxAcct = exclusive
                ? requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), outTaxCode, txDate) : null;

        Customer cust = inv.getCustomerId() == null ? null : customerMapper.selectById(inv.getCustomerId());
        Long custId = cust == null ? null : cust.getId();
        String custName = cust == null ? ("顧客 #" + inv.getCustomerId()) : cust.getCompanyName();
        String summary = "売上計上 " + nz(inv.getInvoiceNo()) + " " + custName;

        List<LineRequest> lines = new ArrayList<>();
        // 保存済みの税率別金額をそのまま使い、絶対に再計算しない（#1570）
        if (inv.getTaxable10() != null || inv.getTaxable8() != null || inv.getExemptAmount() != null) {
            BigDecimal t10 = requireWholeYen(safe(inv.getTaxable10()), "10%税抜額");
            BigDecimal tx10 = requireWholeYen(safe(inv.getTax10()), "10%消費税額");
            BigDecimal t8 = requireWholeYen(safe(inv.getTaxable8()), "8%税抜額");
            BigDecimal tx8 = requireWholeYen(safe(inv.getTax8()), "8%消費税額");
            BigDecimal ex = requireWholeYen(safe(inv.getExemptAmount()), "非課税・対象外額");
            if (exclusive) {
                addSignedLine(lines, salesAcct, "CREDIT", t10, "SALE_10", tx10, custId, custName, "売上10%");
                addSignedLine(lines, outTaxAcct, "CREDIT", tx10, "SALE_10", BigDecimal.ZERO, null, null, "仮受消費税10%");
                addSignedLine(lines, salesAcct, "CREDIT", t8, "SALE_8_REDUCED", tx8, custId, custName, "売上8%軽減");
                addSignedLine(lines, outTaxAcct, "CREDIT", tx8, "SALE_8_REDUCED", BigDecimal.ZERO, null, null, "仮受消費税8%");
                addSignedLine(lines, salesAcct, "CREDIT", ex, "NON_TAXABLE", BigDecimal.ZERO, custId, custName, "非課税・対象外");
            } else {
                addSignedLine(lines, salesAcct, "CREDIT", t10.add(tx10), "SALE_10", tx10, custId, custName, "売上10%（税込）");
                addSignedLine(lines, salesAcct, "CREDIT", t8.add(tx8), "SALE_8_REDUCED", tx8, custId, custName, "売上8%軽減（税込）");
                addSignedLine(lines, salesAcct, "CREDIT", ex, "NON_TAXABLE", BigDecimal.ZERO, custId, custName, "非課税・対象外");
            }
        } else {
            BigDecimal sub = requireWholeYen(safe(inv.getSubtotal()), "小計");
            BigDecimal tax = requireWholeYen(safe(inv.getTax()), "消費税額");
            String tc = tax.signum() == 0 ? "NON_TAXABLE" : "SALE_10";
            if (exclusive) {
                addSignedLine(lines, salesAcct, "CREDIT", sub, tc, tax, custId, custName, "売上高");
                addSignedLine(lines, outTaxAcct, "CREDIT", tax, tc, BigDecimal.ZERO, null, null, "仮受消費税等");
            } else {
                addSignedLine(lines, salesAcct, "CREDIT", sub.add(tax), tc, tax, custId, custName, "売上高（税込）");
            }
        }
        addSignedLine(lines, arAcct, "DEBIT", total, null, BigDecimal.ZERO, custId, custName, nz(inv.getInvoiceNo()));

        GlEntry entry = entryService.postAutoEntry(new GlEntryService.AutoEntryCommand(
                req.getTenantId(), req.getLegalEntityId(), txDate, "NORMAL", summary,
                SRC_INVOICE, inv.getId(), EVT_INVOICE_SENT, 0, null, lines, req.getCreatedBy(), null));
        return PostOutcome.posted(entry.getId(), txDate);
    }

    private PostOutcome postInvoiceReturnSent(GlPostingRequest req) {
        Invoice ret = invoiceMapper.selectById(req.getSourceId());
        if (ret == null || Integer.valueOf(1).equals(ret.getDeletedFlag())) {
            return PostOutcome.skipped("INVOICE_DELETED", "返還請求書が削除済みのためスキップ");
        }
        LocalDate txDate = ret.getIssuedDate();
        if (txDate == null) {
            throw new PostingStopException("RETURN_DATE_MISSING", "返還請求書の発行日が未設定です");
        }
        if (isBeforeAutoPostingStart(req.getTenantId(), req.getLegalEntityId(), txDate)) {
            return PostOutcome.skipped("BEFORE_START_DATE", "自動仕訳開始日より前のためスキップ");
        }
        BigDecimal total = safe(ret.getTotal());
        requireWholeYen(total, "返還合計");
        if (total.signum() == 0) {
            return PostOutcome.skipped("ZERO_AMOUNT", "返還合計0円のためスキップ");
        }
        // 既に同じ返還請求書に対する仕訳がある場合はスキップ
        Long arSourceId = ret.getOriginalInvoiceId() != null ? ret.getOriginalInvoiceId() : ret.getId();
        String eventKey = "RETURN:" + ret.getId();
        if (!entryService.findActiveEntryIdsBySource(
                req.getTenantId(), req.getLegalEntityId(), SRC_INVOICE_RETURN, arSourceId, List.of(eventKey)).isEmpty()) {
            return PostOutcome.skipped("ALREADY_POSTED", "この返還請求書は仕訳計上済みです");
        }

        GlSetting setting = requireSetting(req.getTenantId(), req.getLegalEntityId(), txDate);
        boolean exclusive = isExclusiveAndTaxable(setting);
        Map<String, GlPostingRule> rules = loadRules(req.getTenantId(), req.getLegalEntityId());

        String salesCode = ruleDebit(rules, "AR_RETURN_REVENUE", GlDefaultAccounts.CODE_SALES);
        String arCode = ruleCredit(rules, "AR_RETURN_REVENUE", GlDefaultAccounts.CODE_AR);
        String outTaxCode = ruleCredit(rules, "AR_OUTPUT_TAX", GlDefaultAccounts.CODE_OUTPUT_TAX);
        GlAccount salesAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), salesCode, txDate);
        GlAccount arAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), arCode, txDate);
        GlAccount outTaxAcct = exclusive
                ? requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), outTaxCode, txDate) : null;

        Customer cust = ret.getCustomerId() == null ? null : customerMapper.selectById(ret.getCustomerId());
        Long custId = cust == null ? null : cust.getId();
        String custName = cust == null ? ("顧客 #" + ret.getCustomerId()) : cust.getCompanyName();
        String summary = "売上返還 " + nz(ret.getInvoiceNo()) + " " + custName;

        // 返還請求書の金額は負額で保存されているため、反転して借方=売上高/仮受消費税、貸方=売掛金にする
        List<LineRequest> lines = new ArrayList<>();
        BigDecimal absTotal = total.abs();
        if (ret.getTaxable10() != null || ret.getTaxable8() != null || ret.getExemptAmount() != null) {
            BigDecimal t10 = requireWholeYen(safe(ret.getTaxable10()), "返還10%税抜額").negate();
            BigDecimal tx10 = requireWholeYen(safe(ret.getTax10()), "返還10%税額").negate();
            BigDecimal t8 = requireWholeYen(safe(ret.getTaxable8()), "返還8%税抜額").negate();
            BigDecimal tx8 = requireWholeYen(safe(ret.getTax8()), "返還8%税額").negate();
            BigDecimal ex = requireWholeYen(safe(ret.getExemptAmount()), "返還非課税額").negate();
            if (exclusive) {
                addSignedLine(lines, salesAcct, "DEBIT", t10, "SALE_RETURN_10", tx10, custId, custName, "売上返還10%");
                addSignedLine(lines, outTaxAcct, "DEBIT", tx10, "SALE_RETURN_10", BigDecimal.ZERO, null, null, "仮受消費税返還10%");
                addSignedLine(lines, salesAcct, "DEBIT", t8, "SALE_8_REDUCED", tx8, custId, custName, "売上返還8%軽減");
                addSignedLine(lines, outTaxAcct, "DEBIT", tx8, "SALE_8_REDUCED", BigDecimal.ZERO, null, null, "仮受消費税返還8%");
                addSignedLine(lines, salesAcct, "DEBIT", ex, "NON_TAXABLE", BigDecimal.ZERO, custId, custName, "返還非課税");
            } else {
                addSignedLine(lines, salesAcct, "DEBIT", t10.add(tx10), "SALE_RETURN_10", tx10, custId, custName, "売上返還10%（税込）");
                addSignedLine(lines, salesAcct, "DEBIT", t8.add(tx8), "SALE_8_REDUCED", tx8, custId, custName, "売上返還8%軽減（税込）");
                addSignedLine(lines, salesAcct, "DEBIT", ex, "NON_TAXABLE", BigDecimal.ZERO, custId, custName, "返還非課税");
            }
        } else {
            BigDecimal sub = requireWholeYen(safe(ret.getSubtotal()), "返還小計").negate();
            BigDecimal tax = requireWholeYen(safe(ret.getTax()), "返還税額").negate();
            if (exclusive) {
                addSignedLine(lines, salesAcct, "DEBIT", sub, "SALE_RETURN_10", tax, custId, custName, "売上返還");
                addSignedLine(lines, outTaxAcct, "DEBIT", tax, "SALE_RETURN_10", BigDecimal.ZERO, null, null, "仮受消費税返還");
            } else {
                addSignedLine(lines, salesAcct, "DEBIT", sub.add(tax), "SALE_RETURN_10", tax, custId, custName, "売上返還（税込）");
            }
        }
        addSignedLine(lines, arAcct, "CREDIT", absTotal, null, BigDecimal.ZERO, custId, custName, nz(ret.getInvoiceNo()));

        GlEntry entry = entryService.postAutoEntry(new GlEntryService.AutoEntryCommand(
                req.getTenantId(), req.getLegalEntityId(), txDate, "NORMAL", summary,
                SRC_INVOICE_RETURN, arSourceId, eventKey, 0, null, lines, req.getCreatedBy(), null));
        return PostOutcome.posted(entry.getId(), txDate);
    }

    private PostOutcome postInvoicePaymentReceived(GlPostingRequest req) {
        InvoicePayment payment = invoicePaymentMapper.selectById(req.getSourceId());
        if (payment == null || Integer.valueOf(1).equals(payment.getCancelledFlag())) {
            return PostOutcome.skipped("PAYMENT_CANCELLED", "取消済みの入金のためスキップ");
        }
        Invoice inv = invoiceMapper.selectById(payment.getInvoiceId());
        if (inv == null) {
            throw new PostingStopException("INVOICE_NOT_FOUND", "入金対象の請求書が見つかりません");
        }
        LocalDate txDate = payment.getPaidDate();
        if (txDate == null) {
            throw new PostingStopException("PAID_DATE_MISSING", "入金日が未設定です");
        }
        if (isBeforeAutoPostingStart(req.getTenantId(), req.getLegalEntityId(), txDate)) {
            return PostOutcome.skipped("BEFORE_START_DATE", "自動仕訳開始日より前のためスキップ");
        }
        String eventKey = "PAYMENT:" + payment.getId();
        if (!entryService.findActiveEntryIdsBySource(
                req.getTenantId(), req.getLegalEntityId(), SRC_INVOICE_PAYMENT, inv.getId(), List.of(eventKey)).isEmpty()) {
            return PostOutcome.skipped("ALREADY_POSTED", "この入金は仕訳計上済みです");
        }

        BigDecimal amount = requireWholeYen(safe(payment.getAmount()), "入金額");
        BigDecimal fee = requireWholeYen(safe(payment.getFee()), "振込手数料");
        BigDecimal gross = amount.add(fee);
        if (gross.signum() <= 0) {
            return PostOutcome.skipped("ZERO_AMOUNT", "入金合計0円のためスキップ");
        }

        GlSetting setting = requireSetting(req.getTenantId(), req.getLegalEntityId(), txDate);
        boolean exclusive = isExclusiveAndTaxable(setting);
        RoundingMode mode = GlTaxCalculator.parseRoundingMode(setting.getTaxRoundingMode());
        Map<String, GlPostingRule> rules = loadRules(req.getTenantId(), req.getLegalEntityId());

        String bankCode = ruleDebit(rules, "AR_PAYMENT_RECEIPT", GlDefaultAccounts.CODE_BANK);
        String arCode = ruleCredit(rules, "AR_PAYMENT_RECEIPT", GlDefaultAccounts.CODE_AR);
        GlAccount bankAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), bankCode, txDate);
        GlAccount arAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), arCode, txDate);

        BankLabel bankLabel = resolveBankLabel(req.getLegalEntityId(), payment.getBankAccountId());
        Customer cust = inv.getCustomerId() == null ? null : customerMapper.selectById(inv.getCustomerId());
        String custName = cust == null ? ("顧客 #" + inv.getCustomerId()) : cust.getCompanyName();
        String summary = "入金 " + nz(inv.getInvoiceNo()) + " " + custName;

        List<LineRequest> lines = new ArrayList<>();
        if (amount.signum() > 0) {
            lines.add(buildLine(bankAcct, "DEBIT", amount, null, BigDecimal.ZERO,
                    "BANK_ACCOUNT", bankLabel.id(), bankLabel.label(), nz(inv.getInvoiceNo()), null, null));
        }
        if (fee.signum() > 0) {
            // 初期値（#1564 要判断9）: 科目は支払手数料、消費税は対価の返還等（SALE_RETURN_10）
            String feeCode = ruleDebit(rules, "AR_PAYMENT_FEE", "6180");
            GlAccount feeAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), feeCode, txDate);
            if (exclusive) {
                GlTaxCode refundTax = foundationService.resolveTaxCode(req.getTenantId(), "SALE_RETURN_10", txDate);
                GlTaxCalculator.TaxBreakdown split = GlTaxCalculator.fromInclusive(fee, refundTax, mode);
                String outTaxCode = ruleDebit(rules, "AR_PAYMENT_FEE_TAX", GlDefaultAccounts.CODE_OUTPUT_TAX);
                GlAccount outTaxAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), outTaxCode, txDate);
                lines.add(buildLine(feeAcct, "DEBIT", split.baseAmount(), "SALE_RETURN_10", split.fullTaxAmount(),
                        "NONE", null, null, "振込手数料（対価の返還等）", null, null));
                if (split.fullTaxAmount().signum() > 0) {
                    lines.add(buildLine(outTaxAcct, "DEBIT", split.fullTaxAmount(), "SALE_RETURN_10", BigDecimal.ZERO,
                            "NONE", null, null, "仮受消費税等（振込手数料・対価の返還等）", null, null));
                }
            } else {
                String feeTax = "TAXABLE".equals(setting.getTaxPayerType()) ? "SALE_RETURN_10" : "OUT_OF_SCOPE";
                lines.add(buildLine(feeAcct, "DEBIT", fee, feeTax, BigDecimal.ZERO,
                        "NONE", null, null, "振込手数料（税込）", null, null));
            }
        }
        lines.add(buildLine(arAcct, "CREDIT", gross, null, BigDecimal.ZERO,
                "PARTNER", cust == null ? null : cust.getId(), custName, nz(inv.getInvoiceNo()), null, null));

        GlEntry entry = entryService.postAutoEntry(new GlEntryService.AutoEntryCommand(
                req.getTenantId(), req.getLegalEntityId(), txDate, "NORMAL", summary,
                SRC_INVOICE_PAYMENT, inv.getId(), eventKey, 0, null, lines, req.getCreatedBy(), null));
        return PostOutcome.posted(entry.getId(), txDate);
    }

    private PostOutcome reverseInvoicePayment(GlPostingRequest req) {
        InvoicePayment payment = invoicePaymentMapper.selectById(req.getSourceId());
        if (payment == null) {
            return PostOutcome.skipped("PAYMENT_NOT_FOUND", "取消対象の入金が見つかりません");
        }
        return reverseSourceEvents(req, SRC_INVOICE_PAYMENT, payment.getInvoiceId(),
                List.of("PAYMENT:" + payment.getId()), "入金取消に伴う自動取消");
    }

    private PostOutcome postBpAccrued(GlPostingRequest req) {
        BpPayment bp = bpPaymentMapper.selectById(req.getSourceId());
        if (bp == null || Integer.valueOf(1).equals(bp.getDeletedFlag())) {
            return PostOutcome.skipped("BP_DELETED", "BP支払が削除済みのためスキップ");
        }
        if (!Integer.valueOf(1).equals(bp.getCompanyBearsPaymentFlag())) {
            return PostOutcome.skipped("NOT_COMPANY_PAYMENT", "自社支払対象外の多段BP行のためスキップ");
        }
        if (!Integer.valueOf(1).equals(bp.getTaxConfirmedFlag())) {
            throw new PostingStopException("BP_TAX_UNCONFIRMED", "BP支払の消費税・登録有無が未確認です。BP支払一覧から税情報を確認してください");
        }
        LocalDate txDate = bp.getServiceEndDate() != null ? bp.getServiceEndDate()
                : revenueDateResolver.resolveFromWorkRecord(bp.getWorkRecordId(), req.getTenantId());
        if (txDate == null) {
            throw new PostingStopException("BP_DATE_UNRESOLVED", "BP支払の役務提供終了日を特定できません");
        }
        if (isBeforeAutoPostingStart(req.getTenantId(), req.getLegalEntityId(), txDate)) {
            return PostOutcome.skipped("BEFORE_START_DATE", "自動仕訳開始日より前のためスキップ");
        }

        if (!entryService.findActiveEntryIdsBySource(
                req.getTenantId(), req.getLegalEntityId(), SRC_BP_PAYMENT, bp.getId(), List.of(EVT_BP_ACCRUED)).isEmpty()) {
            return PostOutcome.skipped("ALREADY_POSTED", "このBP支払は既に計上済みです");
        }
        BigDecimal base = requireWholeYen(safe(bp.getAmount()), "BP税抜額");
        BigDecimal tax = requireWholeYen(safe(bp.getTaxAmount()), "BP消費税額");
        BigDecimal gross = bp.getTaxInclusiveAmount() != null ? requireWholeYen(bp.getTaxInclusiveAmount(), "BP税込額") : base.add(tax);
        if (gross.signum() <= 0) {
            return PostOutcome.skipped("ZERO_AMOUNT", "合計0円のBP支払のためスキップ");
        }

        GlSetting setting = requireSetting(req.getTenantId(), req.getLegalEntityId(), txDate);
        boolean exclusive = isExclusiveAndTaxable(setting);
        RoundingMode mode = GlTaxCalculator.parseRoundingMode(setting.getTaxRoundingMode());

        boolean registered = Integer.valueOf(1).equals(bp.getInvoiceRegisteredFlag());
        String taxCodeStr = tax.signum() == 0 ? "NON_TAXABLE"
                : (registered ? "PUR_10_INV" : "PUR_10_NO_INV");
        BigDecimal ratio = bp.getDeductibleRatio();
        if (ratio == null && tax.signum() > 0) {
            GlTaxCode resolvedTax = foundationService.resolveTaxCode(req.getTenantId(), taxCodeStr, txDate);
            ratio = resolvedTax.getDeductibleRatio();
        }
        GlBpTaxCalculator.BpTaxSplit split = GlBpTaxCalculator.split(base, tax, ratio, exclusive, mode);
        String transitionalNote = (!registered && tax.signum() > 0) ? GlBpTaxCalculator.transitionalLabel(ratio) : null;

        Map<String, GlPostingRule> rules = loadRules(req.getTenantId(), req.getLegalEntityId());
        String expCode = ruleDebit(rules, "BP_ACCRUAL_EXPENSE", GlDefaultAccounts.CODE_OUTSOURCING);
        String apCode = ruleCredit(rules, "BP_ACCRUAL_EXPENSE", GlDefaultAccounts.CODE_AP);
        GlAccount expAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), expCode, txDate);
        GlAccount apAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), apCode, txDate);

        String bpName = bp.getBpCompanyNameSnapshot() != null ? bp.getBpCompanyNameSnapshot()
                : (bp.getPayeeCompanyName() != null ? bp.getPayeeCompanyName() : "BP #" + bp.getBpCompanyId());
        String desc = transitionalNote == null ? "BP外注費" : "BP外注費（" + transitionalNote + "）";
        String summary = "外注費計上 " + bpName + (transitionalNote == null ? "" : " [" + transitionalNote + "]");

        List<LineRequest> lines = new ArrayList<>();
        lines.add(buildLine(expAcct, "DEBIT", split.expenseAmount(), taxCodeStr,
                exclusive ? split.deductibleTax() : BigDecimal.ZERO,
                "PARTNER", bp.getBpCompanyId(), bpName, desc,
                bp.getInvoiceRegNoSnapshot(), bp.getInvoiceRegisteredFlag()));
        if (exclusive && split.deductibleTax().signum() > 0) {
            String inTaxCode = ruleDebit(rules, "BP_ACCRUAL_INPUT_TAX", GlDefaultAccounts.CODE_INPUT_TAX);
            GlAccount inTaxAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), inTaxCode, txDate);
            lines.add(buildLine(inTaxAcct, "DEBIT", split.deductibleTax(), taxCodeStr, BigDecimal.ZERO,
                    "NONE", null, null, transitionalNote == null ? "仮払消費税等" : "仮払消費税等（" + transitionalNote + "）",
                    bp.getInvoiceRegNoSnapshot(), bp.getInvoiceRegisteredFlag()));
        }
        lines.add(buildLine(apAcct, "CREDIT", split.grossAmount(), null, BigDecimal.ZERO,
                "PARTNER", bp.getBpCompanyId(), bpName, "BP外注費買掛金",
                bp.getInvoiceRegNoSnapshot(), bp.getInvoiceRegisteredFlag()));

        GlEntry entry = entryService.postAutoEntry(new GlEntryService.AutoEntryCommand(
                req.getTenantId(), req.getLegalEntityId(), txDate, "NORMAL", summary,
                SRC_BP_PAYMENT, bp.getId(), EVT_BP_ACCRUED, 0, null, lines, req.getCreatedBy(), null));
        return PostOutcome.posted(entry.getId(), txDate);
    }

    private PostOutcome postBpPaid(GlPostingRequest req) {
        BpPayment bp = bpPaymentMapper.selectById(req.getSourceId());
        if (bp == null || Integer.valueOf(1).equals(bp.getDeletedFlag()) || !"支払済".equals(bp.getStatus())) {
            return PostOutcome.skipped("BP_NOT_PAID", "BP支払が支払済でないためスキップ");
        }
        if (!Integer.valueOf(1).equals(bp.getCompanyBearsPaymentFlag())) {
            return PostOutcome.skipped("NOT_COMPANY_PAYMENT", "自社支払対象外の多段BP行のためスキップ");
        }
        if (!Integer.valueOf(1).equals(bp.getTaxConfirmedFlag())) {
            throw new PostingStopException("BP_TAX_UNCONFIRMED", "BP支払の消費税・登録有無が未確認です。先に税情報を確定してください");
        }
        if (!entryService.findActiveEntryIdsBySource(
                req.getTenantId(), req.getLegalEntityId(), SRC_BP_PAYMENT, bp.getId(), List.of(EVT_BP_PAID)).isEmpty()) {
            return PostOutcome.skipped("ALREADY_POSTED", "このBP支払は仕訳計上済みです");
        }
        LocalDate txDate = bp.getPaidDate();
        if (txDate == null) {
            throw new PostingStopException("PAID_DATE_MISSING", "BP支払日が未設定です");
        }
        if (isBeforeAutoPostingStart(req.getTenantId(), req.getLegalEntityId(), txDate)) {
            return PostOutcome.skipped("BEFORE_START_DATE", "自動仕訳開始日より前のためスキップ");
        }
        BigDecimal gross = bp.getTaxInclusiveAmount() != null
                ? requireWholeYen(bp.getTaxInclusiveAmount(), "BP税込額")
                : requireWholeYen(safe(bp.getAmount()).add(safe(bp.getTaxAmount())), "BP税込額");
        BigDecimal fee = requireWholeYen(safe(bp.getBankTransferFee()), "振込手数料");
        if (gross.signum() <= 0) {
            return PostOutcome.skipped("ZERO_AMOUNT", "支払合計0円のためスキップ");
        }

        GlSetting setting = requireSetting(req.getTenantId(), req.getLegalEntityId(), txDate);
        boolean exclusive = isExclusiveAndTaxable(setting);
        RoundingMode mode = GlTaxCalculator.parseRoundingMode(setting.getTaxRoundingMode());
        Map<String, GlPostingRule> rules = loadRules(req.getTenantId(), req.getLegalEntityId());

        String apCode = ruleDebit(rules, "BP_PAYMENT_SETTLE", GlDefaultAccounts.CODE_AP);
        String bankCode = ruleCredit(rules, "BP_PAYMENT_SETTLE", GlDefaultAccounts.CODE_BANK);
        GlAccount apAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), apCode, txDate);
        GlAccount bankAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), bankCode, txDate);

        BankLabel bankLabel = resolveBankLabel(req.getLegalEntityId(), bp.getPaidBankAccountId());
        String bpName = bp.getBpCompanyNameSnapshot() != null ? bp.getBpCompanyNameSnapshot()
                : (bp.getPayeeCompanyName() != null ? bp.getPayeeCompanyName() : "BP #" + bp.getBpCompanyId());
        String summary = "BP支払 " + bpName;

        List<LineRequest> lines = new ArrayList<>();
        lines.add(buildLine(apAcct, "DEBIT", gross, null, BigDecimal.ZERO,
                "PARTNER", bp.getBpCompanyId(), bpName, "買掛金支払", null, null));
        if (fee.signum() > 0) {
            String feeCode = ruleDebit(rules, "BP_PAYMENT_FEE", "6180");
            GlAccount feeAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), feeCode, txDate);
            if (exclusive) {
                GlTaxCode purTax = foundationService.resolveTaxCode(req.getTenantId(), "PUR_10_INV", txDate);
                GlTaxCalculator.TaxBreakdown split = GlTaxCalculator.fromInclusive(fee, purTax, mode);
                String inTaxCode = ruleDebit(rules, "BP_PAYMENT_FEE_TAX", GlDefaultAccounts.CODE_INPUT_TAX);
                GlAccount inTaxAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), inTaxCode, txDate);
                lines.add(buildLine(feeAcct, "DEBIT", split.baseAmount(), "PUR_10_INV", split.fullTaxAmount(),
                        "NONE", null, null, "振込手数料（自社負担）", null, null));
                if (split.fullTaxAmount().signum() > 0) {
                    lines.add(buildLine(inTaxAcct, "DEBIT", split.fullTaxAmount(), "PUR_10_INV", BigDecimal.ZERO,
                            "NONE", null, null, "仮払消費税等（振込手数料）", null, null));
                }
            } else {
                lines.add(buildLine(feeAcct, "DEBIT", fee, "TAXABLE".equals(setting.getTaxPayerType()) ? "PUR_10_INV" : "OUT_OF_SCOPE",
                        BigDecimal.ZERO, "NONE", null, null, "振込手数料（税込）", null, null));
            }
        }
        lines.add(buildLine(bankAcct, "CREDIT", gross.add(fee), null, BigDecimal.ZERO,
                "BANK_ACCOUNT", bankLabel.id(), bankLabel.label(), "BP支払", null, null));

        GlEntry entry = entryService.postAutoEntry(new GlEntryService.AutoEntryCommand(
                req.getTenantId(), req.getLegalEntityId(), txDate, "NORMAL", summary,
                SRC_BP_PAYMENT, bp.getId(), EVT_BP_PAID, 0, null, lines, req.getCreatedBy(), null));
        return PostOutcome.posted(entry.getId(), txDate);
    }

    private PostOutcome postExpenseApproved(GlPostingRequest req) {
        ExpenseRequest ex = expenseRequestMapper.selectByIdForTenant(req.getSourceId(), req.getTenantId());
        if (ex == null || Integer.valueOf(1).equals(ex.getDeletedFlag())) {
            return PostOutcome.skipped("EXPENSE_DELETED", "経費が削除済みのためスキップ");
        }
        if (!entryService.findActiveEntryIdsBySource(
                req.getTenantId(), req.getLegalEntityId(), SRC_EXPENSE_REQUEST, ex.getId(), List.of(EVT_EXPENSE_APPROVED)).isEmpty()) {
            return PostOutcome.skipped("ALREADY_POSTED", "この経費は承認仕訳計上済みです");
        }
        LocalDate txDate = ex.getExpenseDate();
        if (txDate == null) {
            throw new PostingStopException("EXPENSE_DATE_MISSING", "経費発生日が未設定です");
        }
        if (isBeforeAutoPostingStart(req.getTenantId(), req.getLegalEntityId(), txDate)) {
            return PostOutcome.skipped("BEFORE_START_DATE", "自動仕訳開始日より前のためスキップ");
        }
        BigDecimal gross = requireWholeYen(safe(ex.getAmount()), "経費金額");
        if (gross.signum() <= 0) {
            return PostOutcome.skipped("ZERO_AMOUNT", "金額0円の経費のためスキップ");
        }

        GlSetting setting = requireSetting(req.getTenantId(), req.getLegalEntityId(), txDate);
        boolean exclusive = isExclusiveAndTaxable(setting);
        RoundingMode mode = GlTaxCalculator.parseRoundingMode(setting.getTaxRoundingMode());
        boolean smallEnabled = !Integer.valueOf(0).equals(setting.getSmallAmountExceptionEnabled());
        Map<String, GlPostingRule> rules = loadRules(req.getTenantId(), req.getLegalEntityId());

        GlExpenseCategory cat = expenseCategoryMapper.resolve(req.getTenantId(), req.getLegalEntityId(), ex.getCategory());
        String expCode = ex.getExpenseAccountCode() != null && !ex.getExpenseAccountCode().isBlank()
                ? ex.getExpenseAccountCode().trim()
                : (cat != null ? cat.getAccountCode() : ruleDebit(rules, "EXPENSE_ACCRUAL_DEBIT", "6150"));
        String apCode = ruleCredit(rules, "EXPENSE_ACCRUAL_DEBIT", GlDefaultAccounts.CODE_ACCOUNTS_PAYABLE_OTHER);
        GlAccount expAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), expCode, txDate);
        GlAccount apAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), apCode, txDate);

        String requestedTax = ex.getTaxCode() != null && !ex.getTaxCode().isBlank()
                ? ex.getTaxCode() : (cat != null ? cat.getDefaultTaxCode() : "PUR_10_INV");
        String requestedReason = ex.getLedgerOnlyReason() != null && !ex.getLedgerOnlyReason().isBlank()
                ? ex.getLedgerOnlyReason() : (cat != null ? cat.getDefaultLedgerOnlyReason() : GlExpenseTaxResolver.REASON_NONE);
        GlExpenseTaxResolver.Resolution taxRes = GlExpenseTaxResolver.resolve(
                requestedTax, requestedReason, ex.getHasInvoiceReg(), gross, txDate, smallEnabled);

        GlTaxCode resolvedTaxCode = foundationService.resolveTaxCode(req.getTenantId(), taxRes.effectiveTaxCode(), txDate);
        GlTaxCalculator.TaxBreakdown split = GlTaxCalculator.fromInclusive(gross, resolvedTaxCode, mode);
        if (ex.getTaxAmount() != null) {
            BigDecimal overrideTax = requireWholeYen(ex.getTaxAmount(), "経費税額");
            if (overrideTax.compareTo(gross) > 0) {
                throw new PostingStopException("EXPENSE_TAX_EXCEEDS_AMOUNT", "消費税額が税込金額を超えています");
            }
            BigDecimal ratio = resolvedTaxCode.getDeductibleRatio() == null ? BigDecimal.ONE : resolvedTaxCode.getDeductibleRatio();
            BigDecimal ded = ratio.compareTo(BigDecimal.ONE) >= 0 ? overrideTax
                    : (ratio.signum() <= 0 ? BigDecimal.ZERO : overrideTax.multiply(ratio).setScale(0, mode));
            BigDecimal nonDed = overrideTax.subtract(ded);
            split = new GlTaxCalculator.TaxBreakdown(gross.subtract(overrideTax), overrideTax, ded, nonDed, gross,
                    resolvedTaxCode.getTaxRate(), resolvedTaxCode.getNationalRate(), resolvedTaxCode.getLocalRate(), ratio);
        }

        Engineer eng = ex.getEngineerId() == null ? null : engineerMapper.selectById(ex.getEngineerId());
        String empName = eng == null ? ("要員 #" + ex.getEngineerId()) : eng.getFullName();
        String note = taxRes.ledgerNote() != null ? taxRes.ledgerNote()
                : GlBpTaxCalculator.transitionalLabel(split.deductibleRatio());
        String summary = "経費計上 " + nz(ex.getExpenseNo()) + " " + nz(ex.getCategory()) + " " + empName
                + (note == null ? "" : " [" + note + "]");
        String desc = (ex.getCounterpartyName() != null && !ex.getCounterpartyName().isBlank() ? ex.getCounterpartyName() + " / " : "")
                + nz(ex.getDescription()) + (note == null ? "" : "（" + note + "）");

        List<LineRequest> lines = new ArrayList<>();
        if (exclusive) {
            lines.add(buildLine(expAcct, "DEBIT", split.expenseAmount(), taxRes.effectiveTaxCode(), split.deductibleTaxAmount(),
                    "EMPLOYEE", ex.getEngineerId(), empName, desc, ex.getInvoiceRegNo(), ex.getHasInvoiceReg()));
            if (split.deductibleTaxAmount().signum() > 0) {
                String inTaxCode = ruleDebit(rules, "EXPENSE_ACCRUAL_INPUT_TAX", GlDefaultAccounts.CODE_INPUT_TAX);
                GlAccount inTaxAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), inTaxCode, txDate);
                lines.add(buildLine(inTaxAcct, "DEBIT", split.deductibleTaxAmount(), taxRes.effectiveTaxCode(), BigDecimal.ZERO,
                        "NONE", null, null, note == null ? "仮払消費税等" : "仮払消費税等（" + note + "）",
                        ex.getInvoiceRegNo(), ex.getHasInvoiceReg()));
            }
        } else {
            lines.add(buildLine(expAcct, "DEBIT", gross, taxRes.effectiveTaxCode(), BigDecimal.ZERO,
                    "EMPLOYEE", ex.getEngineerId(), empName, desc, ex.getInvoiceRegNo(), ex.getHasInvoiceReg()));
        }
        lines.add(buildLine(apAcct, "CREDIT", gross, null, BigDecimal.ZERO,
                "EMPLOYEE", ex.getEngineerId(), empName, nz(ex.getExpenseNo()), null, null));

        GlEntry entry = entryService.postAutoEntry(new GlEntryService.AutoEntryCommand(
                req.getTenantId(), req.getLegalEntityId(), txDate, "NORMAL", summary,
                SRC_EXPENSE_REQUEST, ex.getId(), EVT_EXPENSE_APPROVED, 0, null, lines, req.getCreatedBy(), null));
        return PostOutcome.posted(entry.getId(), txDate);
    }

    private PostOutcome postExpensePaid(GlPostingRequest req) {
        ExpenseRequest ex = expenseRequestMapper.selectByIdForTenant(req.getSourceId(), req.getTenantId());
        if (ex == null || Integer.valueOf(1).equals(ex.getDeletedFlag()) || !"支払済".equals(ex.getStatus())) {
            return PostOutcome.skipped("EXPENSE_NOT_PAID", "経費が支払済でないためスキップ");
        }
        if (!entryService.findActiveEntryIdsBySource(
                req.getTenantId(), req.getLegalEntityId(), SRC_EXPENSE_REQUEST, ex.getId(), List.of(EVT_EXPENSE_PAID)).isEmpty()) {
            return PostOutcome.skipped("ALREADY_POSTED", "この経費支払は仕訳計上済みです");
        }
        LocalDate txDate = ex.getPaidDate() != null ? ex.getPaidDate()
                : (ex.getPaidAt() != null ? ex.getPaidAt().toLocalDate() : null);
        if (txDate == null) {
            throw new PostingStopException("PAID_DATE_MISSING", "経費支払日が未設定です");
        }
        if (isBeforeAutoPostingStart(req.getTenantId(), req.getLegalEntityId(), txDate)) {
            return PostOutcome.skipped("BEFORE_START_DATE", "自動仕訳開始日より前のためスキップ");
        }
        BigDecimal gross = requireWholeYen(safe(ex.getAmount()), "経費金額");
        if (gross.signum() <= 0) {
            return PostOutcome.skipped("ZERO_AMOUNT", "金額0円の経費のためスキップ");
        }

        Map<String, GlPostingRule> rules = loadRules(req.getTenantId(), req.getLegalEntityId());
        String apCode = ruleDebit(rules, "EXPENSE_PAYMENT_SETTLE", GlDefaultAccounts.CODE_ACCOUNTS_PAYABLE_OTHER);
        String bankCode = ruleCredit(rules, "EXPENSE_PAYMENT_SETTLE", GlDefaultAccounts.CODE_BANK);
        GlAccount apAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), apCode, txDate);
        GlAccount bankAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), bankCode, txDate);

        Engineer eng = ex.getEngineerId() == null ? null : engineerMapper.selectById(ex.getEngineerId());
        String empName = eng == null ? ("要員 #" + ex.getEngineerId()) : eng.getFullName();
        BankLabel bankLabel = resolveBankLabel(req.getLegalEntityId(), ex.getPaidBankAccountId());
        String summary = "経費精算支払 " + nz(ex.getExpenseNo()) + " " + empName;

        List<LineRequest> lines = new ArrayList<>();
        lines.add(buildLine(apAcct, "DEBIT", gross, null, BigDecimal.ZERO,
                "EMPLOYEE", ex.getEngineerId(), empName, nz(ex.getExpenseNo()), null, null));
        lines.add(buildLine(bankAcct, "CREDIT", gross, null, BigDecimal.ZERO,
                "BANK_ACCOUNT", bankLabel.id(), bankLabel.label(), nz(ex.getExpenseNo()), null, null));

        GlEntry entry = entryService.postAutoEntry(new GlEntryService.AutoEntryCommand(
                req.getTenantId(), req.getLegalEntityId(), txDate, "NORMAL", summary,
                SRC_EXPENSE_REQUEST, ex.getId(), EVT_EXPENSE_PAID, 0, null, lines, req.getCreatedBy(), null));
        return PostOutcome.posted(entry.getId(), txDate);
    }

    private PostOutcome reverseSourceEvents(GlPostingRequest req, String sourceType, Long sourceId,
                                            List<String> sourceEvents, String reason) {
        List<Long> activeIds = entryService.findActiveEntryIdsBySource(
                req.getTenantId(), req.getLegalEntityId(), sourceType, sourceId, sourceEvents);
        if (activeIds.isEmpty()) {
            return PostOutcome.skipped("NO_ACTIVE_ENTRY", "取消対象の確定仕訳が見つかりません");
        }
        GlEntry last = null;
        for (Long entryId : activeIds) {
            last = entryService.reverseAutoEntry(req.getTenantId(), req.getLegalEntityId(), entryId,
                    sourceType, sourceId, req.getSourceEvent(),
                    req.getTransactionDate(), reason, req.getCreatedBy(), null);
        }
        return PostOutcome.posted(last.getId(), last.getTransactionDate());
    }

    // ----------------------------------------------------------------
    // 状態更新・止まった一覧連携
    // ----------------------------------------------------------------

    private void applyOutcome(GlPostingRequest req, PostOutcome outcome) {
        LocalDateTime now = LocalDateTime.now(clock);
        requestMapper.update(null, new UpdateWrapper<GlPostingRequest>()
                .eq("id", req.getId())
                .set("status", outcome.status())
                .set("entry_id", outcome.entryId())
                .set("transaction_date", outcome.txDate() != null ? outcome.txDate() : req.getTransactionDate())
                .set("work_month", outcome.txDate() != null ? YearMonth.from(outcome.txDate()).toString() : req.getWorkMonth())
                .set("reason_code", outcome.reasonCode())
                .set("reason_message", outcome.reasonMessage())
                .set("updated_at", now));
        // 対応する pending 行を RESOLVED に更新する
        pendingMapper.update(null, new UpdateWrapper<GlAutoJournalPending>()
                .eq("tenant_id", req.getTenantId())
                .eq("posting_request_id", req.getId())
                .eq("status", "PENDING")
                .set("status", "RESOLVED")
                .set("resolution_note", "POSTED".equals(outcome.status()) ? "仕訳作成により解消" : "スキップにより解消")
                .set("resolved_at", now)
                .set("resolved_by", req.getCreatedBy()));
    }

    private void applyStopped(GlPostingRequest req, String reasonCode, String reasonMessage) {
        LocalDateTime now = LocalDateTime.now(clock);
        String msg = reasonMessage == null ? reasonCode : reasonMessage;
        if (msg.length() > 500) {
            msg = msg.substring(0, 500);
        }
        requestMapper.update(null, new UpdateWrapper<GlPostingRequest>()
                .eq("id", req.getId())
                .set("status", "STOPPED")
                .set("reason_code", reasonCode)
                .set("reason_message", msg)
                .set("updated_at", now));

        GlAutoJournalPending existing = pendingMapper.selectOne(new LambdaQueryWrapper<GlAutoJournalPending>()
                .eq(GlAutoJournalPending::getTenantId, req.getTenantId())
                .eq(GlAutoJournalPending::getPostingRequestId, req.getId())
                .eq(GlAutoJournalPending::getStatus, "PENDING")
                .last("LIMIT 1"));
        if (existing != null) {
            pendingMapper.update(null, new UpdateWrapper<GlAutoJournalPending>()
                    .eq("id", existing.getId())
                    .set("reason_code", reasonCode)
                    .set("reason_message", msg));
        } else {
            GlAutoJournalPending p = new GlAutoJournalPending();
            p.setTenantId(req.getTenantId());
            p.setLegalEntityId(req.getLegalEntityId());
            p.setWorkMonth(req.getWorkMonth());
            p.setSourceType(req.getSourceType());
            p.setSourceId(req.getSourceId());
            p.setSourceEvent(req.getSourceEvent());
            p.setPostingRequestId(req.getId());
            p.setReasonCode(reasonCode);
            p.setReasonMessage(msg);
            p.setStatus("PENDING");
            p.setCreatedAt(now);
            pendingMapper.insert(p);
        }
    }

    // ----------------------------------------------------------------
    // 補助メソッド
    // ----------------------------------------------------------------

    private boolean isBeforeAutoPostingStart(String tenantId, Long entityId, LocalDate txDate) {
        GlSetting setting = settingMapper.selectLatest(tenantId, entityId);
        if (setting == null || txDate == null) {
            return false;
        }
        LocalDate start = setting.getAutoPostingStartDate() != null
                ? setting.getAutoPostingStartDate() : setting.getBookkeepingStartDate();
        return start != null && txDate.isBefore(start);
    }

    private Long resolveLegalEntityForSource(String tenantId, String sourceType, Long sourceId) {
        return switch (sourceType) {
            case SRC_INVOICE, SRC_INVOICE_RETURN -> {
                Invoice inv = invoiceMapper.selectById(sourceId);
                yield inv == null ? null : inv.getLegalEntityId();
            }
            case SRC_INVOICE_PAYMENT -> {
                InvoicePayment p = invoicePaymentMapper.selectById(sourceId);
                if (p == null) {
                    yield null;
                }
                Invoice inv = invoiceMapper.selectById(p.getInvoiceId());
                yield inv == null ? null : inv.getLegalEntityId();
            }
            case SRC_BP_PAYMENT -> {
                BpPayment bp = bpPaymentMapper.selectById(sourceId);
                if (bp == null || bp.getWorkRecordId() == null) {
                    yield null;
                }
                WorkRecord wr = workRecordMapper.selectByIdForTenant(bp.getWorkRecordId(), tenantId);
                if (wr == null || wr.getContractId() == null) {
                    yield null;
                }
                Contract c = contractMapper.selectByIdForTenant(wr.getContractId(), tenantId);
                yield c == null ? null : c.getLegalEntityId();
            }
            case SRC_EXPENSE_REQUEST -> {
                ExpenseRequest ex = expenseRequestMapper.selectByIdForTenant(sourceId, tenantId);
                if (ex == null || ex.getEngineerId() == null) {
                    yield null;
                }
                Engineer e = engineerMapper.selectByIdForTenant(ex.getEngineerId(), tenantId);
                yield e == null ? null : e.getLegalEntityId();
            }
            default -> null;
        };
    }

    private GlSetting requireSetting(String tenantId, Long entityId, LocalDate txDate) {
        GlSetting setting = settingMapper.selectEffective(tenantId, entityId, txDate);
        if (setting == null) {
            setting = settingMapper.selectLatest(tenantId, entityId);
        }
        if (setting == null) {
            throw new PostingStopException("SETTING_MISSING", "法人の会計設定が未登録です。会計設定画面から登録してください");
        }
        return setting;
    }

    private GlAccount requireActiveAccount(String tenantId, Long entityId, String code, LocalDate txDate) {
        GlAccount acct = accountMapper.selectOne(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId)
                .eq(GlAccount::getCode, code));
        if (acct == null || !Integer.valueOf(1).equals(acct.getEnabled())) {
            throw new PostingStopException("ACCOUNT_MISSING", "勘定科目 " + code + " が未登録または無効です");
        }
        if ((acct.getValidFrom() != null && txDate.isBefore(acct.getValidFrom()))
                || (acct.getValidTo() != null && txDate.isAfter(acct.getValidTo()))) {
            throw new PostingStopException("ACCOUNT_OUT_OF_PERIOD", "勘定科目 " + code + " は取引日時点で有効期間外です");
        }
        return acct;
    }

    private void requireAccountExists(String tenantId, Long entityId, String code) {
        GlAccount acct = accountMapper.selectOne(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId)
                .eq(GlAccount::getCode, code));
        if (acct == null) {
            throw BusinessException.of(400, "error.gl.account.notFound");
        }
    }

    private Map<String, GlPostingRule> loadRules(String tenantId, Long entityId) {
        List<GlPostingRule> rows = ruleMapper.selectEffectiveForEntity(tenantId, entityId);
        Map<String, GlPostingRule> map = new HashMap<>();
        for (GlPostingRule r : rows) {
            map.putIfAbsent(r.getRuleCode(), r);
        }
        return map;
    }

    private static String ruleDebit(Map<String, GlPostingRule> rules, String code, String fallback) {
        GlPostingRule r = rules.get(code);
        return (r != null && r.getDebitAccountCode() != null && !r.getDebitAccountCode().isBlank())
                ? r.getDebitAccountCode() : fallback;
    }

    private static String ruleCredit(Map<String, GlPostingRule> rules, String code, String fallback) {
        GlPostingRule r = rules.get(code);
        return (r != null && r.getCreditAccountCode() != null && !r.getCreditAccountCode().isBlank())
                ? r.getCreditAccountCode() : fallback;
    }

    private record BankLabel(Long id, String label) {}

    private BankLabel resolveBankLabel(Long entityId, Long bankAccountId) {
        IssuerBankAccount bank = null;
        if (bankAccountId != null) {
            bank = bankAccountMapper.selectById(bankAccountId);
        }
        if (bank == null && entityId != null) {
            bank = bankAccountMapper.selectOne(new LambdaQueryWrapper<IssuerBankAccount>()
                    .eq(IssuerBankAccount::getLegalEntityId, entityId)
                    .eq(IssuerBankAccount::getDefaultFlag, 1)
                    .last("LIMIT 1"));
        }
        if (bank == null) {
            return new BankLabel(null, "普通預金（既定）");
        }
        String label = nz(bank.getBankName())
                + (bank.getBranchName() == null || bank.getBranchName().isBlank() ? "" : " " + bank.getBranchName())
                + (bank.getAccountNumber() == null || bank.getAccountNumber().isBlank() ? "" : " " + bank.getAccountNumber());
        return new BankLabel(bank.getId(), label.trim());
    }

    private static boolean isExclusiveAndTaxable(GlSetting setting) {
        return "TAXABLE".equals(setting.getTaxPayerType()) && "EXCLUSIVE".equals(setting.getTaxAccountingMethod());
    }

    private static void addSignedLine(List<LineRequest> lines, GlAccount acct, String baseSide,
                                      BigDecimal signedAmount, String taxCode, BigDecimal signedTaxAmount,
                                      Long subId, String subName, String desc) {
        if (acct == null || signedAmount == null || signedAmount.signum() == 0) {
            return;
        }
        String side = signedAmount.signum() > 0 ? baseSide : ("DEBIT".equals(baseSide) ? "CREDIT" : "DEBIT");
        BigDecimal amt = signedAmount.abs();
        BigDecimal tax = signedTaxAmount == null ? BigDecimal.ZERO : signedTaxAmount.abs();
        String subType = subId != null || (subName != null && !subName.isBlank()) ? "PARTNER" : "NONE";
        lines.add(buildLine(acct, side, amt, taxCode, tax, subType, subId, subName, desc, null, null));
    }

    private static LineRequest buildLine(GlAccount acct, String side, BigDecimal amount,
                                         String taxCode, BigDecimal taxAmount,
                                         String subledgerType, Long subledgerId, String subledgerName,
                                         String description, String regNo, Integer invoiceRegistered) {
        LineRequest lr = new LineRequest();
        lr.setSide(side);
        lr.setAccountId(acct.getId());
        lr.setAmount(amount.setScale(0, RoundingMode.UNNECESSARY));
        lr.setTaxCode(taxCode);
        lr.setTaxAmount(taxAmount == null ? BigDecimal.ZERO : taxAmount.setScale(0, RoundingMode.UNNECESSARY));
        lr.setSubledgerType(subledgerType == null ? "NONE" : subledgerType);
        lr.setSubledgerId(subledgerId);
        lr.setSubledgerName(subledgerName);
        lr.setDescription(description);
        lr.setCounterpartyRegNo(regNo);
        lr.setInvoiceRegistered(invoiceRegistered);
        return lr;
    }

    private static BigDecimal requireWholeYen(BigDecimal value, String label) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        if (value.stripTrailingZeros().scale() > 0) {
            throw new PostingStopException("FRACTIONAL_YEN", label + " に1円未満の端数が含まれるため自動仕訳できません");
        }
        return value.setScale(0, RoundingMode.UNNECESSARY);
    }

    private String resolveSafeMessage(BusinessException be) {
        if (be.getMessageKey() != null && !be.getMessageKey().isBlank()) {
            try {
                return messageSource.getMessage(be.getMessageKey(), be.getArgs(), Locale.JAPANESE);
            } catch (RuntimeException ignored) {
                return be.getMessageKey();
            }
        }
        return be.getMessage() != null ? be.getMessage() : "自動仕訳を作成できませんでした";
    }

    private PostingRequestView toRequestView(GlPostingRequest r) {
        PostingRequestView v = new PostingRequestView();
        v.setId(r.getId());
        v.setLegalEntityId(r.getLegalEntityId());
        v.setSourceType(r.getSourceType());
        v.setSourceId(r.getSourceId());
        v.setSourceEvent(r.getSourceEvent());
        v.setEventSeq(r.getEventSeq());
        v.setWorkMonth(r.getWorkMonth());
        v.setTransactionDate(r.getTransactionDate());
        v.setStatus(r.getStatus());
        v.setEntryId(r.getEntryId());
        v.setReasonCode(r.getReasonCode());
        v.setReasonMessage(r.getReasonMessage());
        v.setAttemptCount(r.getAttemptCount());
        v.setCreatedAt(r.getCreatedAt());
        v.setUpdatedAt(r.getUpdatedAt());
        return v;
    }

    private static GlPostingRule copyRule(GlPostingRule s) {
        GlPostingRule c = new GlPostingRule();
        c.setId(s.getId());
        c.setTenantId(s.getTenantId());
        c.setLegalEntityId(s.getLegalEntityId());
        c.setRuleCode(s.getRuleCode());
        c.setEventType(s.getEventType());
        c.setName(s.getName());
        c.setDebitAccountCode(s.getDebitAccountCode());
        c.setCreditAccountCode(s.getCreditAccountCode());
        c.setTaxCode(s.getTaxCode());
        c.setDateBasis(s.getDateBasis());
        c.setSortOrder(s.getSortOrder());
        c.setEnabled(s.getEnabled());
        c.setVersion(s.getVersion());
        return c;
    }

    private static BigDecimal safe(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String nz(String v) {
        return v == null ? "" : v;
    }

    private static String blankToNull(String v) {
        return (v == null || v.isBlank()) ? null : v.trim();
    }

    private record PostOutcome(String status, Long entryId, LocalDate txDate, String reasonCode, String reasonMessage) {
        static PostOutcome posted(Long entryId, LocalDate txDate) {
            return new PostOutcome("POSTED", entryId, txDate, null, null);
        }

        static PostOutcome skipped(String code, String message) {
            return new PostOutcome("SKIPPED", null, null, code, message);
        }
    }

    private static class PostingStopException extends RuntimeException {
        final String code;
        final String message;

        PostingStopException(String code, String message) {
            super(message);
            this.code = code;
            this.message = message;
        }
    }
}
