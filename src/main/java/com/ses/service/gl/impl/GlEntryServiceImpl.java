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
import com.ses.entity.SysUser;
import com.ses.entity.gl.GlAccount;
import com.ses.entity.gl.GlAutoJournalPending;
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
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.gl.GlAccountMapper;
import com.ses.mapper.gl.GlAutoJournalPendingMapper;
import com.ses.mapper.gl.GlDraftLineMapper;
import com.ses.mapper.gl.GlDraftMapper;
import com.ses.mapper.gl.GlEntryAttachmentMapper;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.mapper.gl.GlLineMapper;
import com.ses.mapper.gl.GlPeriodSequenceMapper;
import com.ses.mapper.gl.GlRecurringDraftLogMapper;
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
import java.util.HashSet;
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
    /** 金額列（DECIMAL(18,0)）に入る最大の円額。超える入力はDB例外(500)にせず400で断る（#1677）。 */
    static final BigDecimal MAX_YEN_AMOUNT = new BigDecimal("999999999999999999");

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
    private final GlRecurringDraftLogMapper recurringDraftLogMapper;
    private final GlAutoJournalPendingMapper pendingMapper;
    private final com.ses.mapper.gl.GlActiveSourceEntryMapper activeSourceEntryMapper;
    private final com.ses.mapper.gl.GlDirectPostRequestMapper directPostRequestMapper;
    private final SysUserMapper sysUserMapper;
    private final FileStorageService fileStorageService;
    private final Clock clock;

    /** 仕訳取消時に銀行明細の対応づけを解除する（#1573）。循環参照を避けるため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlBankStatementUnlinkService glBankStatementUnlinkService;

    /** 口座補助ID（BANK_ACCOUNT）の法人整合検証用（#1573）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.IssuerBankAccountMapper issuerBankAccountMapper;

    /** 下書き確定・削除・取消時の連携通知（#1575 固定資産・前払費用）。循環参照を避けるため任意・遅延注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private List<com.ses.service.gl.GlDraftLifecycleListener> draftLifecycleListeners;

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
        return createDraftWithSource(request, "MANUAL", null, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DraftView createDraftWithSource(DraftSaveRequest request, String sourceType, Long sourceId, String sourceEvent) {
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
        draft.setSourceType(sourceType == null || sourceType.isBlank() ? "MANUAL" : sourceType.trim());
        draft.setSourceId(sourceId);
        draft.setSourceEvent(blankToNull(sourceEvent));
        draft.setCreatedBy(scopeService.currentUserId());
        draft.setUpdatedBy(scopeService.currentUserId());
        draft.setVersion(0);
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
        if (draftLifecycleListeners != null) {
            for (com.ses.service.gl.GlDraftLifecycleListener l : draftLifecycleListeners) {
                l.beforeDraftUpdated(tenantId, draftId);
            }
        }
        validateDraftHeader(request);
        validateDraftLines(tenantId, draft.getLegalEntityId(), request.getLines(), true);
        if (request.getVersion() != null && !Objects.equals(draft.getVersion(), request.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }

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
        if (draftLifecycleListeners != null) {
            for (com.ses.service.gl.GlDraftLifecycleListener l : draftLifecycleListeners) {
                l.onDraftDeleted(tenantId, draftId);
            }
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public EntryView postDraft(Long draftId) {
        return postDraft(draftId, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public EntryView postDraft(Long draftId, Integer expectedVersion) {
        String tenantId = scopeService.requireTenantId();
        GlDraft draft = draftMapper.selectByIdForUpdate(draftId, tenantId);
        if (draft == null) {
            throw BusinessException.of(404, "error.gl.draft.notFound");
        }
        scopeService.assertEntityAccess(draft.getTenantId(), draft.getLegalEntityId());
        if (expectedVersion != null && !Objects.equals(draft.getVersion(), expectedVersion)) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        Long entityId = scopeService.requireLegalEntityAccess(draft.getLegalEntityId());
        List<GlDraftLine> draftLines = draftLineMapper.selectList(new LambdaQueryWrapper<GlDraftLine>()
                .eq(GlDraftLine::getTenantId, tenantId)
                .eq(GlDraftLine::getDraftId, draftId)
                .orderByAsc(GlDraftLine::getLineNo));
        List<LineRequest> lineRequests = draftLines.stream().map(this::toLineRequest).toList();

        Long enteredBy = draft.getCreatedBy() != null ? draft.getCreatedBy() : scopeService.currentUserId();
        String enteredByName = resolveUserName(enteredBy, scopeService.currentUserName());
        String srcType = (draft.getSourceType() == null || draft.getSourceType().isBlank()) ? "MANUAL" : draft.getSourceType();
        GlEntry entry = postInternal(
                tenantId,
                entityId,
                draft.getTransactionDate(),
                draft.getEntryType(),
                draft.getSummary(),
                srcType,
                draft.getSourceId(),
                draft.getSourceEvent(),
                null,
                null,
                null,
                null,
                Integer.valueOf(1).equals(draft.getPriorMonthFlag()) ? 1 : 0,
                null,
                draft.getId(),
                lineRequests,
                null,
                enteredBy,
                enteredByName,
                scopeService.currentUserId(),
                scopeService.currentUserName()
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

        if (draftLifecycleListeners != null) {
            for (com.ses.service.gl.GlDraftLifecycleListener l : draftLifecycleListeners) {
                l.onDraftPosted(tenantId, draftId, entry);
            }
        }
        return toEntryView(tenantId, entry);
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public EntryView postDirect(DraftSaveRequest request) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(request.getLegalEntityId());
        validateDraftHeader(request);
        String requestKey = request.getRequestKey() == null || request.getRequestKey().isBlank()
                ? null : request.getRequestKey().trim();
        if (requestKey != null) {
            // GL-R16: 番号を先に取る。同じ番号の 2 回目は、先の計上の commit を待ってからその仕訳を返す
            try {
                directPostRequestMapper.claim(tenantId, entityId, requestKey);
            } catch (DuplicateKeyException dup) {
                Long postedId = directPostRequestMapper.selectEntryIdForUpdate(tenantId, entityId, requestKey);
                GlEntry posted = postedId == null ? null : entryMapper.selectById(postedId);
                if (posted == null) {
                    throw BusinessException.of(409, "error.common.optimisticLock");
                }
                return toEntryView(tenantId, posted);
            }
        }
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
                request.getLines(),
                null,
                scopeService.currentUserId(),
                scopeService.currentUserName(),
                scopeService.currentUserId(),
                scopeService.currentUserName()
        );
        if (requestKey != null) {
            directPostRequestMapper.complete(tenantId, entityId, requestKey, entry.getId());
        }
        return toEntryView(tenantId, entry);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public GlEntry postAutoEntry(AutoEntryCommand command) {
        String actorName = resolveUserName(command.actorId(),
                command.actorName() != null && !command.actorName().isBlank() ? command.actorName() : "system");
        GlEntry entry = postInternal(
                command.tenantId(),
                command.legalEntityId(),
                command.transactionDate(),
                command.entryType() == null || command.entryType().isBlank() ? "NORMAL" : command.entryType(),
                command.summary(),
                command.sourceType(),
                command.sourceId(),
                command.sourceEvent(),
                null,
                null,
                null,
                null,
                command.priorMonthFlag(),
                command.reason(),
                null,
                command.lines(),
                null,
                command.actorId(),
                actorName,
                command.actorId(),
                actorName
        );
        claimSource(entry);
        return entry;
    }

    /** 同じ元データ・同じ種類の生きている自動仕訳が既にあれば、計上ごと断る（GL-R02。DB の一意キーで守る）。 */
    private void claimSource(GlEntry entry) {
        if (entry.getSourceType() == null || entry.getSourceId() == null || entry.getSourceEvent() == null) {
            return;
        }
        String key = entry.getSourceEvent().indexOf(':') >= 0
                ? entry.getSourceEvent() : entry.getSourceId() + ":" + entry.getSourceEvent();
        try {
            activeSourceEntryMapper.claim(entry.getTenantId(), entry.getLegalEntityId(), entry.getSourceType(), key, entry.getId());
        } catch (DuplicateKeyException ex) {
            throw BusinessException.of(409, "error.gl.entry.sourceAlreadyPosted");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public GlEntry reverseAutoEntry(String tenantId, Long legalEntityId, Long originalEntryId,
                                    String sourceType, Long sourceId, String sourceEvent,
                                    LocalDate requestedDate, String reason,
                                    Long actorId, String actorName) {
        GlEntry original = entryMapper.selectById(originalEntryId);
        if (original == null || !Objects.equals(tenantId, original.getTenantId())
                || !Objects.equals(legalEntityId, original.getLegalEntityId())) {
            throw BusinessException.of(404, "error.gl.entry.notFound");
        }
        if ("REVERSAL".equals(original.getEntryType())) {
            throw BusinessException.of(409, "error.gl.entry.cannotReverseReversal");
        }
        if (entryMapper.findReversalId(tenantId, originalEntryId) != null) {
            throw BusinessException.of(409, "error.gl.entry.alreadyReversed");
        }
        String resolvedName = resolveUserName(actorId,
                actorName != null && !actorName.isBlank() ? actorName : "system");
        return createReversalInternal(tenantId, legalEntityId, original, requestedDate, reason,
                sourceType, sourceId, sourceEvent, actorId, resolvedName);
    }

    @Override
    public List<Long> findActiveEntryIdsBySource(String tenantId, Long legalEntityId,
                                                 String sourceType, Long sourceId, List<String> sourceEvents) {
        LambdaQueryWrapper<GlEntry> w = new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getTenantId, tenantId)
                .eq(GlEntry::getLegalEntityId, legalEntityId)
                .eq(GlEntry::getSourceType, sourceType)
                .eq(GlEntry::getSourceId, sourceId)
                .ne(GlEntry::getEntryType, "REVERSAL")
                .orderByDesc(GlEntry::getId);
        if (sourceEvents != null && !sourceEvents.isEmpty()) {
            w.in(GlEntry::getSourceEvent, sourceEvents);
        }
        List<GlEntry> entries = entryMapper.selectList(w);
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        List<Long> ids = entries.stream().map(GlEntry::getId).toList();
        List<Long> reversed = entryMapper.selectReversedTargetIdsForUpdate(tenantId, ids);
        Set<Long> reversedSet = reversed == null ? Set.of() : new HashSet<>(reversed);
        return ids.stream().filter(id -> !reversedSet.contains(id)).toList();
    }

    @Override
    public List<GlEntry> findActiveEntriesBySourceEvent(String tenantId, Long legalEntityId,
                                                        String sourceType, String sourceEvent) {
        if (sourceEvent == null || sourceEvent.isBlank()) {
            return List.of();
        }
        List<GlEntry> entries = entryMapper.selectList(new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getTenantId, tenantId)
                .eq(GlEntry::getLegalEntityId, legalEntityId)
                .eq(GlEntry::getSourceType, sourceType)
                .eq(GlEntry::getSourceEvent, sourceEvent)
                .ne(GlEntry::getEntryType, "REVERSAL")
                .orderByDesc(GlEntry::getId));
        return filterUnreversed(tenantId, entries);
    }

    @Override
    public List<GlEntry> findActiveEntriesBySourceEventPrefix(String tenantId, Long legalEntityId,
                                                              String sourceType, String sourceEventPrefix) {
        if (sourceEventPrefix == null || sourceEventPrefix.isBlank()) {
            return List.of();
        }
        List<GlEntry> entries = entryMapper.selectList(new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getTenantId, tenantId)
                .eq(GlEntry::getLegalEntityId, legalEntityId)
                .eq(GlEntry::getSourceType, sourceType)
                .likeRight(GlEntry::getSourceEvent, sourceEventPrefix)
                .ne(GlEntry::getEntryType, "REVERSAL")
                .orderByDesc(GlEntry::getId));
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        // LIKE ワイルドカード衝突を防ぐため Java 側でも接頭辞完全一致を確認する
        List<GlEntry> exact = entries.stream()
                .filter(e -> e.getSourceEvent() != null && e.getSourceEvent().startsWith(sourceEventPrefix))
                .toList();
        return filterUnreversed(tenantId, exact);
    }

    private List<GlEntry> filterUnreversed(String tenantId, List<GlEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        List<Long> ids = entries.stream().map(GlEntry::getId).toList();
        List<Long> reversed = entryMapper.selectReversedTargetIdsForUpdate(tenantId, ids);
        Set<Long> reversedSet = reversed == null ? Set.of() : new HashSet<>(reversed);
        return entries.stream().filter(e -> !reversedSet.contains(e.getId())).toList();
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
        assertManualReversible(original, false);
        if (entryMapper.findReversalId(tenantId, entryId) != null) {
            throw BusinessException.of(409, "error.gl.entry.alreadyReversed");
        }
        // 第4回中1: 消費税精算・法人税等の取消は元の月が開いている時のみ許可（翌期への取消漏れ防止）
        if (original.getSourceType() != null
                && YEAR_END_REVERSIBLE_SOURCES.contains(original.getSourceType())
                && !periodClosingService.isMonthOpen(tenantId, entityId, original.getTransactionDate())) {
            throw BusinessException.of(409, "error.gl.entry.yearEndReverseRequiresOpenMonth");
        }
        GlEntry reversal = createReversalInternal(tenantId, entityId, original,
                request.getReversalDate(), request.getReason().trim(),
                "MANUAL", null, null, scopeService.currentUserId(), scopeService.currentUserName());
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
        assertManualReversible(original, true);
        if (entryMapper.findReversalId(tenantId, entryId) != null) {
            throw BusinessException.of(409, "error.gl.entry.alreadyReversed");
        }
        GlEntry reversal = createReversalInternal(tenantId, entityId, original,
                request.getReversalDate(), request.getReason().trim(),
                "MANUAL", null, null, scopeService.currentUserId(), scopeService.currentUserName());
        GlEntry corrected = postInternal(
                tenantId,
                entityId,
                request.getCorrectedDate(),
                correctionType(original),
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
                request.getCorrectedLines(),
                null,
                scopeService.currentUserId(),
                scopeService.currentUserName(),
                scopeService.currentUserId(),
                scopeService.currentUserName()
        );
        return toEntryView(tenantId, corrected);
    }

    /**
     * GL-R09: 決算整理仕訳の訂正は、決算整理のまま計上する。
     * CORRECTION にすると、決算整理前の試算表から元の仕訳と取消だけが除かれ、訂正分だけが残って見える。
     * 訂正をさらに訂正しても、元が CLOSING_ADJ なので同じ扱いが続く。
     */
    private static String correctionType(GlEntry original) {
        return "CLOSING_ADJ".equals(original.getEntryType()) ? "CLOSING_ADJ" : "CORRECTION";
    }

    private static final java.util.Set<String> YEAR_END_REVERSIBLE_SOURCES = java.util.Set.of(
            SRC_YEAR_END_TAX_SETTLEMENT, SRC_YEAR_END_INCOME_TAX);

    private static final java.util.Set<String> LEDGER_SOURCES = java.util.Set.of(
            SRC_FIXED_ASSET_DEPRECIATION, SRC_FIXED_ASSET_DISPOSAL, SRC_DEFERRAL_TRANSFER);

    /** 固定資産・前払費用の台帳から作った仕訳か（前に作った物は MANUAL のままなので台帳からも判定する。GL-R12）。 */
    private boolean isLedgerEntry(GlEntry entry) {
        return LEDGER_SOURCES.contains(entry.getSourceType() == null ? "" : entry.getSourceType())
                || (draftLifecycleListeners != null && draftLifecycleListeners.stream()
                        .anyMatch(l -> l.isLinkedToLedger(entry.getTenantId(), entry.getId())));
    }

    private void assertManualReversible(GlEntry original, boolean forCorrection) {
        if ("REVERSAL".equals(original.getEntryType())) {
            throw BusinessException.of(409, "error.gl.entry.cannotReverseReversal");
        }
        if (original.getSourceType() != null && YEAR_END_REVERSIBLE_SOURCES.contains(original.getSourceType())) {
            if (forCorrection) {
                throw BusinessException.of(409, "error.gl.entry.yearEndEntryReverseOnly");
            }
            return;
        }
        if (SRC_DIVIDEND.equals(original.getSourceType())) {
            if (forCorrection) {
                // 訂正後の仕訳は手入力の扱いになり、株主資本等変動計算書の配当の行から外れてしまう
                throw BusinessException.of(409, "error.gl.entry.yearEndEntryReverseOnly");
            }
            return;
        }
        if (isLedgerEntry(original)) {
            if (forCorrection) {
                // 訂正すると台帳は「取消済み」「未処理」に戻るのに訂正後の仕訳がつながらず、もう一度動かすと二重になる
                throw BusinessException.of(409, "error.gl.entry.ledgerEntryReverseOnly");
            }
            return;
        }
        if (original.getSourceType() != null && !"MANUAL".equals(original.getSourceType())) {
            throw BusinessException.of(409, "error.gl.entry.autoEntryCannotManualReverse");
        }
    }

    private GlEntry createReversalInternal(String tenantId, Long entityId, GlEntry original,
                                           LocalDate requestedDate, String reason,
                                           String sourceType, Long sourceId, String sourceEvent,
                                           Long actorId, String actorName) {
        // GL-R15: 銀行明細の対応づけ（同じ行を取る）と直列にし、取り消した仕訳へ対応づけが残らないようにする
        entryMapper.lockById(original.getId());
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
        // 取消仕訳は取消日の税率・科目マスタで引き直さず、元の確定明細のスナップショットをそのまま反対側に写す（中6・中7）
        List<GlLine> snapshotReversedLines = origLines.stream().map(line -> {
            GlLine rev = new GlLine();
            rev.setTenantId(tenantId);
            rev.setSide("DEBIT".equals(line.getSide()) ? "CREDIT" : "DEBIT");
            rev.setAccountId(line.getAccountId());
            rev.setAccountCode(line.getAccountCode());
            rev.setAccountName(line.getAccountName());
            rev.setAccountCategory(line.getAccountCategory());
            rev.setDisplaySection(line.getDisplaySection());
            rev.setNormalBalance(line.getNormalBalance());
            rev.setSubledgerType(line.getSubledgerType());
            rev.setSubledgerId(line.getSubledgerId());
            rev.setSubledgerName(line.getSubledgerName());
            rev.setAmount(line.getAmount());
            rev.setTaxCode(line.getTaxCode());
            rev.setTaxCodeName(line.getTaxCodeName());
            rev.setTaxRate(line.getTaxRate());
            rev.setDeductibleRatio(line.getDeductibleRatio());
            rev.setTaxAmount(line.getTaxAmount());
            rev.setCounterpartyRegNo(line.getCounterpartyRegNo());
            rev.setInvoiceRegistered(line.getInvoiceRegistered());
            rev.setDescription(line.getDescription());
            rev.setQuantity(line.getQuantity());
            rev.setUnitPrice(line.getUnitPrice());
            return rev;
        }).toList();

        try {
            GlEntry reversal = postInternal(
                    tenantId,
                    entityId,
                    reversalDate,
                    "REVERSAL",
                    "【取消】" + original.getSummary(),
                    sourceType,
                    sourceId,
                    sourceEvent,
                    original.getId(),
                    null,
                    original.getId(),
                    null,
                    priorMonthFlag,
                    reason,
                    null,
                    null,
                    snapshotReversedLines,
                    actorId,
                    actorName,
                    actorId,
                    actorName
            );
            activeSourceEntryMapper.release(original.getId());
            if (glBankStatementUnlinkService != null) {
                glBankStatementUnlinkService.releaseByReversedEntry(tenantId, original.getId(),
                        original.getSourceType(), original.getSourceId(), original.getSourceEvent());
            }
            if (draftLifecycleListeners != null) {
                for (com.ses.service.gl.GlDraftLifecycleListener l : draftLifecycleListeners) {
                    l.onEntryReversed(tenantId, original, reversal);
                }
            }
            return reversal;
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
                                 List<LineRequest> lineRequests,
                                 List<GlLine> snapshotLines,
                                 Long enteredBy,
                                 String enteredByName,
                                 Long confirmedBy,
                                 String confirmedByName) {
        boolean useSnapshots = snapshotLines != null;
        int lineCount = useSnapshots ? snapshotLines.size() : (lineRequests == null ? 0 : lineRequests.size());
        if (lineCount < 2) {
            throw BusinessException.of(400, "error.gl.entry.minTwoLines");
        }
        GlSetting setting = settingMapper.selectEffective(tenantId, entityId, txDate);
        if (setting == null) {
            throw BusinessException.of(400, "error.gl.setting.notConfigured");
        }
        // ロック順: period → period_month (OPEN確認) → period_sequence
        GlPeriod period = periodClosingService.lockAndAssertMonthOpen(tenantId, entityId, txDate);

        BigDecimal debitTotal = BigDecimal.ZERO;
        BigDecimal creditTotal = BigDecimal.ZERO;
        List<GlLine> preparedLines = new ArrayList<>();
        int lineNo = 1;
        if (useSnapshots) {
            for (GlLine snap : snapshotLines) {
                if (!SIDES.contains(snap.getSide())) {
                    throw BusinessException.of(400, "error.gl.entry.invalidSide");
                }
                if (!GlTaxCalculator.isPositiveWholeYen(snap.getAmount())) {
                    throw BusinessException.of(400, "error.gl.entry.amountMustBePositiveYen");
                }
                assertYenAmountFits(snap.getAmount());
                assertYenAmountFits(snap.getTaxAmount());
                BigDecimal amount = snap.getAmount().setScale(0, RoundingMode.UNNECESSARY);
                if ("DEBIT".equals(snap.getSide())) {
                    debitTotal = debitTotal.add(amount);
                } else {
                    creditTotal = creditTotal.add(amount);
                }
                snap.setLineNo(lineNo++);
                snap.setAmount(amount);
                preparedLines.add(snap);
            }
        } else {
            Map<Long, GlAccount> accountMap = loadAndValidateAccounts(tenantId, entityId, lineRequests, txDate, true);
            RoundingMode roundingMode = GlTaxCalculator.parseRoundingMode(setting.getTaxRoundingMode());

            for (LineRequest req : lineRequests) {
                if (!SIDES.contains(req.getSide())) {
                    throw BusinessException.of(400, "error.gl.entry.invalidSide");
                }
                if (!GlTaxCalculator.isPositiveWholeYen(req.getAmount())) {
                    throw BusinessException.of(400, "error.gl.entry.amountMustBePositiveYen");
                }
                assertYenAmountFits(req.getAmount());
                assertYenAmountFits(req.getTaxAmount());
                assertDecimalFits(req.getQuantity(), 12, 2);
                assertDecimalFits(req.getUnitPrice(), 16, 2);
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
                String resolvedSubledgerType = req.getSubledgerType() == null || req.getSubledgerType().isBlank()
                        ? account.getSubledgerType() : req.getSubledgerType();
                line.setSubledgerType(resolvedSubledgerType);
                if ("BANK_ACCOUNT".equals(resolvedSubledgerType) && req.getSubledgerId() != null
                        && issuerBankAccountMapper != null) {
                    com.ses.entity.IssuerBankAccount bank = issuerBankAccountMapper.selectById(req.getSubledgerId());
                    if (bank == null || Integer.valueOf(1).equals(bank.getDeletedFlag())
                            || !Objects.equals(entityId, bank.getLegalEntityId())) {
                        throw BusinessException.of(400, "error.gl.bank.accountNotFound");
                    }
                }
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
        }

        if (debitTotal.compareTo(creditTotal) != 0 || debitTotal.signum() <= 0) {
            throw BusinessException.of(400, "error.gl.entry.unbalanced", debitTotal, creditTotal);
        }
        // 明細が各々上限内でも、見出し合計（DECIMAL(18,0)）を超えれば同じく400で断る（#1677）
        assertYenAmountFits(debitTotal);

        // 開始残高は未取消のものが期に1件のみ（t_gl_period FOR UPDATE 下で現在読取りし、取消後の再登録を許容）
        Long openingKey = "OPENING".equals(entryType)
                ? (openingPeriodKeyOverride != null ? openingPeriodKeyOverride : period.getId()) : null;
        if ("OPENING".equals(entryType) && hasActiveOpeningEntry(tenantId, entityId, openingKey)) {
            throw BusinessException.of(409, "error.gl.entry.openingAlreadyExists");
        }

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
        // entered_at は DB の DEFAULT CURRENT_TIMESTAMP(3) に任せる（低: 入力時刻はDB時刻）
        entry.setEnteredBy(enteredBy);
        entry.setEnteredByName(enteredByName);
        entry.setConfirmedBy(confirmedBy);
        entry.setConfirmedByName(confirmedByName);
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
        GlEntry persisted = entryMapper.selectById(entry.getId());
        if (persisted != null && persisted.getEnteredAt() != null) {
            entry.setEnteredAt(persisted.getEnteredAt());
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
        return generateMonthlyRecurringDraftsInternal(tenantId, entityId, workMonth, scopeService.currentUserId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int generateMonthlyRecurringDraftsForTenant(String tenantId, String workMonth) {
        int total = 0;
        List<Long> entityIds = settingMapper.selectList(new LambdaQueryWrapper<GlSetting>()
                        .eq(GlSetting::getTenantId, tenantId))
                .stream().map(GlSetting::getLegalEntityId).distinct().toList();
        for (Long entityId : entityIds) {
            total += generateMonthlyRecurringDraftsInternal(tenantId, entityId, workMonth, null);
        }
        return total;
    }

    private int generateMonthlyRecurringDraftsInternal(String tenantId, Long entityId, String workMonth, Long actorId) {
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
                .eq(GlAccount::getLegalEntityId, entityId)
                .eq(GlAccount::getEnabled, 1));
        Map<String, GlAccount> byCode = accounts.stream()
                .collect(Collectors.toMap(GlAccount::getCode, a -> a, (a, b) -> a));

        int created = 0;
        for (GlTemplate tpl : recurring) {
            // 並列実行時の PENDING 二重作成や下書き競合を防ぐため、ひな形行を直列化する
            GlTemplate lockedTpl = templateMapper.selectByIdForUpdate(tpl.getId(), tenantId);
            if (lockedTpl == null || !Integer.valueOf(1).equals(lockedTpl.getEnabled())
                    || !Integer.valueOf(1).equals(lockedTpl.getRecurringMonthly())) {
                continue;
            }
            // 確定・削除・日付移動後も二重生成しないよう専用ログ表で判定する（中2）
            if (recurringDraftLogMapper.countGenerated(tenantId, entityId, lockedTpl.getId(), workMonth) > 0) {
                resolveRecurringPending(tenantId, entityId, workMonth, lockedTpl.getId(), actorId, "下書き作成済のため解消");
                continue;
            }
            int day = lockedTpl.getRecurringDay() == null ? ym.lengthOfMonth()
                    : Math.min(lockedTpl.getRecurringDay(), ym.lengthOfMonth());
            LocalDate targetDate = ym.atDay(day);
            List<GlTemplateLine> tplLines = templateLineMapper.selectList(new LambdaQueryWrapper<GlTemplateLine>()
                    .eq(GlTemplateLine::getTenantId, tenantId)
                    .eq(GlTemplateLine::getTemplateId, lockedTpl.getId())
                    .orderByAsc(GlTemplateLine::getLineNo));
            List<String> missingCodes = tplLines.stream()
                    .map(GlTemplateLine::getAccountCode)
                    .filter(code -> !isAccountEffectiveOn(byCode.get(code), targetDate))
                    .distinct().toList();
            if (!missingCodes.isEmpty()) {
                // 科目不足・有効期間外時は黙って飛ばさず「止まった一覧」へ重複なく記録する（IGNORED済は復活させない）
                String reasonMsg = "ひな形「" + lockedTpl.getName() + "」の勘定科目が未登録または無効・有効期間外です: "
                        + String.join(", ", missingCodes);
                upsertRecurringPending(tenantId, entityId, workMonth, lockedTpl.getId(), reasonMsg);
                continue;
            }

            GlDraft draft = new GlDraft();
            draft.setTenantId(tenantId);
            draft.setLegalEntityId(entityId);
            draft.setTransactionDate(targetDate);
            draft.setEntryType("NORMAL");
            draft.setSummary(lockedTpl.getDefaultSummary() + "（" + workMonth + "）");
            draft.setPriorMonthFlag(0);
            draft.setTemplateId(lockedTpl.getId());
            draft.setSourceType("MANUAL");
            draft.setCreatedBy(actorId);
            draft.setUpdatedBy(actorId);
            draft.setVersion(0);
            draft.setDeletedFlag(0);
            draftMapper.insert(draft);

            int lineNo = 1;
            for (GlTemplateLine tl : tplLines) {
                GlAccount acct = byCode.get(tl.getAccountCode());
                GlDraftLine dl = new GlDraftLine();
                dl.setTenantId(tenantId);
                dl.setDraftId(draft.getId());
                dl.setLineNo(lineNo++);
                dl.setSide(tl.getSide());
                dl.setAccountId(acct.getId());
                dl.setSubledgerType(acct.getSubledgerType());
                // 仮の1円ではなく0円にし、金額を入力するまで確定できないようにする
                dl.setAmount(BigDecimal.ZERO);
                dl.setTaxCode(tl.getTaxCode());
                dl.setTaxAmount(BigDecimal.ZERO);
                dl.setDescription(tl.getDescription());
                draftLineMapper.insert(dl);
            }
            try {
                recurringDraftLogMapper.insertLog(tenantId, entityId, lockedTpl.getId(), workMonth, draft.getId());
                resolveRecurringPending(tenantId, entityId, workMonth, lockedTpl.getId(), actorId, "下書き作成により解消");
                created++;
            } catch (DuplicateKeyException ignored) {
                draftMapper.update(null, new UpdateWrapper<GlDraft>()
                        .eq("id", draft.getId()).eq("tenant_id", tenantId).set("deleted_flag", 1));
                resolveRecurringPending(tenantId, entityId, workMonth, lockedTpl.getId(), actorId, "下書き作成済のため解消");
            }
        }
        return created;
    }

    private static boolean isAccountEffectiveOn(GlAccount acct, LocalDate date) {
        if (acct == null || !Integer.valueOf(1).equals(acct.getEnabled())) {
            return false;
        }
        if (acct.getValidFrom() != null && date.isBefore(acct.getValidFrom())) {
            return false;
        }
        return acct.getValidTo() == null || !date.isAfter(acct.getValidTo());
    }

    private void upsertRecurringPending(String tenantId, Long entityId, String workMonth,
                                        Long templateId, String reasonMessage) {
        // 既に IGNORED 済みのひな形×月は、同じ月の再実行で PENDING を復活させない
        if (pendingMapper.countIgnored(tenantId, entityId, workMonth,
                "RECURRING_TEMPLATE", templateId, "MONTHLY_DRAFT") > 0) {
            return;
        }
        List<GlAutoJournalPending> existing = pendingMapper.selectActivePendingForUpdate(
                tenantId, entityId, workMonth, "RECURRING_TEMPLATE", templateId, "MONTHLY_DRAFT");
        if (existing != null && !existing.isEmpty()) {
            GlAutoJournalPending first = existing.get(0);
            if (!Objects.equals(first.getReasonMessage(), reasonMessage)) {
                pendingMapper.update(null, new UpdateWrapper<GlAutoJournalPending>()
                        .eq("id", first.getId())
                        .eq("tenant_id", tenantId)
                        .set("reason_message", reasonMessage));
            }
            return;
        }
        GlAutoJournalPending p = new GlAutoJournalPending();
        p.setTenantId(tenantId);
        p.setLegalEntityId(entityId);
        p.setWorkMonth(workMonth);
        p.setSourceType("RECURRING_TEMPLATE");
        p.setSourceId(templateId);
        p.setSourceEvent("MONTHLY_DRAFT");
        p.setReasonCode("TEMPLATE_ACCOUNT_MISSING");
        p.setReasonMessage(reasonMessage);
        p.setStatus("PENDING");
        pendingMapper.insert(p);
    }

    private void resolveRecurringPending(String tenantId, Long entityId, String workMonth,
                                         Long templateId, Long actorId, String note) {
        List<GlAutoJournalPending> existing = pendingMapper.selectActivePendingForUpdate(
                tenantId, entityId, workMonth, "RECURRING_TEMPLATE", templateId, "MONTHLY_DRAFT");
        if (existing == null || existing.isEmpty()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        List<Long> ids = existing.stream().map(GlAutoJournalPending::getId).toList();
        pendingMapper.update(null, new UpdateWrapper<GlAutoJournalPending>()
                .eq("tenant_id", tenantId)
                .in("id", ids)
                .eq("status", "PENDING")
                .set("status", "RESOLVED")
                .set("resolution_note", note)
                .set("resolved_at", now)
                .set("resolved_by", actorId));
    }

    private boolean hasActiveOpeningEntry(String tenantId, Long entityId, Long periodId) {
        List<Long> openingIds = entryMapper.selectOpeningIdsForUpdate(tenantId, entityId, periodId);
        if (openingIds == null || openingIds.isEmpty()) {
            return false;
        }
        List<Long> reversed = entryMapper.selectReversedTargetIdsForUpdate(tenantId, openingIds);
        Set<Long> reversedSet = reversed == null ? Set.of() : new HashSet<>(reversed);
        return openingIds.stream().anyMatch(id -> !reversedSet.contains(id));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AttachmentView uploadDraftAttachment(Long draftId, MultipartFile file) {
        String tenantId = scopeService.requireTenantId();
        // 確定と同時実行されたときに下書き側に証憑が残らないよう行ロックを取る
        GlDraft draft = draftMapper.selectByIdForUpdate(draftId, tenantId);
        if (draft == null) {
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

    /** 円額が DECIMAL(18,0) の範囲を超えていないか（#1677）。null は対象外。 */
    static void assertYenAmountFits(BigDecimal value) {
        if (value != null && value.abs().compareTo(MAX_YEN_AMOUNT) > 0) {
            throw BusinessException.of(400, "error.gl.validation.amountTooLarge");
        }
    }

    /** 小数つき数値が列の整数部・小数部桁数を超えていないか（#1677）。null は対象外。 */
    static void assertDecimalFits(BigDecimal value, int integerDigits, int fractionDigits) {
        if (value == null) {
            return;
        }
        BigDecimal stripped = value.stripTrailingZeros();
        int actualInteger = Math.max(stripped.precision() - stripped.scale(), 0);
        int actualFraction = Math.max(stripped.scale(), 0);
        if (actualInteger > integerDigits || actualFraction > fractionDigits) {
            throw BusinessException.of(400, "error.gl.validation.numberTooLarge");
        }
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
        loadAndValidateAccounts(tenantId, entityId, lines, null, false);
        for (LineRequest line : lines) {
            if (!SIDES.contains(line.getSide())) {
                throw BusinessException.of(400, "error.gl.entry.invalidSide");
            }
            if (line.getAmount() == null || line.getAmount().signum() < 0
                    || line.getAmount().stripTrailingZeros().scale() > 0) {
                throw BusinessException.of(400, "error.gl.entry.amountMustBePositiveYen");
            }
            assertYenAmountFits(line.getAmount());
            assertYenAmountFits(line.getTaxAmount());
            assertDecimalFits(line.getQuantity(), 12, 2);
            assertDecimalFits(line.getUnitPrice(), 16, 2);
        }
        if (!allowUnbalanced) {
            BigDecimal debit = lines.stream().filter(l -> "DEBIT".equals(l.getSide()))
                    .map(LineRequest::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal credit = lines.stream().filter(l -> "CREDIT".equals(l.getSide()))
                    .map(LineRequest::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (debit.compareTo(credit) != 0 || debit.signum() <= 0) {
                throw BusinessException.of(400, "error.gl.entry.unbalanced", debit, credit);
            }
        }
    }

    private Map<Long, GlAccount> loadAndValidateAccounts(String tenantId, Long entityId, List<LineRequest> lines,
                                                         LocalDate txDate, boolean enforceActive) {
        Set<Long> accountIds = lines.stream().map(LineRequest::getAccountId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        List<GlAccount> accounts = accountMapper.selectList(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId)
                .in(GlAccount::getId, accountIds));
        Map<Long, GlAccount> map = accounts.stream().collect(Collectors.toMap(GlAccount::getId, a -> a));
        for (Long id : accountIds) {
            GlAccount acct = map.get(id);
            if (acct == null) {
                throw BusinessException.of(400, "error.gl.account.notFound");
            }
            if (enforceActive) {
                if (!Integer.valueOf(1).equals(acct.getEnabled())) {
                    throw BusinessException.of(400, "error.gl.account.disabledOrOutOfPeriod");
                }
                if (txDate != null) {
                    if (acct.getValidFrom() != null && txDate.isBefore(acct.getValidFrom())) {
                        throw BusinessException.of(400, "error.gl.account.disabledOrOutOfPeriod");
                    }
                    if (acct.getValidTo() != null && txDate.isAfter(acct.getValidTo())) {
                        throw BusinessException.of(400, "error.gl.account.disabledOrOutOfPeriod");
                    }
                }
            }
        }
        return map;
    }

    private String resolveUserName(Long userId, String fallback) {
        if (userId == null) {
            return fallback;
        }
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null) {
            return fallback;
        }
        return (user.getRealName() != null && !user.getRealName().isBlank())
                ? user.getRealName() : user.getUsername();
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
        v.setVersion(draft.getVersion());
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
        EntryView view = mapEntryView(entry, lines, atts, revId, corrIds);
        fillRelatedEntryNumbers(tenantId, entry, view, revId, corrIds);
        return view;
    }

    /**
     * 関連リンクの表示用に、元・取消・訂正の仕訳番号と期番号を埋める（#1667）。
     * 内部IDは遷移用に残し、画面の「#n」は仕訳番号にする。期をまたぐ取消・訂正でも
     * 番号を取り違えないよう、期番号も一緒に返す。
     */
    private void fillRelatedEntryNumbers(String tenantId, GlEntry entry, EntryView view,
                                         Long linkedReversalId, List<Long> correctionIds) {
        java.util.LinkedHashSet<Long> ids = new java.util.LinkedHashSet<>();
        ids.add(entry.getId());
        if (entry.getOriginalEntryId() != null) ids.add(entry.getOriginalEntryId());
        if (entry.getReversalEntryId() != null) ids.add(entry.getReversalEntryId());
        if (linkedReversalId != null) ids.add(linkedReversalId);
        ids.addAll(correctionIds);
        Map<Long, com.ses.dto.gl.GlJournalDtos.LinkedEntryView> byId = new HashMap<>();
        for (Map<String, Object> row : entryMapper.selectEntryNumbersByIds(tenantId, List.copyOf(ids))) {
            com.ses.dto.gl.GlJournalDtos.LinkedEntryView linked =
                    new com.ses.dto.gl.GlJournalDtos.LinkedEntryView();
            linked.setId(asLong(col(row, "id")));
            linked.setEntryNumber(asInt(col(row, "entryNumber")));
            linked.setPeriodNumber(asInt(col(row, "periodNumber")));
            if (linked.getId() != null) {
                byId.put(linked.getId(), linked);
            }
        }
        view.setPeriodNumber(numberOf(byId, entry.getId(), true));
        view.setOriginalEntryNumber(numberOf(byId, entry.getOriginalEntryId(), false));
        view.setOriginalPeriodNumber(numberOf(byId, entry.getOriginalEntryId(), true));
        view.setReversalEntryNumber(numberOf(byId, entry.getReversalEntryId(), false));
        view.setReversalPeriodNumber(numberOf(byId, entry.getReversalEntryId(), true));
        view.setLinkedReversalEntryNumber(numberOf(byId, linkedReversalId, false));
        view.setLinkedReversalPeriodNumber(numberOf(byId, linkedReversalId, true));
        view.setLinkedCorrections(correctionIds.stream().map(byId::get)
                .filter(java.util.Objects::nonNull).toList());
    }

    private static Integer numberOf(Map<Long, com.ses.dto.gl.GlJournalDtos.LinkedEntryView> byId,
                                    Long id, boolean period) {
        com.ses.dto.gl.GlJournalDtos.LinkedEntryView linked = id == null ? null : byId.get(id);
        return linked == null ? null : (period ? linked.getPeriodNumber() : linked.getEntryNumber());
    }

    /** H2は列名を大文字で返すため、大小文字を問わず読む。 */
    private static Object col(Map<String, Object> row, String key) {
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static Long asLong(Object value) {
        return value instanceof Number n ? n.longValue() : null;
    }

    private static Integer asInt(Object value) {
        return value instanceof Number n ? n.intValue() : null;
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
