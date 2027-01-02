package com.ses.service.gl.impl;

import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.dto.gl.GlBankStatementDtos.LineView;
import com.ses.dto.gl.GlBankStatementDtos.PreviewView;
import com.ses.entity.IssuerBankAccount;
import com.ses.entity.gl.BankStatementLine;
import com.ses.mapper.BankDepositMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.IssuerBankAccountMapper;
import com.ses.mapper.gl.BankRuleMapper;
import com.ses.mapper.gl.BankStatementImportMapper;
import com.ses.mapper.gl.BankStatementLineLinkMapper;
import com.ses.mapper.gl.BankStatementLineMapper;
import com.ses.mapper.gl.GlAccountMapper;
import com.ses.service.FileStorageService;
import com.ses.service.InvoiceService;
import com.ses.service.expense.ExpenseRequestService;
import com.ses.service.gl.GlEntryService;
import com.ses.service.gl.GlFoundationService;
import com.ses.service.gl.GlScopeService;
import com.ses.service.gl.bank.BankStatementParser;
import com.ses.service.gl.bank.BankStatementParser.ParsedLine;
import com.ses.service.gl.bank.BankStatementParser.ParsedStatement;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atMostOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1573 再レビュー指摘3（N+1防止）の回帰テスト。
 * 未処理明細20行の listLines / preview で、全リンク走査を行わず、
 * 各候補・規則マスタの取得がリクエストあたり最大1回に収まることを検証する。
 */
class GlBankStatementServicePerformanceTest {

    @Test
    void listLinesとpreviewで候補と規則の取得が1回以下に収まり全リンク仕訳検索を行わない() {
        GeneralLedgerProperties props = new GeneralLedgerProperties();
        props.setEnabled(true);
        GlScopeService scopeService = mock(GlScopeService.class);
        BankStatementParser parser = mock(BankStatementParser.class);
        BankStatementImportMapper importMapper = mock(BankStatementImportMapper.class);
        BankStatementLineMapper lineMapper = mock(BankStatementLineMapper.class);
        BankStatementLineLinkMapper linkMapper = mock(BankStatementLineLinkMapper.class);
        BankRuleMapper ruleMapper = mock(BankRuleMapper.class);
        IssuerBankAccountMapper bankAccountMapper = mock(IssuerBankAccountMapper.class);
        GlAccountMapper accountMapper = mock(GlAccountMapper.class);
        GlFoundationService foundationService = mock(GlFoundationService.class);
        GlEntryService entryService = mock(GlEntryService.class);
        InvoiceService invoiceService = mock(InvoiceService.class);
        ExpenseRequestService expenseRequestService = mock(ExpenseRequestService.class);
        InvoiceMapper invoiceMapper = mock(InvoiceMapper.class);
        BankDepositMapper bankDepositMapper = mock(BankDepositMapper.class);
        FileStorageService fileStorageService = mock(FileStorageService.class);
        Clock clock = Clock.fixed(Instant.parse("2026-09-30T00:00:00Z"), ZoneId.of("Asia/Tokyo"));

        GlBankStatementServiceImpl service = new GlBankStatementServiceImpl(
                props, scopeService, List.of(parser), importMapper, lineMapper, linkMapper, ruleMapper,
                bankAccountMapper, accountMapper, foundationService, entryService, invoiceService,
                expenseRequestService, invoiceMapper, bankDepositMapper, fileStorageService, clock,
                mock(org.springframework.context.MessageSource.class));

        IssuerBankAccount account = new IssuerBankAccount();
        account.setId(10L);
        account.setLegalEntityId(1L);
        account.setBranchNumber("211");
        account.setAccountNumber("7654321");
        account.setDepositSource("CSV");
        account.setDeletedFlag(0);

        when(scopeService.requireTenantId()).thenReturn("default");
        when(scopeService.requireLegalEntityAccess(1L)).thenReturn(1L);
        when(bankAccountMapper.selectById(10L)).thenReturn(account);
        when(ruleMapper.selectList(any())).thenReturn(List.of());
        when(invoiceMapper.selectOutstandingBalancesForTenant("default", 1L)).thenReturn(List.of());
        when(lineMapper.selectInvoicePaymentCandidates(eq("default"), eq(1L), eq(10L), anyInt())).thenReturn(List.of());
        when(lineMapper.selectBpCandidates(eq("default"), eq(1L), anyInt())).thenReturn(List.of());
        when(lineMapper.selectExpenseCandidates(eq("default"), eq(1L), anyInt())).thenReturn(List.of());
        when(lineMapper.selectExistingGlEntryCandidates(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of());

        List<BankStatementLine> lines = new ArrayList<>();
        List<ParsedLine> parsedLines = new ArrayList<>();
        BigDecimal balance = new BigDecimal("1000000");
        for (int i = 1; i <= 20; i++) {
            String dir = (i % 2 == 0) ? BankStatementLine.DEPOSIT : BankStatementLine.WITHDRAWAL;
            BigDecimal amt = new BigDecimal(1000 * i);
            balance = BankStatementLine.DEPOSIT.equals(dir) ? balance.add(amt) : balance.subtract(amt);
            LocalDate txDate = LocalDate.of(2026, 9, Math.min(i, 28));

            BankStatementLine line = new BankStatementLine();
            line.setId((long) i);
            line.setTenantId("default");
            line.setLegalEntityId(1L);
            line.setBankAccountId(10L);
            line.setLineNo(i);
            line.setTxDate(txDate);
            line.setDirection(dir);
            line.setAmount(amt);
            line.setBalanceAfter(balance);
            line.setDescription("摘要" + i);
            line.setStatus(BankStatementLine.UNPROCESSED);
            lines.add(line);

            parsedLines.add(new ParsedLine(i, txDate, dir, amt, balance, "摘要" + i, null));
        }

        // listLines 実行（1回目の selectList は明細本体、2回目以降は振替候補プール）
        when(lineMapper.selectList(any())).thenReturn(lines, List.of());
        List<LineView> views = service.listLines(10L, "UNPROCESSED", null, null, 100);
        assertThat(views).hasSize(20);
        verify(entryService, never()).findActiveEntryIdsBySource(any(), any(), any(), any(), any());
        verify(entryService, never()).findActiveEntriesBySourceEvent(any(), any(), any(), any());
        verify(lineMapper, atMostOnce()).selectBpCandidates(eq("default"), eq(1L), anyInt());
        verify(lineMapper, atMostOnce()).selectExpenseCandidates(eq("default"), eq(1L), anyInt());
        verify(invoiceMapper, atMostOnce()).selectOutstandingBalancesForTenant("default", 1L);
        verify(lineMapper, atMostOnce()).selectInvoicePaymentCandidates(eq("default"), eq(1L), eq(10L), anyInt());
        verify(ruleMapper, atMostOnce()).selectList(any());

        // preview 実行でも同じ回帰条件を確認（別サービスインスタンスでカウンタ分離）
        BankStatementLineMapper lineMapper2 = mock(BankStatementLineMapper.class);
        BankRuleMapper ruleMapper2 = mock(BankRuleMapper.class);
        InvoiceMapper invoiceMapper2 = mock(InvoiceMapper.class);
        GlEntryService entryService2 = mock(GlEntryService.class);
        when(ruleMapper2.selectList(any())).thenReturn(List.of());
        when(invoiceMapper2.selectOutstandingBalancesForTenant("default", 1L)).thenReturn(List.of());
        when(lineMapper2.selectInvoicePaymentCandidates(eq("default"), eq(1L), eq(10L), anyInt())).thenReturn(List.of());
        when(lineMapper2.selectBpCandidates(eq("default"), eq(1L), anyInt())).thenReturn(List.of());
        when(lineMapper2.selectExpenseCandidates(eq("default"), eq(1L), anyInt())).thenReturn(List.of());
        when(lineMapper2.selectExistingGlEntryCandidates(any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(List.of());
        when(lineMapper2.selectList(any())).thenReturn(List.of());

        ParsedStatement parsed = new ParsedStatement("TRUNK_WEB_PASSBOOK_CSV", "東京営業部", "211", "普通預金", "7654321",
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30),
                new BigDecimal("1000000"), balance, parsedLines);
        when(parser.supports(any())).thenReturn(true);
        when(parser.parse(any())).thenReturn(parsed);

        GlBankStatementServiceImpl service2 = new GlBankStatementServiceImpl(
                props, scopeService, List.of(parser), importMapper, lineMapper2, linkMapper, ruleMapper2,
                bankAccountMapper, accountMapper, foundationService, entryService2, invoiceService,
                expenseRequestService, invoiceMapper2, bankDepositMapper, fileStorageService, clock,
                mock(org.springframework.context.MessageSource.class));

        MockMultipartFile file = new MockMultipartFile("file", "sep.csv", "text/csv",
                "dummy".getBytes(StandardCharsets.UTF_8));
        PreviewView preview = service2.preview(10L, file);
        assertThat(preview.getLines()).hasSize(20);
        verify(entryService2, never()).findActiveEntryIdsBySource(any(), any(), any(), any(), any());
        verify(entryService2, never()).findActiveEntriesBySourceEvent(any(), any(), any(), any());
        verify(lineMapper2, atMostOnce()).selectBpCandidates(eq("default"), eq(1L), anyInt());
        verify(lineMapper2, atMostOnce()).selectExpenseCandidates(eq("default"), eq(1L), anyInt());
        verify(invoiceMapper2, atMostOnce()).selectOutstandingBalancesForTenant("default", 1L);
        verify(lineMapper2, atMostOnce()).selectInvoicePaymentCandidates(eq("default"), eq(1L), eq(10L), anyInt());
        verify(ruleMapper2, atMostOnce()).selectList(any());
    }
}
