package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.reconciliation.BankDepositDto;
import com.ses.entity.IntegrationConnection;
import com.ses.entity.IssuerBankAccount;
import com.ses.mapper.IssuerBankAccountMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.accounting.provider.FreeeAccountingProvider;
import com.ses.service.billing.BankDepositSource;
import com.ses.service.integration.IntegrationConnectionService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;

/**
 * FR-09: freee会計の口座入金明細（wallet_txns）を、会計連携の接続（m_integration_connection）で取得する。
 *
 * <p>以前は給与（人事労務）の接続 {@code t_freee_connection} のtokenで会計APIを呼んでいた。給与と会計は
 * 別々に認可・別事業所になり得るため、会計データは会計接続から読む。売上送信と同じ全社共通接続を使う。</p>
 */
@Primary
@Component
@RequiredArgsConstructor
public class FreeeBankDepositSource implements BankDepositSource {

    private final IntegrationConnectionService connectionService;
    private final FreeeAccountingProvider freeeAccountingProvider;

    /** 口座ごとの freee walletable_id 絞り込み用（テスト互換のため任意注入、#1573）。 */
    @Autowired(required = false)
    private IssuerBankAccountMapper issuerBankAccountMapper;

    @Override
    public List<BankDepositDto> fetch(LocalDate from, LocalDate to) {
        if (from == null || to == null || from.isAfter(to)) {
            throw BusinessException.of(400, "error.reconciliation.invalidPeriod");
        }
        IntegrationConnection connection = requireConnected();
        return freeeAccountingProvider.fetchBankDeposits(connection, from, to);
    }

    @Override
    public List<BankDepositDto> fetch(LocalDate from, LocalDate to, Long bankAccountId) {
        if (from == null || to == null || from.isAfter(to)) {
            throw BusinessException.of(400, "error.reconciliation.invalidPeriod");
        }
        if (bankAccountId == null) {
            return fetch(from, to);
        }
        IssuerBankAccount account = issuerBankAccountMapper == null ? null
                : issuerBankAccountMapper.selectById(bankAccountId);
        if (account == null || Integer.valueOf(1).equals(account.getDeletedFlag())) {
            throw BusinessException.of(404, "error.gl.bank.accountNotFound");
        }
        Long walletableId = account.getFreeeWalletableId();
        if (walletableId == null) {
            Long csvAccounts = issuerBankAccountMapper.selectCount(
                    new LambdaQueryWrapper<IssuerBankAccount>()
                            .eq(IssuerBankAccount::getLegalEntityId, account.getLegalEntityId())
                            .eq(IssuerBankAccount::getDepositSource, "CSV"));
            if (csvAccounts != null && csvAccounts > 0) {
                throw BusinessException.of(400, "error.reconciliation.freeeWalletableIdRequired");
            }
        }
        IntegrationConnection connection = requireConnected();
        List<BankDepositDto> deposits = freeeAccountingProvider.fetchBankDeposits(connection, from, to, walletableId);
        for (BankDepositDto dto : deposits) {
            if (dto.getBankAccountId() == null) {
                dto.setBankAccountId(account.getId());
            }
            if (dto.getLegalEntityId() == null) {
                dto.setLegalEntityId(account.getLegalEntityId());
            }
        }
        return deposits;
    }

    private IntegrationConnection requireConnected() {
        IntegrationConnection connection = connectionService.getConnection(
                AccountingTenantContextHolder.requireTenantContext(), null, "freee", "accounting");
        if (connection == null || !"CONNECTED".equals(connection.getStatus())
                || connection.getExternalCompanyId() == null) {
            throw BusinessException.of("error.reconciliation.notConnected");
        }
        return connection;
    }
}
