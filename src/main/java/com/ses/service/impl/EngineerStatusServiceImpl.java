package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.entity.Proposal;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProposalMapper;
import com.ses.service.EngineerStatusService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;

@Service
@Transactional(rollbackFor = Exception.class)
public class EngineerStatusServiceImpl implements EngineerStatusService {

    private final EngineerMapper engineerMapper;
    private final ProposalMapper proposalMapper;
    private final ContractMapper contractMapper;
    private final java.time.Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public EngineerStatusServiceImpl(EngineerMapper engineerMapper, ProposalMapper proposalMapper,
                                     ContractMapper contractMapper, java.time.Clock clock) {
        this.engineerMapper = engineerMapper;
        this.proposalMapper = proposalMapper;
        this.contractMapper = contractMapper;
        this.clock = clock;
    }

    /** 既存の直接テストconstructorを維持する。 */
    public EngineerStatusServiceImpl(EngineerMapper engineerMapper, ProposalMapper proposalMapper, ContractMapper contractMapper) {
        this(engineerMapper, proposalMapper, contractMapper,
                java.time.Clock.system(java.time.ZoneId.of("Asia/Tokyo")));
    }

    @Override
    public void onProposalCreated(Long engineerId) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        Engineer engineer = engineerMapper.selectByIdForUpdateForTenant(engineerId, tenantId);
        if (engineer != null && !engineer.isResigned() && "Bench".equals(engineer.getStatus())) {
            engineer.setStatus("提案中");
            engineerMapper.updateById(engineer);
        }
    }

    @Override
    public void onContractActive(Long engineerId) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        Engineer engineer = engineerMapper.selectByIdForUpdateForTenant(engineerId, tenantId);
        if (engineer != null && !engineer.isResigned()) {
            engineer.setStatus("稼動中");
            engineerMapper.updateById(engineer);
        }
    }

    @Override
    public void releaseIfIdle(Long engineerId) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        Engineer engineer = engineerMapper.selectByIdForUpdateForTenant(engineerId, tenantId);
        if (engineer == null || engineer.isResigned()) {
            return;
        }

        Long proposalCount = proposalMapper.selectCount(new LambdaQueryWrapper<Proposal>()
                .eq(Proposal::getEngineerId, engineerId)
                .notIn(Proposal::getStatus, Arrays.asList("成約", "見送り")));

        long contractCount = contractMapper.countActiveByEngineerForTenant(engineerId, tenantId);
        // 解約日が先の解約では、解約日までの稼動が残るため承認時点で Bench にしない（#630）。
        // 解約日を過ぎたら日次バッチ（CancelledContractEngineerStatusScheduler）が
        // この判定を再実行して Bench へ戻す。基準日は tenant の時刻帯で解釈する。
        java.time.LocalDate today = java.time.LocalDate.now(
                clock.withZone(com.ses.service.accounting.AccountingTenantContextHolder.getZoneId()));
        long cancelledInPeriod = contractMapper.countCancelledInPeriodByEngineerForTenant(
                engineerId, tenantId, today);

        if (contractCount == 0L && cancelledInPeriod == 0L) {
            if (proposalCount == null || proposalCount == 0L) {
                engineer.setStatus("Bench");
                engineerMapper.updateById(engineer);
            } else if ("稼動中".equals(engineer.getStatus())) {
                // 稼動契約は無くなったが進行中提案が残る要員は「稼動中」のままにしない（#1219）。
                // Bench でもないため提案中へ寄せる。退場予定など他の状態は上書きしない。
                engineer.setStatus("提案中");
                engineerMapper.updateById(engineer);
            }
        }
    }
}
