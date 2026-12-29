package com.ses.service.search.provider;

import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.exception.BusinessException;
import com.ses.dto.search.GlobalSearchResultDTO;
import com.ses.entity.Invoice;
import com.ses.mapper.InvoiceMapper;
import com.ses.service.search.GlobalSearchProvider;
import com.ses.service.security.DataScopeService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Component
public class InvoiceSearchProvider implements GlobalSearchProvider {

    @Autowired
    private InvoiceMapper invoiceMapper;

    @Autowired
    private DataScopeService dataScopeService;

    @Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    @Autowired(required = false)
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @Override
    public String getType() {
        return "INVOICE";
    }

    @Override
    public String getRequiredActionKey() {
        return "invoice.view";
    }

    @Override
    public List<GlobalSearchResultDTO> search(String query, int maxResults) {
        // 請求書詳細と同じ法人範囲（#1537）。未配線はfail-closed、法人未確定は
        // 横断検索全体を壊さず・WARNスタックトレースを出さずに0件で返す。
        if (legalEntityContextService == null) {
            return List.of();
        }
        Long legalEntityId;
        try {
            legalEntityId = legalEntityContextService.resolveLegalEntityIdForRead();
        } catch (BusinessException e) {
            if ("LEGAL_ENTITY_CONTEXT_REQUIRED".equals(e.getMessageKey())
                    || com.ses.service.security.LegalEntityContextService.isSetupMissing(e.getMessageKey())) {
                log.debug("請求書の横断検索は法人を一意に確定できないため空で返します: key={}", e.getMessageKey());
                return List.of();
            }
            throw e;
        }

        // 担当顧客の絞り込みは営業だけ（一覧・詳細と同じ）。マネージャーは下の請求書ごとの
        // 組織scopeで決まり、今日時点の顧客範囲を重ねると過去の請求書が一覧にあるのに検索に出なくなる。
        boolean salesScoped = dataScopeService.isSalesDataScoped();
        Set<Long> allowedCustomerIds = null;
        if (salesScoped) {
            allowedCustomerIds = dataScopeService.allowedCustomerIds();
            if (allowedCustomerIds == null || allowedCustomerIds.isEmpty()) {
                return List.of();
            }
        }

        LambdaQueryWrapper<Invoice> wrapper = new LambdaQueryWrapper<>();
        wrapper.like(Invoice::getInvoiceNo, LikeEscape.escape(query));
        // 他法人の請求番号・状態、および顧客法人と不一致・論理削除済・他tenant顧客の行を返さない。
        if (legalEntityId != null) {
            String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
            wrapper.eq(Invoice::getLegalEntityId, legalEntityId);
            wrapper.apply("EXISTS (SELECT 1 FROM m_customer c WHERE c.id = t_invoice.customer_id "
                            + "AND c.deleted_flag = 0 AND c.tenant_id = {0} AND c.legal_entity_id = {1})",
                    tenantId, legalEntityId);
        }

        if (salesScoped) {
            wrapper.in(Invoice::getCustomerId, allowedCustomerIds);
        }

        // 更新日時が同じ行（一括生成など）でもページ間で重複・欠落しないよう id まで並べる。
        wrapper.orderByDesc(Invoice::getUpdatedAt).orderByDesc(Invoice::getId);

        // 組織範囲（#1542）: 顧客単位の絞り込みだけでは、同じ顧客の別部の請求書が
        // 番号・対象月・状態まで出てしまう。詳細と同じく請求月の月初日時点の
        // 組織scopeで請求書ごとに判定する。未配線はfail-closedで0件。
        if (organizationScopeService == null) {
            return List.of();
        }
        List<Invoice> visible = new ArrayList<>();
        if (organizationScopeService.hasFullAccess()) {
            visible.addAll(invoiceMapper.selectPage(new Page<>(1, maxResults, false), wrapper).getRecords());
        } else {
            Map<LocalDate, Set<Long>> allowedByAsOf = new HashMap<>();
            int pageSize = Math.max(maxResults * 5, 50);
            int scanned = 0;
            for (long current = 1; visible.size() < maxResults && scanned < 2000; current++) {
                Page<Invoice> page = invoiceMapper.selectPage(new Page<>(current, pageSize, false), wrapper);
                if (page.getRecords().isEmpty()) {
                    break;
                }
                for (Invoice inv : page.getRecords()) {
                    if (scanned >= 2000) {
                        break;
                    }
                    scanned++;
                    LocalDate asOf;
                    try {
                        asOf = inv.getBillingMonth() == null || inv.getBillingMonth().isBlank()
                                ? LocalDate.now()
                                : com.ses.common.util.DateUtils.parseYearMonth(inv.getBillingMonth()).atDay(1);
                    } catch (BusinessException e) {
                        // 請求月が壊れた旧データ1行で請求書検索全体を0件にしない。
                        // 基準日を決められない行は範囲判定できないため出さない（fail-closed）。
                        log.debug("請求月が不正な請求書を横断検索から除外します: invoiceId={}", inv.getId());
                        continue;
                    }
                    if (allowedByAsOf.computeIfAbsent(asOf, organizationScopeService::allowedInvoiceIds)
                            .contains(inv.getId())) {
                        visible.add(inv);
                        if (visible.size() >= maxResults) {
                            break;
                        }
                    }
                }
                if (page.getRecords().size() < pageSize) {
                    break;
                }
            }
        }
        return visible.stream().map(inv -> GlobalSearchResultDTO.builder()
                .type(getType())
                .id(inv.getId())
                .title(inv.getInvoiceNo())
                .subtitle(inv.getBillingMonth())
                .status(inv.getStatus())
                .url("/invoice?openId=" + inv.getId())
                .updatedAt(inv.getUpdatedAt())
                .build()).collect(Collectors.toList());
    }
}
