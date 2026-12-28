package com.ses.service.search.provider;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.util.LikeEscape;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.search.GlobalSearchResultDTO;
import com.ses.entity.BpCompany;
import com.ses.mapper.BpCompanyMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.search.GlobalSearchProvider;
import com.ses.service.security.DataScopeService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Collectors;

/**
 * BP会社マスタ（m_bp_company）の横断検索（#1562）。
 *
 * <p>外部要員在庫（{@link BpAvailabilitySearchProvider}、型キー {@code BP_COMPANY}）とは
 * 別プロバイダにする。在庫だけ見られる利用者にマスタの会社名・詳細リンクを漏らさず、
 * 逆にマスタだけ見られる利用者にも在庫を出さないため、認可は
 * {@code bp-company.view}（menu {@code bp-company}）で判定する。
 *
 * <p>scope は一覧・詳細と同じ営業データスコープ（担当営業＝自分のみ）に加え、
 * tenant を必ず絞る。BP会社の tenant_id は数値（legacy）で、対応付けは
 * BpAvailabilityServiceImpl#legacyBpTenantId と同じ（default→1、数値文字列→その数値）。
 * 対応付けできない tenant では全件へ倒さず 0 件にする（fail-closed）。
 * 法人・組織の列は m_bp_company に無く、一覧・詳細もその軸では絞っていない。
 */
@Component
public class BpCompanySearchProvider implements GlobalSearchProvider {

    @Autowired
    private BpCompanyMapper bpCompanyMapper;

    @Autowired
    private DataScopeService dataScopeService;

    @Override
    public String getType() {
        return "BP_COMPANY_MASTER";
    }

    @Override
    public String getRequiredActionKey() {
        return "bp-company.view";
    }

    @Override
    public List<GlobalSearchResultDTO> search(String query, int maxResults) {
        Long tenantId = legacyBpTenantId(AccountingTenantContextHolder.requireTenantContext());
        if (tenantId == null) {
            return List.of();
        }
        LambdaQueryWrapper<BpCompany> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(BpCompany::getTenantId, tenantId);
        if (dataScopeService.isSalesDataScoped()) {
            Long currentUserId = SecurityUtils.currentUserId();
            if (currentUserId == null) {
                return List.of();
            }
            wrapper.eq(BpCompany::getPrimarySalesUserId, currentUserId);
        }
        // 一覧のキーワード検索と同じ対象（会社名・カナ・法人番号・登録番号）。
        wrapper.and(w -> w.like(BpCompany::getLegalName, LikeEscape.escape(query))
                .or().like(BpCompany::getNameKana, LikeEscape.escape(query))
                .or().like(BpCompany::getCorporateNumber, LikeEscape.escape(query))
                .or().like(BpCompany::getInvoiceRegistrationNumber, LikeEscape.escape(query)));
        wrapper.orderByDesc(BpCompany::getUpdatedAt);

        Page<BpCompany> page = bpCompanyMapper.selectPage(new Page<>(1, maxResults), wrapper);
        return page.getRecords().stream().map(c -> GlobalSearchResultDTO.builder()
                .type(getType())
                .id(c.getId())
                .title(c.getLegalName())
                .subtitle(c.getNameKana())
                .status(c.getStatus())
                .url("/bp-company/" + c.getId())
                .updatedAt(c.getUpdatedAt())
                .build()).collect(Collectors.toList());
    }

    /** BP会社のtenant_idは数値（legacy）。対応付けできない値は null（0件に倒す）。 */
    static Long legacyBpTenantId(String tenantId) {
        if ("default".equals(tenantId)) {
            return 1L;
        }
        try {
            return Long.valueOf(tenantId);
        } catch (NumberFormatException | NullPointerException e) {
            return null;
        }
    }
}
