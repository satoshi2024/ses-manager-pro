package com.ses.service.gl.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.enums.FileKind;
import com.ses.common.exception.BusinessException;
import com.ses.dto.file.StoredFile;
import com.ses.dto.gl.GlJournalDtos.AttachmentView;
import com.ses.dto.gl.GlJournalDtos.CorrectRequest;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftView;
import com.ses.dto.gl.GlJournalDtos.EntryView;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.dto.gl.GlJournalDtos.LineView;
import com.ses.dto.gl.GlJournalDtos.ReverseRequest;
import com.ses.dto.gl.GlJournalDtos.TemplateLineView;
import com.ses.dto.gl.GlJournalDtos.TemplateView;
import com.ses.entity.gl.GlAccount;
import com.ses.entity.gl.GlDraft;
import com.ses.entity.gl.GlDraftLine;
import com.ses.entity.gl.GlEntry;
import com.ses.entity.gl.GlEntryAttachment;
import com.ses.entity.gl.GlLine;
import com.ses.entity.gl.GlPeriod;
import com.ses.entity.gl.GlPeriodSequence;
import com.ses.entity.gl.GlSetting;
import com.ses.entity.gl.GlTaxCode;
import com.ses.entity.gl.GlTemplate;
import com.ses.entity.gl.GlTemplateLine;
import com.ses.mapper.gl.GlAccountMapper;
import com.ses.mapper.gl.GlDraftLineMapper;
import com.ses.mapper.gl.GlDraftMapper;
import com.ses.mapper.gl.GlEntryAttachmentMapper;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.mapper.gl.GlLineMapper;
import com.ses.mapper.gl.GlPeriodSequenceMapper;
import com.ses.mapper.gl.GlSettingMapper;
import com.ses.mapper.gl.GlTemplateLineMapper;
import com.ses.mapper.gl.GlTemplateMapper;
import com.ses.service.FileStorageService;
import com.ses.service.gl.GlEntryService;
import com.ses.service.gl.GlFoundationService;
import com.ses.service.gl.GlPeriodClosingService;
import com.ses.service.gl.GlScopeService;
import com.ses.service.gl.GlTaxCalculator;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 仕訳（下書き・確定・取消・訂正・ひな形・開始残高・証憑）サービス実装。
 *
 * <p>ロック順（デッドロック防止）:
 * {@code t_gl_period} → {@code t_gl_period_month} → {@code t_gl_period_sequence}。</p>
 */
@Service
@RequiredArgsConstructor
public class GlEntryServiceImpl implements GlEntryService {

    private static final Set<String> DRAFT_ENTRY_TYPES = Set.of("NORMAL", "OPENING", "CLOSING_ADJ", "CARRY_FORWARD");
    private static final Set<String> SIDES = Set.of("DEBIT", "CREDIT");

    private final GlScopeService scopeService;
    private final GlFoundationService foundationService;
    private final GlPeriodClosingService periodClosingService;
    private final GlSettingMapper settingMapper;
    private final GlAccountMapper accountMapper;
    private final GlDraftMapper draftMapper;
    private final GlDraftLineMapper draftLineMapper;
    private final GlEntryMapper entryMapper;
    private final GlLineMapper lineMapper;
    private final GlPeriodSequenceMapper sequenceMapper;
    private final GlEntryAttachmentMapper attachmentMapper;
    private final GlTemplateMapper templateMapper;
    private final GlTemplateLineMapper templateLineMapper;
    private final FileStorageService fileStorageService;
    private final Clock clock;

    @Override
    public List<DraftView> listDrafts(Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        List<GlDraft> drafts = draftMapper.selectList(new LambdaQueryWrapper<GlDraft>()
                .eq(GlDraft::getTenantId, tenantId)
                .eq(GlDraft::getLegalEntityId, entityId)
                .eq(GlDraft::getDeletedFlag, 0)
                .orderByDesc(GlDraft::getTransactionDate)
                .orderByDesc(GlDraft::getId));
        return drafts.stream().map(d -> toDraftView(tenantId, d)).toList();
    }

    @Override
    public DraftView getDraft(Long draftId) {
        String tenantId = scopeService.requireTenantId();
        GlDraft draft = draftMapper.selectById(draftId);
        if (draft == null || Integer.valueOf(1).equals(draft.getDeletedFlag())) {
            throw BusinessException.of(404, "error.gl.draft.notFound");
        }
        scopeService.assertEntityAccess(draft.getTenantId(), draft.getLegalEntityId());
        return toDraftView(tenantId, draft);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DraftView createDraft(DraftSaveRequest request) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(request.getLegalEntityId());
        validateDraftHeader(request);
        validateDraftLines(tenantId, entityId, request.getLines(), true);

        GlDraft draft = new GlDraft();
        draft.setTenantId(tenantId);
        draft.setLegalEntityId(entityId);
        draft.setTransactionDate(request.getTransactionDate());
        draft.setEntryType(normalizeDraftType(request.getEntryType()));
        draft.setSummary(request.getSummary().trim());
        draft.setPriorMonthFlag(Boolean.TRUE.equals(Integer.valueOf(1).equals(request.getPriorMonthFlag())) ? 1 : 0);
        draft.setTemplateId(request.getTemplateId());
        draft.setSourceType("MANUAL");
        draft.setCreatedBy(scopeService.currentUserId());
        draft.setUpdatedBy(scopeService.currentUserId());
        draft.setDeletedFlag(0);
        draftMapper.insert(draft);

        insertDraftLines(tenantId, draft.getId(), request.getLines());
        return toDraftView(tenantId, draft);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DraftView updateDraft(Long draftId, DraftSaveRequest request) {
        String tenantId = scopeService.requireTenantId();
        GlDraft draft = draftMapper.selectByIdForUpdate(draftId, tenantId);
        if (draft == null) {
            throw BusinessException.of(404, "error.gl.draft.notFound");
        }
        scopeService.assertEntityAccess(draft.getTenantId(), draft.getLegalEntityId());
        validateDraftHeader(request);
        validateDraftLines(tenantId, draft.getLegalEntityId(), request.getLines(), true);

        draft.setTransactionDate(request.getTransactionDate());
        draft.setEntryType(normalizeDraftType(request.getEntryType()));
        draft.setSummary(request.getSummary().trim());
        draft.setPriorMonthFlag(Integer.valueOf(1).equals(request.getPriorMonthFlag()) ? 1 : 0);
        draft.setUpdatedBy(scopeService.currentUserId());
        int updated = draftMapper.updateById(draft);
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        draftLineMapper.delete(new LambdaQueryWrapper<GlDraftLine>()
                .eq(GlDraftLine::getTenantId, tenantId)
                .eq(GlDraftLine::getDraftId, draftId));
        insertDraftLines(tenantId, draftId, request.getLines());
        return toDraftView(tenantId, draft);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteDraft(Long draftId) {
        String tenantId = scopeService.requireTenantId();
        GlDraft draft = draftMapper.selectByIdForUpdate(draftId, tenantId);
        if (draft == null) {
            throw BusinessException.of(404, "error.gl.draft.notFound");
        }
        scopeService.assertEntityAccess(draft.getTenantId(), draft.getLegalEntityId());
        draftMapper.update(null, new UpdateWrapper<GlDraft>()
                .eq("id", draftId)
                .eq("tenant_id", tenantId)
                .set("deleted_flag", 1)
                .set("updated_by", scopeService.currentUserId()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public EntryView postDraft(Long draftId) {
        String tenantId = scopeService.requireTenantId();
        GlDraft draft = draftMapper.selectByIdForUpdate(draftId, tenantId);
        if (draft == null) {
            throw BusinessException.of(404, "error.gl.draft.notFound");
        }
        Long entityId = scopeService.requireLegalEntityAccess(draft.getLegalEntityId());
        List<GlDraftLine> draftLines = draftLineMapper.selectList(new LambdaQueryWrapper<GlDraftLine>()
                .eq(GlDraftLine::getTenantId, tenantId)
                .eq(GlDraftLine::getDraftId, draftId)
                .orderByAsc(GlDraftLine::getLineNo));
        List<LineRequest> lineRequests = draftLines.stream().map(this::toLineRequest).toList();

        GlEntry entry = postInternal(
                tenantId,
                entityId,
                draft.getTransactionDate(),
                draft.getEntryType(),
                draft.getSummary(),
                "MANUAL",
                null,
                null,
                null,
                null,
                null,
                null,
                Integer.valueOf(1).equals(draft.getPriorMonthFlag()) ? 1 : 0,
                null,
                draft.getId(),
                lineRequests
        );

        // 下書き添付を確定仕訳へ引き継ぐ
        attachmentMapper.update(null, new UpdateWrapper<GlEntryAttachment>()
                .eq("tenant_id", tenantId)
                .eq("draft_id", draftId)
                .set("entry_id", entry.getId()));

        draftMapper.update(null, new UpdateWrapper<GlDraft>()
                .eq("id", draftId)
                .eq("tenant_id", tenantId)
                .set("deleted_flag", 1)
                .set("updated_by", scopeService.currentUserId()));

        return toEntryView(tenantId, entry);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public EntryView postDirect(DraftSaveRequest request) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(request.getLegalEntityId());
        validateDraftHeader(request);
        GlEntry entry = postInternal(
                tenantId,
                entityId,
                request.getTransactionDate(),
                normalizeDraftType(request.getEntryType()),
                request.getSummary().trim(),
                "MANUAL",
                null,
                null,
                null,
                null,
                null,
                null,
                Integer.valueOf(1).equals(request.getPriorMonthFlag()) ? 1 : 0,
                null,
                null,
                request.getLines()
        );
        return toEntryView(tenantId, entry);
    }

    @Override
    public EntryView getEntry(Long entryId) {
        String tenantId = scopeService.requireTenantId();
        GlEntry entry = entryMapper.selectById(entryId);
        if (entry == null) {
            throw BusinessException.of(404, "error.gl.entry.notFound");
        }
        scopeService.assertEntityAccess(entry.getTenantId(), entry.getLegalEntityId());
        return toEntryView(tenantId, entry);
    }

    @Override
    public List<EntryView> findEntriesBySource(Long legalEntityId, String sourceType, Long sourceId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        List<GlEntry> entries = entryMapper.selectList(new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getTenantId, tenantId)
                .eq(GlEntry::getLegalEntityId, entityId)
                .eq(GlEntry::getSourceType, sourceType)
                .eq(GlEntry::getSourceId, sourceId)
                .orderByAsc(GlEntry::getId));
        return entries.stream().map(e -> toEntryView(tenantId, e)).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public EntryView reverseEntry(Long entryId, ReverseRequest request) {
        String tenantId = scopeService.requireTenantId();
        GlEntry original = entryMapper.selectById(entryId);
        if (original == null) {
            throw BusinessException.of(404, "error.gl.entry.notFound");
        }
        Long entityId = scopeService.requireLegalEntityAccess(original.getLegalEntityId());
        assertManualReversible(original);
        if (entryMapper.findReversalId(tenantId, entryId) != null) {
            throw BusinessException.of(409, "error.gl.entry.alreadyReversed");
        }
        GlEntry reversal = createReversalInternal(tenantId, entityId, original,
                request.getReversalDate(), request.getReason().trim());
        return toEntryView(tenantId, reversal);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public EntryView correctEntry(Long entryId, CorrectRequest request) {
        String tenantId = scopeService.requireTenantId();
        GlEntry original = entryMapper.selectById(entryId);
        if (original == null) {
            throw BusinessException.of(404, "error.gl.entry.notFound");
        }
        Long entityId = scopeService.requireLegalEntityAccess(original.getLegalEntityId());
        assertManualReversible(original);
        if (entryMapper.findReversalId(tenantId, entryId) != null) {
            throw BusinessException.of(409, "error.gl.entry.alreadyReversed");
        }
        GlEntry reversal = createReversalInternal(tenantId, entityId, original,
                request.getReversalDate(), request.getReason().trim());
        GlEntry corrected = postInternal(
                tenantId,
                entityId,
                request.getCorrectedDate(),
                "CORRECTION",
                request.getCorrectedSummary().trim(),
                "MANUAL",
                null,
                null,
                original.getId(),
                reversal.getId(),
                null,
                null,
                reversal.getPriorMonthFlag(),
                request.getReason().trim(),
                null,
                request.getCorrectedLines()
        );
        return toEntryView(tenantId, corrected);
    }

    private void assertManualReversible(GlEntry original) {
        if ("REVERSAL".equals(original.getEntryType())) {
            throw BusinessException.of(409, "error.gl.entry.cannotReverseReversal");
        }
        if (original.getSourceType() != null && !"MANUAL".equals(original.getSourceType())) {
            throw BusinessException.of(409, "error.gl.entry.autoEntryCannotManualReverse");
        }
    }

    private GlEntry createReversalInternal(String tenantId, Long entityId, GlEntry original,
                                           LocalDate requestedDate, String reason) {
        boolean origMonthOpen = periodClosingService.isMonthOpen(tenantId, entityId, original.getTransactionDate());
        LocalDate reversalDate;
        int priorMonthFlag = 0;
        if (origMonthOpen) {
            reversalDate = original.getTransactionDate();
        } else {
            reversalDate = requestedDate != null ? requestedDate : LocalDate.now(clock);
            priorMonthFlag = 1;
        }
        List<GlLine> origLines = lineMapper.selectList(new LambdaQueryWrapper<GlLine>()
                .eq(GlLine::getTenantId, tenantId)
                .eq(GlLine::getEntryId, original.getId())
                .orderByAsc(GlLine::getLineNo));
        List<LineRequest> reversedLines = origLines.stream().map(line -> {
            LineRequest req = new LineRequest();
            req.setSide("DEBIT".equals(line.getSide()) ? "CREDIT" : "DEBIT");
            req.setAccountId(line.getAccountId());
            req.setSubledgerType(line.getSubledgerType());
            req.setSubledgerId(line.getSubledgerId());
            req.setSubledgerName(line.getSubledgerName());
            req.setAmount(line.getAmount());
            req.setTaxCode(line.getTaxCode());
            req.setTaxAmount(line.getTaxAmount());
            req.setCounterpartyRegNo(line.getCounterpartyRegNo());
            req.setInvoiceRegistered(line.getInvoiceRegistered());
            req.setDescription(line.getDescription());
            req.setQuantity(line.getQuantity());
            req.setUnitPrice(line.getUnitPrice());
            return req;
        }).toList();

        try {
            return postInternal(
                    tenantId,
                    entityId,
                    reversalDate,
                    "REVERSAL",
                    "【取消】" + original.getSummary(),
                    "MANUAL",
                    null,
                    null,
                    original.getId(),
                    null,
                    original.getId(),
                    null,
                    priorMonthFlag,
                    reason,
                    null,
                    reversedLines
            );
        } catch (DuplicateKeyException ex) {
            throw BusinessException.of(409, "error.gl.entry.alreadyReversed");
        }
    }

    /**
     * 確定仕訳のコア登録処理。
     *
     * <ol>
     *   <li>法人設定・勘定科目・税区分の存在チェック</li>
     *   <li>借方・貸方の正の整数円検証と一致チェック</li>
     *   <li>会計期間解決＆ {@code t_gl_period_month} を {@code FOR UPDATE} でロックし OPEN 確認</li>
     *   <li>{@code t_gl_period_sequence} を {@code FOR UPDATE} でロックして採番</li>
     *   <li>見出し・明細（マスタスナップショット込み）を挿入</li>
     *   <li>同一 transaction 内で DB 集計を再取得し見出しと照合（不一致は例外で全ロールバック）</li>
     * </ol>
     */
    private GlEntry postInternal(String tenantId,
                                 Long entityId,
                                 LocalDate txDate,
                                 String entryType,
                                 String summary,
                                 String sourceType,
                                 Long sourceId,
                                 String sourceEvent,
                                 Long originalEntryId,
                                 Long reversalEntryId,
                                 Long reversedTargetId,
                                 Long openingPeriodKeyOverride,
                                 int priorMonthFlag,
                                 String reason,
                                 Long draftId,
                                 List<LineRequest> lineRequests) {
        if (lineRequests == null || lineRequests.size() < 2) {
            throw BusinessException.of(400, "error.gl.entry.minTwoLines");
        }
        GlSetting setting = settingMapper.selectEffective(tenantId, entityId, txDate);
        if (setting == null) {
            throw BusinessException.of(400, "error.gl.setting.notConfigured");
        }
        // ロック順: period → period_month (OPEN確認) → period_sequence
        GlPeriod period = periodClosingService.lockAndAssertMonthOpen(tenantId, entityId, txDate);

        Map<Long, GlAccount> accountMap = loadAndValidateAccounts(tenantId, entityId, lineRequests);
        BigDecimal debitTotal = BigDecimal.ZERO;
        BigDecimal creditTotal = BigDecimal.ZERO;
        List<GlLine> preparedLines = new ArrayList<>();
        int lineNo = 1;
        RoundingMode roundingMode = GlTaxCalculator.parseRoundingMode(setting.getTaxRoundingMode());

        for (LineRequest req : lineRequests) {
            if (!SIDES.contains(req.getSide())) {
                throw BusinessException.of(400, "error.gl.entry.invalidSide");
            }
            if (!GlTaxCalculator.isPositiveWholeYen(req.getAmount())) {
                throw BusinessException.of(400, "error.gl.entry.amountMustBePositiveYen");
            }
            BigDecimal amount = req.getAmount().setScale(0, RoundingMode.UNNECESSARY);
            if ("DEBIT".equals(req.getSide())) {
                debitTotal = debitTotal.add(amount);
            } else {
                creditTotal = creditTotal.add(amount);
            }

            GlAccount account = accountMap.get(req.getAccountId());
            GlLine line = new GlLine();
            line.setTenantId(tenantId);
            line.setLineNo(lineNo++);
            line.setSide(req.getSide());
            line.setAccountId(account.getId());
            line.setAccountCode(account.getCode());
            line.setAccountName(account.getName());
            line.setAccountCategory(account.getCategory());
            line.setDisplaySection(account.getDisplaySection());
            line.setNormalBalance(account.getNormalBalance());
            line.setSubledgerType(req.getSubledgerType() == null || req.getSubledgerType().isBlank()
                    ? account.getSubledgerType() : req.getSubledgerType());
            line.setSubledgerId(req.getSubledgerId());
            line.setSubledgerName(blankToNull(req.getSubledgerName()));
            line.setAmount(amount);
            if (req.getTaxCode() != null && !req.getTaxCode().isBlank()) {
                GlTaxCode taxCode = foundationService.resolveTaxCode(tenantId, req.getTaxCode(), txDate);
                line.setTaxCode(taxCode.getCode());
                line.setTaxCodeName(taxCode.getName());
                line.setTaxRate(taxCode.getTaxRate());
                line.setDeductibleRatio(taxCode.getDeductibleRatio());
                BigDecimal taxAmt = req.getTaxAmount() != null
                        ? req.getTaxAmount().setScale(0, roundingMode)
                        : GlTaxCalculator.fromExclusive(amount, taxCode, roundingMode).deductibleTaxAmount();
                line.setTaxAmount(taxAmt);
            } else {
                line.setTaxAmount(req.getTaxAmount() == null ? BigDecimal.ZERO
                        : req.getTaxAmount().setScale(0, roundingMode));
            }
            line.setCounterpartyRegNo(blankToNull(req.getCounterpartyRegNo()));
            line.setInvoiceRegistered(req.getInvoiceRegistered());
            line.setDescription(blankToNull(req.getDescription()));
            line.setQuantity(req.getQuantity());
            line.setUnitPrice(req.getUnitPrice());
            preparedLines.add(line);
        }

        if (debitTotal.compareTo(creditTotal) != 0 || debitTotal.signum() <= 0) {
            throw BusinessException.of(400, "error.gl.entry.unbalanced",
                    debitTotal.toPlainString(), creditTotal.toPlainString());
        }

        // 開始残高は期に1件のみ
        Long openingKey = "OPENING".equals(entryType)
                ? (openingPeriodKeyOverride != null ? openingPeriodKeyOverride : period.getId()) : null;

        // 採番（ロック取得・失敗時は採番もロールバック）
        sequenceMapper.initIfAbsent(tenantId, entityId, period.getId());
        GlPeriodSequence seq = sequenceMapper.lock(tenantId, entityId, period.getId());
        int entryNumber = seq.getNextNumber();
        sequenceMapper.increment(seq.getId());

        LocalDate today = LocalDate.now(clock);
        boolean lateEntry = GlTaxCalculator.isLateEntry(setting, txDate, today);

        GlEntry entry = new GlEntry();
        entry.setTenantId(tenantId);
        entry.setLegalEntityId(entityId);
        entry.setPeriodId(period.getId());
        entry.setEntryNumber(entryNumber);
        entry.setTransactionDate(txDate);
        entry.setEnteredAt(LocalDateTime.now(clock));
        entry.setEnteredBy(scopeService.currentUserId());
        entry.setEnteredByName(scopeService.currentUserName());
        entry.setConfirmedBy(scopeService.currentUserId());
        entry.setConfirmedByName(scopeService.currentUserName());
        entry.setSummary(summary);
        entry.setEntryType(entryType);
        entry.setSourceType(sourceType);
        entry.setSourceId(sourceId);
        entry.setSourceEvent(sourceEvent);
        entry.setOriginalEntryId(originalEntryId);
        entry.setReversalEntryId(reversalEntryId);
        entry.setReversedTargetId(reversedTargetId);
        entry.setOpeningPeriodKey(openingKey);
        entry.setLateEntryFlag(lateEntry ? 1 : 0);
        entry.setPriorMonthFlag(priorMonthFlag);
        entry.setReason(blankToNull(reason));
        entry.setDraftId(draftId);
        entry.setTotalDebit(debitTotal);
        entry.setTotalCredit(creditTotal);

        try {
            entryMapper.insert(entry);
        } catch (DuplicateKeyException ex) {
            if ("OPENING".equals(entryType)) {
                throw BusinessException.of(409, "error.gl.entry.openingAlreadyExists");
            }
            if ("REVERSAL".equals(entryType)) {
                throw BusinessException.of(409, "error.gl.entry.alreadyReversed");
            }
            throw ex;
        }

        for (GlLine line : preparedLines) {
            line.setEntryId(entry.getId());
            lineMapper.insert(line);
        }

        // 三重防御 第2層: 挿入後に DB から明細合計を再集計し、見出しと1円も狂いがないか確認する
        BigDecimal dbDebit = entryMapper.sumDebitByEntry(entry.getId());
        BigDecimal dbCredit = entryMapper.sumCreditByEntry(entry.getId());
        if (dbDebit.compareTo(debitTotal) != 0 || dbCredit.compareTo(creditTotal) != 0
                || dbDebit.compareTo(dbCredit) != 0) {
            throw BusinessException.of(500, "error.gl.entry.integrityCheckFailed");
        }
        return entry;
    }

    @Override
    public List<TemplateView> listTemplates() {
        String tenantId = scopeService.requireTenantId();
        List<GlTemplate> templates = templateMapper.selectList(new LambdaQueryWrapper<GlTemplate>()
                .eq(GlTemplate::getTenantId, tenantId)
                .eq(GlTemplate::getEnabled, 1)
                .orderByAsc(GlTemplate::getSortOrder));
        if (templates.isEmpty()) {
            return List.of();
        }
        List<Long> ids = templates.stream().map(GlTemplate::getId).toList();
        List<GlTemplateLine> lines = templateLineMapper.selectList(new LambdaQueryWrapper<GlTemplateLine>()
                .eq(GlTemplateLine::getTenantId, tenantId)
                .in(GlTemplateLine::getTemplateId, ids)
                .orderByAsc(GlTemplateLine::getLineNo));
        Map<Long, List<TemplateLineView>> lineMap = new HashMap<>();
        for (GlTemplateLine l : lines) {
            TemplateLineView lv = new TemplateLineView();
            lv.setLineNo(l.getLineNo());
            lv.setSide(l.getSide());
            lv.setAccountCode(l.getAccountCode());
            lv.setTaxCode(l.getTaxCode());
            lv.setDescription(l.getDescription());
            lineMap.computeIfAbsent(l.getTemplateId(), k -> new ArrayList<>()).add(lv);
        }
        return templates.stream().map(t -> {
            TemplateView tv = new TemplateView();
            tv.setId(t.getId());
            tv.setTemplateCode(t.getTemplateCode());
            tv.setName(t.getName());
            tv.setDefaultSummary(t.getDefaultSummary());
            tv.setRecurringMonthly(t.getRecurringMonthly());
            tv.setRecurringDay(t.getRecurringDay());
            tv.setLines(lineMap.getOrDefault(t.getId(), List.of()));
            return tv;
        }).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int generateMonthlyRecurringDrafts(Long legalEntityId, String workMonth) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        YearMonth ym = YearMonth.parse(workMonth);
        List<GlTemplate> recurring = templateMapper.selectList(new LambdaQueryWrapper<GlTemplate>()
                .eq(GlTemplate::getTenantId, tenantId)
                .eq(GlTemplate::getEnabled, 1)
                .eq(GlTemplate::getRecurringMonthly, 1)
                .orderByAsc(GlTemplate::getSortOrder));
        if (recurring.isEmpty()) {
            return 0;
        }
        List<GlAccount> accounts = accountMapper.selectList(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId));
        Map<String, GlAccount> byCode = accounts.stream()
                .collect(Collectors.toMap(GlAccount::getCode, a -> a, (a, b) -> a));

        int created = 0;
        for (GlTemplate tpl : recurring) {
            long dup = draftMapper.selectCount(new LambdaQueryWrapper<GlDraft>()
                    .eq(GlDraft::getTenantId, tenantId)
                    .eq(GlDraft::getLegalEntityId, entityId)
                    .eq(GlDraft::getTemplateId, tpl.getId())
                    .eq(GlDraft::getDeletedFlag, 0)
                    .ge(GlDraft::getTransactionDate, ym.atDay(1))
                    .le(GlDraft::getTransactionDate, ym.atEndOfMonth()));
            if (dup > 0) {
                continue;
            }
            int day = tpl.getRecurringDay() == null ? ym.lengthOfMonth()
                    : Math.min(tpl.getRecurringDay(), ym.lengthOfMonth());
            GlDraft draft = new GlDraft();
            draft.setTenantId(tenantId);
            draft.setLegalEntityId(entityId);
            draft.setTransactionDate(ym.atDay(day));
            draft.setEntryType("NORMAL");
            draft.setSummary(tpl.getDefaultSummary() + "（" + workMonth + "）");
            draft.setPriorMonthFlag(0);
            draft.setTemplateId(tpl.getId());
            draft.setSourceType("MANUAL");
            draft.setCreatedBy(scopeService.currentUserId());
            draft.setUpdatedBy(scopeService.currentUserId());
            draft.setDeletedFlag(0);
            draftMapper.insert(draft);

            List<GlTemplateLine> tplLines = templateLineMapper.selectList(new LambdaQueryWrapper<GlTemplateLine>()
                    .eq(GlTemplateLine::getTenantId, tenantId)
                    .eq(GlTemplateLine::getTemplateId, tpl.getId())
                    .orderByAsc(GlTemplateLine::getLineNo));
            int lineNo = 1;
            for (GlTemplateLine tl : tplLines) {
                GlAccount acct = byCode.get(tl.getAccountCode());
                if (acct == null) {
                    continue;
                }
                GlDraftLine dl = new GlDraftLine();
                dl.setTenantId(tenantId);
                dl.setDraftId(draft.getId());
                dl.setLineNo(lineNo++);
                dl.setSide(tl.getSide());
                dl.setAccountId(acct.getId());
                dl.setSubledgerType(acct.getSubledgerType());
                dl.setAmount(BigDecimal.ONE);
                dl.setTaxCode(tl.getTaxCode());
                dl.setTaxAmount(BigDecimal.ZERO);
                dl.setDescription(tl.getDescription());
                draftLineMapper.insert(dl);
            }
            created++;
        }
        return created;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AttachmentView uploadDraftAttachment(Long draftId, MultipartFile file) {
        String tenantId = scopeService.requireTenantId();
        GlDraft draft = draftMapper.selectById(draftId);
        if (draft == null || Integer.valueOf(1).equals(draft.getDeletedFlag())) {
            throw BusinessException.of(404, "error.gl.draft.notFound");
        }
        Long entityId = scopeService.requireLegalEntityAccess(draft.getLegalEntityId());
        return storeAttachment(tenantId, entityId, draftId, null, file);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AttachmentView uploadEntryAttachment(Long entryId, MultipartFile file) {
        String tenantId = scopeService.requireTenantId();
        GlEntry entry = entryMapper.selectById(entryId);
        if (entry == null) {
            throw BusinessException.of(404, "error.gl.entry.notFound");
        }
        Long entityId = scopeService.requireLegalEntityAccess(entry.getLegalEntityId());
        return storeAttachment(tenantId, entityId, null, entryId, file);
    }

    private AttachmentView storeAttachment(String tenantId, Long entityId, Long draftId, Long entryId, MultipartFile file) {
        StoredFile stored = fileStorageService.store(file, FileKind.GL_EVIDENCE);
        GlEntryAttachment att = new GlEntryAttachment();
        att.setTenantId(tenantId);
        att.setLegalEntityId(entityId);
        att.setDraftId(draftId);
        att.setEntryId(entryId);
        att.setStoredName(stored.getStoredName());
        att.setOriginalName(stored.getOriginalName() == null ? stored.getStoredName() : stored.getOriginalName());
        att.setContentType(file.getContentType());
        att.setFileSize(stored.getSize());
        att.setUploadedBy(scopeService.currentUserId());
        att.setUploadedAt(LocalDateTime.now(clock));
        attachmentMapper.insert(att);
        return toAttachmentView(att);
    }

    @Override
    public DownloadedAttachment downloadAttachment(Long attachmentId) {
        GlEntryAttachment att = attachmentMapper.selectById(attachmentId);
        if (att == null) {
            throw BusinessException.of(404, "error.gl.attachment.notFound");
        }
        scopeService.assertEntityAccess(att.getTenantId(), att.getLegalEntityId());
        Resource resource = fileStorageService.load(att.getStoredName());
        return new DownloadedAttachment(resource, att.getOriginalName(), att.getContentType());
    }

    private void validateDraftHeader(DraftSaveRequest request) {
        String type = normalizeDraftType(request.getEntryType());
        if (!DRAFT_ENTRY_TYPES.contains(type)) {
            throw BusinessException.of(400, "error.gl.entry.invalidType");
        }
    }

    private void validateDraftLines(String tenantId, Long entityId, List<LineRequest> lines, boolean allowUnbalanced) {
        if (lines == null || lines.isEmpty()) {
            throw BusinessException.of(400, "error.gl.entry.minTwoLines");
        }
        loadAndValidateAccounts(tenantId, entityId, lines);
        for (LineRequest line : lines) {
            if (!SIDES.contains(line.getSide())) {
                throw BusinessException.of(400, "error.gl.entry.invalidSide");
            }
            if (!GlTaxCalculator.isPositiveWholeYen(line.getAmount())) {
                throw BusinessException.of(400, "error.gl.entry.amountMustBePositiveYen");
            }
        }
        if (!allowUnbalanced) {
            BigDecimal debit = lines.stream().filter(l -> "DEBIT".equals(l.getSide()))
                    .map(LineRequest::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal credit = lines.stream().filter(l -> "CREDIT".equals(l.getSide()))
                    .map(LineRequest::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (debit.compareTo(credit) != 0 || debit.signum() <= 0) {
                throw BusinessException.of(400, "error.gl.entry.unbalanced",
                        debit.toPlainString(), credit.toPlainString());
            }
        }
    }

    private Map<Long, GlAccount> loadAndValidateAccounts(String tenantId, Long entityId, List<LineRequest> lines) {
        Set<Long> accountIds = lines.stream().map(LineRequest::getAccountId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        List<GlAccount> accounts = accountMapper.selectList(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId)
                .in(GlAccount::getId, accountIds));
        Map<Long, GlAccount> map = accounts.stream().collect(Collectors.toMap(GlAccount::getId, a -> a));
        for (Long id : accountIds) {
            if (!map.containsKey(id)) {
                throw BusinessException.of(400, "error.gl.account.notFound");
            }
        }
        return map;
    }

    private void insertDraftLines(String tenantId, Long draftId, List<LineRequest> lines) {
        int no = 1;
        for (LineRequest req : lines) {
            GlDraftLine l = new GlDraftLine();
            l.setTenantId(tenantId);
            l.setDraftId(draftId);
            l.setLineNo(no++);
            l.setSide(req.getSide());
            l.setAccountId(req.getAccountId());
            l.setSubledgerType(req.getSubledgerType() == null || req.getSubledgerType().isBlank()
                    ? "NONE" : req.getSubledgerType());
            l.setSubledgerId(req.getSubledgerId());
            l.setSubledgerName(blankToNull(req.getSubledgerName()));
            l.setAmount(req.getAmount().setScale(0, RoundingMode.UNNECESSARY));
            l.setTaxCode(blankToNull(req.getTaxCode()));
            l.setTaxAmount(req.getTaxAmount() == null ? BigDecimal.ZERO
                    : req.getTaxAmount().setScale(0, RoundingMode.DOWN));
            l.setCounterpartyRegNo(blankToNull(req.getCounterpartyRegNo()));
            l.setInvoiceRegistered(req.getInvoiceRegistered());
            l.setDescription(blankToNull(req.getDescription()));
            l.setQuantity(req.getQuantity());
            l.setUnitPrice(req.getUnitPrice());
            draftLineMapper.insert(l);
        }
    }

    private DraftView toDraftView(String tenantId, GlDraft draft) {
        List<GlDraftLine> lines = draftLineMapper.selectList(new LambdaQueryWrapper<GlDraftLine>()
                .eq(GlDraftLine::getTenantId, tenantId)
                .eq(GlDraftLine::getDraftId, draft.getId())
                .orderByAsc(GlDraftLine::getLineNo));
        Set<Long> accountIds = lines.stream().map(GlDraftLine::getAccountId).collect(Collectors.toSet());
        Map<Long, GlAccount> accountMap = accountIds.isEmpty() ? Map.of()
                : accountMapper.selectBatchIds(accountIds).stream()
                .collect(Collectors.toMap(GlAccount::getId, a -> a));
        BigDecimal debit = BigDecimal.ZERO;
        BigDecimal credit = BigDecimal.ZERO;
        List<LineView> lineViews = new ArrayList<>();
        for (GlDraftLine l : lines) {
            if ("DEBIT".equals(l.getSide())) {
                debit = debit.add(l.getAmount());
            } else {
                credit = credit.add(l.getAmount());
            }
            GlAccount a = accountMap.get(l.getAccountId());
            LineView lv = new LineView();
            lv.setId(l.getId());
            lv.setLineNo(l.getLineNo());
            lv.setSide(l.getSide());
            lv.setAccountId(l.getAccountId());
            lv.setAccountCode(a == null ? null : a.getCode());
            lv.setAccountName(a == null ? null : a.getName());
            lv.setAccountCategory(a == null ? null : a.getCategory());
            lv.setSubledgerType(l.getSubledgerType());
            lv.setSubledgerId(l.getSubledgerId());
            lv.setSubledgerName(l.getSubledgerName());
            lv.setAmount(l.getAmount());
            lv.setTaxCode(l.getTaxCode());
            lv.setTaxAmount(l.getTaxAmount());
            lv.setCounterpartyRegNo(l.getCounterpartyRegNo());
            lv.setInvoiceRegistered(l.getInvoiceRegistered());
            lv.setDescription(l.getDescription());
            lv.setQuantity(l.getQuantity());
            lv.setUnitPrice(l.getUnitPrice());
            lineViews.add(lv);
        }
        List<AttachmentView> atts = attachmentMapper.selectList(new LambdaQueryWrapper<GlEntryAttachment>()
                        .eq(GlEntryAttachment::getTenantId, tenantId)
                        .eq(GlEntryAttachment::getDraftId, draft.getId())
                        .orderByAsc(GlEntryAttachment::getId))
                .stream().map(this::toAttachmentView).toList();
        DraftView v = new DraftView();
        v.setId(draft.getId());
        v.setLegalEntityId(draft.getLegalEntityId());
        v.setTransactionDate(draft.getTransactionDate());
        v.setEntryType(draft.getEntryType());
        v.setSummary(draft.getSummary());
        v.setPriorMonthFlag(draft.getPriorMonthFlag());
        v.setTemplateId(draft.getTemplateId());
        v.setTotalDebit(debit);
        v.setTotalCredit(credit);
        v.setDifference(debit.subtract(credit));
        v.setCreatedAt(draft.getCreatedAt());
        v.setUpdatedAt(draft.getUpdatedAt());
        v.setLines(lineViews);
        v.setAttachments(atts);
        return v;
    }

    private EntryView toEntryView(String tenantId, GlEntry entry) {
        List<GlLine> lines = lineMapper.selectList(new LambdaQueryWrapper<GlLine>()
                .eq(GlLine::getTenantId, tenantId)
                .eq(GlLine::getEntryId, entry.getId())
                .orderByAsc(GlLine::getLineNo));
        List<AttachmentView> atts = attachmentMapper.selectList(new LambdaQueryWrapper<GlEntryAttachment>()
                        .eq(GlEntryAttachment::getTenantId, tenantId)
                        .eq(GlEntryAttachment::getEntryId, entry.getId())
                        .orderByAsc(GlEntryAttachment::getId))
                .stream().map(this::toAttachmentView).toList();
        Long revId = entryMapper.findReversalId(tenantId, entry.getId());
        List<Long> corrIds = entryMapper.findCorrectionIds(tenantId, entry.getId());
        return mapEntryView(entry, lines, atts, revId, corrIds);
    }

    public static EntryView mapEntryView(GlEntry entry, List<GlLine> lines,
                                         List<AttachmentView> atts,
                                         Long linkedReversalEntryId,
                                         List<Long> linkedCorrectionIds) {
        EntryView v = new EntryView();
        v.setId(entry.getId());
        v.setLegalEntityId(entry.getLegalEntityId());
        v.setPeriodId(entry.getPeriodId());
        v.setEntryNumber(entry.getEntryNumber());
        v.setTransactionDate(entry.getTransactionDate());
        v.setEnteredAt(entry.getEnteredAt());
        v.setEnteredBy(entry.getEnteredBy());
        v.setEnteredByName(entry.getEnteredByName());
        v.setConfirmedBy(entry.getConfirmedBy());
        v.setConfirmedByName(entry.getConfirmedByName());
        v.setSummary(entry.getSummary());
        v.setEntryType(entry.getEntryType());
        v.setSourceType(entry.getSourceType());
        v.setSourceId(entry.getSourceId());
        v.setSourceEvent(entry.getSourceEvent());
        v.setOriginalEntryId(entry.getOriginalEntryId());
        v.setReversalEntryId(entry.getReversalEntryId());
        v.setLinkedReversalEntryId(linkedReversalEntryId);
        v.setLinkedCorrectionEntryIds(linkedCorrectionIds == null ? List.of() : linkedCorrectionIds);
        v.setReversed(linkedReversalEntryId != null);
        v.setLateEntryFlag(entry.getLateEntryFlag());
        v.setPriorMonthFlag(entry.getPriorMonthFlag());
        v.setReason(entry.getReason());
        v.setTotalDebit(entry.getTotalDebit());
        v.setTotalCredit(entry.getTotalCredit());
        v.setLines(lines.stream().map(l -> {
            LineView lv = new LineView();
            lv.setId(l.getId());
            lv.setLineNo(l.getLineNo());
            lv.setSide(l.getSide());
            lv.setAccountId(l.getAccountId());
            lv.setAccountCode(l.getAccountCode());
            lv.setAccountName(l.getAccountName());
            lv.setAccountCategory(l.getAccountCategory());
            lv.setSubledgerType(l.getSubledgerType());
            lv.setSubledgerId(l.getSubledgerId());
            lv.setSubledgerName(l.getSubledgerName());
            lv.setAmount(l.getAmount());
            lv.setTaxCode(l.getTaxCode());
            lv.setTaxCodeName(l.getTaxCodeName());
            lv.setTaxRate(l.getTaxRate());
            lv.setDeductibleRatio(l.getDeductibleRatio());
            lv.setTaxAmount(l.getTaxAmount());
            lv.setCounterpartyRegNo(l.getCounterpartyRegNo());
            lv.setInvoiceRegistered(l.getInvoiceRegistered());
            lv.setDescription(l.getDescription());
            lv.setQuantity(l.getQuantity());
            lv.setUnitPrice(l.getUnitPrice());
            return lv;
        }).toList());
        v.setAttachments(atts == null ? List.of() : atts);
        return v;
    }

    private AttachmentView toAttachmentView(GlEntryAttachment att) {
        AttachmentView v = new AttachmentView();
        v.setId(att.getId());
        v.setDraftId(att.getDraftId());
        v.setEntryId(att.getEntryId());
        v.setOriginalName(att.getOriginalName());
        v.setContentType(att.getContentType());
        v.setFileSize(att.getFileSize());
        v.setUploadedAt(att.getUploadedAt());
        return v;
    }

    private LineRequest toLineRequest(GlDraftLine l) {
        LineRequest req = new LineRequest();
        req.setSide(l.getSide());
        req.setAccountId(l.getAccountId());
        req.setSubledgerType(l.getSubledgerType());
        req.setSubledgerId(l.getSubledgerId());
        req.setSubledgerName(l.getSubledgerName());
        req.setAmount(l.getAmount());
        req.setTaxCode(l.getTaxCode());
        req.setTaxAmount(l.getTaxAmount());
        req.setCounterpartyRegNo(l.getCounterpartyRegNo());
        req.setInvoiceRegistered(l.getInvoiceRegistered());
        req.setDescription(l.getDescription());
        req.setQuantity(l.getQuantity());
        req.setUnitPrice(l.getUnitPrice());
        return req;
    }

    private static String normalizeDraftType(String type) {
        return (type == null || type.isBlank()) ? "NORMAL" : type.trim();
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
