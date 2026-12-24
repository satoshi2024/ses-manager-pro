package com.ses.service.impl;

import com.ses.entity.Contract;
import com.ses.mapper.ContractMapper;
import com.ses.service.ContractRenewalService;
import com.ses.service.ContractService;
import com.ses.service.NotificationService;
import com.ses.service.SystemConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.ses.service.accounting.AccountingTenantContextHolder;

import java.time.LocalDate;
import java.util.List;

/**
 * 契約自動更新ドラフト生成サービス実装。
 *
 * auto_renew=1 かつ status=稼動中 の契約のうち、終了日が
 * notice.contract-end-days（既定30日）以内に迫っているものについて、
 * 終了日の翌日を開始日とする「準備中」の後続契約ドラフトを自動生成する。
 * 生成済みかどうかは renewed_from_contract_id で判定し、日次実行しても
 * 重複生成しない。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContractRenewalServiceImpl implements ContractRenewalService {

    private final ContractMapper contractMapper;
    private final ContractService contractService;
    private final SystemConfigService systemConfigService;
    private final ObjectProvider<NotificationService> notificationServiceProvider;
    private final com.ses.service.EngineerSalesService engineerSalesService;
    private final org.springframework.context.ApplicationContext applicationContext;
    /** 担当営業が解決できない場合の管理者フォールバック用（#797）。未配線sliceではnull。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.SysUserMapper sysUserMapper;

    @Override
    public int generateRenewalDrafts() {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        int days = systemConfigService.getInt("notice.contract-end-days", 30);
        LocalDate today = LocalDate.now();
        LocalDate horizon = today.plusDays(days);

        List<Contract> candidates = contractMapper.selectAutoRenewCandidatesForTenant(tenantId, today, horizon);

        int created = 0;
        ContractRenewalService self = applicationContext.getBean(ContractRenewalService.class);
        for (Contract original : candidates) {
            try {
                if (self.processSingleRenewal(original)) {
                    created++;
                }
            } catch (Exception e) {
                log.warn("契約更新ドラフト作成失敗: {}", original.getContractNo(), e);
                // #1008: 失敗通知自体の失敗（dedupe_key必須等）で定時処理全体を止めない。
                // 通知はtenantの管理者へ個別に送り（成功時と同じ宛先解決）、管理者が
                // 解決できない場合だけSYSTEM通知として残す。dedupeキーは契約+日付で、
                // 同日の再実行では重複せず、翌日の再試行失敗では改めて知らせる。
                try {
                    notificationServiceProvider.ifAvailable(ns -> {
                        String title = com.ses.service.notification.NotificationMessageText.keyForm(
                                "notification.title.CONTRACT_RENEWAL_DRAFT_ERROR");
                        String message = com.ses.service.notification.NotificationMessageText.keyForm(
                                "notification.msg.CONTRACT_RENEWAL_DRAFT_ERROR", original.getContractNo());
                        String link = com.ses.common.constant.NotificationLinks.contract(original.getId());
                        String dedupeKey = "CONTRACT_RENEWAL_DRAFT_ERROR:" + original.getId()
                                + ":" + today;
                        java.util.List<Long> adminIds = activeAdminIds(tenantId);
                        if (adminIds.isEmpty()) {
                            ns.publish("SYSTEM", title, message, link, dedupeKey);
                            return;
                        }
                        adminIds.forEach(adminId -> ns.publishToUser(adminId,
                                "CONTRACT_RENEWAL_DRAFT_ERROR",
                                title, message, link, dedupeKey));
                    });
                } catch (Exception notificationFailure) {
                    log.error("契約更新ドラフト作成エラーの通知に失敗しました（次の契約へ進みます）: {}",
                            original.getContractNo(), notificationFailure);
                }
            }
        }

        if (created > 0) {
            log.info("契約自動更新ドラフトを{}件生成しました", created);
        }
        return created;
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public boolean processSingleRenewal(Contract original) {
        if (hasExistingDraft(original.getId())) {
            return false;
        }
        Contract draft = buildDraft(original);
        contractService.saveWithBusinessRules(draft);

        // #797: 宛先未指定のpublishはSYSTEM以外破棄されるため、担当営業（ドラフトへ
        // 引き継いだ有効な営業）へ個別に送り、解決できなければtenantの管理者へ送る。
        notificationServiceProvider.ifAvailable(ns -> {
            // #1265: 表示時に閲覧者の言語で解決できるようkey形式で保存する。
            String title = com.ses.service.notification.NotificationMessageText.keyForm(
                    "notification.title.CONTRACT_RENEWAL_DRAFT");
            String message = com.ses.service.notification.NotificationMessageText.keyForm(
                    "notification.msg.CONTRACT_RENEWAL_DRAFT", original.getContractNo(),
                    String.valueOf(draft.getStartDate()));
            String dedupeKey = "CONTRACT_RENEWAL_DRAFT:" + original.getId();
            if (draft.getSalesUserId() != null) {
                ns.publishToUser(draft.getSalesUserId(), "CONTRACT_RENEWAL_DRAFT", title, message,
                        com.ses.common.constant.NotificationLinks.contract(draft.getId()), dedupeKey);
                return;
            }
            java.util.List<Long> adminIds = activeAdminIds(draft.getTenantId());
            if (adminIds.isEmpty()) {
                log.warn("契約更新ドラフト通知の宛先を解決できません: contractNo={} tenantId={}",
                        original.getContractNo(), draft.getTenantId());
                return;
            }
            adminIds.forEach(adminId -> ns.publishToUser(adminId, "CONTRACT_RENEWAL_DRAFT",
                    title, message, com.ses.common.constant.NotificationLinks.contract(draft.getId()),
                    dedupeKey));
        });
        
        return true;
    }

    /** tenant内の有効な管理者ID（担当営業未設定・退職時のフォールバック宛先）。 */
    private java.util.List<Long> activeAdminIds(String tenantId) {
        if (sysUserMapper == null || tenantId == null || tenantId.isBlank()) {
            return java.util.List.of();
        }
        java.util.List<com.ses.entity.SysUser> admins =
                sysUserMapper.selectActiveByRoleAndTenant("管理者", tenantId);
        if (admins == null) {
            return java.util.List.of();
        }
        return admins.stream().filter(java.util.Objects::nonNull)
                .map(com.ses.entity.SysUser::getId).filter(java.util.Objects::nonNull)
                .distinct().toList();
    }

    private boolean hasExistingDraft(Long originalContractId) {
        // 元の契約を指す草案は、論理削除・関連の削除・tenant を問わず数える。草案の INSERT が当たる
        // uk_contract_active_renewal_source（DB 全体）の範囲を含めるため（ContractMapper の comment）。
        return contractMapper.countRenewedDraftsIncludingDeleted(originalContractId) > 0;
    }

    private Contract buildDraft(Contract original) {
        Contract draft = new Contract();
        draft.setTenantId(AccountingTenantContextHolder.requireTenantContext());
        // 法人は元の契約から引き継ぐ（#1007）。関連行の法人と食い違う場合は
        // ContractServiceImpl#validateLegalEntityRelations が不一致で止める。
        draft.setLegalEntityId(original.getLegalEntityId());
        draft.setEngineerId(original.getEngineerId());
        draft.setProjectId(original.getProjectId());
        draft.setCustomerId(original.getCustomerId());
        draft.setPositionId(original.getPositionId());
        draft.setContractType(original.getContractType());
        draft.setStartDate(original.getEndDate().plusDays(1));
        draft.setEndDate(null);
        draft.setSellingPrice(original.getSellingPrice());
        draft.setCostPrice(original.getCostPrice());
        draft.setSettlementHoursMin(original.getSettlementHoursMin());
        draft.setSettlementHoursMax(original.getSettlementHoursMax());
        draft.setSettlementUnitMinutes(original.getSettlementUnitMinutes());
        // 精算方式・直接指定単価（#858）も更新ドラフトへ引き継ぐ。
        draft.setSettlementMethod(original.getSettlementMethod());
        draft.setOverUnitPrice(original.getOverUnitPrice());
        draft.setUnderUnitPrice(original.getUnderUnitPrice());
        draft.setCostOverUnitPrice(original.getCostOverUnitPrice());
        draft.setCostUnderUnitPrice(original.getCostUnderUnitPrice());
        draft.setFractionRule(original.getFractionRule());
        draft.setAutoRenew(original.getAutoRenew());
        // #723: 必須明示事項のうち継続する内容（役務内容・提供場所・支払方法）は引き継ぐ。
        // 委託日・検査完了期日・具体的支払期日は元の発注固有の日付のため引き継がず、
        // 稼働開始前の入力に委ねる（不足は稼働開始の検査で止まる）。
        draft.setJobDescription(original.getJobDescription());
        draft.setWorkLocation(original.getWorkLocation());
        draft.setPaymentMethod(original.getPaymentMethod());
        
        Long primaryId = original.getSalesUserId();
        if (primaryId != null && !engineerSalesService.isActiveSalesUser(primaryId)) {
            primaryId = null;
        }
        draft.setSalesUserId(primaryId);
        
        draft.setCommissionBaseType(original.getCommissionBaseType());
        draft.setCommissionRate(original.getCommissionRate());
        // #1221: 継続する契約条件は全て引き継ぐ。検収要否とその理由を写さないと
        // DB既定（検収必須）に戻り、更新後の請求書生成が未検収で止まる。費用負担の
        // 部門（costCenterId）と指揮命令の実態（directCommandFlag）も同じく継続条件。
        draft.setAcceptanceRequired(original.getAcceptanceRequired());
        draft.setAcceptanceExemptionReason(original.getAcceptanceExemptionReason());
        draft.setCostCenterId(original.getCostCenterId());
        draft.setDirectCommandFlag(original.getDirectCommandFlag());
        // 意図的に引き継がない項目: contractNo（新規採番）、contractDate・
        // inspectionDueDate・paymentDueDate（元の発注固有の日付。#723）、remarks
        // （ドラフト注記で置換）、renewalDecision（ドラフト自身の次回更新判断は
        // 未定から始める）、proposalId・quotationId・orderLineId・quotationLineId
        // （元の契約の成立由来。注文・見積明細は1明細→1契約のUNIQUEがあり、
        // 写すと重複帰属になる）、createdBy・version等の監査項目。
        draft.setStatus("準備中");
        draft.setRemarks("契約 " + original.getContractNo() + " の自動更新ドラフト");
        draft.setRenewedFromContractId(original.getId());
        return draft;
    }
}
