package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.BpPriceNegotiation;
import com.ses.mapper.BpPriceNegotiationMapper;
import com.ses.service.BpCompanyService;
import com.ses.service.BpPriceNegotiationService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * BP価格協議記録（#858 項目14）。
 * 会社範囲は BpCompanyService.requireAccessibleBpCompany に委ねる（不存在・担当外は404）。
 * 協議内容（summary）は回答で上書きせず、結果は resultSummary に分けて残す。
 */
@Service
@RequiredArgsConstructor
public class BpPriceNegotiationServiceImpl extends ServiceImpl<BpPriceNegotiationMapper, BpPriceNegotiation> implements BpPriceNegotiationService {

    private final BpCompanyService bpCompanyService;

    /** 対象契約の存在・tenant確認用。テストslice等で無い場合は確認を省略する。 */
    @Autowired(required = false)
    private com.ses.mapper.ContractMapper contractMapper;

    /** 記録者・回答記録者の氏名解決用（#998）。テストslice等で無い場合はログインIDを表示する。 */
    @Autowired(required = false)
    private com.ses.mapper.SysUserMapper sysUserMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BpPriceNegotiation requestNegotiation(RequestCommand command) {
        return create(command, true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BpPriceNegotiation requestNegotiation(Long bpCompanyId, BigDecimal requestedAmount, String summary, Long documentId) {
        return create(new RequestCommand(bpCompanyId, requestedAmount, summary, documentId,
                null, null, null, null), false);
    }

    private BpPriceNegotiation create(RequestCommand command, boolean strict) {
        if (command == null || command.bpCompanyId() == null || command.requestedAmount() == null) {
            throw BusinessException.of(400, "error.bpPriceNegotiation.requestRequired");
        }
        if (command.requestedAmount().signum() <= 0
                || (command.currentAmount() != null && command.currentAmount().signum() <= 0)) {
            throw BusinessException.of(400, "error.bpPriceNegotiation.amountInvalid");
        }
        String summary = trimToNull(command.summary());
        String counterpartName = trimToNull(command.counterpartName());
        if (strict && summary == null) {
            throw BusinessException.of(400, "error.bpPriceNegotiation.summaryRequired");
        }
        if (strict && counterpartName == null) {
            throw BusinessException.of(400, "error.bpPriceNegotiation.counterpartRequired");
        }
        if (counterpartName != null && counterpartName.length() > 200) {
            throw BusinessException.of(400, "error.bpPriceNegotiation.counterpartTooLong");
        }
        LocalDateTime negotiatedAt = command.negotiatedAt() != null
                ? command.negotiatedAt() : LocalDateTime.now();
        if (negotiatedAt.isAfter(LocalDateTime.now().plusMinutes(1))) {
            throw BusinessException.of(400, "error.bpPriceNegotiation.negotiatedAtFuture");
        }
        // 不存在・営業データ範囲外の会社への協議（孤児行）を作らせない。
        bpCompanyService.requireAccessibleBpCompany(command.bpCompanyId());
        assertContractAccessible(command.contractId());

        BpPriceNegotiation neg = BpPriceNegotiation.builder()
                .tenantId(1L)
                .bpCompanyId(command.bpCompanyId())
                .requestedAt(negotiatedAt.toLocalDate())
                .status("REQUESTED")
                .requestedAmount(command.requestedAmount())
                .summary(summary)
                .documentId(command.documentId())
                .negotiatedAt(negotiatedAt)
                .counterpartName(counterpartName)
                .currentAmount(command.currentAmount())
                .contractId(command.contractId())
                .recordedBy(SecurityUtils.currentUsername())
                .build();

        this.save(neg);
        resolveDisplayNames(List.of(neg));
        return neg;
    }

    /** 対象契約を指定した場合は同一tenantに存在することだけ確認する（所属BPとの一致までは見ない）。 */
    private void assertContractAccessible(Long contractId) {
        if (contractId == null || contractMapper == null) {
            return;
        }
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        if (contractMapper.selectByIdForTenant(contractId, tenantId) == null) {
            throw BusinessException.of(404, "error.bpPriceNegotiation.contractNotFound");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BpPriceNegotiation respondNegotiation(RespondCommand command) {
        if (command == null || command.negotiationId() == null) {
            throw BusinessException.of(404, "error.bpPriceNegotiation.notFound");
        }
        BpPriceNegotiation neg = this.getById(command.negotiationId());
        if (neg == null) {
            throw BusinessException.of(404, "error.bpPriceNegotiation.notFound");
        }
        // 経路のBP会社と協議の会社が違う場合は存在を漏らさず404にする。
        if (command.bpCompanyId() != null && !command.bpCompanyId().equals(neg.getBpCompanyId())) {
            throw BusinessException.of(404, "error.bpPriceNegotiation.notFound");
        }
        // 読取・新規作成と同じ会社範囲。範囲外会社の協議への回答も404にする。
        bpCompanyService.requireAccessibleBpCompany(neg.getBpCompanyId());

        String nextStatus = command.status() != null ? command.status() : "AGREED";
        if (!List.of("RESPONDED", "AGREED", "REJECTED").contains(nextStatus)) {
            throw BusinessException.of(400, "error.bpPriceNegotiation.statusInvalid");
        }
        boolean allowed = "REQUESTED".equals(neg.getStatus()) || "RESPONDED".equals(neg.getStatus());
        if (!allowed) {
            throw BusinessException.of(409, "error.bpPriceNegotiation.alreadyResponded");
        }
        String resultSummary = trimToNull(command.resultSummary());
        if ("AGREED".equals(nextStatus)) {
            if (command.agreedAmount() == null || command.agreedAmount().signum() <= 0) {
                throw BusinessException.of(400, "error.bpPriceNegotiation.agreedAmountRequired");
            }
            if (resultSummary == null) {
                throw BusinessException.of(400, "error.bpPriceNegotiation.resultRequired");
            }
        }
        if ("REJECTED".equals(nextStatus) && resultSummary == null) {
            throw BusinessException.of(400, "error.bpPriceNegotiation.resultRequired");
        }
        if (command.agreedAmount() != null && command.agreedAmount().signum() <= 0) {
            throw BusinessException.of(400, "error.bpPriceNegotiation.amountInvalid");
        }

        LambdaUpdateWrapper<BpPriceNegotiation> update = new LambdaUpdateWrapper<>();
        update.eq(BpPriceNegotiation::getId, command.negotiationId())
                .eq(BpPriceNegotiation::getStatus, neg.getStatus())
                .set(BpPriceNegotiation::getStatus, nextStatus)
                .set(BpPriceNegotiation::getRespondedAt, LocalDate.now())
                .set(BpPriceNegotiation::getRespondedBy, SecurityUtils.currentUsername());
        if (command.agreedAmount() != null) {
            update.set(BpPriceNegotiation::getAgreedAmount, command.agreedAmount());
        }
        if (resultSummary != null) {
            // 協議内容（summary）は上書きせず、結果として分けて残す（#858）。
            update.set(BpPriceNegotiation::getResultSummary, resultSummary);
        }
        boolean updated = this.update(update);
        if (!updated) {
            throw BusinessException.of(409, "error.bpPriceNegotiation.conflict");
        }
        BpPriceNegotiation updatedNeg = this.getById(command.negotiationId());
        if (updatedNeg != null) {
            resolveDisplayNames(List.of(updatedNeg));
        }
        return updatedNeg;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BpPriceNegotiation respondNegotiation(Long negotiationId, String status, BigDecimal agreedAmount, String summary) {
        return respondNegotiation(new RespondCommand(null, negotiationId, status, agreedAmount, summary));
    }

    @Override
    public List<BpPriceNegotiation> getNegotiationsByBpCompany(Long bpCompanyId) {
        bpCompanyService.requireAccessibleBpCompany(bpCompanyId);
        LambdaQueryWrapper<BpPriceNegotiation> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(BpPriceNegotiation::getBpCompanyId, bpCompanyId)
                .orderByDesc(BpPriceNegotiation::getRequestedAt)
                .orderByDesc(BpPriceNegotiation::getId);
        List<BpPriceNegotiation> negotiations = this.list(wrapper);
        resolveDisplayNames(negotiations);
        return negotiations;
    }

    /**
     * 記録者・回答記録者の表示名を氏名へ解決する（#998）。
     * DB にはログインIDを残し（改名・同姓同名でも行為者を特定できる）、表示だけを
     * 同一tenantの sys_user.real_name にする。利用者が見つからない・氏名が空の
     * 旧行はログインIDをそのまま出す（空欄にして誰の記録か分からなくしない）。
     */
    private void resolveDisplayNames(List<BpPriceNegotiation> negotiations) {
        if (negotiations == null || negotiations.isEmpty()) {
            return;
        }
        java.util.Set<String> usernames = new java.util.LinkedHashSet<>();
        for (BpPriceNegotiation neg : negotiations) {
            if (neg.getRecordedBy() != null && !neg.getRecordedBy().isBlank()) {
                usernames.add(neg.getRecordedBy());
            }
            if (neg.getRespondedBy() != null && !neg.getRespondedBy().isBlank()) {
                usernames.add(neg.getRespondedBy());
            }
        }
        java.util.Map<String, String> names = new java.util.HashMap<>();
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.getExplicitTenantId();
        if (tenantId == null) {
            tenantId = SecurityUtils.currentTenantId();
        }
        if (sysUserMapper != null && tenantId != null && !usernames.isEmpty()) {
            for (com.ses.entity.SysUser user
                    : sysUserMapper.selectDisplayNamesByUsernamesAndTenant(usernames, tenantId)) {
                if (user.getUsername() != null && user.getRealName() != null
                        && !user.getRealName().isBlank()) {
                    names.put(user.getUsername(), user.getRealName());
                }
            }
        }
        for (BpPriceNegotiation neg : negotiations) {
            neg.setRecordedByName(names.getOrDefault(neg.getRecordedBy(), neg.getRecordedBy()));
            neg.setRespondedByName(names.getOrDefault(neg.getRespondedBy(), neg.getRespondedBy()));
        }
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
