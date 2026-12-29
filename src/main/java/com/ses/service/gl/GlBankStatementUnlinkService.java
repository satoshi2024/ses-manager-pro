package com.ses.service.gl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.gl.BankStatementLine;
import com.ses.entity.gl.BankStatementLineLink;
import com.ses.entity.gl.GlEntry;
import com.ses.mapper.gl.BankStatementLineLinkMapper;
import com.ses.mapper.gl.BankStatementLineMapper;
import com.ses.mapper.gl.GlEntryMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 入金取消・BP支払の未払戻し・仕訳の取消に合わせて、銀行明細の対応づけを外し
 * 明細を未処理（UNPROCESSED）へ戻す低レベルサービス（#1573）。
 *
 * <p>{@code GlBankStatementServiceImpl} は {@code InvoiceService} / {@code GlEntryService}
 * に依存するため、循環参照を避ける目的で mapper のみに依存する本クラスを分離する。</p>
 */
@Service
@RequiredArgsConstructor
public class GlBankStatementUnlinkService {

    private final BankStatementLineMapper lineMapper;
    private final BankStatementLineLinkMapper linkMapper;

    /**
     * 循環参照を避けつつ BANK_STATEMENT_LINE の手数料仕訳等を反対仕訳で取り消すための任意注入（#1573）。
     */
    @Autowired(required = false)
    private GlEntryMapper entryMapper;

    @Autowired(required = false)
    private ObjectProvider<GlEntryService> entryServiceProvider;

    @Autowired(required = false)
    private Clock clock;

    /** 指定業務データ（INVOICE_PAYMENT / BP_PAYMENT / EXPENSE_REQUEST 等）に紐づく明細を解除して未処理へ戻す。 */
    @Transactional(rollbackFor = Exception.class)
    public void releaseByTarget(String tenantId, String linkType, Long targetId) {
        if (tenantId == null || linkType == null || targetId == null) {
            return;
        }
        List<BankStatementLineLink> hits = linkMapper.selectList(
                new LambdaQueryWrapper<BankStatementLineLink>()
                        .eq(BankStatementLineLink::getTenantId, tenantId)
                        .eq(BankStatementLineLink::getLinkType, linkType)
                        .eq(BankStatementLineLink::getTargetId, targetId));
        if (hits == null || hits.isEmpty()) {
            return;
        }
        Set<Long> lineIds = new TreeSet<>();
        for (BankStatementLineLink hit : hits) {
            if (hit.getLineId() != null) {
                lineIds.add(hit.getLineId());
            }
        }
        releaseLines(lineIds, null);
    }

    /** 取り消された仕訳（originalEntryId）に紐づく明細（口座間振替は両側）を解除して未処理へ戻す。 */
    @Transactional(rollbackFor = Exception.class)
    public void releaseByReversedEntry(String tenantId, Long reversedEntryId) {
        releaseByReversedEntry(tenantId, reversedEntryId, null, null, null);
    }

    /**
     * 取り消された仕訳に紐づく明細を解除して未処理へ戻す。
     * 経費の支払仕訳（EXPENSE_PAID）は未払戻しAPIが無いため、元データ種別のリンク（EXPENSE_REQUEST）も解放する。
     */
    @Transactional(rollbackFor = Exception.class)
    public void releaseByReversedEntry(String tenantId, Long reversedEntryId,
                                       String sourceType, Long sourceId, String sourceEvent) {
        if (tenantId == null || reversedEntryId == null) {
            return;
        }
        Set<Long> lineIds = new TreeSet<>();
        List<BankStatementLineLink> links = linkMapper.selectList(
                new LambdaQueryWrapper<BankStatementLineLink>()
                        .eq(BankStatementLineLink::getTenantId, tenantId)
                        .and(w -> w.eq(BankStatementLineLink::getGlEntryId, reversedEntryId)
                                .or(o -> o.eq(BankStatementLineLink::getLinkType, BankStatementLineLink.GL_ENTRY)
                                        .eq(BankStatementLineLink::getTargetId, reversedEntryId))));
        if (links != null) {
            for (BankStatementLineLink link : links) {
                if (link.getLineId() != null) {
                    lineIds.add(link.getLineId());
                }
            }
        }
        if (GlAutoPostingService.SRC_EXPENSE_REQUEST.equals(sourceType)
                && GlAutoPostingService.EVT_EXPENSE_PAID.equals(sourceEvent)
                && sourceId != null) {
            List<BankStatementLineLink> expenseLinks = linkMapper.selectList(
                    new LambdaQueryWrapper<BankStatementLineLink>()
                            .eq(BankStatementLineLink::getTenantId, tenantId)
                            .eq(BankStatementLineLink::getLinkType, BankStatementLineLink.EXPENSE_REQUEST)
                            .eq(BankStatementLineLink::getTargetId, sourceId));
            if (expenseLinks != null) {
                for (BankStatementLineLink link : expenseLinks) {
                    if (link.getLineId() != null) {
                        lineIds.add(link.getLineId());
                    }
                }
            }
        }
        List<BankStatementLine> lines = lineMapper.selectList(
                new LambdaQueryWrapper<BankStatementLine>()
                        .eq(BankStatementLine::getTenantId, tenantId)
                        .eq(BankStatementLine::getGlEntryId, reversedEntryId));
        if (lines != null) {
            for (BankStatementLine line : lines) {
                if (line.getId() != null) {
                    lineIds.add(line.getId());
                }
            }
        }
        releaseLines(lineIds, reversedEntryId);
    }

    private void releaseLines(Set<Long> sortedLineIds, Long excludeEntryId) {
        for (Long lineId : sortedLineIds) {
            BankStatementLine locked = lineMapper.selectByIdForUpdate(lineId);
            if (locked == null) {
                continue;
            }
            List<BankStatementLineLink> currentLinks = linkMapper.selectList(
                    new LambdaQueryWrapper<BankStatementLineLink>()
                            .eq(BankStatementLineLink::getLineId, lineId));
            Set<Long> entryIdsToReverse = new LinkedHashSet<>();
            collectReversibleBankStatementEntry(entryIdsToReverse, locked.getTenantId(),
                    locked.getGlEntryId(), excludeEntryId);
            if (currentLinks != null) {
                for (BankStatementLineLink link : currentLinks) {
                    collectReversibleBankStatementEntry(entryIdsToReverse, locked.getTenantId(),
                            link.getGlEntryId(), excludeEntryId);
                }
            }
            // 再入防止のため、反対仕訳を呼ぶ前にリンク削除と明細リセットを完了する
            linkMapper.delete(new LambdaQueryWrapper<BankStatementLineLink>()
                    .eq(BankStatementLineLink::getLineId, lineId));
            lineMapper.update(null, new UpdateWrapper<BankStatementLine>()
                    .eq("id", lineId)
                    .set("status", BankStatementLine.UNPROCESSED)
                    .set("gl_entry_id", null)
                    .set("exclude_reason", null)
                    .setSql("version = version + 1"));
            GlEntryService entryService = entryServiceProvider == null ? null : entryServiceProvider.getIfAvailable();
            if (entryService != null && !entryIdsToReverse.isEmpty()) {
                LocalDate reversalDate = LocalDate.now(
                        clock != null ? clock : Clock.system(ZoneId.of("Asia/Tokyo")));
                for (Long eid : entryIdsToReverse) {
                    entryService.reverseAutoEntry(
                            locked.getTenantId(), locked.getLegalEntityId(), eid,
                            GlBankStatementService.SRC_BANK_STATEMENT_LINE, locked.getId(),
                            "UNLINK:" + locked.getId() + ":" + eid,
                            reversalDate, "業務データの取消に伴う銀行明細仕訳の自動取消",
                            SecurityUtils.currentUserId(), SecurityUtils.currentUsername());
                }
            }
        }
    }

    private void collectReversibleBankStatementEntry(Set<Long> target, String tenantId,
                                                     Long entryId, Long excludeEntryId) {
        if (entryId == null || entryId.equals(excludeEntryId) || entryMapper == null) {
            return;
        }
        GlEntry entry = entryMapper.selectById(entryId);
        if (entry != null
                && GlBankStatementService.SRC_BANK_STATEMENT_LINE.equals(entry.getSourceType())
                && !"REVERSAL".equals(entry.getEntryType())
                && entryMapper.findReversalId(tenantId, entryId) == null) {
            target.add(entryId);
        }
    }
}
