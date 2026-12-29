package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.reconciliation.BankDepositDto;
import com.ses.entity.IssuerBankAccount;
import com.ses.entity.gl.BankStatementLine;
import com.ses.mapper.IssuerBankAccountMapper;
import com.ses.mapper.gl.BankStatementLineMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.billing.BankDepositSource;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;

/**
 * FR-09 入金消込の取込元（銀行明細CSV、#1573）。
 *
 * <p>取り込み済みの銀行明細の入金行を、入金消込画面へ渡す。
 * 口座の取込元が CSV のときだけ使う（freee と同じ入金が2回出ないように）。</p>
 */
@Component
@RequiredArgsConstructor
public class CsvBankDepositSource implements BankDepositSource {

    private final BankStatementLineMapper lineMapper;
    private final IssuerBankAccountMapper bankAccountMapper;

    @Override
    public String sourceType() {
        return "CSV";
    }

    @Override
    public List<BankDepositDto> fetch(LocalDate from, LocalDate to) {
        throw BusinessException.of(400, "error.reconciliation.csvAccountRequired");
    }

    @Override
    public List<BankDepositDto> fetch(LocalDate from, LocalDate to, Long bankAccountId) {
        if (from == null || to == null || from.isAfter(to)) {
            throw BusinessException.of(400, "error.reconciliation.invalidPeriod");
        }
        if (bankAccountId == null) {
            throw BusinessException.of(400, "error.reconciliation.csvAccountRequired");
        }
        IssuerBankAccount account = bankAccountMapper.selectById(bankAccountId);
        if (account == null || Integer.valueOf(1).equals(account.getDeletedFlag())) {
            throw BusinessException.of(404, "error.gl.bank.accountNotFound");
        }
        if (!"CSV".equals(account.getDepositSource())) {
            throw BusinessException.of(400, "error.gl.bank.depositSourceNotCsv");
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        return lineMapper.selectList(new LambdaQueryWrapper<BankStatementLine>()
                        .eq(BankStatementLine::getTenantId, tenantId)
                        .eq(BankStatementLine::getBankAccountId, bankAccountId)
                        .eq(BankStatementLine::getDirection, BankStatementLine.DEPOSIT)
                        .eq(BankStatementLine::getStatus, BankStatementLine.UNPROCESSED)
                        .ge(BankStatementLine::getTxDate, from)
                        .le(BankStatementLine::getTxDate, to)
                        .orderByAsc(BankStatementLine::getTxDate)
                        .orderByAsc(BankStatementLine::getId))
                .stream()
                .map(line -> {
                    BankDepositDto dto = new BankDepositDto();
                    dto.setSourceType("CSV");
                    dto.setTenantId(line.getTenantId());
                    dto.setLegalEntityId(line.getLegalEntityId());
                    dto.setBankAccountId(line.getBankAccountId());
                    dto.setStatementLineId(line.getId());
                    dto.setDepositDate(line.getTxDate());
                    dto.setAmount(line.getAmount());
                    dto.setPayerName(line.getCounterpartyName() != null
                            ? line.getCounterpartyName() : line.getDescription());
                    return dto;
                })
                .toList();
    }
}
