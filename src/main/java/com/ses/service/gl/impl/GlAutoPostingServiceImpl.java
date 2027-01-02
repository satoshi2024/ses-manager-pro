package com.ses.service.gl.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.dto.gl.GlAutoPostingDtos.BackfillResult;
import com.ses.dto.gl.GlAutoPostingDtos.BpPaymentTaxUpdateRequest;
import com.ses.dto.gl.GlAutoPostingDtos.ExpenseAccountingConfirmRequest;
import com.ses.dto.gl.GlAutoPostingDtos.ExpenseCategorySaveRequest;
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
import com.ses.entity.InvoiceItem;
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
import com.ses.mapper.InvoiceItemMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.InvoicePaymentMapper;
import com.ses.mapper.IssuerBankAccountMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.mapper.gl.GlAccountMapper;
import com.ses.mapper.gl.GlAutoJournalPendingMapper;
import com.ses.mapper.gl.GlEntryMapper;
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
import com.ses.service.gl.GlPeriodClosingService;
import com.ses.service.gl.GlRevenueDateResolver;
import com.ses.service.gl.GlScopeService;
import com.ses.service.gl.GlTaxCalculator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.CannotCreateTransactionException;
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
 *   <li>ただし行 lock の競合（MySQL 1205・1213）は業務側へ必ず投げ直す。1213 ではサーバー側で業務トランザクション全体が
 *       既に巻き戻っており、握りつぶすと業務データが消えたまま成功を返してしまう（GL-R01）。</li>
 *   <li>同じ元データの依頼は、元データの行 lock で1件ずつ処理する。lock 順は「元データ → 期 → 月 → 番号」（GL-R02 / R03）。</li>
 *   <li>lock 待ち・接続失敗など一時的な失敗は {@code PENDING} に戻し、時間をおいて自動で再実行する（GL-R06）。</li>
 *   <li>機能スイッチ OFF 時、および自動仕訳開始日より前の取引では何もしない。</li>
 * </ul></p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GlAutoPostingServiceImpl implements GlAutoPostingService {

    /** commit 後の即時作成を同時に動かす数。DB 接続の pool（20 本）の半分より少なくする（GL-R19）。 */
    static final java.util.concurrent.Semaphore AFTER_COMMIT_SLOTS = new java.util.concurrent.Semaphore(8);

    private final GeneralLedgerProperties properties;
    private final GlScopeService scopeService;
    private final GlFoundationService foundationService;
    private final GlEntryService entryService;
    private final GlPeriodClosingService closingService;
    private final GlRevenueDateResolver revenueDateResolver;
    private final GlMasterHistoryService historyService;
    private final GlSettingMapper settingMapper;
    private final GlAccountMapper accountMapper;
    private final GlEntryMapper entryMapper;
    private final GlPostingRuleMapper ruleMapper;
    private final GlPostingRequestMapper requestMapper;
    private final GlAutoJournalPendingMapper pendingMapper;
    private final GlExpenseCategoryMapper expenseCategoryMapper;
    private final InvoiceMapper invoiceMapper;
    private final InvoiceItemMapper invoiceItemMapper;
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

    /** 税抜金額の変更は、月次締めの後は断る（#1906）。循環参照を避けるため遅延で注入する。 */
    @org.springframework.beans.factory.annotation.Autowired
    @org.springframework.context.annotation.Lazy
    private com.ses.service.MonthlyClosingService monthlyClosingService;

    /** t_bp_payment.amount DECIMAL(12,0) の上限（BpPaymentServiceImpl と同じ）。 */
    private static final BigDecimal MAX_BP_AMOUNT = new BigDecimal("999999999999");

    /** 一時的な失敗を自動でやり直す上限。超えたら止まった一覧へ出す（GL-R06）。 */
    static final int MAX_TRANSIENT_ATTEMPTS = 5;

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
            LocalDate refDate = dateHint != null ? dateHint : LocalDate.now(clock);
            // 低1: 通常請求書は発行日ではなく役務提供基準の売上計上日で開始日判定を行う
            if (SRC_INVOICE.equals(sourceType)) {
                Invoice inv = invoiceMapper.selectById(sourceId);
                if (inv != null && !"RETURN".equals(inv.getInvoiceType())) {
                    GlRevenueDateResolver.Resolution dr = revenueDateResolver.resolveInvoiceDate(inv, tenantId);
                    if (dr.ok()) {
                        refDate = dr.date();
                    }
                }
            }
            if (entityId == null) {
                // 低1: 全法人の自動仕訳開始日より前の業務データなら停止記録を作らずスキップする
                if (isBeforeAllTenantStarts(tenantId, refDate)) {
                    return null;
                }
                // 中2: 法人が未確定でも止まった依頼・止まった一覧に必ず理由を残す
                log.warn("[自動仕訳] 法人が未確定のため依頼を停止記録します: type={} id={} event={}",
                        sourceType, sourceId, sourceEvent);
                return recordStoppedOnEnqueue(tenantId, null, sourceType, sourceId, sourceEvent,
                        refDate, payloadJson, actorId, "LEGAL_ENTITY_MISSING",
                        "法人が未確定のため自動仕訳を作成できません。組織・契約の法人設定を確認してください", false);
            }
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
            req.setTransactionDate(refDate);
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
                        // GL-R19: ここでは業務側の DB 接続をまだ持ったまま、もう 1 本使う。一括処理が重なって接続が
                        // 足りなくならないよう同時の数を決め、入れなかった分はスケジューラに任せる（依頼は PENDING のまま）
                        if (!AFTER_COMMIT_SLOTS.tryAcquire()) {
                            log.info("[自動仕訳] commit後の即時作成が混んでいるため、スケジューラに任せます: reqId={}", reqId);
                            return;
                        }
                        try {
                            dispatchRequest(reqId);
                        } catch (RuntimeException ex) {
                            log.warn("[自動仕訳] commit後の即時作成に失敗（スケジューラが再試行します）: reqId={} err={}",
                                    reqId, ex.getMessage());
                        } finally {
                            AFTER_COMMIT_SLOTS.release();
                        }
                    }
                });
            }
            return reqId;
        } catch (PessimisticLockingFailureException lock) {
            // GL-R01: deadlock では業務トランザクション自体が巻き戻っている。継続すると一部だけ commit されるため必ず投げ直す
            throw lock;
        } catch (RuntimeException ex) {
            // 自動仕訳の依頼作成の失敗で業務処理を絶対に失敗させない。ただし止まった一覧へ痕跡を残す（中2）
            log.warn("[自動仕訳] 依頼登録に失敗しました（業務処理は継続）: type={} id={} event={} err={}",
                    sourceType, sourceId, sourceEvent, ex.getMessage());
            LocalDate fallbackDate = dateHint != null ? dateHint : LocalDate.now(clock);
            recordStoppedOnEnqueue(tenantId, legalEntityId, sourceType, sourceId, sourceEvent,
                    fallbackDate, payloadJson, actorId, "GL_ENQUEUE_ERROR",
                    "自動仕訳の依頼登録に失敗しました。設定・ログを確認して再実行してください", true);
            return null;
        }
    }

    private Long recordStoppedOnEnqueue(String tenantId, Long entityId, String sourceType, Long sourceId,
                                        String sourceEvent, LocalDate refDate, String payloadJson, Long actorId,
                                        String reasonCode, String reasonMessage, boolean separateTx) {
        Runnable writer = () -> {
            LocalDateTime now = LocalDateTime.now(clock);
            int nextSeq = requestMapper.selectMaxSeq(tenantId, sourceType, sourceId, sourceEvent) + 1;
            GlPostingRequest req = new GlPostingRequest();
            req.setTenantId(tenantId);
            req.setLegalEntityId(entityId);
            req.setSourceType(sourceType);
            req.setSourceId(sourceId);
            req.setSourceEvent(sourceEvent);
            req.setEventSeq(nextSeq);
            req.setWorkMonth(YearMonth.from(refDate).toString());
            req.setTransactionDate(refDate);
            req.setPayloadJson(payloadJson);
            req.setStatus("STOPPED");
            req.setReasonCode(reasonCode);
            req.setReasonMessage(reasonMessage);
            req.setAttemptCount(0);
            req.setCreatedBy(actorId);
            req.setCreatedAt(now);
            req.setUpdatedAt(now);
            requestMapper.insert(req);

            GlAutoJournalPending p = new GlAutoJournalPending();
            p.setTenantId(tenantId);
            p.setLegalEntityId(entityId);
            p.setWorkMonth(YearMonth.from(refDate).toString());
            p.setSourceType(sourceType);
            p.setSourceId(sourceId);
            p.setSourceEvent(sourceEvent);
            p.setPostingRequestId(req.getId());
            p.setReasonCode(reasonCode);
            p.setReasonMessage(reasonMessage);
            p.setStatus("PENDING");
            p.setCreatedAt(now);
            pendingMapper.insert(p);
        };
        try {
            if (separateTx && TransactionSynchronizationManager.isSynchronizationActive()) {
                // 低4: 業務トランザクションが巻き戻った時に孤立した停止依頼を残さないよう、commit 確定後にだけ別txで記録する
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        if (status == STATUS_COMMITTED) {
                            try {
                                requiresNewTx().executeWithoutResult(st -> writer.run());
                            } catch (RuntimeException secondary) {
                                log.warn("[自動仕訳] 停止記録の保存にも失敗しました（業務処理は継続）: type={} id={} event={} err={}",
                                        sourceType, sourceId, sourceEvent, secondary.getMessage());
                            }
                        }
                    }
                });
            } else if (separateTx) {
                requiresNewTx().executeWithoutResult(st -> writer.run());
            } else {
                writer.run();
            }
        } catch (PessimisticLockingFailureException lock) {
            if (!separateTx) {
                // GL-R01: 業務トランザクションの中で書いているため、巻き戻りを隠さない
                throw lock;
            }
            log.warn("[自動仕訳] 停止記録の保存がlock競合で失敗しました: type={} id={} event={}",
                    sourceType, sourceId, sourceEvent);
        } catch (RuntimeException secondary) {
            log.warn("[自動仕訳] 停止記録の保存にも失敗しました（業務処理は継続）: type={} id={} event={} err={}",
                    sourceType, sourceId, sourceEvent, secondary.getMessage());
        }
        return null;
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
            Long origEntity = req.getLegalEntityId();
            Long resolvedEntity = origEntity;
            if (resolvedEntity == null) {
                resolvedEntity = resolveLegalEntityForSource(req.getTenantId(), req.getSourceType(), req.getSourceId());
            }
            requestMapper.update(null, new UpdateWrapper<GlPostingRequest>()
                    .eq("id", requestId)
                    .in("status", "PENDING", "STOPPED")
                    .set("status", "PROCESSING")
                    .set(resolvedEntity != null, "legal_entity_id", resolvedEntity)
                    .set("attempt_count", attempts)
                    .set("next_attempt_at", null)
                    .set("updated_at", LocalDateTime.now(clock)));
            // 低1: 法人が確定して再処理した時は pending 行の法人IDも更新する
            if (origEntity == null && resolvedEntity != null) {
                pendingMapper.update(null, new UpdateWrapper<GlAutoJournalPending>()
                        .eq("tenant_id", req.getTenantId())
                        .eq("posting_request_id", requestId)
                        .isNull("legal_entity_id")
                        .set("legal_entity_id", resolvedEntity));
            }
            req.setLegalEntityId(resolvedEntity);
            req.setStatus("PROCESSING");
            req.setAttemptCount(attempts);
            return req;
        });
        if (claimed == null) {
            return requestMapper.selectById(requestId);
        }
        if (claimed.getLegalEntityId() == null) {
            requiresNewTx().executeWithoutResult(st -> applyStopped(claimed, "LEGAL_ENTITY_MISSING",
                    "法人が未確定のため自動仕訳を作成できません。組織・契約の法人設定を確認してください"));
            return requestMapper.selectById(requestId);
        }

        try {
            PostOutcome outcome = requiresNewTx().execute(st -> executePosting(claimed));
            if (outcome == null) {
                outcome = PostOutcome.skipped("NO_ACTION", "仕訳作成対象なし");
            }
            PostOutcome finalOutcome = outcome;
            requiresNewTx().executeWithoutResult(st -> applyOutcome(claimed, finalOutcome));
        } catch (PostingDeferException defer) {
            requiresNewTx().executeWithoutResult(st -> applyRetryLater(claimed, defer.code, defer.message, false));
        } catch (PostingStopException stop) {
            requiresNewTx().executeWithoutResult(st -> applyStopped(claimed, stop.code, stop.message));
        } catch (BusinessException be) {
            String msg = resolveSafeMessage(be);
            String code = be.getMessageKey() != null && !be.getMessageKey().isBlank()
                    ? be.getMessageKey() : "GL_BUSINESS_ERROR";
            requiresNewTx().executeWithoutResult(st -> applyStopped(claimed, code, msg));
        } catch (TransientDataAccessException | DataAccessResourceFailureException
                 | CannotCreateTransactionException transientEx) {
            log.warn("[自動仕訳] 一時的な失敗のため後で再実行します: reqId={} attempt={} exceptionClass={}",
                    claimed.getId(), claimed.getAttemptCount(), transientEx.getClass().getSimpleName());
            requiresNewTx().executeWithoutResult(st -> applyRetryLater(claimed, "GL_TRANSIENT_FAILURE",
                    "ほかの処理と重なったため自動仕訳を作成できませんでした", true));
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
        LocalDateTime now = LocalDateTime.now(clock);
        // 中1: 処理途中でプロセスが停止して残った PROCESSING 行（15分以上更新なし）を PENDING へ戻す
        int recovered = requestMapper.recoverStaleProcessing(tenantId, now.minusMinutes(15), now);
        if (recovered > 0) {
            log.warn("[自動仕訳] 滞留していた PROCESSING 依頼を PENDING へ復旧しました: tenant={} count={}", tenantId, recovered);
        }
        List<GlPostingRequest> due = requestMapper.selectDuePending(
                tenantId, now, Math.min(Math.max(limit, 1), 200));
        int processed = 0;
        for (GlPostingRequest req : due) {
            GlPostingRequest after;
            try {
                after = dispatchRequest(req.getId());
            } catch (TransientDataAccessException ex) {
                // 1件のlock競合で残りの依頼を止めない。依頼は PENDING のまま（または滞留復旧）で次回拾う
                log.warn("[自動仕訳] 依頼の取得がlock競合で失敗しました（次回再試行）: reqId={}", req.getId());
                continue;
            }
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
        if (req.getLegalEntityId() == null) {
            if (!scopeService.isAdmin()) {
                throw BusinessException.of(403, "LEGAL_ENTITY_MISMATCH");
            }
        } else {
            scopeService.assertEntityAccess(req.getTenantId(), req.getLegalEntityId());
        }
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
        if (pending.getLegalEntityId() == null) {
            if (!scopeService.isAdmin()) {
                throw BusinessException.of(403, "LEGAL_ENTITY_MISMATCH");
            }
        } else {
            scopeService.assertEntityAccess(pending.getTenantId(), pending.getLegalEntityId());
        }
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
        List<GlPostingRequest> rows = scopeService.isAdmin()
                ? requestMapper.selectRecentByEntityIncludingUnassigned(tenantId, entityId, capped)
                : requestMapper.selectRecentByEntity(tenantId, entityId, capped);
        return rows.stream().map(this::toRequestView).toList();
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
        // 空欄を「変更なし」と読み替えて成功にすると、消したつもりの科目が残ったまま保存済みに見える（#1828）。
        if (debitCode == null || creditCode == null) {
            throw BusinessException.of(400, "error.gl.postingRule.accountRequired");
        }
        requireUsableAccount(tenantId, entityId, debitCode);
        requireUsableAccount(tenantId, entityId, creditCode);
        Long actorId = scopeService.currentUserId();
        String actorName = scopeService.currentUserName();
        if (existing == null) {
            GlPostingRule created = new GlPostingRule();
            created.setTenantId(tenantId);
            created.setLegalEntityId(entityId);
            created.setRuleCode(base.getRuleCode());
            created.setEventType(base.getEventType());
            created.setName(base.getName());
            created.setDebitAccountCode(debitCode);
            created.setCreditAccountCode(creditCode);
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
            ruleMapper.update(null, new UpdateWrapper<GlPostingRule>()
                    .eq("id", existing.getId())
                    .set("debit_account_code", debitCode)
                    .set("credit_account_code", creditCode)
                    .set("updated_by", actorId)
                    .setSql("version = version + 1"));
            existing.setDebitAccountCode(debitCode);
            existing.setCreditAccountCode(creditCode);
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

        // 2. 有効な入金（中1: 一部振替残額行 R は、元行 P の有効仕訳が未分割の全額を覆っている時だけ除外する）
        if (!invoices.isEmpty()) {
            List<Long> invIds = invoices.stream().map(Invoice::getId).toList();
            List<InvoicePayment> payments = invoicePaymentMapper.selectList(new LambdaQueryWrapper<InvoicePayment>()
                    .in(InvoicePayment::getInvoiceId, invIds)
                    .eq(InvoicePayment::getCancelledFlag, 0)
                    .ge(InvoicePayment::getPaidDate, start)
                    .le(InvoicePayment::getPaidDate, end));
            for (InvoicePayment p : payments) {
                if (p.getTransferSourcePaymentId() != null && isRemainderCoveredBySourcePaymentEntry(tenantId, entityId, p.getTransferSourcePaymentId())) {
                    continue;
                }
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
            if ("STOPPED".equals(existing.getStatus())) {
                return existing.getId();
            }
            // 低1: 開始日の変更前に BEFORE_START_DATE でスキップされた行は再評価できるようにする
            if ("SKIPPED".equals(existing.getStatus()) && "BEFORE_START_DATE".equals(existing.getReasonCode())) {
                requestMapper.update(null, new UpdateWrapper<GlPostingRequest>()
                        .eq("id", existing.getId())
                        .eq("status", "SKIPPED")
                        .set("status", "PENDING")
                        .set("transaction_date", dateHint)
                        .set("work_month", YearMonth.from(dateHint).toString())
                        .set("reason_code", null)
                        .set("reason_message", null)
                        .set("updated_at", LocalDateTime.now(clock)));
                return existing.getId();
            }
            return null;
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

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BpPayment updateBpPaymentTax(Long id, BpPaymentTaxUpdateRequest req) {
        String tenantId = scopeService.requireTenantId();
        // #1906: 税抜金額を変える時は月次締めも確かめる。lock はほかの金額変更と同じく「月次締め → BP支払」の順に取る。
        // この後 lock するまでに金額が変わった時は、版が合わず 409 になる。
        assertMonthOpenForAmountChange(id, req, tenantId);
        // 中5: tenant境界をSQL条件に付け、勤務実績・契約・法人が解決できない場合は404にする
        BpPayment bp = bpPaymentMapper.selectByIdForTenantForUpdate(id, tenantId);
        if (bp == null) {
            throw BusinessException.of(404, "error.bpPayment.notFound");
        }
        WorkRecord wr = bp.getWorkRecordId() == null ? null : workRecordMapper.selectByIdForTenant(bp.getWorkRecordId(), tenantId);
        Contract c = (wr == null || wr.getContractId() == null) ? null : contractMapper.selectByIdForTenant(wr.getContractId(), tenantId);
        if (wr == null || c == null || c.getLegalEntityId() == null) {
            throw BusinessException.of(404, "error.bpPayment.notFound");
        }
        Long entityId = scopeService.requireLegalEntityAccess(c.getLegalEntityId());

        // 中4: 支払済のBP支払は税情報のみ変更して買掛金を残さないよう拒否する
        if ("支払済".equals(bp.getStatus())) {
            throw BusinessException.of(409, "error.gl.bp.alreadyPaid");
        }
        // #1902: 画面を開いた後にほかの人が直していれば、上書きせず知らせる。同じ保存の 2 回目は、そのまま通す。
        if (!Objects.equals(req.getVersion(), bp.getVersion())) {
            if (isSameAsSaved(bp, req)) {
                return bp;
            }
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        // #1906: 原価を税込で入れた行は、税抜金額をここで直す。直さないと、税込の金額へさらに税を足して freee へ送る。
        boolean amountChanged = isAmountChanged(bp, req);
        if (amountChanged && (req.getAmount().signum() <= 0 || req.getAmount().compareTo(MAX_BP_AMOUNT) > 0
                || req.getAmount().stripTrailingZeros().scale() > 0)) {
            throw BusinessException.of(400, "error.bpPayment.amountInvalid");
        }
        // 低4: 振込元口座が指定された場合は法人の所属を検証し、未指定時は既存値を維持する
        Long nextBankAccountId = bp.getPaidBankAccountId();
        if (req.getPaidBankAccountId() != null) {
            IssuerBankAccount ba = bankAccountMapper.selectById(req.getPaidBankAccountId());
            if (ba == null || !Objects.equals(entityId, ba.getLegalEntityId())) {
                throw BusinessException.of(400, "error.gl.bankAccount.invalid");
            }
            nextBankAccountId = ba.getId();
        }

        // #1857: 税の入力が前と同じなら、手数料と振込元の口座だけを保存する。
        // 取引先マスタは登録番号を 1 組しか持たず、判定し直すと過去の登録の控えと仕訳が付け替わってしまう。
        boolean recheckRegistration = Boolean.TRUE.equals(req.getRecheckRegistration());
        if (!recheckRegistration && isTaxInputUnchanged(bp, req)) {
            BigDecimal feeOnly = req.getBankTransferFee() != null
                    ? req.getBankTransferFee().setScale(0, RoundingMode.DOWN) : bp.getBankTransferFee();
            bpPaymentMapper.update(null, new UpdateWrapper<BpPayment>()
                    .eq("id", id)
                    .set("paid_bank_account_id", nextBankAccountId)
                    .set("bank_transfer_fee", feeOnly == null ? BigDecimal.ZERO : feeOnly)
                    .setSql("version = version + 1"));
            return bpPaymentMapper.selectByIdForTenant(id, tenantId);
        }

        LocalDate serviceEndDate = req.getServiceEndDate() != null ? req.getServiceEndDate()
                : (bp.getServiceEndDate() != null ? bp.getServiceEndDate()
                : revenueDateResolver.resolveFromWorkRecord(bp.getWorkRecordId(), tenantId));
        if (serviceEndDate == null) {
            throw BusinessException.of(400, "error.gl.bp.serviceEndDateRequired");
        }
        // 中3: 旧仕訳の取引日と新役務提供終了日の両方で会計の月が未締めか確認する
        List<Long> activeAccruals = entryService.findActiveEntryIdsBySource(
                tenantId, entityId, SRC_BP_PAYMENT, id, List.of(EVT_BP_ACCRUED));
        // GL-R23: 月の行は、いつも古い月から順に lock する
        java.util.TreeMap<YearMonth, LocalDate> months = new java.util.TreeMap<>();
        months.put(YearMonth.from(serviceEndDate), serviceEndDate);
        for (Long entryId : activeAccruals) {
            GlEntry oldEntry = entryMapper.selectById(entryId);
            if (oldEntry != null && oldEntry.getTransactionDate() != null) {
                months.putIfAbsent(YearMonth.from(oldEntry.getTransactionDate()), oldEntry.getTransactionDate());
            }
        }
        months.values().forEach(d -> closingService.assertMonthOpenIfEnabled(tenantId, entityId, d));

        GlSetting setting = settingMapper.selectEffective(tenantId, entityId, serviceEndDate);
        if (setting == null) {
            setting = settingMapper.selectLatest(tenantId, entityId);
        }
        RoundingMode mode = GlTaxCalculator.parseRoundingMode(setting == null ? null : setting.getTaxRoundingMode());

        BigDecimal base = amountChanged ? req.getAmount()
                : (bp.getAmount() == null ? BigDecimal.ZERO : bp.getAmount());
        BigDecimal rate = req.getTaxRate() != null ? req.getTaxRate() : new BigDecimal("0.1000");
        BigDecimal taxAmt = req.getTaxAmount() != null
                ? req.getTaxAmount().setScale(0, mode)
                : base.multiply(rate).setScale(0, mode);
        // 税率と税額の明らかな矛盾（税率10%・税額0円、税率0%・税額あり等）は
        // 保存させない。freee送信・プレビューと同じ判定（PR #1607 中3）。
        if (com.ses.service.accounting.BpPurchaseAmountResolver.hasTaxRateAmountContradiction(base, rate, taxAmt)) {
            throw BusinessException.of(400, "error.gl.bp.taxRateAmountMismatch");
        }
        BigDecimal gross = base.add(taxAmt);

        BpCompany company = bp.getBpCompanyId() == null ? null : bpCompanyMapper.selectById(bp.getBpCompanyId());
        // #1857: 一度確認した登録の有無と番号の控えは、役務提供終了日が同じなら引き継ぐ。
        // 取引先マスタの今の登録で見直すのは、人が明示した時（recheckRegistration）だけ。
        boolean keepRegistration = !recheckRegistration
                && Integer.valueOf(1).equals(bp.getTaxConfirmedFlag())
                && bp.getInvoiceRegisteredFlag() != null
                && serviceEndDate.equals(bp.getServiceEndDate());
        boolean registered = keepRegistration ? Integer.valueOf(1).equals(bp.getInvoiceRegisteredFlag())
                : GlBpTaxCalculator.isInvoiceRegisteredAsOf(company, serviceEndDate);
        String regNoSnapshot = keepRegistration ? bp.getInvoiceRegNoSnapshot()
                : (company == null ? null : company.getInvoiceRegistrationNumber());
        BigDecimal deductibleRatio = BigDecimal.ONE;
        if (taxAmt.signum() > 0 && !registered) {
            GlTaxCode tc = foundationService.resolveTaxCode(tenantId, "PUR_10_NO_INV", serviceEndDate);
            deductibleRatio = tc.getDeductibleRatio();
        }
        int companyBears = req.getCompanyBearsPayment() != null
                ? (Boolean.TRUE.equals(req.getCompanyBearsPayment()) ? 1 : 0)
                : (bp.getCompanyBearsPaymentFlag() != null ? bp.getCompanyBearsPaymentFlag() : 1);
        BigDecimal fee = req.getBankTransferFee() != null ? req.getBankTransferFee().setScale(0, RoundingMode.DOWN)
                : (bp.getBankTransferFee() != null ? bp.getBankTransferFee() : BigDecimal.ZERO);

        bpPaymentMapper.update(null, new UpdateWrapper<BpPayment>()
                .eq("id", id)
                .set(amountChanged, "amount", base)
                .set("tax_rate", rate)
                .set("tax_amount", taxAmt)
                .set("tax_inclusive_amount", gross)
                .set("tax_confirmed_flag", 1)
                .set("tax_amount_from_invoice", Boolean.TRUE.equals(req.getTaxAmountFromInvoice()) ? 1 : 0)
                .set("service_end_date", serviceEndDate)
                .set("invoice_reg_no_snapshot", regNoSnapshot)
                .set("invoice_registered_flag", registered ? 1 : 0)
                .set("deductible_ratio", deductibleRatio)
                .set("transitional_measure_flag", (!registered && taxAmt.signum() > 0) ? 1 : 0)
                .set("company_bears_payment_flag", companyBears)
                .set("paid_bank_account_id", nextBankAccountId)
                .set("bank_transfer_fee", fee)
                .setSql("version = version + 1"));

        // 中3: 取消と再計上を1つの原子依頼 EVT_BP_ACCRUAL_REPLACE にまとめる
        if (companyBears == 1) {
            enqueue(tenantId, entityId, SRC_BP_PAYMENT, id, EVT_BP_ACCRUAL_REPLACE,
                    serviceEndDate, null, scopeService.currentUserId());
        } else {
            enqueue(tenantId, entityId, SRC_BP_PAYMENT, id, EVT_BP_ACCRUAL_CANCELLED,
                    serviceEndDate, null, scopeService.currentUserId());
        }
        return bpPaymentMapper.selectByIdForTenant(id, tenantId);
    }

    /** 手数料と振込元の口座も含めて、今回の入力が保存済みの値と全て同じか（#1902）。登録の見直しを求めた保存は含めない。 */
    private static boolean isSameAsSaved(BpPayment bp, BpPaymentTaxUpdateRequest req) {
        BigDecimal savedFee = bp.getBankTransferFee() == null ? BigDecimal.ZERO : bp.getBankTransferFee();
        return !Boolean.TRUE.equals(req.getRecheckRegistration()) && isTaxInputUnchanged(bp, req)
                && (req.getPaidBankAccountId() == null || req.getPaidBankAccountId().equals(bp.getPaidBankAccountId()))
                && (req.getBankTransferFee() == null
                || req.getBankTransferFee().setScale(0, RoundingMode.DOWN).compareTo(savedFee) == 0);
    }

    private void assertMonthOpenForAmountChange(Long id, BpPaymentTaxUpdateRequest req, String tenantId) {
        BpPayment current = req.getAmount() == null ? null : bpPaymentMapper.selectByIdForTenant(id, tenantId);
        if (current == null || !isAmountChanged(current, req) || current.getWorkRecordId() == null) {
            return;
        }
        WorkRecord wr = workRecordMapper.selectByIdForTenant(current.getWorkRecordId(), tenantId);
        if (wr != null && wr.getWorkMonth() != null) {
            monthlyClosingService.assertOpenForUpdate(tenantId, wr.getWorkMonth());
        }
    }

    /** 税抜金額が送られ、今の金額と違うか（#1906）。 */
    private static boolean isAmountChanged(BpPayment bp, BpPaymentTaxUpdateRequest req) {
        return req.getAmount() != null
                && (bp.getAmount() == null || req.getAmount().compareTo(bp.getAmount()) != 0);
    }

    /**
     * 税の確認が済んでいて、今回の入力（税抜金額・役務提供終了日・税率・税額・請求書の税額か・自社負担）が保存済みの値と同じか（#1857）。
     * 省略された項目は「変えない」とみなす。金額が変わって税込額が合わなくなった行は、もう一度計算する。
     */
    private static boolean isTaxInputUnchanged(BpPayment bp, BpPaymentTaxUpdateRequest req) {
        if (isAmountChanged(bp, req) || !Integer.valueOf(1).equals(bp.getTaxConfirmedFlag())
                || bp.getTaxRate() == null || bp.getTaxAmount() == null || bp.getServiceEndDate() == null) {
            return false;
        }
        BigDecimal base = bp.getAmount() == null ? BigDecimal.ZERO : bp.getAmount();
        boolean fromInvoice = Integer.valueOf(1).equals(bp.getTaxAmountFromInvoice());
        boolean companyBears = !Integer.valueOf(0).equals(bp.getCompanyBearsPaymentFlag());
        return (req.getServiceEndDate() == null || req.getServiceEndDate().equals(bp.getServiceEndDate()))
                && req.getTaxRate() != null && req.getTaxRate().compareTo(bp.getTaxRate()) == 0
                && req.getTaxAmount() != null && req.getTaxAmount().compareTo(bp.getTaxAmount()) == 0
                && Boolean.TRUE.equals(req.getTaxAmountFromInvoice()) == fromInvoice
                && (req.getCompanyBearsPayment() == null || req.getCompanyBearsPayment() == companyBears)
                && bp.getTaxInclusiveAmount() != null
                && base.add(bp.getTaxAmount()).compareTo(bp.getTaxInclusiveAmount()) == 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public GlExpenseCategory createExpenseCategory(ExpenseCategorySaveRequest req) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(req.getLegalEntityId());
        if (req.getCategoryCode() == null || req.getCategoryCode().isBlank()
                || req.getAccountCode() == null || req.getAccountCode().isBlank()) {
            throw BusinessException.of(400, "error.common.invalidParameter");
        }
        GlExpenseCategory cat = new GlExpenseCategory();
        cat.setTenantId(tenantId);
        cat.setLegalEntityId(entityId);
        cat.setCategoryCode(req.getCategoryCode().trim());
        cat.setName(req.getName() == null || req.getName().isBlank() ? req.getCategoryCode().trim() : req.getName().trim());
        cat.setAccountCode(req.getAccountCode().trim());
        cat.setDefaultTaxCode(req.getDefaultTaxCode());
        cat.setDefaultLedgerOnlyReason(req.getDefaultLedgerOnlyReason());
        cat.setRequiresAccountSelection(req.getRequiresAccountSelection() == null ? 0 : req.getRequiresAccountSelection());
        cat.setSortOrder(req.getSortOrder() == null ? 100 : req.getSortOrder());
        cat.setEnabled(req.getEnabled() == null ? 1 : req.getEnabled());
        expenseCategoryMapper.insert(cat);
        return cat;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExpenseRequest confirmExpenseAccounting(Long id, ExpenseAccountingConfirmRequest req) {
        String tenantId = scopeService.requireTenantId();
        ExpenseRequest ex = expenseRequestMapper.selectByIdForUpdateForTenant(id, tenantId);
        if (ex == null) {
            throw BusinessException.of(404, "error.expense.notFound");
        }
        Engineer eng = ex.getEngineerId() == null ? null : engineerMapper.selectByIdForTenant(ex.getEngineerId(), tenantId);
        // 中5: 要員・法人が解決できない場合は404にし、nullを requireLegalEntityAccess に渡さない
        if (eng == null || eng.getLegalEntityId() == null) {
            throw BusinessException.of(404, "error.expense.notFound");
        }
        Long entityId = scopeService.requireLegalEntityAccess(eng.getLegalEntityId());

        // 中7: 支払済は変更不可、計上済みがある場合は締め確認のうえで原子的に取消＋再計上する
        if ("支払済".equals(ex.getStatus())) {
            throw BusinessException.of(409, "error.gl.expense.alreadyPaid");
        }
        List<Long> activeEntries = entryService.findActiveEntryIdsBySource(
                tenantId, entityId, SRC_EXPENSE_REQUEST, id, List.of(EVT_EXPENSE_APPROVED));
        if (!activeEntries.isEmpty() || "承認済".equals(ex.getStatus()) || "会計連携済".equals(ex.getStatus())) {
            closingService.assertMonthOpenIfEnabled(tenantId, entityId, ex.getExpenseDate());
        }

        // #1662: 申請中（承認前・未計上）の会計専用項目（確定科目・税区分・税額・
        // 帳簿のみ特例・取引先・登録番号）の保存でversionを進めると、承認engineの
        // 対象version検証に当たって「承認対象が変更されたため適用されませんでした」
        // 競合になり、経理が会計欄を直すたび再申請が要ってしまう。金額・科目・内容
        // など申請内容はこの経路では変わらず、仕訳は承認時に最新値で生成されるため、
        // 申請中だけversionを据え置いて競合対象外にする。申請内容の変更（本人編集・
        // 領収書差替）は従来どおりversionを進め、競合として止まる。
        // 承認済・計上済みは従来どおりversionを進める（差替依頼と楽観ロックのため）。
        boolean preApproval = "申請中".equals(ex.getStatus()) && activeEntries.isEmpty();
        UpdateWrapper<ExpenseRequest> update = new UpdateWrapper<ExpenseRequest>()
                .eq("id", id)
                .set("expense_account_code", blankToNull(req.getExpenseAccountCode()))
                .set("tax_code", blankToNull(req.getTaxCode()))
                .set("tax_amount", req.getTaxAmount())
                .set("ledger_only_reason", blankToNull(req.getLedgerOnlyReason()))
                .set(req.getCounterpartyName() != null, "counterparty_name", blankToNull(req.getCounterpartyName()))
                .set(req.getInvoiceRegNo() != null, "invoice_reg_no", blankToNull(req.getInvoiceRegNo()))
                .set(req.getHasInvoiceReg() != null, "has_invoice_reg", req.getHasInvoiceReg());
        if (!preApproval) {
            update.setSql("version = version + 1");
        }
        expenseRequestMapper.update(null, update);

        if (!activeEntries.isEmpty()) {
            enqueue(tenantId, entityId, SRC_EXPENSE_REQUEST, id, EVT_EXPENSE_APPROVAL_REPLACE,
                    ex.getExpenseDate(), null, scopeService.currentUserId());
        }
        return expenseRequestMapper.selectByIdForTenant(id, tenantId);
    }

    // ----------------------------------------------------------------
    // イベント別仕訳組み立て
    // ----------------------------------------------------------------

    private PostOutcome executePosting(GlPostingRequest req) {
        // GL-R02: 必ず最初の文を元データの行 lock にする。普通の SELECT を先に置くと、待っている間の commit が見えなくなる
        lockSource(req);
        // 高2: 入金振替（source_event = "XFER:<paymentId>:<oldInvoiceId>"）
        if (SRC_INVOICE_PAYMENT_TRANSFER.equals(req.getSourceType())
                || (req.getSourceEvent() != null && req.getSourceEvent().startsWith("XFER:"))) {
            return postInvoicePaymentTransferred(req);
        }
        return switch (req.getSourceEvent()) {
            case EVT_INVOICE_SENT -> postInvoiceSent(req);
            case EVT_INVOICE_UNSENT -> {
                // 低2: 既に再送付済みの請求書に対して古い取消依頼が再実行されても有効な売上を取り消さない
                Invoice currentInv = invoiceMapper.selectById(req.getSourceId());
                // #1781: 送付の事実は sent_at にある。入金済などの状態は、未送付に戻した後の入金でも付くため、再送付の証拠にしない
                if (currentInv != null && (currentInv.getSentAt() != null || "送付済".equals(currentInv.getStatus()))) {
                    yield PostOutcome.skipped("INVOICE_RESENT", "請求書が再送付済みのため古い取消依頼をスキップ");
                }
                if (SRC_INVOICE_RETURN.equals(req.getSourceType())) {
                    invalidateStaleSentRequests(req, SRC_INVOICE_RETURN, EVT_INVOICE_RETURN_SENT);
                    Long arSourceId = (currentInv != null && currentInv.getOriginalInvoiceId() != null)
                            ? currentInv.getOriginalInvoiceId() : req.getSourceId();
                    yield reverseSourceEvents(req, SRC_INVOICE_RETURN, arSourceId,
                            List.of("RETURN:" + req.getSourceId()), List.of(EVT_INVOICE_RETURN_SENT), "返還請求書の送付取り下げに伴う自動取消");
                }
                invalidateStaleSentRequests(req, SRC_INVOICE, EVT_INVOICE_SENT);
                yield reverseSourceEvents(req, SRC_INVOICE, req.getSourceId(),
                        List.of(EVT_INVOICE_SENT), List.of(EVT_INVOICE_SENT), "請求書の送付取り下げに伴う自動取消");
            }
            case EVT_INVOICE_RETURN_SENT -> postInvoiceReturnSent(req);
            case EVT_INVOICE_PAYMENT_RECEIVED -> postInvoicePaymentReceived(req);
            case EVT_INVOICE_PAYMENT_CANCELLED -> reverseInvoicePayment(req);
            case EVT_BP_ACCRUED -> postBpAccrued(req);
            case EVT_BP_ACCRUAL_CANCELLED -> cancelSourceEvents(req, SRC_BP_PAYMENT,
                    List.of(EVT_BP_ACCRUED, EVT_BP_ACCRUAL_REPLACE), EVT_BP_ACCRUED, "BP実績解除・金額変更に伴う自動取消");
            case EVT_BP_ACCRUAL_REPLACE -> replaceBpAccrual(req);
            case EVT_BP_PAID -> postBpPaid(req);
            case EVT_BP_PAID_CANCELLED -> cancelSourceEvents(req, SRC_BP_PAYMENT,
                    List.of(EVT_BP_PAID), EVT_BP_PAID, "BP支払の未払戻しに伴う自動取消");
            case EVT_EXPENSE_APPROVED -> postExpenseApproved(req);
            case EVT_EXPENSE_APPROVAL_CANCELLED -> cancelSourceEvents(req, SRC_EXPENSE_REQUEST,
                    List.of(EVT_EXPENSE_APPROVED, EVT_EXPENSE_APPROVAL_REPLACE), EVT_EXPENSE_APPROVED, "経費承認取消・差戻しに伴う自動取消");
            case EVT_EXPENSE_APPROVAL_REPLACE -> replaceExpenseApproval(req);
            case EVT_EXPENSE_PAID -> postExpensePaid(req);
            case EVT_EXPENSE_PAID_CANCELLED -> cancelSourceEvents(req, SRC_EXPENSE_REQUEST,
                    List.of(EVT_EXPENSE_PAID), EVT_EXPENSE_PAID, "経費支払取消に伴う自動取消");
            default -> PostOutcome.skipped("UNKNOWN_EVENT", "未対応イベント: " + req.getSourceEvent());
        };
    }

    /**
     * 元データの行を {@code FOR UPDATE} で取り、同じ元データに対する別の依頼を直列にする（GL-R02 / GL-R03）。
     * 論理削除された行でも取消の依頼は動くため、削除フラグでは絞らない。
     */
    private void lockSource(GlPostingRequest req) {
        switch (req.getSourceType()) {
            case SRC_INVOICE, SRC_INVOICE_RETURN -> requestMapper.lockInvoiceSource(req.getSourceId());
            case SRC_INVOICE_PAYMENT -> requestMapper.lockInvoicePaymentSource(req.getSourceId());
            case SRC_INVOICE_PAYMENT_TRANSFER -> transferPaymentIds(req).stream().sorted()
                    .forEach(requestMapper::lockInvoicePaymentSource);
            case SRC_BP_PAYMENT -> requestMapper.lockBpPaymentSource(req.getSourceId());
            case SRC_EXPENSE_REQUEST -> requestMapper.lockExpenseSource(req.getSourceId());
            default -> { }
        }
    }

    /** 入金振替の依頼が扱う入金行（振替した行と、一部振替の残額の行）。 */
    private Set<Long> transferPaymentIds(GlPostingRequest req) {
        Set<Long> ids = new java.util.TreeSet<>();
        if (req.getPayloadJson() == null || req.getPayloadJson().isBlank()) {
            return ids;
        }
        try {
            JsonNode node = objectMapper.readTree(req.getPayloadJson());
            for (String field : List.of("paymentId", "remainderPaymentId")) {
                long id = node.path(field).asLong(0);
                if (id > 0) {
                    ids.add(id);
                }
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
            // 読めない内容は後段で INVALID_PAYLOAD として止める
        }
        return ids;
    }

    /**
     * 取り消す仕訳がまだ無くても、先に始まった計上の依頼が処理中なら後でやり直す（GL-R03）。
     * 計上側が元データの lock を取る前に取消が動いた場合に、取消だけが SKIPPED で終わるのを防ぐ。
     */
    private void deferIfOlderPostingInProgress(GlPostingRequest req, String sourceType, List<String> events) {
        if (requestMapper.countOlderProcessing(req.getTenantId(), sourceType, req.getSourceId(), events, req.getId()) > 0) {
            throw new PostingDeferException("SOURCE_IN_PROGRESS", "同じ元データの計上処理が終わるのを待っています");
        }
    }

    /** 高3 / 低2: 送付取り下げ時に、この取消依頼より古い未解消の送付依頼・止まった一覧だけを無効化する。 */
    private void invalidateStaleSentRequests(GlPostingRequest req, String sourceType, String sentEvent) {
        List<GlPostingRequest> stale = requestMapper.selectList(new LambdaQueryWrapper<GlPostingRequest>()
                .eq(GlPostingRequest::getTenantId, req.getTenantId())
                .eq(GlPostingRequest::getSourceType, sourceType)
                .eq(GlPostingRequest::getSourceId, req.getSourceId())
                .eq(GlPostingRequest::getSourceEvent, sentEvent)
                .in(GlPostingRequest::getStatus, "PENDING", "STOPPED")
                .lt(GlPostingRequest::getId, req.getId()));
        if (stale == null || stale.isEmpty()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        for (GlPostingRequest old : stale) {
            requestMapper.update(null, new UpdateWrapper<GlPostingRequest>()
                    .eq("id", old.getId())
                    .in("status", "PENDING", "STOPPED")
                    .set("status", "SKIPPED")
                    .set("reason_code", "UNSENT_CANCELLED")
                    .set("reason_message", "送付取り下げにより無効化")
                    .set("updated_at", now));
            pendingMapper.update(null, new UpdateWrapper<GlAutoJournalPending>()
                    .eq("tenant_id", req.getTenantId())
                    .eq("posting_request_id", old.getId())
                    .eq("status", "PENDING")
                    .set("status", "RESOLVED")
                    .set("resolution_note", "送付取り下げにより無効化")
                    .set("resolved_at", now)
                    .set("resolved_by", req.getCreatedBy()));
        }
    }

    /** 差替成功後に、同じ元データに対する古い未解消の計上/差替依頼を無効化する（中2）。 */
    private void invalidateOlderRequests(GlPostingRequest req, String sourceType, List<String> events, String note) {
        List<GlPostingRequest> stale = requestMapper.selectList(new LambdaQueryWrapper<GlPostingRequest>()
                .eq(GlPostingRequest::getTenantId, req.getTenantId())
                .eq(GlPostingRequest::getSourceType, sourceType)
                .eq(GlPostingRequest::getSourceId, req.getSourceId())
                .in(GlPostingRequest::getSourceEvent, events)
                .in(GlPostingRequest::getStatus, "PENDING", "STOPPED")
                .lt(GlPostingRequest::getId, req.getId()));
        if (stale == null || stale.isEmpty()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        for (GlPostingRequest old : stale) {
            requestMapper.update(null, new UpdateWrapper<GlPostingRequest>()
                    .eq("id", old.getId())
                    .in("status", "PENDING", "STOPPED")
                    .set("status", "SKIPPED")
                    .set("reason_code", "SUPERSEDED")
                    .set("reason_message", note)
                    .set("updated_at", now));
            pendingMapper.update(null, new UpdateWrapper<GlAutoJournalPending>()
                    .eq("tenant_id", req.getTenantId())
                    .eq("posting_request_id", old.getId())
                    .eq("status", "PENDING")
                    .set("status", "RESOLVED")
                    .set("resolution_note", note)
                    .set("resolved_at", now)
                    .set("resolved_by", req.getCreatedBy()));
        }
    }

    private PostOutcome postInvoiceSent(GlPostingRequest req) {
        Invoice inv = invoiceMapper.selectById(req.getSourceId());
        if (inv == null || Integer.valueOf(1).equals(inv.getDeletedFlag())) {
            return PostOutcome.skipped("INVOICE_DELETED", "請求書が削除済みのためスキップ");
        }
        // 高3: 送付済以上の状態でない請求書、または既に計上済みの請求書は二重計上しない
        if (!Set.of("送付済", "一部入金", "入金済", "一部返還", "返還済").contains(nz(inv.getStatus()))) {
            return PostOutcome.skipped("INVOICE_NOT_SENT", "請求書が送付済でないためスキップ");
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
        // 高3 / 低1(回3): 既に計上済みの場合は通常 ALREADY_POSTED で止める。
        // ただし、未解消の「未送付に戻す」取消依頼が残っていて金額または計上日が変わっている再送付時のみ原子的に差し替える。
        List<Long> activeSentIds = entryService.findActiveEntryIdsBySource(
                req.getTenantId(), req.getLegalEntityId(), SRC_INVOICE, inv.getId(), List.of(EVT_INVOICE_SENT));
        boolean replacedFromPendingUnsent = false;
        if (!activeSentIds.isEmpty()) {
            long pendingUnsentCount = requestMapper.selectCount(new LambdaQueryWrapper<GlPostingRequest>()
                    .eq(GlPostingRequest::getTenantId, req.getTenantId())
                    .eq(GlPostingRequest::getSourceType, SRC_INVOICE)
                    .eq(GlPostingRequest::getSourceId, inv.getId())
                    .eq(GlPostingRequest::getSourceEvent, EVT_INVOICE_UNSENT)
                    .in(GlPostingRequest::getStatus, "PENDING", "PROCESSING", "STOPPED")
                    .lt(GlPostingRequest::getId, req.getId()));
            if (pendingUnsentCount == 0) {
                return PostOutcome.skipped("ALREADY_POSTED", "この請求書は仕訳計上済みです");
            }
            GlEntry existingEntry = entryMapper.selectById(activeSentIds.get(0));
            if (existingEntry != null
                    && safe(existingEntry.getTotalDebit()).compareTo(total) == 0
                    && Objects.equals(existingEntry.getTransactionDate(), txDate)) {
                invalidateOlderRequests(req, SRC_INVOICE, List.of(EVT_INVOICE_UNSENT),
                        "同一内容で再送付済みのため古い取消依頼を解消");
                return PostOutcome.skipped("ALREADY_POSTED", "この請求書は仕訳計上済みです");
            }
            for (Long oldEntryId : activeSentIds) {
                GlEntry orig = entryMapper.selectById(oldEntryId);
                LocalDate revDate = orig != null ? orig.getTransactionDate() : txDate;
                entryService.reverseAutoEntry(req.getTenantId(), req.getLegalEntityId(), oldEntryId,
                        SRC_INVOICE, inv.getId(), EVT_INVOICE_UNSENT,
                        revDate, "再送付に伴う旧売上仕訳の自動差替", req.getCreatedBy(), null);
            }
            replacedFromPendingUnsent = true;
        }
        if (total.signum() == 0) {
            if (replacedFromPendingUnsent) {
                invalidateOlderRequests(req, SRC_INVOICE, List.of(EVT_INVOICE_UNSENT),
                        "再送付時の金額変更（0円）に伴う差替完了により解消");
            }
            return PostOutcome.skipped("ZERO_AMOUNT", "合計0円の請求書のためスキップ");
        }

        GlSetting setting = requireSetting(req.getTenantId(), req.getLegalEntityId(), txDate);
        boolean exclusive = isExclusiveAndTaxable(setting);
        Map<String, GlPostingRule> rules = loadRules(req.getTenantId(), req.getLegalEntityId());

        String arCode = ruleDebit(rules, "AR_REVENUE_10", GlDefaultAccounts.CODE_AR);
        String salesCode10 = ruleCredit(rules, "AR_REVENUE_10", GlDefaultAccounts.CODE_SALES);
        String salesCode8 = ruleCredit(rules, "AR_REVENUE_8", salesCode10);
        String salesCodeExempt = ruleCredit(rules, "AR_REVENUE_EXEMPT", salesCode10);
        String outTaxCode = ruleCredit(rules, "AR_OUTPUT_TAX", GlDefaultAccounts.CODE_OUTPUT_TAX);
        GlAccount arAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), arCode, txDate);
        GlAccount salesAcct10 = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), salesCode10, txDate);
        GlAccount outTaxAcct = exclusive
                ? requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), outTaxCode, txDate) : null;

        Customer cust = inv.getCustomerId() == null ? null : customerMapper.selectById(inv.getCustomerId());
        Long custId = cust == null ? null : cust.getId();
        String custName = cust == null ? ("顧客 #" + inv.getCustomerId()) : cust.getCompanyName();
        String summary = "売上計上 " + nz(inv.getInvoiceNo()) + " " + custName;

        List<LineRequest> lines = new ArrayList<>();
        // 保存済みの税率別金額をそのまま使い、絶対に再計算しない（#1570）。8%・非課税はそれぞれの規則科目を使う（低3）
        if (inv.getTaxable10() != null || inv.getTaxable8() != null || inv.getExemptAmount() != null) {
            BigDecimal t10 = requireWholeYen(safe(inv.getTaxable10()), "10%税抜額");
            BigDecimal tx10 = requireWholeYen(safe(inv.getTax10()), "10%消費税額");
            BigDecimal t8 = requireWholeYen(safe(inv.getTaxable8()), "8%税抜額");
            BigDecimal tx8 = requireWholeYen(safe(inv.getTax8()), "8%消費税額");
            BigDecimal ex = requireWholeYen(safe(inv.getExemptAmount()), "対象外・非課税額");
            // #1682: exempt_amount は対象外（不課税）と非課税の合計。課税売上割合の
            // 分母に入るのは非課税売上だけなので、明細税区分で分けて計上する。
            ExemptSplit split = splitExemptAmount(inv.getId(), ex);
            GlAccount salesAcct8 = (t8.signum() != 0 || tx8.signum() != 0)
                    ? (salesCode8.equals(salesCode10) ? salesAcct10 : requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), salesCode8, txDate))
                    : salesAcct10;
            GlAccount salesAcctEx = (split.outOfScope().signum() != 0 || split.nonTaxable().signum() != 0)
                    ? (salesCodeExempt.equals(salesCode10) ? salesAcct10 : requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), salesCodeExempt, txDate))
                    : salesAcct10;
            if (exclusive) {
                addSignedLine(lines, salesAcct10, "CREDIT", t10, "SALE_10", tx10, custId, custName, "売上10%");
                addSignedLine(lines, outTaxAcct, "CREDIT", tx10, "SALE_10", BigDecimal.ZERO, null, null, "仮受消費税10%");
                addSignedLine(lines, salesAcct8, "CREDIT", t8, "SALE_8_REDUCED", tx8, custId, custName, "売上8%軽減");
                addSignedLine(lines, outTaxAcct, "CREDIT", tx8, "SALE_8_REDUCED", BigDecimal.ZERO, null, null, "仮受消費税8%");
                addSignedLine(lines, salesAcctEx, "CREDIT", split.outOfScope(), "OUT_OF_SCOPE", BigDecimal.ZERO, custId, custName, "対象外（不課税）");
                addSignedLine(lines, salesAcctEx, "CREDIT", split.nonTaxable(), "NON_TAXABLE", BigDecimal.ZERO, custId, custName, "非課税");
            } else {
                addSignedLine(lines, salesAcct10, "CREDIT", t10.add(tx10), "SALE_10", tx10, custId, custName, "売上10%（税込）");
                addSignedLine(lines, salesAcct8, "CREDIT", t8.add(tx8), "SALE_8_REDUCED", tx8, custId, custName, "売上8%軽減（税込）");
                addSignedLine(lines, salesAcctEx, "CREDIT", split.outOfScope(), "OUT_OF_SCOPE", BigDecimal.ZERO, custId, custName, "対象外（不課税）");
                addSignedLine(lines, salesAcctEx, "CREDIT", split.nonTaxable(), "NON_TAXABLE", BigDecimal.ZERO, custId, custName, "非課税");
            }
        } else {
            BigDecimal sub = requireWholeYen(safe(inv.getSubtotal()), "小計");
            BigDecimal tax = requireWholeYen(safe(inv.getTax()), "消費税額");
            String tc = tax.signum() == 0 ? "NON_TAXABLE" : "SALE_10";
            GlAccount salesAcct = tax.signum() == 0 && !salesCodeExempt.equals(salesCode10)
                    ? requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), salesCodeExempt, txDate) : salesAcct10;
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
        if (replacedFromPendingUnsent) {
            invalidateOlderRequests(req, SRC_INVOICE, List.of(EVT_INVOICE_UNSENT),
                    "再送付時の自動差替完了により古い取消依頼を解消");
        }
        return PostOutcome.posted(entry.getId(), txDate);
    }

    private PostOutcome postInvoiceReturnSent(GlPostingRequest req) {
        Invoice ret = invoiceMapper.selectById(req.getSourceId());
        if (ret == null || Integer.valueOf(1).equals(ret.getDeletedFlag())) {
            return PostOutcome.skipped("INVOICE_DELETED", "返還請求書が削除済みのためスキップ");
        }
        if (!Set.of("送付済", "一部入金", "入金済", "一部返還", "返還済").contains(nz(ret.getStatus()))) {
            return PostOutcome.skipped("INVOICE_NOT_SENT", "返還請求書が送付済でないためスキップ");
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
            // #1682: 返還も原請求書と同じく対象外（不課税）と非課税を分ける。
            // 明細税区分は原明細から複製されているため、保存符号（負額）のまま照合してから反転する。
            ExemptSplit split = splitExemptAmount(ret.getId(),
                    requireWholeYen(safe(ret.getExemptAmount()), "返還対象外・非課税額"));
            if (exclusive) {
                addSignedLine(lines, salesAcct, "DEBIT", t10, "SALE_RETURN_10", tx10, custId, custName, "売上返還10%");
                addSignedLine(lines, outTaxAcct, "DEBIT", tx10, "SALE_RETURN_10", BigDecimal.ZERO, null, null, "仮受消費税返還10%");
                addSignedLine(lines, salesAcct, "DEBIT", t8, "SALE_RETURN_8", tx8, custId, custName, "売上返還8%軽減");
                addSignedLine(lines, outTaxAcct, "DEBIT", tx8, "SALE_RETURN_8", BigDecimal.ZERO, null, null, "仮受消費税返還8%");
                addSignedLine(lines, salesAcct, "DEBIT", split.outOfScope().negate(), "OUT_OF_SCOPE", BigDecimal.ZERO, custId, custName, "返還対象外（不課税）");
                addSignedLine(lines, salesAcct, "DEBIT", split.nonTaxable().negate(), "NON_TAXABLE", BigDecimal.ZERO, custId, custName, "返還非課税");
            } else {
                addSignedLine(lines, salesAcct, "DEBIT", t10.add(tx10), "SALE_RETURN_10", tx10, custId, custName, "売上返還10%（税込）");
                addSignedLine(lines, salesAcct, "DEBIT", t8.add(tx8), "SALE_RETURN_8", tx8, custId, custName, "売上返還8%軽減（税込）");
                addSignedLine(lines, salesAcct, "DEBIT", split.outOfScope().negate(), "OUT_OF_SCOPE", BigDecimal.ZERO, custId, custName, "返還対象外（不課税）");
                addSignedLine(lines, salesAcct, "DEBIT", split.nonTaxable().negate(), "NON_TAXABLE", BigDecimal.ZERO, custId, custName, "返還非課税");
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
        // 高2: 振替後は payment.invoice_id が変わるため source_id 非依存で既存仕訳を探す
        if (!entryService.findActiveEntriesBySourceEvent(
                req.getTenantId(), req.getLegalEntityId(), SRC_INVOICE_PAYMENT, eventKey).isEmpty()) {
            return PostOutcome.skipped("ALREADY_POSTED", "この入金は仕訳計上済みです");
        }

        BigDecimal amount = requireWholeYen(safe(payment.getAmount()), "入金額");
        BigDecimal fee = requireWholeYen(safe(payment.getFee()), "振込手数料");
        if (amount.add(fee).signum() <= 0) {
            return PostOutcome.skipped("ZERO_AMOUNT", "入金合計0円のためスキップ");
        }
        GlEntry entry = buildAndPostPaymentEntry(req, payment.getId(), inv, amount, fee,
                payment.getBankAccountId(), txDate, "入金 ");
        return PostOutcome.posted(entry.getId(), txDate);
    }

    private GlEntry buildAndPostPaymentEntry(GlPostingRequest req, long paymentId, Invoice inv,
                                             BigDecimal amount, BigDecimal fee, Long bankAccountId,
                                             LocalDate txDate, String summaryPrefix) {
        BigDecimal gross = amount.add(fee);
        GlSetting setting = requireSetting(req.getTenantId(), req.getLegalEntityId(), txDate);
        boolean exclusive = isExclusiveAndTaxable(setting);
        RoundingMode mode = GlTaxCalculator.parseRoundingMode(setting.getTaxRoundingMode());
        Map<String, GlPostingRule> rules = loadRules(req.getTenantId(), req.getLegalEntityId());

        String bankCode = ruleDebit(rules, "AR_PAYMENT_RECEIPT", GlDefaultAccounts.CODE_BANK);
        String arCode = ruleCredit(rules, "AR_PAYMENT_RECEIPT", GlDefaultAccounts.CODE_AR);
        GlAccount bankAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), bankCode, txDate);
        GlAccount arAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), arCode, txDate);

        BankLabel bankLabel = resolveBankLabel(req.getLegalEntityId(), bankAccountId);
        Customer cust = inv.getCustomerId() == null ? null : customerMapper.selectById(inv.getCustomerId());
        String custName = cust == null ? ("顧客 #" + inv.getCustomerId()) : cust.getCompanyName();
        String summary = summaryPrefix + nz(inv.getInvoiceNo()) + " " + custName;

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

        return entryService.postAutoEntry(new GlEntryService.AutoEntryCommand(
                req.getTenantId(), req.getLegalEntityId(), txDate, "NORMAL", summary,
                SRC_INVOICE_PAYMENT, inv.getId(), "PAYMENT:" + paymentId, 0, null, lines, req.getCreatedBy(), null));
    }

    /** 高2 / 中1: 全額振替は売掛金移動仕訳、一部振替は元仕訳を取り消して P と R の2仕訳へ原子的に分割再計上する。 */
    private PostOutcome postInvoicePaymentTransferred(GlPostingRequest req) {
        if (req.getPayloadJson() == null || req.getPayloadJson().isBlank()) {
            return PostOutcome.skipped("INVALID_PAYLOAD", "振替情報が不足しているためスキップ");
        }
        JsonNode node;
        try {
            node = objectMapper.readTree(req.getPayloadJson());
        } catch (Exception ex) {
            throw new PostingStopException("INVALID_PAYLOAD", "振替情報の解析に失敗しました");
        }
        long paymentId = node.path("paymentId").asLong(0);
        long oldInvoiceId = node.path("oldInvoiceId").asLong(0);
        long newInvoiceId = node.path("newInvoiceId").asLong(0);
        BigDecimal amount = requireWholeYen(new BigDecimal(node.path("amount").asText("0")), "入金振替額");
        boolean isPartial = node.path("isPartial").asBoolean(false);
        long remainderPaymentId = node.hasNonNull("remainderPaymentId") ? node.path("remainderPaymentId").asLong(0) : 0;
        String dateStr = node.path("transferDate").asText("");
        LocalDate txDate = !dateStr.isBlank() ? LocalDate.parse(dateStr) : req.getTransactionDate();
        if (paymentId <= 0 || oldInvoiceId <= 0 || newInvoiceId <= 0 || amount.signum() <= 0 || txDate == null) {
            return PostOutcome.skipped("INVALID_PAYLOAD", "振替対象が不正のためスキップ");
        }
        if (isBeforeAutoPostingStart(req.getTenantId(), req.getLegalEntityId(), txDate)) {
            return PostOutcome.skipped("BEFORE_START_DATE", "自動仕訳開始日より前のためスキップ");
        }
        if (!entryService.findActiveEntriesBySourceEvent(
                req.getTenantId(), req.getLegalEntityId(), SRC_INVOICE_PAYMENT_TRANSFER, req.getSourceEvent()).isEmpty()) {
            return PostOutcome.skipped("ALREADY_POSTED", "この入金振替は仕訳計上済みです");
        }
        assertNoUnresolvedPriorSplit(req, paymentId);
        // 元の入金仕訳が存在しない（開始日前など）場合は振替仕訳・分割仕訳を作らない
        List<GlEntry> origPayments = entryService.findActiveEntriesBySourceEvent(
                req.getTenantId(), req.getLegalEntityId(), SRC_INVOICE_PAYMENT, "PAYMENT:" + paymentId);
        if (origPayments.isEmpty()) {
            return PostOutcome.skipped("NO_ACTIVE_PAYMENT_ENTRY", "振替元の入金仕訳が存在しないためスキップ");
        }

        Invoice oldInv = invoiceMapper.selectById(oldInvoiceId);
        Invoice newInv = invoiceMapper.selectById(newInvoiceId);

        // 中1: 一部振替は元仕訳を取消し、新請求書側の P と原請求書側の R の2仕訳へ原子的に分割再計上する
        if (isPartial && remainderPaymentId > 0) {
            if (!entryService.findActiveEntriesBySourceEvent(
                    req.getTenantId(), req.getLegalEntityId(), SRC_INVOICE_PAYMENT, "PAYMENT:" + remainderPaymentId).isEmpty()) {
                return PostOutcome.skipped("ALREADY_SPLIT", "この一部振替は既に分割計上済みです");
            }
            if (oldInv == null || newInv == null) {
                throw new PostingStopException("INVOICE_NOT_FOUND", "一部振替の元または先請求書が見つかりません");
            }
            BigDecimal movedAmount = node.hasNonNull("movedAmount")
                    ? requireWholeYen(new BigDecimal(node.path("movedAmount").asText("0")), "振替入金額")
                    : amount;
            BigDecimal movedFee = node.hasNonNull("movedFee")
                    ? requireWholeYen(new BigDecimal(node.path("movedFee").asText("0")), "振替振込手数料")
                    : BigDecimal.ZERO;
            BigDecimal remAmount;
            BigDecimal remFee;
            Long bankAccountId = node.hasNonNull("bankAccountId") ? node.path("bankAccountId").asLong() : null;
            if (node.hasNonNull("remAmount")) {
                remAmount = requireWholeYen(new BigDecimal(node.path("remAmount").asText("0")), "残額入金額");
                remFee = node.hasNonNull("remFee")
                        ? requireWholeYen(new BigDecimal(node.path("remFee").asText("0")), "残額振込手数料")
                        : BigDecimal.ZERO;
            } else {
                InvoicePayment remRow = invoicePaymentMapper.selectById(remainderPaymentId);
                if (remRow == null) {
                    throw new PostingStopException("PAYMENT_NOT_FOUND", "一部振替の残額入金行が見つかりません");
                }
                remAmount = requireWholeYen(safe(remRow.getAmount()), "残額入金額");
                remFee = requireWholeYen(safe(remRow.getFee()), "残額振込手数料");
                if (bankAccountId == null) {
                    bankAccountId = remRow.getBankAccountId();
                }
            }
            LocalDate splitDate = origPayments.get(0).getTransactionDate();
            for (GlEntry orig : origPayments) {
                entryService.reverseAutoEntry(req.getTenantId(), req.getLegalEntityId(), orig.getId(),
                        orig.getSourceType(), orig.getSourceId(), "SPLIT:" + paymentId,
                        orig.getTransactionDate(), "一部入金振替に伴う分割再計上（元仕訳取消）", req.getCreatedBy(), null);
            }
            // 中1(回3): 先に全額振替があった場合は旧 XFER:P: 仕訳も同時に取り消し、分割後の残高ズレを防ぐ
            List<GlEntry> origXfers = entryService.findActiveEntriesBySourceEventPrefix(
                    req.getTenantId(), req.getLegalEntityId(), SRC_INVOICE_PAYMENT_TRANSFER, "XFER:" + paymentId + ":");
            for (GlEntry origXfer : origXfers) {
                entryService.reverseAutoEntry(req.getTenantId(), req.getLegalEntityId(), origXfer.getId(),
                        origXfer.getSourceType(), origXfer.getSourceId(), "SPLIT:" + paymentId,
                        origXfer.getTransactionDate(), "一部入金振替に伴う分割再計上（旧振替仕訳取消）", req.getCreatedBy(), null);
            }
            GlEntry movedEntry = null;
            if (movedAmount.add(movedFee).signum() > 0) {
                movedEntry = buildAndPostPaymentEntry(req, paymentId, newInv, movedAmount, movedFee,
                        bankAccountId, splitDate, "入金（一部振替） ");
            }
            GlEntry remEntry = null;
            if (remAmount.add(remFee).signum() > 0) {
                remEntry = buildAndPostPaymentEntry(req, remainderPaymentId, oldInv, remAmount, remFee,
                        bankAccountId, splitDate, "入金（一部振替残） ");
            }
            GlEntry resultEntry = movedEntry != null ? movedEntry : remEntry;
            if (resultEntry == null) {
                return PostOutcome.skipped("ZERO_AMOUNT", "一部振替合計0円のためスキップ");
            }
            // 低1(回4): 分割再計上が完了したら、同じ入金の古い未解消 XFER:<paymentId>: 依頼を無効化する
            String xferPrefix = "XFER:" + paymentId + ":";
            List<GlPostingRequest> staleXfers = requestMapper.selectList(new LambdaQueryWrapper<GlPostingRequest>()
                    .eq(GlPostingRequest::getTenantId, req.getTenantId())
                    .eq(GlPostingRequest::getSourceType, SRC_INVOICE_PAYMENT_TRANSFER)
                    .likeRight(GlPostingRequest::getSourceEvent, xferPrefix)
                    .in(GlPostingRequest::getStatus, "PENDING", "STOPPED")
                    .lt(GlPostingRequest::getId, req.getId()));
            if (staleXfers != null && !staleXfers.isEmpty()) {
                LocalDateTime now = LocalDateTime.now(clock);
                for (GlPostingRequest old : staleXfers) {
                    if (old.getSourceEvent() == null || !old.getSourceEvent().startsWith(xferPrefix)) {
                        continue;
                    }
                    requestMapper.update(null, new UpdateWrapper<GlPostingRequest>()
                            .eq("id", old.getId())
                            .in("status", "PENDING", "STOPPED")
                            .set("status", "SKIPPED")
                            .set("reason_code", "SUPERSEDED")
                            .set("reason_message", "後続の一部振替分割により解消")
                            .set("updated_at", now));
                    pendingMapper.update(null, new UpdateWrapper<GlAutoJournalPending>()
                            .eq("tenant_id", req.getTenantId())
                            .eq("posting_request_id", old.getId())
                            .eq("status", "PENDING")
                            .set("status", "RESOLVED")
                            .set("resolution_note", "後続の一部振替分割により解消")
                            .set("resolved_at", now)
                            .set("resolved_by", req.getCreatedBy()));
                }
            }
            return PostOutcome.posted(resultEntry.getId(), splitDate);
        }

        Map<String, GlPostingRule> rules = loadRules(req.getTenantId(), req.getLegalEntityId());
        String arCode = ruleCredit(rules, "AR_PAYMENT_RECEIPT", GlDefaultAccounts.CODE_AR);
        GlAccount arAcct = requireActiveAccount(req.getTenantId(), req.getLegalEntityId(), arCode, txDate);
        Long custId = newInv != null ? newInv.getCustomerId() : (oldInv == null ? null : oldInv.getCustomerId());
        Customer cust = custId == null ? null : customerMapper.selectById(custId);
        String custName = cust == null ? ("顧客 #" + custId) : cust.getCompanyName();
        String oldNo = oldInv == null ? String.valueOf(oldInvoiceId) : nz(oldInv.getInvoiceNo());
        String newNo = newInv == null ? String.valueOf(newInvoiceId) : nz(newInv.getInvoiceNo());
        String summary = "入金振替 " + oldNo + " → " + newNo + " " + custName;

        List<LineRequest> lines = List.of(
                buildLine(arAcct, "DEBIT", amount, null, BigDecimal.ZERO,
                        "PARTNER", custId, custName, "入金振替元: " + oldNo, null, null),
                buildLine(arAcct, "CREDIT", amount, null, BigDecimal.ZERO,
                        "PARTNER", custId, custName, "入金振替先: " + newNo, null, null)
        );
        GlEntry entry = entryService.postAutoEntry(new GlEntryService.AutoEntryCommand(
                req.getTenantId(), req.getLegalEntityId(), txDate, "NORMAL", summary,
                SRC_INVOICE_PAYMENT_TRANSFER, newInvoiceId, req.getSourceEvent(), 0, null, lines, req.getCreatedBy(), null));
        return PostOutcome.posted(entry.getId(), txDate);
    }

    /**
     * 同じ入金の前の一部振替が未処理なら止める（#1584）。残額として分けられた入金の振替は、
     * その入金を作った一部振替（別の入金の番号の依頼）も見る（#1890）。
     * 一部振替の残額（remainderPaymentId）の仕訳はその依頼でしか作られないため、飛ばして後の振替を計上すると
     * 残額の入金が会計から抜ける。前の全額振替は残額を持たず、後の分割計上で置き換わるため対象外。
     */
    private void assertNoUnresolvedPriorSplit(GlPostingRequest req, long paymentId) {
        List<GlPostingRequest> priors = requestMapper.selectList(new LambdaQueryWrapper<GlPostingRequest>()
                .eq(GlPostingRequest::getTenantId, req.getTenantId())
                .eq(GlPostingRequest::getSourceType, SRC_INVOICE_PAYMENT_TRANSFER)
                .likeRight(GlPostingRequest::getSourceEvent, "XFER:")
                .in(GlPostingRequest::getStatus, "PENDING", "PROCESSING", "STOPPED")
                .lt(GlPostingRequest::getId, req.getId())
                .orderByAsc(GlPostingRequest::getId));
        if (priors == null) {
            return;
        }
        for (GlPostingRequest prior : priors) {
            if (isPriorSplitOf(prior, paymentId)) {
                if ("PROCESSING".equals(prior.getStatus())) {
                    throw new PostingDeferException("SOURCE_IN_PROGRESS", "同じ入金の前の振替処理が終わるのを待っています");
                }
                throw new PostingStopException("PRIOR_TRANSFER_UNRESOLVED",
                        "同じ入金の前の一部振替（依頼 #" + prior.getId()
                                + "）が未処理です。先にその依頼を再実行してから、この依頼を再実行してください");
            }
        }
    }

    /** この入金を分けた（同じ入金の一部振替）、またはこの入金を残額として作った一部振替の依頼か。 */
    private boolean isPriorSplitOf(GlPostingRequest prior, long paymentId) {
        if (!isPartialTransferPayload(prior.getPayloadJson())) {
            return false;
        }
        if (prior.getSourceEvent() != null && prior.getSourceEvent().startsWith("XFER:" + paymentId + ":")) {
            return true;
        }
        try {
            return objectMapper.readTree(prior.getPayloadJson()).path("remainderPaymentId").asLong(0) == paymentId;
        } catch (Exception ex) {
            // 読めない依頼は、番号が違えばこの入金のものと分からない。関係の無い入金まで止めない。
            return false;
        }
    }

    /** 残額の入金行を持つ一部振替の依頼か。読めない内容は安全側（一部振替）とみなす。 */
    private boolean isPartialTransferPayload(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            return false;
        }
        try {
            JsonNode node = objectMapper.readTree(payloadJson);
            return node.path("isPartial").asBoolean(false) && node.path("remainderPaymentId").asLong(0) > 0;
        } catch (Exception ex) {
            return true;
        }
    }

    private PostOutcome reverseInvoicePayment(GlPostingRequest req) {
        invalidateOlderRequests(req, SRC_INVOICE_PAYMENT, List.of(EVT_INVOICE_PAYMENT_RECEIVED), "後続の入金取消により無効化");
        // 高2: 振替後は t_invoice_payment.invoice_id が変わっているため、source_event で元入金仕訳と振替仕訳の両方を探して取り消す
        List<GlEntry> targets = new ArrayList<>();
        targets.addAll(entryService.findActiveEntriesBySourceEvent(
                req.getTenantId(), req.getLegalEntityId(), SRC_INVOICE_PAYMENT, "PAYMENT:" + req.getSourceId()));
        targets.addAll(entryService.findActiveEntriesBySourceEventPrefix(
                req.getTenantId(), req.getLegalEntityId(), SRC_INVOICE_PAYMENT_TRANSFER, "XFER:" + req.getSourceId() + ":"));
        if (targets.isEmpty()) {
            // GL-R03: 先に始まった入金の計上・振替が終わる前に取り消すと、取り消した入金の仕訳が残る
            deferIfOlderPostingInProgress(req, SRC_INVOICE_PAYMENT, List.of(EVT_INVOICE_PAYMENT_RECEIVED));
            boolean transferUnfinished = requestMapper.selectOlderUnfinishedTransfers(
                            req.getTenantId(), SRC_INVOICE_PAYMENT_TRANSFER, req.getId()).stream()
                    .anyMatch(t -> transferPaymentIds(t).contains(req.getSourceId()));
            if (transferUnfinished) {
                throw new PostingDeferException("SOURCE_IN_PROGRESS", "同じ入金の振替処理が終わるのを待っています");
            }
            return PostOutcome.skipped("NO_ACTIVE_ENTRY", "取消対象の確定仕訳が見つかりません");
        }
        GlEntry last = null;
        for (GlEntry orig : targets) {
            last = entryService.reverseAutoEntry(req.getTenantId(), req.getLegalEntityId(), orig.getId(),
                    orig.getSourceType(), orig.getSourceId(), req.getSourceEvent(),
                    orig.getTransactionDate(), "入金取消に伴う自動取消", req.getCreatedBy(), null);
        }
        return PostOutcome.posted(last.getId(), last.getTransactionDate());
    }

    /** 中3: BP外注費計上の取消と再計上を1トランザクションで原子的に行う。 */
    private PostOutcome replaceBpAccrual(GlPostingRequest req) {
        List<Long> activeIds = entryService.findActiveEntryIdsBySource(
                req.getTenantId(), req.getLegalEntityId(), SRC_BP_PAYMENT, req.getSourceId(), List.of(EVT_BP_ACCRUED));
        for (Long entryId : activeIds) {
            GlEntry orig = entryMapper.selectById(entryId);
            LocalDate revDate = orig != null ? orig.getTransactionDate() : req.getTransactionDate();
            entryService.reverseAutoEntry(req.getTenantId(), req.getLegalEntityId(), entryId,
                    SRC_BP_PAYMENT, req.getSourceId(), EVT_BP_ACCRUAL_CANCELLED,
                    revDate, "BP税情報・金額変更に伴う自動差替", req.getCreatedBy(), null);
        }
        PostOutcome outcome = postBpAccrued(req);
        if ("POSTED".equals(outcome.status())) {
            invalidateOlderRequests(req, SRC_BP_PAYMENT,
                    List.of(EVT_BP_ACCRUED, EVT_BP_ACCRUAL_REPLACE), "後続のBP税確定・差替により解消");
        }
        return outcome;
    }

    /** 中7: 経費計上の取消と再計上を1トランザクションで原子的に行う。 */
    private PostOutcome replaceExpenseApproval(GlPostingRequest req) {
        List<Long> activeIds = entryService.findActiveEntryIdsBySource(
                req.getTenantId(), req.getLegalEntityId(), SRC_EXPENSE_REQUEST, req.getSourceId(), List.of(EVT_EXPENSE_APPROVED));
        for (Long entryId : activeIds) {
            GlEntry orig = entryMapper.selectById(entryId);
            LocalDate revDate = orig != null ? orig.getTransactionDate() : req.getTransactionDate();
            entryService.reverseAutoEntry(req.getTenantId(), req.getLegalEntityId(), entryId,
                    SRC_EXPENSE_REQUEST, req.getSourceId(), EVT_EXPENSE_APPROVAL_CANCELLED,
                    revDate, "経費会計情報の変更に伴う自動差替", req.getCreatedBy(), null);
        }
        PostOutcome outcome = postExpenseApproved(req);
        if ("POSTED".equals(outcome.status())) {
            invalidateOlderRequests(req, SRC_EXPENSE_REQUEST,
                    List.of(EVT_EXPENSE_APPROVED, EVT_EXPENSE_APPROVAL_REPLACE), "後続の経費会計更新により解消");
        }
        return outcome;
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

    /** BP・経費の取消。処理中の計上を待ち、まだ計上されていない古い依頼は無効化してから取り消す（GL-R03）。 */
    private PostOutcome cancelSourceEvents(GlPostingRequest req, String sourceType, List<String> postingEvents,
                                           String postedEvent, String reason) {
        invalidateOlderRequests(req, sourceType, postingEvents, "後続の取消により無効化");
        return reverseSourceEvents(req, sourceType, req.getSourceId(), List.of(postedEvent), postingEvents, reason);
    }

    private PostOutcome reverseSourceEvents(GlPostingRequest req, String sourceType, Long sourceId,
                                            List<String> sourceEvents, List<String> postingEvents, String reason) {
        List<Long> activeIds = entryService.findActiveEntryIdsBySource(
                req.getTenantId(), req.getLegalEntityId(), sourceType, sourceId, sourceEvents);
        if (activeIds.isEmpty()) {
            deferIfOlderPostingInProgress(req, sourceType, postingEvents);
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

    /**
     * 一時的な失敗を PENDING に戻し、時間をおいて scheduler にやり直させる（GL-R06）。
     *
     * @param limited true なら上限を超えた時に止まった一覧へ出す。先の依頼を待つだけの時は false
     *                （待つ相手は長くても滞留復旧の15分で PROCESSING を抜けるので、待ち続けることはない）
     */
    private void applyRetryLater(GlPostingRequest req, String reasonCode, String reasonMessage, boolean limited) {
        int attempts = req.getAttemptCount() == null ? 1 : req.getAttemptCount();
        if (limited && attempts >= MAX_TRANSIENT_ATTEMPTS) {
            applyStopped(req, reasonCode, reasonMessage + "（自動の再試行が上限に達しました。時間をおいて再実行してください）");
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        requestMapper.update(null, new UpdateWrapper<GlPostingRequest>()
                .eq("id", req.getId())
                .set("status", "PENDING")
                .set("next_attempt_at", now.plusMinutes(limited ? attempts : 1))
                .set("reason_code", reasonCode)
                .set("reason_message", reasonMessage)
                .set("updated_at", now));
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

    /** 低1: 法人未確定時、tenant内の全法人の開始日より前であれば停止記録を作らずスキップする。 */
    private boolean isBeforeAllTenantStarts(String tenantId, LocalDate txDate) {
        if (txDate == null) {
            return false;
        }
        List<GlSetting> settings = settingMapper.selectList(new LambdaQueryWrapper<GlSetting>()
                .eq(GlSetting::getTenantId, tenantId));
        if (settings == null || settings.isEmpty()) {
            return false;
        }
        Map<Long, LocalDate> latestStartByEntity = new HashMap<>();
        Map<Long, LocalDate> latestEffByEntity = new HashMap<>();
        for (GlSetting s : settings) {
            Long eid = s.getLegalEntityId();
            if (eid == null) {
                continue;
            }
            LocalDate eff = s.getEffectiveFrom();
            LocalDate prevEff = latestEffByEntity.get(eid);
            if (prevEff == null || (eff != null && eff.isAfter(prevEff))) {
                latestEffByEntity.put(eid, eff);
                latestStartByEntity.put(eid, s.getAutoPostingStartDate() != null
                        ? s.getAutoPostingStartDate() : s.getBookkeepingStartDate());
            }
        }
        return !latestStartByEntity.isEmpty()
                && latestStartByEntity.values().stream().allMatch(st -> st != null && txDate.isBefore(st));
    }

    /** 中1: 元入金行 P の有効仕訳が分割前の全額を覆っている時だけ true を返す。 */
    private boolean isRemainderCoveredBySourcePaymentEntry(String tenantId, Long entityId, Long sourcePaymentId) {
        InvoicePayment src = invoicePaymentMapper.selectById(sourcePaymentId);
        if (src == null) {
            return false;
        }
        List<GlEntry> srcEntries = entryService.findActiveEntriesBySourceEvent(
                tenantId, entityId, SRC_INVOICE_PAYMENT, "PAYMENT:" + sourcePaymentId);
        if (srcEntries.isEmpty()) {
            return false;
        }
        BigDecimal srcCurrentGross = safe(src.getAmount()).add(safe(src.getFee()));
        BigDecimal postedCredit = safe(srcEntries.get(0).getTotalCredit());
        return postedCredit.compareTo(srcCurrentGross) > 0;
    }

    private Long resolveLegalEntityForSource(String tenantId, String sourceType, Long sourceId) {
        return switch (sourceType) {
            case SRC_INVOICE, SRC_INVOICE_RETURN, SRC_INVOICE_PAYMENT_TRANSFER -> {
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

    /** 仕訳ルールに設定できる科目か。無効な科目を保存すると、以後の自動仕訳が止まる（#1828）。 */
    private void requireUsableAccount(String tenantId, Long entityId, String code) {
        GlAccount acct = accountMapper.selectOne(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId)
                .eq(GlAccount::getCode, code));
        if (acct == null) {
            throw BusinessException.of(400, "error.gl.account.notFound");
        }
        if (!Integer.valueOf(1).equals(acct.getEnabled())) {
            throw BusinessException.of(400, "error.gl.postingRule.accountDisabled", code);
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

    /** 請求書 exempt_amount の内訳（保存符号のまま）。 */
    private record ExemptSplit(BigDecimal outOfScope, BigDecimal nonTaxable) {
    }

    /**
     * 請求書ヘッダーの exempt_amount（対象外＋非課税の合計）を明細税区分で分ける（#1682）。
     * EXEMPT は画面表示どおり対象外（不課税＝OUT_OF_SCOPE、課税売上割合の対象外）、
     * NONTAX は非課税（NON_TAXABLE、割合の分母に入る）。
     * 明細合計がヘッダーと一致しない場合は内訳を推測で埋めず、止まった一覧へ回す。
     */
    private ExemptSplit splitExemptAmount(Long invoiceId, BigDecimal exemptAmount) {
        // 合計0円でも対象外と非課税が相殺している場合があるため、明細は常に読む。
        List<InvoiceItem> items = invoiceItemMapper.selectList(new LambdaQueryWrapper<InvoiceItem>()
                .eq(InvoiceItem::getInvoiceId, invoiceId)
                .in(InvoiceItem::getTaxCategory, "EXEMPT", "NONTAX"));
        BigDecimal outOfScope = BigDecimal.ZERO;
        BigDecimal nonTaxable = BigDecimal.ZERO;
        if (items != null) {
            for (InvoiceItem item : items) {
                BigDecimal amount = requireWholeYen(safe(item.getAmount()), "請求書明細金額");
                if ("EXEMPT".equals(item.getTaxCategory())) {
                    outOfScope = outOfScope.add(amount);
                } else {
                    nonTaxable = nonTaxable.add(amount);
                }
            }
        }
        if (outOfScope.add(nonTaxable).compareTo(exemptAmount) != 0) {
            throw new PostingStopException("INVOICE_TAX_CATEGORY_MISMATCH",
                    "請求書の対象外・非課税額と明細税区分の合計が一致しないため自動仕訳できません。"
                            + "請求書明細の税区分（対象外／非課税）を確認してください");
        }
        return new ExemptSplit(outOfScope, nonTaxable);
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

    /** 今は処理できないが、ほかの依頼が終われば処理できる（止まった一覧には出さず、後でやり直す）。 */
    private static class PostingDeferException extends RuntimeException {
        final String code;
        final String message;

        PostingDeferException(String code, String message) {
            super(message);
            this.code = code;
            this.message = message;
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
