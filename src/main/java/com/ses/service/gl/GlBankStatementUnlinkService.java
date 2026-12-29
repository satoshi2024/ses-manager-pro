package com.ses.service.gl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.entity.gl.BankStatementLine;
import com.ses.entity.gl.BankStatementLineLink;
import com.ses.mapper.gl.BankStatementLineLinkMapper;
import com.ses.mapper.gl.BankStatementLineMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
        releaseLines(lineIds);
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
        releaseLines(lineIds);
    }

    private void releaseLines(Set<Long> sortedLineIds) {
        for (Long lineId : sortedLineIds) {
            BankStatementLine locked = lineMapper.selectByIdForUpdate(lineId);
            if (locked == null) {
                continue;
            }
            linkMapper.delete(new LambdaQueryWrapper<BankStatementLineLink>()
                    .eq(BankStatementLineLink::getLineId, lineId));
            lineMapper.update(null, new UpdateWrapper<BankStatementLine>()
                    .eq("id", lineId)
                    .set("status", BankStatementLine.UNPROCESSED)
                    .set("gl_entry_id", null)
                    .set("exclude_reason", null)
                    .setSql("version = version + 1"));
        }
    }
}
