package com.ses.service.search.provider;

import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.search.GlobalSearchResultDTO;
import com.ses.entity.Invoice;
import com.ses.mapper.InvoiceMapper;
import com.ses.service.search.GlobalSearchProvider;
import com.ses.service.security.DataScopeService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class InvoiceSearchProvider implements GlobalSearchProvider {

    @Autowired
    private InvoiceMapper invoiceMapper;

    @Autowired
    private DataScopeService dataScopeService;

    @Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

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
        if (dataScopeService.isScoped()) {
            Set<Long> allowedCustomerIds = dataScopeService.allowedCustomerIds();
            if (allowedCustomerIds == null || allowedCustomerIds.isEmpty()) {
                return List.of();
            }
        }

        LambdaQueryWrapper<Invoice> wrapper = new LambdaQueryWrapper<>();
        wrapper.like(Invoice::getInvoiceNo, LikeEscape.escape(query));
        // 請求書詳細と同じ法人範囲（#1537）。他法人の請求番号・状態を返さない。
        Long legalEntityId = legalEntityContextService == null ? null
                : legalEntityContextService.resolveLegalEntityIdForRead();
        if (legalEntityId != null) {
            wrapper.eq(Invoice::getLegalEntityId, legalEntityId);
        }

        if (dataScopeService.isScoped()) {
            wrapper.in(Invoice::getCustomerId, dataScopeService.allowedCustomerIds());
        }

        wrapper.orderByDesc(Invoice::getUpdatedAt);

        Page<Invoice> page = invoiceMapper.selectPage(new Page<>(1, maxResults), wrapper);
        return page.getRecords().stream().map(inv -> GlobalSearchResultDTO.builder()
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
