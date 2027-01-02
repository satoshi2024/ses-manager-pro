package com.ses.service.gl.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.entity.gl.BankStatementImport;
import com.ses.mapper.gl.BankStatementImportMapper;
import com.ses.mapper.gl.BankStatementLineMapper;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 取り込んだ銀行明細から出す残高。銀行明細の画面と月の締め（#1859）で同じ計算を使う。 */
final class GlBankBalances {

    private GlBankBalances() {
    }

    /** 基準日の銀行の残高（最初の取込の始まりの残高 + 基準日までの明細）。まだ取り込んでいない日は null。 */
    static BigDecimal at(BankStatementImportMapper importMapper, BankStatementLineMapper lineMapper,
                         String tenantId, Long bankAccountId, LocalDate asOf) {
        BankStatementImport first = importMapper.selectOne(new LambdaQueryWrapper<BankStatementImport>()
                .eq(BankStatementImport::getTenantId, tenantId)
                .eq(BankStatementImport::getBankAccountId, bankAccountId)
                .orderByAsc(BankStatementImport::getPeriodFrom)
                .orderByAsc(BankStatementImport::getId)
                .last("LIMIT 1"));
        if (first == null || asOf.isBefore(first.getPeriodFrom())) {
            return null;
        }
        BigDecimal net = lineMapper.selectStatementNetAmount(tenantId, bankAccountId, asOf);
        return net == null ? first.getOpeningBalance() : first.getOpeningBalance().add(net);
    }
}
