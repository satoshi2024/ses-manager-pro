package com.ses.service.gl.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.enums.FileKind;
import com.ses.common.exception.BusinessException;
import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.dto.file.StoredFile;
import com.ses.dto.gl.GlBankStatementDtos.AccountSettingRequest;
import com.ses.dto.gl.GlBankStatementDtos.AccountView;
import com.ses.dto.gl.GlBankStatementDtos.CandidateView;
import com.ses.dto.gl.GlBankStatementDtos.ExcludeRequest;
import com.ses.dto.gl.GlBankStatementDtos.GlOnlyView;
import com.ses.dto.gl.GlBankStatementDtos.ImportView;
import com.ses.dto.gl.GlBankStatementDtos.LineView;
import com.ses.dto.gl.GlBankStatementDtos.LinkView;
import com.ses.dto.gl.GlBankStatementDtos.MatchAccountRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchExistingRequest;
import com.ses.dto.gl.GlBankStatementDtos.InvoiceAllocation;
import com.ses.dto.gl.GlBankStatementDtos.MatchInvoiceRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchInvoicesRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchPaymentsRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchTransferRequest;
import com.ses.dto.gl.GlBankStatementDtos.PreviewView;
import com.ses.dto.gl.GlBankStatementDtos.ReconciliationView;
import com.ses.dto.gl.GlBankStatementDtos.RuleSaveRequest;
import com.ses.dto.gl.GlBankStatementDtos.RuleView;
import com.ses.dto.gl.GlBankStatementDtos.UnlinkRequest;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.dto.invoice.InvoiceBalanceDto;
import com.ses.dto.invoice.InvoicePaymentCreateRequest;
import com.ses.dto.invoice.InvoicePaymentResponse;
import com.ses.dto.reconciliation.ReconciliationCandidateDto;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.BankDeposit;
import com.ses.entity.BpPayment;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.InvoicePayment;
import com.ses.entity.IssuerBankAccount;
import com.ses.entity.gl.BankRule;
import com.ses.entity.gl.BankStatementImport;
import com.ses.entity.gl.BankStatementLine;
import com.ses.entity.gl.BankStatementLineLink;
import com.ses.entity.gl.GlAccount;
import com.ses.entity.gl.GlEntry;
import com.ses.entity.gl.GlPostingRule;
import com.ses.entity.gl.GlSetting;
import com.ses.entity.gl.GlTaxCode;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.BankDepositMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.IssuerBankAccountMapper;
import com.ses.mapper.gl.BankRuleMapper;
import com.ses.mapper.gl.BankStatementImportMapper;
import com.ses.mapper.gl.BankStatementLineLinkMapper;
import com.ses.mapper.gl.BankStatementLineMapper;
import com.ses.mapper.gl.GlAccountMapper;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.mapper.gl.GlPostingRuleMapper;
import com.ses.service.BpPaymentService;
import com.ses.service.FileStorageService;
import com.ses.service.InvoiceService;
import com.ses.service.expense.ExpenseRequestService;
import com.ses.service.gl.GlAutoPostingService;
import com.ses.service.gl.GlBankStatementService;
import com.ses.service.gl.GlDefaultAccounts;
import com.ses.service.gl.GlEntryService;
import com.ses.service.gl.GlFoundationService;
import com.ses.service.gl.GlScopeService;
import com.ses.service.gl.GlTaxCalculator;
import com.ses.service.gl.bank.BankStatementParseException;
import com.ses.service.gl.bank.BankStatementParser;
import com.ses.service.gl.bank.BankStatementParser.ParsedLine;
import com.ses.service.gl.bank.BankStatementParser.ParsedStatement;
import com.ses.service.impl.PaymentReconciliationServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;

/**
 * 銀行明細CSVの取込・対応づけ・残高照合の実装（#1573）。
 *
 * <p>取込前の確認（口座一致・見出し一致・残高連続性全行・日付範囲・続き残高）で
 * 1つでも違えば全部取り込まない。重なりは日付・入出金・金額・摘要・取引後残高の
 * 件数比較で除く。対応づけは候補を出して人が確定し、入金は既存 addPayment、
 * 出金は既存の支払済遷移（自動仕訳）を経由する。既に仕訳がある分はつなぐだけ。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GlBankStatementServiceImpl implements GlBankStatementService {

    /** Trunkの振込手数料戻り（45円）の依頼人名の接頭辞（半角カナ・全角カナ両対応で正規化して比べる）。 */
    static final String FEE_REFUND_PATTERN = "SMBCフリコミテスウリヨウヘンキン";
    static final BigDecimal FEE_REFUND_AMOUNT = new BigDecimal("45");
    static final String FEE_ACCOUNT_CODE = "6180";

    private final GeneralLedgerProperties properties;
    private final GlScopeService scopeService;
    private final List<BankStatementParser> parsers;
    private final BankStatementImportMapper importMapper;
    private final BankStatementLineMapper lineMapper;
    private final BankStatementLineLinkMapper linkMapper;
    private final BankRuleMapper ruleMapper;
    private final IssuerBankAccountMapper bankAccountMapper;
    private final GlAccountMapper accountMapper;
    private final GlFoundationService foundationService;
    private final GlEntryService entryService;
    private final InvoiceService invoiceService;
    private final ExpenseRequestService expenseRequestService;
    private final InvoiceMapper invoiceMapper;
    private final BankDepositMapper bankDepositMapper;
    private final FileStorageService fileStorageService;
    private final Clock clock;
    private final MessageSource messageSource;

    /** 仕訳規則（BANK_STATEMENT_FEE / BANK_FEE_REFUND、#1573）。テスト互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private GlPostingRuleMapper postingRuleMapper;

    /** 確定仕訳の検証・取消判定用（#1573）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private GlEntryMapper entryMapper;

    /** BP支払の権限スコープ確認用（InvoiceApiController と同等の確認、#1573）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private BpPaymentService bpPaymentService;

    /** 審査中のBP支払承認申請の確認用（#1573）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ApprovalRequestMapper approvalRequestMapper;

    /** 振込名義の学習（#1712。テスト互換のため任意注入）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.PayerNameAliasMapper payerNameAliasMapper;

    /** 手数料候補の上限設定（入金消込と共通。テスト互換のため任意注入）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.SystemConfigService systemConfigService;

    /** 対応づける相手（請求書・入金・BP支払・経費）の行 lock 用（GL-R15・R23）。 */
    @org.springframework.beans.factory.annotation.Autowired
    private com.ses.mapper.gl.GlPostingRequestMapper postingRequestMapper;

    // ----------------------------------------------------------------
    // 口座
    // ----------------------------------------------------------------

    @Override
    public List<AccountView> listAccounts(Long legalEntityId) {
        requireEnabled();
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        List<IssuerBankAccount> accounts = bankAccountMapper.selectList(
                new LambdaQueryWrapper<IssuerBankAccount>()
                        .eq(IssuerBankAccount::getLegalEntityId, entityId)
                        .orderByAsc(IssuerBankAccount::getSortOrder)
                        .orderByAsc(IssuerBankAccount::getId));
        LocalDate today = LocalDate.now(clock);
        List<AccountView> views = new ArrayList<>();
        for (IssuerBankAccount account : accounts) {
            AccountView view = toAccountView(account);
            BankStatementImport last = latestImport(tenantId, account.getId());
            view.setLastPeriodTo(last == null ? null : last.getPeriodTo());
            BigDecimal bank = bankBalanceAt(tenantId, account.getId(), today);
            BigDecimal gl = nz(lineMapper.selectGlBankBalance(tenantId, entityId, account.getId(), today));
            view.setBankBalance(bank);
            view.setGlBalance(gl);
            view.setBalanceDiff(bank == null ? null : bank.subtract(gl));
            view.setUnprocessedCount(lineMapper.selectCount(new LambdaQueryWrapper<BankStatementLine>()
                    .eq(BankStatementLine::getTenantId, tenantId)
                    .eq(BankStatementLine::getBankAccountId, account.getId())
                    .eq(BankStatementLine::getStatus, BankStatementLine.UNPROCESSED)));
            views.add(view);
        }
        return views;
    }

    /** 帳簿に関わる変更前後の記録（#1579）。会計帳簿のスイッチが OFF なら何もしない。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlBusinessMasterHistoryRecorder masterHistoryRecorder;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AccountView updateAccountSetting(Long bankAccountId, AccountSettingRequest request) {
        requireEnabled();
        IssuerBankAccount account = requireAccount(bankAccountId);
        String source = request.getDepositSource() == null ? "" : request.getDepositSource().trim().toUpperCase();
        if (!"FREEE".equals(source) && !"CSV".equals(source)) {
            throw BusinessException.of(400, "error.gl.bank.depositSourceInvalid");
        }
        String branchNumber = request.getBranchNumber() == null ? null : request.getBranchNumber().trim();
        if (branchNumber != null && branchNumber.isEmpty()) {
            branchNumber = null;
        }
        if (branchNumber != null && !branchNumber.matches("\\d{1,10}")) {
            throw BusinessException.of(400, "error.gl.bank.branchNumberInvalid");
        }
        if ("CSV".equals(source) && (branchNumber == null || account.getAccountNumber() == null
                || account.getAccountNumber().isBlank())) {
            // 口座一致を確認できないままCSV取込元にしない
            throw BusinessException.of(400, "error.gl.bank.csvAccountIncomplete");
        }
        Long freeeWalletableId = request.getFreeeWalletableId();
        if (freeeWalletableId != null && freeeWalletableId <= 0) {
            throw BusinessException.of(400, "error.gl.bank.freeeWalletableIdInvalid");
        }
        IssuerBankAccount beforeSetting = masterHistoryRecorder != null && masterHistoryRecorder.isActive()
                ? bankAccountMapper.selectById(account.getId()) : null;
        bankAccountMapper.update(null, new UpdateWrapper<IssuerBankAccount>()
                .eq("id", account.getId())
                .set("branch_number", branchNumber)
                .set("deposit_source", source)
                .set("freee_walletable_id", freeeWalletableId));
        account.setBranchNumber(branchNumber);
        account.setDepositSource(source);
        account.setFreeeWalletableId(freeeWalletableId);
        if (beforeSetting != null) {
            masterHistoryRecorder.issuerBankAccount(beforeSetting, account);
        }
        return toAccountView(account);
    }

    // ----------------------------------------------------------------
    // 取込前の確認・取込
    // ----------------------------------------------------------------

    @Override
    public PreviewView preview(Long bankAccountId, MultipartFile file) {
        requireEnabled();
        IssuerBankAccount account = requireAccount(bankAccountId);
        byte[] content = readFile(file);
        ParsedStatement parsed = parse(content);
        ImportCheck check = checkImport(account, parsed, sha256(content));
        PreviewView view = new PreviewView();
        view.setBankAccountId(account.getId());
        view.setFormatCode(parsed.formatCode());
        view.setFileName(file.getOriginalFilename());
        view.setFileSha256(sha256(content));
        view.setPeriodFrom(parsed.periodFrom());
        view.setPeriodTo(parsed.periodTo());
        view.setOpeningBalance(parsed.openingBalance());
        view.setClosingBalance(parsed.closingBalance());
        view.setLineCount(parsed.lines().size());
        view.setNewLineCount(check.newLines().size());
        view.setDuplicateLineCount(parsed.lines().size() - check.newLines().size());
        view.setWarnings(check.warnings());
        // 読み取れなかった摘要（規則にも候補にも当たらないもの）を上に出す
        CandidateContext ctx = new CandidateContext(scopeService.requireTenantId(), account,
                parsed.periodFrom(), parsed.periodTo());
        List<LineView> lines = new ArrayList<>();
        Set<ParsedLine> newSet = new HashSet<>(check.newLines());
        for (ParsedLine line : parsed.lines()) {
            LineView lv = toLineView(null, account, line);
            lv.setDuplicate(!newSet.contains(line));
            CandidateResult result = candidatesFor(ctx, line.txDate(), line.direction(), line.amount(),
                    line.description(), line.counterpartyName());
            lv.setCandidates(result.candidates());
            lv.setCandidatesTruncated(result.truncated());
            lines.add(lv);
        }
        lines.sort(Comparator.comparing((LineView l) -> l.getCandidates().isEmpty() ? 0 : 1)
                .thenComparing(LineView::getTxDate).thenComparing(LineView::getLineNo));
        view.setLines(lines);
        return view;
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public ImportView importStatement(Long bankAccountId, MultipartFile file) {
        requireEnabled();
        IssuerBankAccount account = requireAccount(bankAccountId);
        byte[] content = readFile(file);
        String sha = sha256(content);
        // 同時取込を口座ごとに直列化し、SHA拒否と件数比較の競合を防ぐ。
        // 口座の確認（普通の SELECT）が先にあるため、待っている間の取込が見えるよう READ COMMITTED にしている（GL-R14）
        IssuerBankAccount locked = bankAccountMapper.selectByIdForUpdate(account.getId());
        if (locked == null) {
            throw BusinessException.of(404, "error.gl.bank.accountNotFound");
        }
        ParsedStatement parsed = parse(content);
        ImportCheck check = checkImport(account, parsed, sha);

        // 元fileは文書保管へ元のまま保存する（電子取引の記録保存。再download可能）
        String originalName = file.getOriginalFilename() == null ? "bank-statement.csv" : file.getOriginalFilename();
        StoredFile stored = fileStorageService.store(content, originalName, FileKind.GL_EVIDENCE);

        String tenantId = scopeService.requireTenantId();
        LocalDateTime now = LocalDateTime.now(clock);
        BankStatementImport imp = new BankStatementImport();
        imp.setTenantId(tenantId);
        imp.setLegalEntityId(account.getLegalEntityId());
        imp.setBankAccountId(account.getId());
        imp.setFormatCode(parsed.formatCode());
        imp.setFileName(originalName);
        imp.setFileSha256(sha);
        imp.setStoredName(stored.getStoredName());
        imp.setFileSize((long) content.length);
        imp.setPeriodFrom(parsed.periodFrom());
        imp.setPeriodTo(parsed.periodTo());
        imp.setOpeningBalance(parsed.openingBalance());
        imp.setClosingBalance(parsed.closingBalance());
        imp.setLineCount(parsed.lines().size());
        imp.setImportedLineCount(check.newLines().size());
        imp.setDuplicateLineCount(parsed.lines().size() - check.newLines().size());
        imp.setImportedBy(scopeService.currentUserId());
        imp.setImportedAt(now);
        imp.setCreatedAt(now);
        imp.setUpdatedAt(now);
        try {
            importMapper.insert(imp);
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(409, "error.gl.bank.duplicateFile");
        }
        for (ParsedLine line : check.newLines()) {
            BankStatementLine entity = new BankStatementLine();
            entity.setTenantId(tenantId);
            entity.setLegalEntityId(account.getLegalEntityId());
            entity.setBankAccountId(account.getId());
            entity.setImportId(imp.getId());
            entity.setLineNo(line.lineNo());
            entity.setTxDate(line.txDate());
            entity.setDirection(line.direction());
            entity.setAmount(line.amount());
            entity.setBalanceAfter(line.balanceAfter());
            entity.setDescription(line.description());
            entity.setCounterpartyName(line.counterpartyName());
            entity.setStatus(BankStatementLine.UNPROCESSED);
            entity.setVersion(0);
            entity.setCreatedAt(now);
            entity.setUpdatedAt(now);
            lineMapper.insert(entity);
        }
        log.info("[銀行明細] 取込完了 accountId={} period={}..{} lines={} new={} dup={}",
                account.getId(), parsed.periodFrom(), parsed.periodTo(),
                parsed.lines().size(), check.newLines().size(), check.duplicateCount());
        return toImportView(imp);
    }

    @Override
    public List<ImportView> listImports(Long bankAccountId) {
        requireEnabled();
        IssuerBankAccount account = requireAccount(bankAccountId);
        String tenantId = scopeService.requireTenantId();
        return importMapper.selectList(new LambdaQueryWrapper<BankStatementImport>()
                        .eq(BankStatementImport::getTenantId, tenantId)
                        .eq(BankStatementImport::getBankAccountId, account.getId())
                        .orderByDesc(BankStatementImport::getPeriodTo)
                        .orderByDesc(BankStatementImport::getId))
                .stream().map(this::toImportView).toList();
    }

    @Override
    public DownloadedOriginal downloadOriginal(Long importId) {
        requireEnabled();
        BankStatementImport imp = importMapper.selectById(importId);
        if (imp == null) {
            throw BusinessException.of(404, "error.gl.bank.importNotFound");
        }
        scopeService.assertEntityAccess(imp.getTenantId(), imp.getLegalEntityId());
        return new DownloadedOriginal(fileStorageService.load(imp.getStoredName()), imp.getFileName());
    }

    /** 取込前の確認結果（新規行・警告）。 */
    private record ImportCheck(List<ParsedLine> newLines, int duplicateCount, List<String> warnings) {
    }

    /**
     * 取込前の確認。口座一致・同じfile拒否・続き残高・重なりの整合を確かめ、
     * 新規に入れる行だけを返す。1つでも違えば全部取り込まない。
     */
    private ImportCheck checkImport(IssuerBankAccount account, ParsedStatement parsed, String sha) {
        String tenantId = scopeService.requireTenantId();
        // 店番号と口座番号が選んだ口座と同じこと
        if (account.getBranchNumber() == null || account.getBranchNumber().isBlank()
                || account.getAccountNumber() == null || account.getAccountNumber().isBlank()) {
            throw BusinessException.of(400, "error.gl.bank.accountNumberUnset");
        }
        if (!normalizeAccountNumber(account.getBranchNumber()).equals(normalizeAccountNumber(parsed.branchNumber()))
                || !normalizeAccountNumber(account.getAccountNumber()).equals(normalizeAccountNumber(parsed.accountNumber()))) {
            String branchArg = normalizeAccountNumber(parsed.branchNumber());
            String acctArg = normalizeAccountNumber(parsed.accountNumber());
            throw BusinessException.of(400, "error.gl.bank.accountMismatch",
                    branchArg.isEmpty() ? "-" : branchArg,
                    acctArg.isEmpty() ? "-" : acctArg);
        }
        // 同じfile（SHA-256）は拒む
        Long sameFile = importMapper.selectCount(new LambdaQueryWrapper<BankStatementImport>()
                .eq(BankStatementImport::getTenantId, tenantId)
                .eq(BankStatementImport::getBankAccountId, account.getId())
                .eq(BankStatementImport::getFileSha256, sha));
        if (sameFile != null && sameFile > 0) {
            throw BusinessException.of(409, "error.gl.bank.duplicateFile");
        }

        List<BankStatementImport> imports = importMapper.selectList(new LambdaQueryWrapper<BankStatementImport>()
                .eq(BankStatementImport::getTenantId, tenantId)
                .eq(BankStatementImport::getBankAccountId, account.getId())
                .orderByAsc(BankStatementImport::getPeriodFrom)
                .orderByAsc(BankStatementImport::getId));
        List<String> warnings = new ArrayList<>();
        // 続きの期間: 前に取り込んだ最後の残高 = 今回の始まりの残高。
        // 同じ periodTo（月末の取り直し等）は ID が大きい最新取込を採用する。
        BankStatementImport previous = null;
        BankStatementImport next = null;
        for (BankStatementImport imp : imports) {
            if (imp.getPeriodTo().isBefore(parsed.periodFrom())) {
                if (previous == null || imp.getPeriodTo().isAfter(previous.getPeriodTo())
                        || (imp.getPeriodTo().isEqual(previous.getPeriodTo()) && imp.getId() > previous.getId())) {
                    previous = imp;
                }
            }
            if (imp.getPeriodFrom().isAfter(parsed.periodTo())) {
                if (next == null || imp.getPeriodFrom().isBefore(next.getPeriodFrom())
                        || (imp.getPeriodFrom().isEqual(next.getPeriodFrom()) && imp.getId() > next.getId())) {
                    next = imp;
                }
            }
        }
        if (previous != null && previous.getClosingBalance().compareTo(parsed.openingBalance()) != 0) {
            throw BusinessException.of(400, "error.gl.bank.openingBalanceMismatch",
                    previous.getPeriodTo().toString(), previous.getClosingBalance().toPlainString(),
                    parsed.openingBalance().toPlainString());
        }
        if (next != null && next.getOpeningBalance().compareTo(parsed.closingBalance()) != 0) {
            throw BusinessException.of(400, "error.gl.bank.closingBalanceMismatch",
                    next.getPeriodFrom().toString(), next.getOpeningBalance().toPlainString(),
                    parsed.closingBalance().toPlainString());
        }
        if (previous != null && parsed.periodFrom().isAfter(previous.getPeriodTo().plusDays(1))) {
            warnings.add("GAP:" + previous.getPeriodTo().plusDays(1) + ".." + parsed.periodFrom().minusDays(1));
        }

        // 重なりの除き方: 日付・入出金・金額・摘要・取引後残高が全部同じなら同じ明細。
        // 全部同じ明細が複数あるときは件数を比べ、足りない分だけ足す。
        List<BankStatementLine> existing = lineMapper.selectList(new LambdaQueryWrapper<BankStatementLine>()
                .eq(BankStatementLine::getTenantId, tenantId)
                .eq(BankStatementLine::getBankAccountId, account.getId())
                .ge(BankStatementLine::getTxDate, parsed.periodFrom())
                .le(BankStatementLine::getTxDate, parsed.periodTo()));
        Map<String, Integer> existingCounts = new HashMap<>();
        for (BankStatementLine line : existing) {
            existingCounts.merge(dedupeKey(line.getTxDate(), line.getDirection(), line.getAmount(),
                    line.getBalanceAfter(), line.getDescription()), 1, Integer::sum);
        }
        Map<String, Integer> parsedCounts = new HashMap<>();
        for (ParsedLine line : parsed.lines()) {
            parsedCounts.merge(dedupeKey(line.txDate(), line.direction(), line.amount(),
                    line.balanceAfter(), line.description()), 1, Integer::sum);
        }
        // 重なる期間の整合: 既存明細が今回のfileに無ければ、書き換え・欠けとして拒む
        for (Map.Entry<String, Integer> e : existingCounts.entrySet()) {
            if (parsedCounts.getOrDefault(e.getKey(), 0) < e.getValue()) {
                throw BusinessException.of(400, "error.gl.bank.overlapInconsistent");
            }
        }
        List<ParsedLine> newLines = new ArrayList<>();
        Map<String, Integer> remaining = new HashMap<>(existingCounts);
        for (ParsedLine line : parsed.lines()) {
            String key = dedupeKey(line.txDate(), line.direction(), line.amount(),
                    line.balanceAfter(), line.description());
            int left = remaining.getOrDefault(key, 0);
            if (left > 0) {
                remaining.put(key, left - 1);
            } else {
                newLines.add(line);
            }
        }
        return new ImportCheck(newLines, parsed.lines().size() - newLines.size(), warnings);
    }

    private static String dedupeKey(LocalDate date, String direction, BigDecimal amount,
                                    BigDecimal balanceAfter, String description) {
        return date + "|" + direction + "|" + amount.stripTrailingZeros().toPlainString()
                + "|" + balanceAfter.stripTrailingZeros().toPlainString()
                + "|" + (description == null ? "" : description.trim());
    }

    private ParsedStatement parse(byte[] content) {
        for (BankStatementParser parser : parsers) {
            if (parser.supports(content)) {
                try {
                    return parser.parse(content);
                } catch (BankStatementParseException e) {
                    throw parseError(e);
                }
            }
        }
        // 見出しがどの形式とも合わない（文字コード違い含む）は取り込まない。
        // 行ごとの理由を出すため、最初の形式で読み取りを試みて理由をそのまま返す。
        if (!parsers.isEmpty()) {
            try {
                return parsers.get(0).parse(content);
            } catch (BankStatementParseException e) {
                throw parseError(e);
            }
        }
        throw BusinessException.of(400, "error.gl.bank.unknownFormat");
    }

    private BusinessException parseError(BankStatementParseException e) {
        String encoded = e.errors().stream()
                .limit(10)
                .map(err -> err.fileRow() + ":" + err.code())
                .collect(java.util.stream.Collectors.joining(","));
        return BusinessException.of(400, "error.gl.bank.parseFailed", encoded);
    }

    private byte[] readFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw BusinessException.of(400, "error.gl.bank.fileRequired");
        }
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase();
        if (!name.endsWith(".csv")) {
            throw BusinessException.of(400, "error.gl.bank.fileNotCsv");
        }
        if (file.getSize() > FileKind.GL_EVIDENCE.getMaxBytes()) {
            throw BusinessException.of(400, "error.file.sizeOver", FileKind.GL_EVIDENCE.getMaxBytes() / 1024 / 1024);
        }
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw BusinessException.of(400, "error.file.readFailed");
        }
    }

    static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String normalizeAccountNumber(String value) {
        if (value == null) {
            return "";
        }
        String digits = value.replaceAll("[^0-9０-９]", "");
        StringBuilder sb = new StringBuilder();
        for (char c : digits.toCharArray()) {
            sb.append(c >= '０' && c <= '９' ? (char) (c - '０' + '0') : c);
        }
        String s = sb.toString().replaceFirst("^0+(?!$)", "");
        return s;
    }

    // ----------------------------------------------------------------
    // 明細一覧・候補
    // ----------------------------------------------------------------

    @Override
    public List<LineView> listLines(Long bankAccountId, String status, LocalDate from, LocalDate to, int limit) {
        requireEnabled();
        IssuerBankAccount account = requireAccount(bankAccountId);
        String tenantId = scopeService.requireTenantId();
        LambdaQueryWrapper<BankStatementLine> query = new LambdaQueryWrapper<BankStatementLine>()
                .eq(BankStatementLine::getTenantId, tenantId)
                .eq(BankStatementLine::getBankAccountId, account.getId())
                .orderByDesc(BankStatementLine::getTxDate)
                .orderByDesc(BankStatementLine::getId)
                .last("LIMIT " + Math.max(1, Math.min(limit, 500)));
        if (status != null && !status.isBlank()) {
            query.eq(BankStatementLine::getStatus, status.trim());
        }
        if (from != null) {
            query.ge(BankStatementLine::getTxDate, from);
        }
        if (to != null) {
            query.le(BankStatementLine::getTxDate, to);
        }
        List<BankStatementLine> lines = lineMapper.selectList(query);
        if (lines.isEmpty()) {
            return List.of();
        }
        LocalDate minDate = null;
        LocalDate maxDate = null;
        List<Long> nonUnprocessedIds = new ArrayList<>();
        for (BankStatementLine line : lines) {
            if (BankStatementLine.UNPROCESSED.equals(line.getStatus())) {
                if (line.getTxDate() != null) {
                    if (minDate == null || line.getTxDate().isBefore(minDate)) {
                        minDate = line.getTxDate();
                    }
                    if (maxDate == null || line.getTxDate().isAfter(maxDate)) {
                        maxDate = line.getTxDate();
                    }
                }
            } else {
                nonUnprocessedIds.add(line.getId());
            }
        }
        Map<Long, List<BankStatementLineLink>> linksByLine = new HashMap<>();
        if (!nonUnprocessedIds.isEmpty()) {
            List<BankStatementLineLink> loadedLinks = linkMapper.selectList(
                    new LambdaQueryWrapper<BankStatementLineLink>()
                            .in(BankStatementLineLink::getLineId, nonUnprocessedIds)
                            .orderByAsc(BankStatementLineLink::getId));
            if (loadedLinks != null) {
                for (BankStatementLineLink link : loadedLinks) {
                    linksByLine.computeIfAbsent(link.getLineId(), k -> new ArrayList<>()).add(link);
                }
            }
        }
        CandidateContext ctx = minDate == null ? null : new CandidateContext(tenantId, account, minDate, maxDate);
        List<LineView> views = new ArrayList<>(lines.size());
        for (BankStatementLine line : lines) {
            List<BankStatementLineLink> preloaded = BankStatementLine.UNPROCESSED.equals(line.getStatus())
                    ? List.of() : linksByLine.getOrDefault(line.getId(), List.of());
            views.add(toLineView(line, account, true, preloaded, ctx));
        }
        return views;
    }

    /** 一覧・取込前確認の1回あたり候補計算キャッシュ（N+1防止、#1573）。 */
    private final class CandidateContext {
        private final String tenantId;
        private final Long entityId;
        private final IssuerBankAccount account;
        private final LocalDate minDate;
        private final LocalDate maxDate;
        private Map<String, GlPostingRule> postingRules;
        private List<BankRule> enabledRules;
        private final Map<String, String> accountNames = new HashMap<>();
        private List<InvoiceBalanceDto> outstandingInvoices;
        private List<Map<String, Object>> invoicePaymentCandidates;
        private List<Map<String, Object>> bpCandidates;
        private List<Map<String, Object>> expenseCandidates;
        private List<BankStatementLine> transferPool;
        private final Map<String, List<Map<String, Object>>> existingGlCandidates = new HashMap<>();
        /** 学習済み振込名義（正規化名義 → 顧客ID集合。#1712）。 */
        private final Map<String, Set<Long>> learnedAliases = new HashMap<>();
        /** 手数料候補の上限（システム設定。入金消込と同じ値を使う）。 */
        private BigDecimal feeLimit;

        private CandidateContext(String tenantId, IssuerBankAccount account, LocalDate minDate, LocalDate maxDate) {
            this.tenantId = tenantId;
            this.entityId = account.getLegalEntityId();
            this.account = account;
            this.minDate = minDate;
            this.maxDate = maxDate;
        }

        private Map<String, GlPostingRule> postingRules() {
            if (postingRules == null) {
                postingRules = loadPostingRules(tenantId, entityId);
            }
            return postingRules;
        }

        private List<BankRule> enabledRules() {
            if (enabledRules == null) {
                List<BankRule> rows = ruleMapper.selectList(new LambdaQueryWrapper<BankRule>()
                        .eq(BankRule::getTenantId, tenantId)
                        .eq(BankRule::getLegalEntityId, entityId)
                        .eq(BankRule::getEnabled, 1)
                        .in(BankRule::getBankAccountId, 0L, account.getId())
                        .orderByAsc(BankRule::getPriority).orderByAsc(BankRule::getId));
                enabledRules = rows == null ? List.of() : rows;
            }
            return enabledRules;
        }

        private String cachedAccountName(String code) {
            return accountNames.computeIfAbsent(code, c -> accountName(tenantId, entityId, c));
        }

        private BigDecimal feeLimit() {
            if (feeLimit == null) {
                feeLimit = PaymentReconciliationServiceImpl.configuredFeeLimit(systemConfigService);
            }
            return feeLimit;
        }

        private List<InvoiceBalanceDto> outstandingInvoices() {
            if (outstandingInvoices == null) {
                List<InvoiceBalanceDto> rows = invoiceMapper.selectOutstandingBalancesForTenant(tenantId, entityId);
                outstandingInvoices = PaymentReconciliationServiceImpl.receivableOnly(rows);
            }
            return outstandingInvoices;
        }

        private List<Map<String, Object>> invoicePaymentCandidates() {
            if (invoicePaymentCandidates == null) {
                List<Map<String, Object>> rows = lineMapper.selectInvoicePaymentCandidates(
                        tenantId, entityId, account.getId(), 100);
                invoicePaymentCandidates = rows == null ? List.of() : rows;
            }
            return invoicePaymentCandidates;
        }

        private List<Map<String, Object>> bpCandidates() {
            if (bpCandidates == null) {
                List<Map<String, Object>> rows = lineMapper.selectBpCandidates(tenantId, entityId, 200);
                bpCandidates = rows == null ? List.of() : rows;
            }
            return bpCandidates;
        }

        private List<Map<String, Object>> expenseCandidates() {
            if (expenseCandidates == null) {
                List<Map<String, Object>> rows = lineMapper.selectExpenseCandidates(tenantId, entityId, 200);
                expenseCandidates = rows == null ? List.of() : rows;
            }
            return expenseCandidates;
        }

        private List<BankStatementLine> transferPool() {
            if (transferPool == null) {
                if (minDate == null || maxDate == null) {
                    transferPool = List.of();
                } else {
                    List<BankStatementLine> rows = lineMapper.selectList(new LambdaQueryWrapper<BankStatementLine>()
                            .eq(BankStatementLine::getTenantId, tenantId)
                            .eq(BankStatementLine::getLegalEntityId, entityId)
                            .ne(BankStatementLine::getBankAccountId, account.getId())
                            .eq(BankStatementLine::getStatus, BankStatementLine.UNPROCESSED)
                            .ge(BankStatementLine::getTxDate, minDate.minusDays(5))
                            .le(BankStatementLine::getTxDate, maxDate.plusDays(5))
                            .last("LIMIT 500"));
                    transferPool = rows == null ? List.of() : rows;
                }
            }
            return transferPool;
        }

        private List<Map<String, Object>> existingGlCandidates(String side, BigDecimal amount) {
            String key = side + ":" + amount.stripTrailingZeros().toPlainString();
            return existingGlCandidates.computeIfAbsent(key, k -> {
                List<Map<String, Object>> rows = lineMapper.selectExistingGlEntryCandidates(
                        tenantId, entityId, account.getId(), side, amount, 50);
                return rows == null ? List.of() : rows;
            });
        }
    }

    /** 候補の区分を付けた見出し。区分は画面の表示言語で出す（#1900）。 */
    private String candidateLabel(String kind, Object... args) {
        return messageSource.getMessage("gl.bank.candidate." + kind, args, LocaleContextHolder.getLocale());
    }

    /** 経費の種別を、経費の画面と同じ文言で出す（#1910）。知らない種別は保存値のまま。 */
    private String expenseCategoryLabel(String category) {
        if (category == null) {
            return "";
        }
        String key = switch (category) {
            case ExpenseRequestService.CATEGORY_TRANSPORT -> "my.expense.category.transport";
            case ExpenseRequestService.CATEGORY_REIMBURSEMENT -> "my.expense.category.reimbursement";
            case ExpenseRequestService.CATEGORY_TRAINING -> "my.expense.category.training";
            default -> null;
        };
        return key == null ? category : messageSource.getMessage(key, null, category, LocaleContextHolder.getLocale());
    }

    /**
     * 対応づけ候補。入金は未入金請求書（金額・名前カナ・日付）、出金は未払BP・経費、
     * どちらも摘要規則と口座間振替の相手明細を出す。候補は提示だけで自動確定しない。
     */
    /** 候補一覧と、全体上限で打ち切ったかどうか（画面に続きがある旨を出すため）。 */
    private record CandidateResult(List<CandidateView> candidates, boolean truncated) {
    }

    private CandidateResult candidatesFor(CandidateContext ctx, LocalDate txDate, String direction,
                                              BigDecimal amount, String description, String counterparty) {
        List<CandidateView> candidates = new ArrayList<>();

        // 45円の手数料戻り（初期値: 戻った日に支払手数料を減らす。m_gl_posting_rule の BANK_FEE_REFUND から読む）
        if (BankStatementLine.DEPOSIT.equals(direction) && amount.compareTo(FEE_REFUND_AMOUNT) == 0
                && isFeeRefund(description)) {
            Map<String, GlPostingRule> postingRules = ctx.postingRules();
            String refundAccountCode = ruleCredit(postingRules, "BANK_FEE_REFUND", FEE_ACCOUNT_CODE);
            String refundTaxCode = ruleTaxCode(postingRules, "BANK_FEE_REFUND", "PUR_RETURN_10");
            CandidateView c = new CandidateView();
            c.setType("ACCOUNT");
            c.setAccountCode(refundAccountCode);
            c.setAccountName(ctx.cachedAccountName(refundAccountCode));
            c.setTaxCode(refundTaxCode);
            c.setLabel(candidateLabel("feeRefund", c.getAccountName()));
            c.setAmount(amount);
            c.setDate(txDate);
            c.setScore(100);
            c.setAmountMatch(true);
            c.setNameMatch(true);
            c.setNote("FEE_REFUND");
            candidates.add(c);
        }
        // 摘要規則
        for (BankRule rule : matchingRules(ctx, direction, description)) {
            CandidateView c = new CandidateView();
            c.setType("ACCOUNT");
            c.setTargetId(rule.getId());
            c.setAccountCode(rule.getAccountCode());
            c.setAccountName(ctx.cachedAccountName(rule.getAccountCode()));
            c.setTaxCode(rule.getTaxCode());
            c.setLabel(candidateLabel("rule", rule.getPattern(), c.getAccountName()));
            c.setAmount(amount);
            c.setDate(txDate);
            c.setScore(90);
            c.setNameMatch(true);
            c.setNote("RULE");
            candidates.add(c);
        }

        if (BankStatementLine.DEPOSIT.equals(direction)) {
            BankDeposit probe = new BankDeposit();
            probe.setDepositDate(txDate);
            probe.setAmount(amount);
            probe.setPayerName(counterparty != null ? counterparty : description);
            Set<Long> learnedCustomerIds = learnedCustomerIds(ctx, probe.getPayerName());
            for (InvoiceBalanceDto inv : ctx.outstandingInvoices()) {
                // 手数料上限は入金消込と同じシステム設定値を使う（既定値固定にしない）
                ReconciliationCandidateDto scored = PaymentReconciliationServiceImpl.score(probe, inv,
                        ctx.feeLimit(),
                        inv.getCustomerId() != null && learnedCustomerIds.contains(inv.getCustomerId()));
                if (scored == null) {
                    continue;
                }
                CandidateView c = new CandidateView();
                c.setType("INVOICE");
                c.setTargetId(inv.getInvoiceId());
                c.setLabel(inv.getInvoiceNo() + " " + inv.getCustomerName());
                c.setAmount(inv.getBalance());
                c.setDate(inv.getDueDate());
                c.setTargetMonth(inv.getBillingMonth());
                c.setScore(scored.getScore());
                c.setAmountMatch(scored.isAmountMatch());
                c.setNameMatch(scored.isNameMatch() || scored.isLearnedNameMatch());
                candidates.add(c);
            }
            // 既に登録済みの未対応入金（t_invoice_payment）はリンクだけを作る候補に出す
            Set<Long> candidatePaymentIds = new HashSet<>();
            for (Map<String, Object> rawRow : ctx.invoicePaymentCandidates()) {
                Map<String, Object> row = lowerKeys(rawRow);
                BigDecimal payAmt = new BigDecimal(row.get("amount").toString());
                String custName = (String) row.get("customername");
                String custKana = (String) row.get("customernamekana");
                boolean amountMatch = payAmt.compareTo(amount) == 0;
                boolean nameMatch = PaymentReconciliationServiceImpl.isNameMatch(custName, probe.getPayerName())
                        || PaymentReconciliationServiceImpl.isKanaNameMatch(custKana, probe.getPayerName())
                        || PaymentReconciliationServiceImpl.isKanaNameMatch(custName, probe.getPayerName());
                if (!amountMatch && !nameMatch) {
                    continue;
                }
                Long paymentId = ((Number) row.get("paymentid")).longValue();
                candidatePaymentIds.add(paymentId);
                CandidateView c = new CandidateView();
                c.setType(BankStatementLineLink.INVOICE_PAYMENT);
                c.setTargetId(paymentId);
                c.setLabel(candidateLabel("existingPayment", nzText((String) row.get("invoiceno")), nzText(custName)));
                c.setAmount(payAmt);
                c.setDate(toLocalDate(row.get("paiddate")));
                c.setTargetMonth((String) row.get("billingmonth"));
                c.setScore((amountMatch ? 60 : 0) + (nameMatch ? 30 : 0));
                c.setAmountMatch(amountMatch);
                c.setNameMatch(nameMatch);
                c.setAlreadyPaid(true);
                candidates.add(c);
            }
            addExistingGlEntryCandidates(candidates, ctx, txDate, "DEBIT", amount,
                    candidatePaymentIds, Set.of(), Set.of());
        } else {
            Set<Long> candidateBpIds = new HashSet<>();
            for (Map<String, Object> rawRow : ctx.bpCandidates()) {
                Map<String, Object> row = lowerKeys(rawRow);
                Long bpId = ((Number) row.get("id")).longValue();
                BigDecimal gross = row.get("taxinclusiveamount") != null
                        ? new BigDecimal(row.get("taxinclusiveamount").toString())
                        : nz(toBigDecimal(row.get("amount"))).add(nz(toBigDecimal(row.get("taxamount"))));
                BigDecimal fee = nz(toBigDecimal(row.get("banktransferfee")));
                boolean exactAmountMatch = gross.compareTo(amount) == 0
                        || gross.add(fee).compareTo(amount) == 0;
                boolean withinAmount = gross.signum() > 0 && gross.compareTo(amount) <= 0;
                String bpName = row.get("bpcompanynamesnapshot") != null
                        ? (String) row.get("bpcompanynamesnapshot") : (String) row.get("payeecompanyname");
                boolean nameMatch = PaymentReconciliationServiceImpl.isNameMatch(bpName, counterparty)
                        || PaymentReconciliationServiceImpl.isKanaNameMatch(bpName, counterparty);
                if (!exactAmountMatch && !nameMatch && !withinAmount) {
                    continue;
                }
                candidateBpIds.add(bpId);
                int amountScore = exactAmountMatch ? 50
                        : (withinAmount ? (amount.subtract(gross).compareTo(new BigDecimal("2000")) <= 0 ? 25 : 10) : 0);
                CandidateView c = new CandidateView();
                c.setType("BP_PAYMENT");
                c.setTargetId(bpId);
                c.setLabel(candidateLabel("bpPayment", bpName == null ? "#" + bpId : bpName));
                c.setAmount(gross);
                c.setDate(toLocalDate(row.get("paiddate")));
                // 同BP・同額が複数あっても区別できるよう対象月・要員・案件を付ける（#1663）
                c.setTargetMonth((String) row.get("workmonth"));
                c.setPersonName((String) row.get("engineername"));
                c.setProjectName((String) row.get("projectname"));
                c.setScore(amountScore + (nameMatch ? 30 : 0) + dateProximityScore(txDate, c.getDate(), c.getTargetMonth()));
                c.setAmountMatch(exactAmountMatch);
                c.setNameMatch(nameMatch);
                c.setAlreadyPaid("支払済".equals(row.get("status")));
                candidates.add(c);
            }
            Set<Long> candidateExpenseIds = new HashSet<>();
            for (Map<String, Object> rawRow : ctx.expenseCandidates()) {
                Map<String, Object> row = lowerKeys(rawRow);
                Long expenseId = ((Number) row.get("id")).longValue();
                BigDecimal exAmt = nz(toBigDecimal(row.get("amount")));
                boolean exactAmountMatch = exAmt.compareTo(amount) == 0;
                boolean withinAmount = exAmt.signum() > 0 && exAmt.compareTo(amount) <= 0;
                String engineerName = (String) row.get("engineername");
                boolean nameMatch = PaymentReconciliationServiceImpl.isNameMatch(
                        (String) row.get("counterpartyname"), counterparty)
                        || PaymentReconciliationServiceImpl.isNameMatch(engineerName, counterparty);
                if (!exactAmountMatch && !nameMatch && !withinAmount) {
                    continue;
                }
                candidateExpenseIds.add(expenseId);
                int amountScore = exactAmountMatch ? 50
                        : (withinAmount ? (amount.subtract(exAmt).compareTo(new BigDecimal("2000")) <= 0 ? 25 : 10) : 0);
                CandidateView c = new CandidateView();
                c.setType("EXPENSE_REQUEST");
                c.setTargetId(expenseId);
                String counterpartyName = (String) row.get("counterpartyname");
                c.setLabel(candidateLabel("expense", nzText((String) row.get("expenseno")) + " " + expenseCategoryLabel((String) row.get("category"))
                        + (counterpartyName == null || counterpartyName.isBlank() ? "" : " " + counterpartyName)));
                c.setAmount(exAmt);
                LocalDate paidDate = toLocalDate(row.get("paiddate"));
                c.setDate(paidDate != null ? paidDate : toLocalDate(row.get("expensedate")));
                c.setPersonName(engineerName);
                c.setScore(amountScore + (nameMatch ? 30 : 0) + dateProximityScore(txDate, c.getDate(), null));
                c.setAmountMatch(exactAmountMatch);
                c.setNameMatch(nameMatch);
                c.setAlreadyPaid("支払済".equals(row.get("status")));
                candidates.add(c);
            }
            addExistingGlEntryCandidates(candidates, ctx, txDate, "CREDIT", amount,
                    Set.of(), candidateBpIds, candidateExpenseIds);
        }

        // 口座間振替の相手明細（別口座・逆向き・同額・±5日・未処理）
        String opposite = BankStatementLine.DEPOSIT.equals(direction)
                ? BankStatementLine.WITHDRAWAL : BankStatementLine.DEPOSIT;
        int transferAdded = 0;
        for (BankStatementLine other : ctx.transferPool()) {
            if (!opposite.equals(other.getDirection())
                    || other.getAmount() == null || other.getAmount().compareTo(amount) != 0
                    || other.getTxDate() == null
                    || Math.abs(java.time.temporal.ChronoUnit.DAYS.between(txDate, other.getTxDate())) > 5) {
                continue;
            }
            CandidateView c = new CandidateView();
            c.setType("TRANSFER");
            c.setTargetId(other.getId());
            c.setLabel(candidateLabel("transfer", String.valueOf(other.getTxDate()), nzText(other.getDescription())));
            c.setAmount(other.getAmount());
            c.setDate(other.getTxDate());
            c.setScore(80);
            c.setAmountMatch(true);
            candidates.add(c);
            if (++transferAdded >= 10) {
                break;
            }
        }

        // 金額一致を先に並べ、金額不一致は合算・一部支払の可能性として後ろに分ける（#1663）。
        // 不一致候補は画面で折りたたんで分離表示するため少数に絞らず、変更前の全体上限50件まで残す。
        // 10件で打ち切ると11件以上の合算振込が対応づけできず、BP支払と経費で枠を奪い合う。
        // 金額一致が先に並ぶので、不一致候補が同額の正しい候補を上限の外へ押し出すことはない。
        candidates.sort(Comparator
                .comparing((CandidateView c) -> !c.isAmountMatch() && !"ACCOUNT".equals(c.getType()))
                .thenComparing(Comparator.comparingInt(CandidateView::getScore).reversed())
                .thenComparing(c -> c.getDate() == null ? LocalDate.MAX : c.getDate())
                .thenComparing(c -> c.getTargetId() == null ? Long.MAX_VALUE : c.getTargetId()));
        boolean truncated = candidates.size() > 50;
        List<CandidateView> result = truncated ? new ArrayList<>(candidates.subList(0, 50)) : candidates;
        return new CandidateResult(result, truncated);
    }

    /** 同じ口座・借貸・金額の既存確定仕訳をリンク専用候補として追加する（#1573）。 */
    private void addExistingGlEntryCandidates(List<CandidateView> candidates, CandidateContext ctx,
                                              LocalDate txDate, String side, BigDecimal amount,
                                              Set<Long> candidatePaymentIds,
                                              Set<Long> candidateBpIds,
                                              Set<Long> candidateExpenseIds) {
        List<Map<String, Object>> filteredRows = new ArrayList<>();
        Map<String, Set<Long>> targetIdsByType = new HashMap<>();
        for (Map<String, Object> rawRow : ctx.existingGlCandidates(side, amount)) {
            Map<String, Object> row = lowerKeys(rawRow);
            CanonicalTarget canonical = resolveCanonicalTarget(
                    (String) row.get("sourcetype"),
                    row.get("sourceid") == null ? null : ((Number) row.get("sourceid")).longValue(),
                    (String) row.get("sourceevent"));
            if (canonical != null) {
                boolean alreadyInCandidates = switch (canonical.linkType()) {
                    case BankStatementLineLink.INVOICE_PAYMENT -> candidatePaymentIds.contains(canonical.targetId());
                    case BankStatementLineLink.BP_PAYMENT -> candidateBpIds.contains(canonical.targetId());
                    case BankStatementLineLink.EXPENSE_REQUEST -> candidateExpenseIds.contains(canonical.targetId());
                    default -> false;
                };
                if (alreadyInCandidates) {
                    continue; // 入金・BP・経費候補と重複させない
                }
                targetIdsByType.computeIfAbsent(canonical.linkType(), k -> new HashSet<>()).add(canonical.targetId());
            }
            filteredRows.add(row);
        }
        if (filteredRows.isEmpty()) {
            return;
        }
        // 見つかった仕訳の元データ（最大50件）のみ種別ごとに1回ずつ既リンク確認する
        Map<String, Set<Long>> linkedTargetsByType = new HashMap<>();
        for (Map.Entry<String, Set<Long>> e : targetIdsByType.entrySet()) {
            if (e.getValue().isEmpty()) {
                continue;
            }
            List<BankStatementLineLink> hits = linkMapper.selectList(
                    new LambdaQueryWrapper<BankStatementLineLink>()
                            .eq(BankStatementLineLink::getTenantId, ctx.tenantId)
                            .eq(BankStatementLineLink::getLinkType, e.getKey())
                            .in(BankStatementLineLink::getTargetId, e.getValue()));
            if (hits != null && !hits.isEmpty()) {
                Set<Long> ids = linkedTargetsByType.computeIfAbsent(e.getKey(), k -> new HashSet<>());
                for (BankStatementLineLink hit : hits) {
                    ids.add(hit.getTargetId());
                }
            }
        }
        for (Map<String, Object> row : filteredRows) {
            CanonicalTarget canonical = resolveCanonicalTarget(
                    (String) row.get("sourcetype"),
                    row.get("sourceid") == null ? null : ((Number) row.get("sourceid")).longValue(),
                    (String) row.get("sourceevent"));
            if (canonical != null && linkedTargetsByType
                    .getOrDefault(canonical.linkType(), Set.of()).contains(canonical.targetId())) {
                continue;
            }
            Long entryId = ((Number) row.get("entryid")).longValue();
            LocalDate entryDate = toLocalDate(row.get("txdate"));
            boolean near = entryDate != null && txDate != null
                    && Math.abs(java.time.temporal.ChronoUnit.DAYS.between(entryDate, txDate)) <= 7;
            CandidateView c = new CandidateView();
            c.setType(BankStatementLineLink.GL_ENTRY);
            c.setTargetId(entryId);
            c.setLabel(candidateLabel("existingEntry",
                    nzText(row.get("entrynumber") == null ? null : row.get("entrynumber").toString()),
                    nzText((String) row.get("summary"))));
            c.setAmount(amount);
            c.setDate(entryDate);
            c.setScore(55 + (near ? 10 : 0));
            c.setAmountMatch(true);
            c.setAlreadyPaid(true);
            candidates.add(c);
        }
    }

    /** 45円戻りの摘要か（依頼人名 SMBC ﾌﾘｺﾐﾃｽｳﾘﾖｳﾍﾝｷﾝYYYYMM を正規化して比べる）。 */
    static boolean isFeeRefund(String description) {
        if (description == null) {
            return false;
        }
        String normalized = PaymentReconciliationServiceImpl.normalizeKana(
                description.replaceAll("[0-9０-９]", ""));
        return normalized.contains(PaymentReconciliationServiceImpl.normalizeKana(FEE_REFUND_PATTERN))
                || normalized.contains("フリコミテスウリヨウヘンキン");
    }

    // ----------------------------------------------------------------
    // 対応づけ
    // ----------------------------------------------------------------

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public LineView matchInvoice(Long lineId, MatchInvoiceRequest request) {
        requireEnabled();
        // GL-R23: lock の順は、業務の取消と同じ「請求書・BP支払 → 入金 → 銀行明細」にそろえる
        postingRequestMapper.lockInvoiceSource(request.getInvoiceId());
        BankStatementLine line = requireLineForUpdate(lineId);
        IssuerBankAccount account = requireAccount(line.getBankAccountId());
        if (!BankStatementLine.DEPOSIT.equals(line.getDirection())) {
            throw BusinessException.of(400, "error.gl.bank.notDeposit");
        }
        if (!"CSV".equals(account.getDepositSource())) {
            // freeeとCSVの両方で同じ入金が出ないよう、口座の取込元がCSVのときだけここで消し込む
            throw BusinessException.of(400, "error.gl.bank.depositSourceNotCsv");
        }
        // もう一度押しても増えない（同じ請求書への対応づけ済みはそのまま返す）
        BankStatementLineLink existing = findLink(line.getId(), BankStatementLineLink.INVOICE_PAYMENT);
        if (existing != null) {
            BankDeposit deposit = depositForLine(line);
            if (deposit != null && request.getInvoiceId().equals(deposit.getMatchedInvoiceId())) {
                return toLineView(line, account, true);
            }
            throw BusinessException.of(409, "error.gl.bank.alreadyMatched");
        }
        requireUnprocessed(line);
        BigDecimal fee = requireDepositFee(request.getFee());
        // 入金消込画面とも共有する入金行を用意し、既存 addPayment を呼ぶ（直接仕訳を作らない）
        BankDeposit deposit = ensureDeposit(line, account);
        InvoicePaymentCreateRequest paymentRequest = new InvoicePaymentCreateRequest();
        paymentRequest.setPaidDate(line.getTxDate());
        paymentRequest.setAmount(line.getAmount());
        paymentRequest.setFee(fee);
        paymentRequest.setBankAccountId(account.getId());
        paymentRequest.setRemarks("銀行明細CSV 摘要: " + nzText(line.getDescription()));
        InvoicePaymentResponse payment = invoiceService.addPayment(request.getInvoiceId(), paymentRequest);

        bankDepositMapper.update(null, new UpdateWrapper<BankDeposit>()
                .eq("id", deposit.getId())
                .set("status", "消込済")
                .set("matched_invoice_id", request.getInvoiceId())
                .set("matched_payment_id", payment.getId()));
        insertLink(line, BankStatementLineLink.INVOICE_PAYMENT, payment.getId(), line.getAmount(), fee, null, true);
        markPosted(line, null);
        learnPayerNameAlias(line, request.getInvoiceId());
        return toLineView(reloadLine(line.getId()), account, true);
    }

    /** 画面では支払済だった相手が、その後に未払へ戻っていれば止める（#1868）。 */
    private static void assertStillPaid(Long id, List<Long> shownPaidIds, String status) {
        if (shownPaidIds != null && shownPaidIds.contains(id) && !"支払済".equals(status)) {
            throw BusinessException.of(409, "error.gl.bank.paidReverted");
        }
    }

    /** 入金から差し引かれた振込手数料。入金消込と同じ上限を超える差は手数料ではなく残高として残す（#1856）。 */
    private BigDecimal requireDepositFee(BigDecimal requested) {
        BigDecimal fee = nz(requested);
        if (fee.signum() < 0 || fee.stripTrailingZeros().scale() > 0) {
            throw BusinessException.of(400, "error.gl.bank.feeInvalid");
        }
        BigDecimal limit = PaymentReconciliationServiceImpl.configuredFeeLimit(systemConfigService);
        if (fee.compareTo(limit) > 0) {
            throw BusinessException.of(400, "error.gl.bank.feeOverLimit", limit.longValue());
        }
        return fee;
    }

    /**
     * 1 つの入金を複数の請求書へ分ける（#1858）。請求書ごとに入金を作り、明細からはその全部へ link を張る。
     * 一部の入金を後で取り消すと明細は未処理に戻り、残った入金は「登録済みの入金」として選び直せる。
     */
    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public LineView matchInvoices(Long lineId, MatchInvoicesRequest request) {
        requireEnabled();
        List<InvoiceAllocation> allocations = request.getInvoices() == null ? List.of()
                : request.getInvoices().stream()
                        .sorted(Comparator.comparing(InvoiceAllocation::getInvoiceId)).toList();
        Set<Long> allocatedInvoiceIds = new java.util.TreeSet<>();
        for (InvoiceAllocation allocation : allocations) {
            BigDecimal part = nz(allocation.getAmount());
            if (part.signum() <= 0 || part.stripTrailingZeros().scale() > 0) {
                throw BusinessException.of(400, "error.gl.bank.splitAmountInvalid");
            }
            if (!allocatedInvoiceIds.add(allocation.getInvoiceId())) {
                throw BusinessException.of(400, "error.gl.bank.splitDuplicated");
            }
        }
        Set<Long> paymentIds = new java.util.TreeSet<>();
        if (request.getPaymentIds() != null) {
            request.getPaymentIds().stream().filter(java.util.Objects::nonNull).forEach(paymentIds::add);
        }
        if (allocations.size() + paymentIds.size() < 2) {
            throw BusinessException.of(400, "error.gl.bank.splitNeedsTwo");
        }
        // GL-R23: lock の順は「請求書 → 入金 → 銀行明細」。請求書どうし・入金どうしは番号の小さい順
        Set<Long> invoiceIds = new java.util.TreeSet<>(allocatedInvoiceIds);
        for (Long paymentId : paymentIds) {
            Long invoiceId = postingRequestMapper.selectInvoiceIdOfPayment(paymentId);
            if (invoiceId == null) {
                throw BusinessException.of(404, "error.gl.bank.invoicePaymentNotFound");
            }
            invoiceIds.add(invoiceId);
        }
        invoiceIds.forEach(postingRequestMapper::lockInvoiceSource);
        paymentIds.forEach(postingRequestMapper::lockInvoicePaymentSource);

        BankStatementLine line = requireLineForUpdate(lineId);
        IssuerBankAccount account = requireAccount(line.getBankAccountId());
        if (!BankStatementLine.DEPOSIT.equals(line.getDirection())) {
            throw BusinessException.of(400, "error.gl.bank.notDeposit");
        }
        if (!allocations.isEmpty() && !"CSV".equals(account.getDepositSource())) {
            throw BusinessException.of(400, "error.gl.bank.depositSourceNotCsv");
        }
        // もう一度押した時は、明細が対応づけ済みなので 409 で止まり、入金は増えない
        requireUnprocessed(line);
        String tenantId = scopeService.requireTenantId();

        List<InvoicePayment> existingPayments = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (Long paymentId : paymentIds) {
            InvoicePayment payment = requireLinkablePayment(tenantId, line, account, paymentId);
            existingPayments.add(payment);
            total = total.add(nz(payment.getAmount()));
        }
        Map<Long, BigDecimal> fees = new HashMap<>();
        for (InvoiceAllocation allocation : allocations) {
            fees.put(allocation.getInvoiceId(), requireDepositFee(allocation.getFee()));
            total = total.add(allocation.getAmount());
        }
        if (total.compareTo(line.getAmount()) != 0) {
            throw BusinessException.of(400, "error.gl.bank.splitTotalMismatch",
                    total.longValue(), line.getAmount().longValue());
        }

        // 入金消込の画面の入金行は 1 件の請求書しか持てないため、分けた明細では使わない
        removeUnmatchedCsvDeposit(line.getId());
        for (InvoicePayment payment : existingPayments) {
            insertLink(line, BankStatementLineLink.INVOICE_PAYMENT, payment.getId(), payment.getAmount(),
                    nz(payment.getFee()), null, false);
        }
        for (InvoiceAllocation allocation : allocations) {
            BigDecimal fee = fees.get(allocation.getInvoiceId());
            InvoicePaymentCreateRequest paymentRequest = new InvoicePaymentCreateRequest();
            paymentRequest.setPaidDate(line.getTxDate());
            paymentRequest.setAmount(allocation.getAmount());
            paymentRequest.setFee(fee);
            paymentRequest.setBankAccountId(account.getId());
            paymentRequest.setRemarks("銀行明細CSV（分割） 摘要: " + nzText(line.getDescription()));
            InvoicePaymentResponse payment = invoiceService.addPayment(allocation.getInvoiceId(), paymentRequest);
            insertLink(line, BankStatementLineLink.INVOICE_PAYMENT, payment.getId(), allocation.getAmount(),
                    fee, null, true);
            learnPayerNameAlias(line, allocation.getInvoiceId());
        }
        markPosted(line, null);
        return toLineView(reloadLine(line.getId()), account, true);
    }

    /** 明細へつなげる登録済みの入金（同じ法人・同じ口座・まだどの明細にもつないでいない）。 */
    private InvoicePayment requireLinkablePayment(String tenantId, BankStatementLine line,
                                                  IssuerBankAccount account, Long paymentId) {
        InvoicePayment payment = lineMapper.selectInvoicePaymentForTenantEntity(
                paymentId, tenantId, line.getLegalEntityId());
        if (payment == null) {
            throw BusinessException.of(404, "error.gl.bank.invoicePaymentNotFound");
        }
        if (payment.getBankAccountId() != null && !payment.getBankAccountId().equals(account.getId())) {
            throw BusinessException.of(400, "error.gl.bank.paidAccountMismatch");
        }
        assertNotLinked(tenantId, BankStatementLineLink.INVOICE_PAYMENT, paymentId);
        for (GlEntry e : entryService.findActiveEntriesBySourceEvent(tenantId, line.getLegalEntityId(),
                GlAutoPostingService.SRC_INVOICE_PAYMENT, "PAYMENT:" + paymentId)) {
            assertGlEntryNotLinked(tenantId, e.getId());
        }
        return payment;
    }

    /** 学習済み振込名義に対応する顧客ID集合（#1712。候補算出の文脈でキャッシュする）。 */
    private Set<Long> learnedCustomerIds(CandidateContext ctx, String payerName) {
        if (payerNameAliasMapper == null || payerName == null) {
            return Set.of();
        }
        String aliasKey = PaymentReconciliationServiceImpl.payerAliasKey(payerName);
        if (aliasKey.isEmpty()) {
            return Set.of();
        }
        return ctx.learnedAliases.computeIfAbsent(aliasKey, key -> {
            Set<Long> customerIds = new HashSet<>();
            List<com.ses.entity.PayerNameAlias> rows = payerNameAliasMapper.selectList(
                    new LambdaQueryWrapper<com.ses.entity.PayerNameAlias>()
                            .eq(com.ses.entity.PayerNameAlias::getTenantId, ctx.tenantId)
                            .eq(com.ses.entity.PayerNameAlias::getAliasKey, key));
            for (com.ses.entity.PayerNameAlias alias
                    : rows == null ? List.<com.ses.entity.PayerNameAlias>of() : rows) {
                customerIds.add(alias.getCustomerId());
            }
            return customerIds;
        });
    }

    /** 人が対応づけた振込名義を顧客ごとに覚える（#1712）。 */
    private void learnPayerNameAlias(BankStatementLine line, Long invoiceId) {
        if (payerNameAliasMapper == null) {
            return;
        }
        String payerName = line.getCounterpartyName() != null && !line.getCounterpartyName().isBlank()
                ? line.getCounterpartyName() : line.getDescription();
        if (payerName == null || payerName.isBlank()) {
            return;
        }
        String aliasKey = PaymentReconciliationServiceImpl.payerAliasKey(payerName);
        if (aliasKey.isEmpty()) {
            return;
        }
        com.ses.entity.Invoice invoice = invoiceService.getById(invoiceId);
        if (invoice == null || invoice.getCustomerId() == null) {
            return;
        }
        com.ses.entity.PayerNameAlias alias = new com.ses.entity.PayerNameAlias();
        alias.setTenantId(line.getTenantId());
        alias.setCustomerId(invoice.getCustomerId());
        alias.setAliasKey(aliasKey);
        alias.setPayerName(payerName);
        try {
            payerNameAliasMapper.insert(alias);
        } catch (DuplicateKeyException ignored) {
            // 既に学習済み（冪等）
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public LineView matchPayments(Long lineId, MatchPaymentsRequest request) {
        requireEnabled();
        String tenantId = scopeService.requireTenantId();
        List<Long> bpIds = distinct(request.getBpPaymentIds());
        List<Long> expenseIds = distinct(request.getExpenseIds());
        // GL-R15・R23: 相手の行を先に lock し、状態の判定はその後にする。別の画面で先に「支払済」になった時は、
        // 支払済の相手につなぐだけの扱いになる。lock の順は「承認申請 → BP支払 → 経費 → 銀行明細」（同じ種類は ID 順）
        Map<Long, List<ApprovalRequest>> activeApprovalsByBp = new HashMap<>();
        if (approvalRequestMapper != null) {
            bpIds.stream().sorted().forEach(id -> activeApprovalsByBp.put(id, approvalRequestMapper
                    .selectActiveByOperationForUpdate(tenantId, "bp_payment.confirm", "BP_PAYMENT", id)));
        }
        bpIds.stream().sorted().forEach(postingRequestMapper::lockBpPaymentSource);
        expenseIds.stream().sorted().forEach(postingRequestMapper::lockExpenseSource);
        BankStatementLine line = requireLineForUpdate(lineId);
        IssuerBankAccount account = requireAccount(line.getBankAccountId());
        if (!BankStatementLine.WITHDRAWAL.equals(line.getDirection())) {
            throw BusinessException.of(400, "error.gl.bank.notWithdrawal");
        }
        if (bpIds.isEmpty() && expenseIds.isEmpty()) {
            throw BusinessException.of(400, "error.gl.bank.paymentTargetRequired");
        }
        // もう一度押しても増えない（同じ組み合わせの対応づけ済みはそのまま返す）
        if (BankStatementLine.POSTED.equals(line.getStatus())) {
            Set<String> linked = new HashSet<>();
            for (BankStatementLineLink link : linksOf(line.getId())) {
                linked.add(link.getLinkType() + ":" + link.getTargetId());
            }
            Set<String> requested = new HashSet<>();
            bpIds.forEach(id -> requested.add(BankStatementLineLink.BP_PAYMENT + ":" + id));
            expenseIds.forEach(id -> requested.add(BankStatementLineLink.EXPENSE_REQUEST + ":" + id));
            if (linked.equals(requested)) {
                return toLineView(line, account, true);
            }
            throw BusinessException.of(409, "error.gl.bank.alreadyMatched");
        }
        requireUnprocessed(line);
        BigDecimal fee = nz(request.getFeeAmount());
        if (fee.signum() < 0 || fee.stripTrailingZeros().scale() > 0) {
            throw BusinessException.of(400, "error.gl.bank.feeInvalid");
        }

        // 全部検証してから動かす（途中で失敗したら全部巻き戻る）
        List<BpPayment> bps = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal recordedFee = BigDecimal.ZERO;
        for (Long bpId : bpIds) {
            BpPayment bp = lineMapper.selectBpForTenantEntity(bpId, tenantId, line.getLegalEntityId());
            if (bp == null) {
                throw BusinessException.of(404, "error.gl.bank.bpPaymentNotFound");
            }
            if (bpPaymentService != null) {
                // InvoiceApiController.updateBpPaymentStatus と同じスコープ検査を通す
                bpPaymentService.assertAllowed(bpId);
            }
            if (!"未払".equals(bp.getStatus()) && !"支払済".equals(bp.getStatus())) {
                throw BusinessException.of(400, "error.gl.bank.bpPaymentStatusInvalid", bp.getStatus());
            }
            if ("未払".equals(bp.getStatus())) {
                // 審査中の承認申請がある場合は二重遷移・版不一致を防ぐため拒否する
                List<ApprovalRequest> activeApprovals = activeApprovalsByBp.get(bpId);
                if (activeApprovals != null && !activeApprovals.isEmpty()) {
                    throw BusinessException.of(409, "error.gl.bank.bpPaymentPendingApproval");
                }
            }
            assertStillPaid(bpId, request.getShownPaidBpPaymentIds(), bp.getStatus());
            assertNotLinked(tenantId, BankStatementLineLink.BP_PAYMENT, bpId);
            if ("支払済".equals(bp.getStatus())) {
                if (bp.getPaidBankAccountId() != null && !bp.getPaidBankAccountId().equals(account.getId())) {
                    throw BusinessException.of(400, "error.gl.bank.paidAccountMismatch");
                }
                for (Long eid : entryService.findActiveEntryIdsBySource(tenantId, line.getLegalEntityId(),
                        GlAutoPostingService.SRC_BP_PAYMENT, bpId, List.of(GlAutoPostingService.EVT_BP_PAID))) {
                    assertGlEntryNotLinked(tenantId, eid);
                }
            }
            bps.add(bp);
            total = total.add(bpGross(bp));
            recordedFee = recordedFee.add(nz(bp.getBankTransferFee()));
        }
        List<ExpenseRequest> expenses = new ArrayList<>();
        for (Long expenseId : expenseIds) {
            ExpenseRequest ex = lineMapper.selectExpenseForTenantEntity(expenseId, tenantId, line.getLegalEntityId());
            if (ex == null) {
                throw BusinessException.of(404, "error.gl.bank.expenseNotFound");
            }
            if (!"会計連携済".equals(ex.getStatus()) && !"支払済".equals(ex.getStatus())) {
                throw BusinessException.of(400, "error.gl.bank.expenseStatusInvalid", ex.getStatus());
            }
            assertStillPaid(expenseId, request.getShownPaidExpenseIds(), ex.getStatus());
            assertNotLinked(tenantId, BankStatementLineLink.EXPENSE_REQUEST, expenseId);
            if ("支払済".equals(ex.getStatus())) {
                if (ex.getPaidBankAccountId() != null && !ex.getPaidBankAccountId().equals(account.getId())) {
                    throw BusinessException.of(400, "error.gl.bank.paidAccountMismatch");
                }
                for (Long eid : entryService.findActiveEntryIdsBySource(tenantId, line.getLegalEntityId(),
                        GlAutoPostingService.SRC_EXPENSE_REQUEST, expenseId,
                        List.of(GlAutoPostingService.EVT_EXPENSE_PAID))) {
                    assertGlEntryNotLinked(tenantId, eid);
                }
            }
            expenses.add(ex);
            total = total.add(nz(ex.getAmount()));
        }
        if (total.add(fee).compareTo(line.getAmount()) != 0) {
            throw BusinessException.of(400, "error.gl.bank.amountMismatch",
                    total.toPlainString(), fee.toPlainString(), line.getAmount().toPlainString());
        }
        BigDecimal feeRemainder = fee.subtract(recordedFee);
        if (feeRemainder.signum() < 0) {
            throw BusinessException.of(400, "error.gl.bank.feeLessThanRecorded");
        }

        // 未払分は既存の支払済遷移を経由する（自動仕訳ができる）。支払済分はつなぐだけ（二重に作らない）
        BpPayment firstUnpaidBp = bps.stream().filter(bp -> "未払".equals(bp.getStatus())).findFirst().orElse(null);
        for (BpPayment bp : bps) {
            boolean created = "未払".equals(bp.getStatus());
            if (created) {
                BigDecimal assignFee = bp == firstUnpaidBp && feeRemainder.signum() > 0
                        ? nz(bp.getBankTransferFee()).add(feeRemainder) : null;
                log.info("[銀行明細] 出金実績によりBP支払を支払済へ遷移します lineId={} bpPaymentId={} actorId={}",
                        line.getId(), bp.getId(), scopeService.currentUserId());
                invoiceService.changeBpPaymentStatus(bp.getId(), "支払済", line.getTxDate(),
                        account.getId(), assignFee);
            }
            // リンクの手数料額は、遷移で割り当てた残りも含めた実際の負担額にする
            BigDecimal linkFee = bp == firstUnpaidBp && feeRemainder.signum() > 0
                    ? nz(bp.getBankTransferFee()).add(feeRemainder) : nz(bp.getBankTransferFee());
            insertLink(line, BankStatementLineLink.BP_PAYMENT, bp.getId(), bpGross(bp),
                    linkFee, null, created);
        }
        for (ExpenseRequest ex : expenses) {
            boolean created = "会計連携済".equals(ex.getStatus());
            if (created) {
                expenseRequestService.markPaid(ex.getId(), line.getTxDate(), account.getId());
            }
            insertLink(line, BankStatementLineLink.EXPENSE_REQUEST, ex.getId(), nz(ex.getAmount()),
                    BigDecimal.ZERO, null, created);
        }
        // 手数料の残り（経費だけ・支払済だけのとき）は手数料行の仕訳を足す
        Long feeEntryId = null;
        if (feeRemainder.signum() > 0 && firstUnpaidBp == null) {
            feeEntryId = postFeeEntry(line, account, feeRemainder).getId();
            insertLink(line, BankStatementLineLink.GL_ENTRY, feeEntryId, feeRemainder, feeRemainder, feeEntryId, true);
        }
        markPosted(line, feeEntryId);
        return toLineView(reloadLine(line.getId()), account, true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LineView matchAccount(Long lineId, MatchAccountRequest request) {
        requireEnabled();
        BankStatementLine line = requireLineForUpdate(lineId);
        IssuerBankAccount account = requireAccount(line.getBankAccountId());
        if (BankStatementLine.POSTED.equals(line.getStatus())) {
            BankStatementLineLink existing = findLink(line.getId(), BankStatementLineLink.GL_ENTRY);
            if (existing != null) {
                return toLineView(line, account, true);
            }
            throw BusinessException.of(409, "error.gl.bank.alreadyMatched");
        }
        requireUnprocessed(line);
        GlEntry entry = postAccountEntry(line, account, request.getAccountCode(), request.getTaxCode());
        insertLink(line, BankStatementLineLink.GL_ENTRY, entry.getId(), line.getAmount(),
                BigDecimal.ZERO, entry.getId(), true);
        markPosted(line, entry.getId());
        removeUnmatchedCsvDeposit(line.getId());
        if (Boolean.TRUE.equals(request.getSaveRule())
                && line.getDescription() != null && !line.getDescription().isBlank()) {
            RuleSaveRequest rule = new RuleSaveRequest();
            rule.setLegalEntityId(line.getLegalEntityId());
            rule.setBankAccountId(account.getId());
            rule.setDirection(line.getDirection());
            rule.setMatchType("CONTAINS");
            rule.setPattern(line.getDescription());
            rule.setAccountCode(request.getAccountCode());
            rule.setTaxCode(request.getTaxCode());
            try {
                saveRule(rule);
            } catch (BusinessException e) {
                log.info("[銀行明細] 規則の保存をスキップしました lineId={} reason={}", lineId, e.getMessage());
            }
        }
        return toLineView(reloadLine(line.getId()), account, true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LineView matchTransfer(Long lineId, MatchTransferRequest request) {
        requireEnabled();
        // 同時に逆向きで押されても止まらないよう、明細IDの小さい順にロックする
        BankStatementLine first = requireLineForUpdate(Math.min(lineId, request.getOtherLineId()));
        BankStatementLine second = requireLineForUpdate(Math.max(lineId, request.getOtherLineId()));
        BankStatementLine line = lineId.equals(first.getId()) ? first : second;
        BankStatementLine other = lineId.equals(first.getId()) ? second : first;
        IssuerBankAccount account = requireAccount(line.getBankAccountId());
        IssuerBankAccount otherAccount = requireAccount(other.getBankAccountId());
        if (line.getId().equals(other.getId())
                || line.getBankAccountId().equals(other.getBankAccountId())
                || line.getDirection().equals(other.getDirection())
                || line.getAmount().compareTo(other.getAmount()) != 0
                || !line.getLegalEntityId().equals(other.getLegalEntityId())
                || !line.getTenantId().equals(other.getTenantId())) {
            throw BusinessException.of(400, "error.gl.bank.transferMismatch");
        }
        if (Math.abs(java.time.temporal.ChronoUnit.DAYS.between(line.getTxDate(), other.getTxDate())) > 5) {
            throw BusinessException.of(400, "error.gl.bank.transferDateTooFar");
        }
        if (BankStatementLine.POSTED.equals(line.getStatus())
                && BankStatementLine.POSTED.equals(other.getStatus())) {
            BankStatementLineLink existing = findLink(line.getId(), BankStatementLineLink.TRANSFER_LINE);
            if (existing != null && existing.getTargetId().equals(other.getId())) {
                return toLineView(line, account, true);
            }
            throw BusinessException.of(409, "error.gl.bank.alreadyMatched");
        }
        requireUnprocessed(line);
        requireUnprocessed(other);

        BankStatementLine withdrawal = BankStatementLine.WITHDRAWAL.equals(line.getDirection()) ? line : other;
        BankStatementLine deposit = withdrawal == line ? other : line;
        IssuerBankAccount fromAccount = withdrawal == line ? account : otherAccount;
        IssuerBankAccount toAccount = withdrawal == line ? otherAccount : account;
        LocalDate txDate = line.getTxDate().isAfter(other.getTxDate()) ? line.getTxDate() : other.getTxDate();
        GlAccount bankAcct = requireGlAccount(line.getTenantId(), line.getLegalEntityId(),
                GlDefaultAccounts.CODE_BANK, txDate);
        List<LineRequest> lines = List.of(
                buildLine(bankAcct, "DEBIT", line.getAmount(), null, BigDecimal.ZERO,
                        "BANK_ACCOUNT", toAccount.getId(), bankLabel(toAccount), "口座間振替"),
                buildLine(bankAcct, "CREDIT", line.getAmount(), null, BigDecimal.ZERO,
                        "BANK_ACCOUNT", fromAccount.getId(), bankLabel(fromAccount), "口座間振替"));
        GlEntry entry = entryService.postAutoEntry(new GlEntryService.AutoEntryCommand(
                line.getTenantId(), line.getLegalEntityId(), txDate, "NORMAL",
                "口座間振替 " + bankLabel(fromAccount) + " → " + bankLabel(toAccount),
                SRC_BANK_STATEMENT_LINE, withdrawal.getId(),
                "TRANSFER:" + withdrawal.getId() + ":" + deposit.getId(),
                0, null, lines, scopeService.currentUserId(), scopeService.currentUserName()));
        insertLink(line, BankStatementLineLink.TRANSFER_LINE, other.getId(), line.getAmount(),
                BigDecimal.ZERO, entry.getId(), true);
        insertLink(other, BankStatementLineLink.TRANSFER_LINE, line.getId(), other.getAmount(),
                BigDecimal.ZERO, entry.getId(), true);
        markPosted(line, entry.getId());
        markPosted(other, entry.getId());
        removeUnmatchedCsvDeposit(line.getId());
        removeUnmatchedCsvDeposit(other.getId());
        return toLineView(reloadLine(line.getId()), account, true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public LineView matchExisting(Long lineId, MatchExistingRequest request) {
        requireEnabled();
        String linkType = request.getLinkType().trim().toUpperCase(java.util.Locale.ROOT);
        Long targetId = request.getTargetId();
        lockExistingTarget(linkType, targetId);
        BankStatementLine line = requireLineForUpdate(lineId);
        IssuerBankAccount account = requireAccount(line.getBankAccountId());
        if (!BankStatementLineLink.INVOICE_PAYMENT.equals(linkType)
                && !BankStatementLineLink.GL_ENTRY.equals(linkType)) {
            throw BusinessException.of(400, "error.gl.bank.linkTypeInvalid");
        }
        if (BankStatementLine.POSTED.equals(line.getStatus())) {
            for (BankStatementLineLink existing : linksOf(line.getId())) {
                if ((linkType.equals(existing.getLinkType()) && targetId.equals(existing.getTargetId()))
                        || (BankStatementLineLink.GL_ENTRY.equals(linkType)
                                && targetId.equals(existing.getGlEntryId()))) {
                    return toLineView(line, account, true);
                }
            }
            throw BusinessException.of(409, "error.gl.bank.alreadyMatched");
        }
        requireUnprocessed(line);
        String tenantId = scopeService.requireTenantId();

        if (BankStatementLineLink.INVOICE_PAYMENT.equals(linkType)) {
            if (!BankStatementLine.DEPOSIT.equals(line.getDirection())) {
                throw BusinessException.of(400, "error.gl.bank.notDeposit");
            }
            InvoicePayment payment = requireLinkablePayment(tenantId, line, account, targetId);
            if (nz(payment.getAmount()).compareTo(line.getAmount()) != 0) {
                throw BusinessException.of(400, "error.gl.bank.amountMismatch",
                        nz(payment.getAmount()).toPlainString(), "0", line.getAmount().toPlainString());
            }
            linkExistingInvoicePayment(line, payment, null);
        } else {
            String side = BankStatementLine.DEPOSIT.equals(line.getDirection()) ? "DEBIT" : "CREDIT";
            GlEntry entry = null;
            if (entryMapper != null) {
                entry = entryMapper.selectById(targetId);
                if (entry == null || !tenantId.equals(entry.getTenantId())
                        || !line.getLegalEntityId().equals(entry.getLegalEntityId())) {
                    throw BusinessException.of(404, "error.gl.entry.notFound");
                }
                if ("REVERSAL".equals(entry.getEntryType())
                        || entryMapper.findReversalId(tenantId, targetId) != null) {
                    throw BusinessException.of(409, "error.gl.bank.glEntryReversed");
                }
            }
            long matches = lineMapper.countMatchingGlEntryBankLine(
                    tenantId, line.getLegalEntityId(), targetId, account.getId(), side, line.getAmount());
            if (matches == 0) {
                throw BusinessException.of(400, "error.gl.bank.glEntryMismatch");
            }
            assertNotLinked(tenantId, BankStatementLineLink.GL_ENTRY, targetId);
            assertGlEntryNotLinked(tenantId, targetId);

            // 元データが業務データ（入金・BP支払・経費）の自動仕訳なら、その正規種別としてリンク保存して二重対応を防ぐ
            CanonicalTarget canonical = entry == null ? null
                    : resolveCanonicalTarget(entry.getSourceType(), entry.getSourceId(), entry.getSourceEvent());
            if (canonical != null) {
                switch (canonical.linkType()) {
                    case BankStatementLineLink.INVOICE_PAYMENT -> {
                        if (!BankStatementLine.DEPOSIT.equals(line.getDirection())) {
                            throw BusinessException.of(400, "error.gl.bank.notDeposit");
                        }
                        InvoicePayment payment = lineMapper.selectInvoicePaymentForTenantEntity(
                                canonical.targetId(), tenantId, line.getLegalEntityId());
                        if (payment == null) {
                            throw BusinessException.of(404, "error.gl.bank.invoicePaymentNotFound");
                        }
                        if (payment.getBankAccountId() != null && !payment.getBankAccountId().equals(account.getId())) {
                            throw BusinessException.of(400, "error.gl.bank.paidAccountMismatch");
                        }
                        assertNotLinked(tenantId, BankStatementLineLink.INVOICE_PAYMENT, payment.getId());
                        linkExistingInvoicePayment(line, payment, entry.getId());
                    }
                    case BankStatementLineLink.BP_PAYMENT -> {
                        if (!BankStatementLine.WITHDRAWAL.equals(line.getDirection())) {
                            throw BusinessException.of(400, "error.gl.bank.notWithdrawal");
                        }
                        BpPayment bp = lineMapper.selectBpForTenantEntity(
                                canonical.targetId(), tenantId, line.getLegalEntityId());
                        if (bp == null) {
                            throw BusinessException.of(404, "error.gl.bank.bpPaymentNotFound");
                        }
                        if (bpPaymentService != null) {
                            bpPaymentService.assertAllowed(bp.getId());
                        }
                        if (!"支払済".equals(bp.getStatus())) {
                            throw BusinessException.of(400, "error.gl.bank.bpPaymentStatusInvalid", bp.getStatus());
                        }
                        if (bp.getPaidBankAccountId() != null && !bp.getPaidBankAccountId().equals(account.getId())) {
                            throw BusinessException.of(400, "error.gl.bank.paidAccountMismatch");
                        }
                        assertNotLinked(tenantId, BankStatementLineLink.BP_PAYMENT, bp.getId());
                        insertLink(line, BankStatementLineLink.BP_PAYMENT, bp.getId(), bpGross(bp),
                                nz(bp.getBankTransferFee()), entry.getId(), false);
                        markPosted(line, null);
                    }
                    case BankStatementLineLink.EXPENSE_REQUEST -> {
                        if (!BankStatementLine.WITHDRAWAL.equals(line.getDirection())) {
                            throw BusinessException.of(400, "error.gl.bank.notWithdrawal");
                        }
                        ExpenseRequest ex = lineMapper.selectExpenseForTenantEntity(
                                canonical.targetId(), tenantId, line.getLegalEntityId());
                        if (ex == null) {
                            throw BusinessException.of(404, "error.gl.bank.expenseNotFound");
                        }
                        if (!"支払済".equals(ex.getStatus())) {
                            throw BusinessException.of(400, "error.gl.bank.expenseStatusInvalid", ex.getStatus());
                        }
                        if (ex.getPaidBankAccountId() != null && !ex.getPaidBankAccountId().equals(account.getId())) {
                            throw BusinessException.of(400, "error.gl.bank.paidAccountMismatch");
                        }
                        assertNotLinked(tenantId, BankStatementLineLink.EXPENSE_REQUEST, ex.getId());
                        insertLink(line, BankStatementLineLink.EXPENSE_REQUEST, ex.getId(), nz(ex.getAmount()),
                                BigDecimal.ZERO, entry.getId(), false);
                        markPosted(line, null);
                    }
                    default -> {
                        removeUnmatchedCsvDeposit(line.getId());
                        insertLink(line, BankStatementLineLink.GL_ENTRY, targetId, line.getAmount(),
                                BigDecimal.ZERO, targetId, false);
                        markPosted(line, targetId);
                    }
                }
            } else {
                removeUnmatchedCsvDeposit(line.getId());
                insertLink(line, BankStatementLineLink.GL_ENTRY, targetId, line.getAmount(),
                        BigDecimal.ZERO, targetId, false);
                markPosted(line, targetId);
            }
        }
        return toLineView(reloadLine(line.getId()), account, true);
    }

    /**
     * 対応づける相手（入金・BP支払・経費・仕訳）を、銀行明細より先に lock する（GL-R15・R23）。
     * 同時に取り消された時は、待った後の判定で「取消済み」と分かる。存在と所属の確認は後段で行う。
     */
    private void lockExistingTarget(String linkType, Long targetId) {
        GlEntry entry = BankStatementLineLink.GL_ENTRY.equals(linkType) && entryMapper != null
                ? entryMapper.selectById(targetId) : null;
        CanonicalTarget canonical = entry == null ? null
                : resolveCanonicalTarget(entry.getSourceType(), entry.getSourceId(), entry.getSourceEvent());
        String sourceLink = canonical == null ? linkType : canonical.linkType();
        Long sourceId = canonical == null ? targetId : canonical.targetId();
        switch (sourceLink) {
            case BankStatementLineLink.INVOICE_PAYMENT -> {
                Long invoiceId = postingRequestMapper.selectInvoiceIdOfPayment(sourceId);
                if (invoiceId != null) {
                    postingRequestMapper.lockInvoiceSource(invoiceId);
                    postingRequestMapper.lockInvoicePaymentSource(sourceId);
                }
            }
            case BankStatementLineLink.BP_PAYMENT -> postingRequestMapper.lockBpPaymentSource(sourceId);
            case BankStatementLineLink.EXPENSE_REQUEST -> postingRequestMapper.lockExpenseSource(sourceId);
            default -> { }
        }
        if (entry != null) {
            entryMapper.lockById(entry.getId());
        }
    }

    /** 既存の t_invoice_payment へリンクだけを張る共通処理（addPayment は呼ばない）。 */
    private void linkExistingInvoicePayment(BankStatementLine line, InvoicePayment payment, Long glEntryId) {
        BankDeposit depositForPayment = bankDepositMapper.selectOne(
                new LambdaQueryWrapper<BankDeposit>().eq(BankDeposit::getMatchedPaymentId, payment.getId()));
        BankDeposit depositForLine = depositForLine(line);
        if (depositForPayment != null) {
            removeUnmatchedCsvDeposit(line.getId());
        } else if (depositForLine != null) {
            bankDepositMapper.update(null, new UpdateWrapper<BankDeposit>()
                    .eq("id", depositForLine.getId())
                    .eq("status", "未消込")
                    .set("status", "消込済")
                    .set("matched_invoice_id", payment.getInvoiceId())
                    .set("matched_payment_id", payment.getId()));
        }
        insertLink(line, BankStatementLineLink.INVOICE_PAYMENT, payment.getId(), line.getAmount(),
                nz(payment.getFee()), glEntryId, false);
        markPosted(line, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LineView unlinkLine(Long lineId, UnlinkRequest request) {
        requireEnabled();
        BankStatementLine probe = lineMapper.selectById(lineId);
        if (probe == null) {
            throw BusinessException.of(404, "error.gl.bank.lineNotFound");
        }
        scopeService.assertEntityAccess(probe.getTenantId(), probe.getLegalEntityId());
        // 振替の相手明細がある場合は ID 昇順でロックしてデッドロックを防ぐ
        List<BankStatementLineLink> initialLinks = linksOf(lineId);
        Long partnerId = initialLinks.stream()
                .filter(l -> BankStatementLineLink.TRANSFER_LINE.equals(l.getLinkType()))
                .map(BankStatementLineLink::getTargetId)
                .findFirst().orElse(null);
        BankStatementLine line;
        BankStatementLine partner = null;
        if (partnerId != null && !partnerId.equals(lineId)) {
            BankStatementLine first = requireLineForUpdate(Math.min(lineId, partnerId));
            BankStatementLine second = requireLineForUpdate(Math.max(lineId, partnerId));
            line = lineId.equals(first.getId()) ? first : second;
            partner = lineId.equals(first.getId()) ? second : first;
        } else {
            line = requireLineForUpdate(lineId);
        }
        IssuerBankAccount account = requireAccount(line.getBankAccountId());
        if (BankStatementLine.UNPROCESSED.equals(line.getStatus())) {
            return toLineView(line, account, true);
        }
        if (BankStatementLine.EXCLUDED.equals(line.getStatus())) {
            lineMapper.update(null, new UpdateWrapper<BankStatementLine>()
                    .eq("id", line.getId())
                    .set("status", BankStatementLine.UNPROCESSED)
                    .set("exclude_reason", null)
                    .setSql("version = version + 1"));
            return toLineView(reloadLine(line.getId()), account, true);
        }

        String reason = (request != null && request.getReason() != null && !request.getReason().isBlank())
                ? request.getReason().trim() : "銀行明細の対応づけ解除";
        List<BankStatementLineLink> links = linksOf(line.getId());
        // この明細から作成・支払済にした業務データがある場合は、ここでの解除を止めて業務画面へ案内する（二重計上防止）
        for (BankStatementLineLink link : links) {
            if (!Integer.valueOf(1).equals(link.getCreatedByStatement())) {
                continue;
            }
            if (BankStatementLineLink.INVOICE_PAYMENT.equals(link.getLinkType())) {
                throw BusinessException.of(409, "error.gl.bank.unlinkRequiresPaymentCancel");
            }
            if (BankStatementLineLink.BP_PAYMENT.equals(link.getLinkType())) {
                throw BusinessException.of(409, "error.gl.bank.unlinkRequiresBpRevert");
            }
            if (BankStatementLineLink.EXPENSE_REQUEST.equals(link.getLinkType())) {
                throw BusinessException.of(409, "error.gl.bank.unlinkRequiresExpenseAdjustment");
            }
        }
        Set<Long> entryIdsToCheck = new java.util.LinkedHashSet<>();
        if (line.getGlEntryId() != null) {
            entryIdsToCheck.add(line.getGlEntryId());
        }
        for (BankStatementLineLink link : links) {
            if (link.getGlEntryId() != null) {
                entryIdsToCheck.add(link.getGlEntryId());
            }
        }
        String tenantId = line.getTenantId();
        if (entryMapper != null) {
            for (Long eid : entryIdsToCheck) {
                GlEntry entry = entryMapper.selectById(eid);
                if (entry != null && SRC_BANK_STATEMENT_LINE.equals(entry.getSourceType())
                        && !"REVERSAL".equals(entry.getEntryType())
                        && entryMapper.findReversalId(tenantId, eid) == null) {
                    entryService.reverseAutoEntry(tenantId, line.getLegalEntityId(), eid,
                            SRC_BANK_STATEMENT_LINE, line.getId(), "UNLINK:" + line.getId() + ":" + eid,
                            LocalDate.now(clock), reason,
                            scopeService.currentUserId(), scopeService.currentUserName());
                }
            }
        }
        // リンクのみ（既存入金・BP・経費・手動仕訳）や既に取消済の仕訳分のリンクも外して未処理へ戻す
        linkMapper.delete(new LambdaQueryWrapper<BankStatementLineLink>()
                .eq(BankStatementLineLink::getLineId, line.getId()));
        lineMapper.update(null, new UpdateWrapper<BankStatementLine>()
                .eq("id", line.getId())
                .set("status", BankStatementLine.UNPROCESSED)
                .set("gl_entry_id", null)
                .set("exclude_reason", null)
                .setSql("version = version + 1"));
        if (partner != null) {
            linkMapper.delete(new LambdaQueryWrapper<BankStatementLineLink>()
                    .eq(BankStatementLineLink::getLineId, partner.getId()));
            lineMapper.update(null, new UpdateWrapper<BankStatementLine>()
                    .eq("id", partner.getId())
                    .set("status", BankStatementLine.UNPROCESSED)
                    .set("gl_entry_id", null)
                    .set("exclude_reason", null)
                    .setSql("version = version + 1"));
        }
        // CSV由来の入金行が消込済のまま残っていると再対応づけできないため未消込へ戻す
        BankDeposit deposit = depositForLine(line);
        if (deposit != null && "消込済".equals(deposit.getStatus())) {
            bankDepositMapper.update(null, new UpdateWrapper<BankDeposit>()
                    .eq("id", deposit.getId())
                    .set("status", "未消込")
                    .set("matched_invoice_id", null)
                    .set("matched_payment_id", null));
        }
        return toLineView(reloadLine(line.getId()), account, true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LineView excludeLine(Long lineId, ExcludeRequest request) {
        requireEnabled();
        BankStatementLine line = requireLineForUpdate(lineId);
        IssuerBankAccount account = requireAccount(line.getBankAccountId());
        requireUnprocessed(line);
        lineMapper.update(null, new UpdateWrapper<BankStatementLine>()
                .eq("id", line.getId())
                .eq("status", BankStatementLine.UNPROCESSED)
                .set("status", BankStatementLine.EXCLUDED)
                .set("exclude_reason", request.getReason().trim())
                .setSql("version = version + 1"));
        removeUnmatchedCsvDeposit(line.getId());
        return toLineView(reloadLine(line.getId()), account, true);
    }

    /**
     * 税区分を指定しない時に使う、科目の既定の税区分（#1718）。費用の科目への入金は仕入の返還、
     * 売上の科目からの出金は売上の返還なので、既定の税区分と税率が同じ返還の税区分へ読み替える。
     * 控除割合が100%でない仕入など、同じ計算にならない税区分は読み替えず、向きの検査で断る。
     */
    private String defaultTaxCodeForDirection(String tenantId, GlAccount target, boolean deposit,
                                              LocalDate txDate) {
        String code = target.getDefaultTaxCode();
        if (code == null || code.isBlank()) {
            return code;
        }
        GlTaxCode tax = foundationService.resolveTaxCode(tenantId, code, txDate);
        if (tax == null) {
            return code;
        }
        List<String> returnCodes;
        if (deposit && "TAXABLE_PURCHASE".equals(tax.getTaxCategory())
                && tax.getDeductibleRatio() != null
                && tax.getDeductibleRatio().compareTo(BigDecimal.ONE) == 0) {
            returnCodes = List.of("PUR_RETURN_10");
        } else if (!deposit && "TAXABLE_SALES".equals(tax.getTaxCategory())) {
            returnCodes = List.of("SALE_RETURN_10", "SALE_RETURN_8");
        } else {
            return code;
        }
        for (String returnCode : returnCodes) {
            GlTaxCode candidate = foundationService.resolveTaxCode(tenantId, returnCode, txDate);
            if (candidate != null && candidate.getTaxRate() != null && tax.getTaxRate() != null
                    && candidate.getTaxRate().compareTo(tax.getTaxRate()) == 0) {
                return returnCode;
            }
        }
        return code;
    }

    /** 仕訳にできない向きと税区分の組み合わせか。向きを問わない税区分（非課税・対象外など）は仕訳にできる。 */
    private static boolean taxDirectionMismatch(GlTaxCode tax, boolean deposit) {
        return switch (tax.getTaxCategory() == null ? "" : tax.getTaxCategory()) {
            case "TAXABLE_PURCHASE", "SALES_REFUND" -> deposit;
            case "PURCHASE_REFUND", "TAXABLE_SALES" -> !deposit;
            default -> false;
        };
    }

    /**
     * 摘要規則を足す時に、候補に出ても仕訳にできない税区分を断る（#1718）。
     * 向きが「両方」の規則は、明細の向きが決まるまで判定できないため、対応づけの時の検査に任せる。
     */
    private void assertRuleTaxDirection(String tenantId, Long entityId, GlAccount target,
                                        String requestedTaxCode, String direction) {
        LocalDate today = LocalDate.now(clock);
        GlSetting setting = foundationService.getCurrentSetting(entityId, today);
        boolean exclusive = setting != null && "TAXABLE".equals(setting.getTaxPayerType())
                && "EXCLUSIVE".equals(setting.getTaxAccountingMethod());
        if ("BOTH".equals(direction) || !exclusive) {
            return;
        }
        boolean deposit = BankStatementLine.DEPOSIT.equals(direction);
        String code = requestedTaxCode != null ? requestedTaxCode
                : defaultTaxCodeForDirection(tenantId, target, deposit, today);
        if (code == null || code.isBlank()) {
            return;
        }
        GlTaxCode tax = foundationService.resolveTaxCode(tenantId, code, today);
        if (tax != null && taxDirectionMismatch(tax, deposit)) {
            throw BusinessException.of(400, "error.gl.bank.taxDirectionMismatch", code);
        }
    }

    /** 科目選択の仕訳。税区分の種類と入出金の向きが合わない組み合わせは推測せず拒む。 */
    private GlEntry postAccountEntry(BankStatementLine line, IssuerBankAccount account,
                                     String accountCode, String requestedTaxCode) {
        String tenantId = line.getTenantId();
        Long entityId = line.getLegalEntityId();
        LocalDate txDate = line.getTxDate();
        GlAccount target = requireGlAccount(tenantId, entityId, accountCode, txDate);
        if (GlDefaultAccounts.CODE_BANK.equals(target.getCode())) {
            throw BusinessException.of(400, "error.gl.bank.bankAccountItself");
        }
        GlAccount bankAcct = requireGlAccount(tenantId, entityId, GlDefaultAccounts.CODE_BANK, txDate);
        GlSetting setting = foundationService.getCurrentSetting(entityId, txDate);
        boolean exclusive = setting != null && "TAXABLE".equals(setting.getTaxPayerType())
                && "EXCLUSIVE".equals(setting.getTaxAccountingMethod());
        RoundingMode mode = GlTaxCalculator.parseRoundingMode(
                setting == null ? null : setting.getTaxRoundingMode());
        boolean deposit = BankStatementLine.DEPOSIT.equals(line.getDirection());
        String taxCode = requestedTaxCode != null && !requestedTaxCode.isBlank()
                ? requestedTaxCode.trim()
                : defaultTaxCodeForDirection(tenantId, target, deposit, txDate);
        BigDecimal amount = line.getAmount();

        List<LineRequest> lines = new ArrayList<>();
        String bankSide = deposit ? "DEBIT" : "CREDIT";
        String targetSide = deposit ? "CREDIT" : "DEBIT";
        if (taxCode == null || taxCode.isBlank() || !exclusive) {
            lines.add(buildLine(target, targetSide, amount,
                    taxCode == null || taxCode.isBlank() ? "OUT_OF_SCOPE" : taxCode, BigDecimal.ZERO,
                    "NONE", null, null, nzText(line.getDescription())));
        } else {
            GlTaxCode tax = foundationService.resolveTaxCode(tenantId, taxCode, txDate);
            if (tax == null) {
                throw BusinessException.of(400, "error.gl.bank.taxCodeNotFound", taxCode);
            }
            GlTaxCalculator.TaxBreakdown split = GlTaxCalculator.fromInclusive(amount, tax, mode);
            String category = tax.getTaxCategory();
            if (split.fullTaxAmount().signum() == 0
                    || "NON_TAXABLE".equals(category) || "OUT_OF_SCOPE".equals(category)
                    || "EXEMPT_EXPORT".equals(category)) {
                lines.add(buildLine(target, targetSide, amount, taxCode, BigDecimal.ZERO,
                        "NONE", null, null, nzText(line.getDescription())));
            } else if ("TAXABLE_PURCHASE".equals(category) && !deposit) {
                // 出金の課税仕入: 借方 科目（税抜）+ 仮払消費税等 / 貸方 普通預金
                GlAccount inTax = requireGlAccount(tenantId, entityId,
                        GlDefaultAccounts.CODE_INPUT_TAX, txDate);
                lines.add(buildLine(target, "DEBIT", split.expenseAmount(), taxCode,
                        split.deductibleTaxAmount(), "NONE", null, null, nzText(line.getDescription())));
                if (split.deductibleTaxAmount().signum() > 0) {
                    lines.add(buildLine(inTax, "DEBIT", split.deductibleTaxAmount(), taxCode,
                            BigDecimal.ZERO, "NONE", null, null, "仮払消費税等"));
                }
            } else if ("PURCHASE_REFUND".equals(category) && deposit) {
                // 入金の仕入返還（手数料戻り45円等）: 借方 普通預金 / 貸方 科目41 + 仮払消費税等4
                GlAccount inTax = requireGlAccount(tenantId, entityId,
                        GlDefaultAccounts.CODE_INPUT_TAX, txDate);
                lines.add(buildLine(target, "CREDIT", split.expenseAmount(), taxCode,
                        split.deductibleTaxAmount(), "NONE", null, null, nzText(line.getDescription())));
                if (split.deductibleTaxAmount().signum() > 0) {
                    lines.add(buildLine(inTax, "CREDIT", split.deductibleTaxAmount(), taxCode,
                            BigDecimal.ZERO, "NONE", null, null, "仮払消費税等（返還）"));
                }
            } else if (("TAXABLE_SALES".equals(category) && deposit)
                    || ("SALES_REFUND".equals(category) && !deposit)) {
                GlAccount outTax = requireGlAccount(tenantId, entityId,
                        GlDefaultAccounts.CODE_OUTPUT_TAX, txDate);
                lines.add(buildLine(target, targetSide, split.baseAmount(), taxCode,
                        split.fullTaxAmount(), "NONE", null, null, nzText(line.getDescription())));
                if (split.fullTaxAmount().signum() > 0) {
                    lines.add(buildLine(outTax, targetSide, split.fullTaxAmount(), taxCode,
                            BigDecimal.ZERO, "NONE", null, null, "仮受消費税等"));
                }
            } else {
                throw BusinessException.of(400, "error.gl.bank.taxDirectionMismatch", taxCode);
            }
        }
        lines.add(buildLine(bankAcct, bankSide, amount, null, BigDecimal.ZERO,
                "BANK_ACCOUNT", account.getId(), bankLabel(account), nzText(line.getDescription())));
        // 借方を先に並べる
        lines.sort(Comparator.comparing(l -> "DEBIT".equals(l.getSide()) ? 0 : 1));
        return entryService.postAutoEntry(new GlEntryService.AutoEntryCommand(
                tenantId, entityId, txDate, "NORMAL",
                (deposit ? "入金 " : "出金 ") + nzText(line.getDescription()),
                SRC_BANK_STATEMENT_LINE, line.getId(), "ACCOUNT:" + line.getId(),
                0, null, lines, scopeService.currentUserId(), scopeService.currentUserName()));
    }

    /** 振込手数料だけの仕訳（m_gl_posting_rule の BANK_STATEMENT_FEE から科目・税区分を取得）。 */
    private GlEntry postFeeEntry(BankStatementLine line, IssuerBankAccount account, BigDecimal fee) {
        String tenantId = line.getTenantId();
        Long entityId = line.getLegalEntityId();
        LocalDate txDate = line.getTxDate();
        GlSetting setting = foundationService.getCurrentSetting(entityId, txDate);
        boolean exclusive = setting != null && "TAXABLE".equals(setting.getTaxPayerType())
                && "EXCLUSIVE".equals(setting.getTaxAccountingMethod());
        RoundingMode mode = GlTaxCalculator.parseRoundingMode(
                setting == null ? null : setting.getTaxRoundingMode());
        Map<String, GlPostingRule> postingRules = loadPostingRules(tenantId, entityId);
        String feeAccountCode = ruleDebit(postingRules, "BANK_STATEMENT_FEE", FEE_ACCOUNT_CODE);
        String bankAccountCode = ruleCredit(postingRules, "BANK_STATEMENT_FEE", GlDefaultAccounts.CODE_BANK);
        String feeTaxCode = ruleTaxCode(postingRules, "BANK_STATEMENT_FEE", "PUR_10_INV");
        GlAccount feeAcct = requireGlAccount(tenantId, entityId, feeAccountCode, txDate);
        GlAccount bankAcct = requireGlAccount(tenantId, entityId, bankAccountCode, txDate);
        List<LineRequest> lines = new ArrayList<>();
        if (exclusive && feeTaxCode != null && !feeTaxCode.isBlank()) {
            GlTaxCode tax = foundationService.resolveTaxCode(tenantId, feeTaxCode, txDate);
            if (tax == null) {
                throw BusinessException.of(400, "error.gl.bank.taxCodeNotFound", feeTaxCode);
            }
            String category = tax.getTaxCategory();
            if ("NON_TAXABLE".equals(category) || "OUT_OF_SCOPE".equals(category)
                    || "EXEMPT_EXPORT".equals(category)) {
                lines.add(buildLine(feeAcct, "DEBIT", fee, feeTaxCode,
                        BigDecimal.ZERO, "NONE", null, null, "振込手数料（銀行明細）"));
            } else {
                GlTaxCalculator.TaxBreakdown split = GlTaxCalculator.fromInclusive(fee, tax, mode);
                lines.add(buildLine(feeAcct, "DEBIT", split.expenseAmount(), feeTaxCode,
                        split.deductibleTaxAmount(), "NONE", null, null, "振込手数料（銀行明細）"));
                if (split.deductibleTaxAmount().signum() > 0) {
                    GlAccount inTax = requireGlAccount(tenantId, entityId,
                            GlDefaultAccounts.CODE_INPUT_TAX, txDate);
                    lines.add(buildLine(inTax, "DEBIT", split.deductibleTaxAmount(), feeTaxCode,
                            BigDecimal.ZERO, "NONE", null, null, "仮払消費税等（振込手数料）"));
                }
            }
        } else {
            String taxForInclusive = setting != null && "TAXABLE".equals(setting.getTaxPayerType())
                    ? (feeTaxCode != null && !feeTaxCode.isBlank() ? feeTaxCode : "PUR_10_INV")
                    : "OUT_OF_SCOPE";
            lines.add(buildLine(feeAcct, "DEBIT", fee, taxForInclusive,
                    BigDecimal.ZERO, "NONE", null, null, "振込手数料（銀行明細・税込）"));
        }
        lines.add(buildLine(bankAcct, "CREDIT", fee, null, BigDecimal.ZERO,
                "BANK_ACCOUNT", account.getId(), bankLabel(account), "振込手数料"));
        return entryService.postAutoEntry(new GlEntryService.AutoEntryCommand(
                tenantId, entityId, txDate, "NORMAL", "振込手数料 " + nzText(line.getDescription()),
                SRC_BANK_STATEMENT_LINE, line.getId(), "FEE:" + line.getId(),
                0, null, lines, scopeService.currentUserId(), scopeService.currentUserName()));
    }

    // ----------------------------------------------------------------
    // 摘要規則
    // ----------------------------------------------------------------

    @Override
    public List<RuleView> listRules(Long legalEntityId) {
        requireEnabled();
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        return ruleMapper.selectList(new LambdaQueryWrapper<BankRule>()
                        .eq(BankRule::getTenantId, tenantId)
                        .eq(BankRule::getLegalEntityId, entityId)
                        .orderByAsc(BankRule::getPriority).orderByAsc(BankRule::getId))
                .stream().map(rule -> toRuleView(tenantId, rule)).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public RuleView saveRule(RuleSaveRequest request) {
        requireEnabled();
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(request.getLegalEntityId());
        String direction = request.getDirection().trim().toUpperCase();
        if (!List.of("DEPOSIT", "WITHDRAWAL", "BOTH").contains(direction)) {
            throw BusinessException.of(400, "error.gl.bank.directionInvalid");
        }
        String matchType = request.getMatchType() == null || request.getMatchType().isBlank()
                ? "CONTAINS" : request.getMatchType().trim().toUpperCase();
        if (!List.of("CONTAINS", "EXACT", "PREFIX").contains(matchType)) {
            throw BusinessException.of(400, "error.gl.bank.matchTypeInvalid");
        }
        GlAccount target = requireGlAccount(tenantId, entityId, request.getAccountCode(), LocalDate.now(clock));
        String taxCode = request.getTaxCode() == null || request.getTaxCode().isBlank()
                ? null : request.getTaxCode().trim();
        assertRuleTaxDirection(tenantId, entityId, target, taxCode, direction);
        Long bankAccountId = request.getBankAccountId() == null ? 0L : request.getBankAccountId();
        if (bankAccountId != 0) {
            IssuerBankAccount account = requireAccount(bankAccountId);
            if (!account.getLegalEntityId().equals(entityId)) {
                throw BusinessException.of(403, "LEGAL_ENTITY_MISMATCH");
            }
        }
        BankRule rule = new BankRule();
        rule.setTenantId(tenantId);
        rule.setLegalEntityId(entityId);
        rule.setBankAccountId(bankAccountId);
        rule.setDirection(direction);
        rule.setMatchType(matchType);
        rule.setPattern(request.getPattern().trim());
        rule.setNormalizedPattern(normalizeForRule(request.getPattern()));
        rule.setAccountCode(request.getAccountCode().trim());
        rule.setTaxCode(taxCode);
        rule.setPriority(request.getPriority() == null ? 100 : request.getPriority());
        rule.setEnabled(1);
        rule.setCreatedBy(scopeService.currentUserId());
        LocalDateTime now = LocalDateTime.now(clock);
        rule.setCreatedAt(now);
        rule.setUpdatedAt(now);
        rule.setVersion(0);
        try {
            ruleMapper.insert(rule);
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(409, "error.gl.bank.ruleDuplicate");
        }
        return toRuleView(tenantId, rule);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteRule(Long ruleId) {
        requireEnabled();
        BankRule rule = ruleMapper.selectById(ruleId);
        if (rule == null) {
            throw BusinessException.of(404, "error.gl.bank.ruleNotFound");
        }
        scopeService.assertEntityAccess(rule.getTenantId(), rule.getLegalEntityId());
        ruleMapper.deleteById(ruleId);
    }

    private List<BankRule> matchingRules(CandidateContext ctx, String direction, String description) {
        if (description == null || description.isBlank()) {
            return List.of();
        }
        String normalized = normalizeForRule(description);
        return ctx.enabledRules().stream()
                .filter(rule -> direction.equals(rule.getDirection()) || "BOTH".equals(rule.getDirection()))
                .filter(rule -> {
                    String pattern = normalizeForRule(rule.getPattern());
                    return switch (rule.getMatchType()) {
                        case "EXACT" -> normalized.equals(pattern);
                        case "PREFIX" -> normalized.startsWith(pattern);
                        default -> normalized.contains(pattern);
                    };
                })
                .limit(5)
                .toList();
    }

    /** 規則照合用の正規化（漢字・英数字混在でも同じ文字単位の正規化を通す）。 */
    static String normalizeForRule(String value) {
        if (value == null) {
            return "";
        }
        String nfkc = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC);
        StringBuilder sb = new StringBuilder(nfkc.length());
        for (int i = 0; i < nfkc.length(); i++) {
            char c = nfkc.charAt(i);
            // ひらがな → カタカナ
            if (c >= 'ぁ' && c <= 'ゖ') {
                c = (char) (c + 0x60);
            }
            // 小書きカタカナ → 大文字カタカナ
            c = switch (c) {
                case 'ァ' -> 'ア';
                case 'ィ' -> 'イ';
                case 'ゥ' -> 'ウ';
                case 'ェ' -> 'エ';
                case 'ォ' -> 'オ';
                case 'ッ' -> 'ツ';
                case 'ャ' -> 'ヤ';
                case 'ュ' -> 'ユ';
                case 'ョ' -> 'ヨ';
                case 'ヮ' -> 'ワ';
                case 'ヵ' -> 'カ';
                case 'ヶ' -> 'ケ';
                default -> c;
            };
            // 長音・ハイフン類と空白は除去する
            if (c == 'ー' || c == 'ｰ' || c == '-' || c == '‐' || c == '‑' || c == '‒'
                    || c == '–' || c == '—' || c == '―' || c == '−'
                    || Character.isWhitespace(c) || c == '　') {
                continue;
            }
            sb.append(c);
        }
        return sb.toString().toLowerCase(java.util.Locale.ROOT);
    }

    // ----------------------------------------------------------------
    // 残高照合
    // ----------------------------------------------------------------

    @Override
    public ReconciliationView reconcile(Long bankAccountId, LocalDate asOf) {
        requireEnabled();
        IssuerBankAccount account = requireAccount(bankAccountId);
        String tenantId = scopeService.requireTenantId();
        LocalDate date = asOf == null ? LocalDate.now(clock) : asOf;
        BigDecimal bank = bankBalanceAt(tenantId, account.getId(), date);
        BigDecimal gl = nz(lineMapper.selectGlBankBalance(tenantId, account.getLegalEntityId(),
                account.getId(), date));

        // 基準日時点で有効（未取消）な預金仕訳を先に収集する
        List<Map<String, Object>> activeGlRows = lineMapper.selectGlBankLines(
                tenantId, account.getLegalEntityId(), account.getId(), date, 5000);
        Set<Long> activeGlEntryIdsAsOf = new HashSet<>();
        for (Map<String, Object> rawRow : activeGlRows) {
            Map<String, Object> row = lowerKeys(rawRow);
            activeGlEntryIdsAsOf.add(((Number) row.get("entryid")).longValue());
        }

        // 基準日以前の銀行明細を走査し、基準日時点で有効な相手仕訳が紐づくか確認する
        List<BankStatementLine> stmtLinesAsOf = lineMapper.selectList(new LambdaQueryWrapper<BankStatementLine>()
                .eq(BankStatementLine::getTenantId, tenantId)
                .eq(BankStatementLine::getBankAccountId, account.getId())
                .le(BankStatementLine::getTxDate, date)
                .orderByAsc(BankStatementLine::getTxDate).orderByAsc(BankStatementLine::getId));
        Map<Long, List<BankStatementLineLink>> linksByLine = new HashMap<>();
        List<Long> postedLineIds = stmtLinesAsOf.stream()
                .filter(l -> BankStatementLine.POSTED.equals(l.getStatus()))
                .map(BankStatementLine::getId)
                .toList();
        if (!postedLineIds.isEmpty()) {
            for (BankStatementLineLink link : linkMapper.selectList(new LambdaQueryWrapper<BankStatementLineLink>()
                    .eq(BankStatementLineLink::getTenantId, tenantId)
                    .in(BankStatementLineLink::getLineId, postedLineIds))) {
                linksByLine.computeIfAbsent(link.getLineId(), k -> new ArrayList<>()).add(link);
            }
        }

        Set<Long> matchedEntryIdsAsOf = new HashSet<>();
        List<BankStatementLine> bankOnlyAll = new ArrayList<>();
        for (BankStatementLine line : stmtLinesAsOf) {
            if (!BankStatementLine.POSTED.equals(line.getStatus())) {
                bankOnlyAll.add(line);
                continue;
            }
            List<BankStatementLineLink> lineLinks = linksByLine.getOrDefault(line.getId(), List.of());
            boolean hasMissingCounterpart = false;
            boolean hasAnyResolved = false;
            if (line.getGlEntryId() != null && activeGlEntryIdsAsOf.contains(line.getGlEntryId())) {
                matchedEntryIdsAsOf.add(line.getGlEntryId());
                hasAnyResolved = true;
            }
            for (BankStatementLineLink link : lineLinks) {
                Set<Long> resolved = resolveActiveEntriesForLink(tenantId, account.getLegalEntityId(),
                        link, activeGlEntryIdsAsOf);
                if (resolved.isEmpty()) {
                    // 仕訳が未作成（止まった一覧）または基準日より後の日付の仕訳は「銀行にだけある」へ出す
                    hasMissingCounterpart = true;
                } else {
                    matchedEntryIdsAsOf.addAll(resolved);
                    hasAnyResolved = true;
                }
            }
            if ((lineLinks.isEmpty() && !hasAnyResolved) || hasMissingCounterpart) {
                bankOnlyAll.add(line);
            }
        }

        // 会計にだけある: 基準日時点で有効だが、基準日以前の明細に対応づいていない預金仕訳
        List<GlOnlyView> glOnly = new ArrayList<>();
        long glOnlyCount = 0;
        for (Map<String, Object> rawRow : activeGlRows) {
            Map<String, Object> row = lowerKeys(rawRow);
            Long entryId = ((Number) row.get("entryid")).longValue();
            if (matchedEntryIdsAsOf.contains(entryId)) {
                continue;
            }
            glOnlyCount++;
            if (glOnly.size() < 200) {
                glOnly.add(toGlOnlyView(row));
            }
        }

        // 口座未指定（subledger_id IS NULL）の普通預金仕訳
        List<GlOnlyView> unassignedGl = new ArrayList<>();
        for (Map<String, Object> rawRow : lineMapper.selectUnassignedGlBankLines(
                tenantId, account.getLegalEntityId(), date, 200)) {
            unassignedGl.add(toGlOnlyView(lowerKeys(rawRow)));
        }
        long unassignedGlCount = lineMapper.countUnassignedGlBankLines(tenantId, account.getLegalEntityId(), date);

        ReconciliationView view = new ReconciliationView();
        view.setBankAccountId(account.getId());
        view.setAsOf(date);
        view.setBankBalance(bank);
        view.setGlBalance(gl);
        view.setDiff(bank == null ? null : bank.subtract(gl));
        view.setMatched(bank != null && bank.compareTo(gl) == 0);
        view.setBankOnlyCount(bankOnlyAll.size());
        view.setGlOnlyCount(glOnlyCount);
        view.setUnassignedGlCount(unassignedGlCount);
        view.setBankOnly(bankOnlyAll.stream().limit(200).map(l -> toLineView(l, account, false)).toList());
        view.setGlOnly(glOnly);
        view.setUnassignedGl(unassignedGl);
        return view;
    }

    private Set<Long> resolveActiveEntriesForLink(String tenantId, Long entityId,
                                                  BankStatementLineLink link,
                                                  Set<Long> activeGlEntryIdsAsOf) {
        Set<Long> resolved = new HashSet<>();
        if (link.getGlEntryId() != null && activeGlEntryIdsAsOf.contains(link.getGlEntryId())) {
            resolved.add(link.getGlEntryId());
        }
        switch (link.getLinkType()) {
            case BankStatementLineLink.GL_ENTRY -> {
                if (activeGlEntryIdsAsOf.contains(link.getTargetId())) {
                    resolved.add(link.getTargetId());
                }
            }
            case BankStatementLineLink.INVOICE_PAYMENT -> entryService
                    .findActiveEntriesBySourceEvent(tenantId, entityId,
                            GlAutoPostingService.SRC_INVOICE_PAYMENT, "PAYMENT:" + link.getTargetId())
                    .stream().map(GlEntry::getId)
                    .filter(activeGlEntryIdsAsOf::contains)
                    .forEach(resolved::add);
            case BankStatementLineLink.BP_PAYMENT -> entryService
                    .findActiveEntryIdsBySource(tenantId, entityId,
                            GlAutoPostingService.SRC_BP_PAYMENT, link.getTargetId(),
                            List.of(GlAutoPostingService.EVT_BP_PAID))
                    .stream()
                    .filter(activeGlEntryIdsAsOf::contains)
                    .forEach(resolved::add);
            case BankStatementLineLink.EXPENSE_REQUEST -> entryService
                    .findActiveEntryIdsBySource(tenantId, entityId,
                            GlAutoPostingService.SRC_EXPENSE_REQUEST, link.getTargetId(),
                            List.of(GlAutoPostingService.EVT_EXPENSE_PAID))
                    .stream()
                    .filter(activeGlEntryIdsAsOf::contains)
                    .forEach(resolved::add);
            default -> {
            }
        }
        return resolved;
    }

    private static GlOnlyView toGlOnlyView(Map<String, Object> row) {
        GlOnlyView view = new GlOnlyView();
        view.setEntryId(((Number) row.get("entryid")).longValue());
        view.setEntryNumber(row.get("entrynumber") == null ? null
                : ((Number) row.get("entrynumber")).intValue());
        view.setTxDate(toLocalDate(row.get("txdate")));
        view.setSummary((String) row.get("summary"));
        view.setSide((String) row.get("side"));
        view.setAmount(new BigDecimal(row.get("amount").toString()));
        view.setSourceType((String) row.get("sourcetype"));
        view.setSourceId(row.get("sourceid") == null ? null
                : ((Number) row.get("sourceid")).longValue());
        return view;
    }

    private static Map<String, Object> lowerKeys(Map<String, Object> rawRow) {
        Map<String, Object> row = new HashMap<>();
        rawRow.forEach((k, v) -> row.put(k.toLowerCase(java.util.Locale.ROOT), v));
        return row;
    }

    private static BigDecimal toBigDecimal(Object value) {
        return value == null ? null : new BigDecimal(value.toString());
    }

    /**
     * 候補の日付（支払日等）や対象月が明細日に近いほど少しだけ上位にする（#1663）。
     * 金額・名前の一致（50/30点）を覆さない範囲の補助点で、同額候補の並びを安定させる。
     */
    private static int dateProximityScore(LocalDate txDate, LocalDate candidateDate, String targetMonth) {
        if (txDate == null) {
            return 0;
        }
        LocalDate ref = candidateDate;
        if (ref == null && targetMonth != null && targetMonth.matches("\\d{4}-\\d{2}")) {
            ref = java.time.YearMonth.parse(targetMonth).atEndOfMonth();
        }
        if (ref == null) {
            return 0;
        }
        long days = Math.abs(java.time.temporal.ChronoUnit.DAYS.between(txDate, ref));
        if (days <= 7) {
            return 5;
        }
        if (days <= 31) {
            return 3;
        }
        if (days <= 62) {
            return 1;
        }
        return 0;
    }

    private static LocalDate toLocalDate(Object value) {
        if (value instanceof LocalDate d) {
            return d;
        }
        if (value instanceof java.sql.Date d) {
            return d.toLocalDate();
        }
        return null;
    }

    private void removeUnmatchedCsvDeposit(Long lineId) {
        bankDepositMapper.delete(new LambdaQueryWrapper<BankDeposit>()
                .eq(BankDeposit::getStatementLineId, lineId)
                .eq(BankDeposit::getStatus, "未消込")
                .isNull(BankDeposit::getMatchedPaymentId));
    }

    private Map<String, GlPostingRule> loadPostingRules(String tenantId, Long entityId) {
        if (postingRuleMapper == null) {
            return Map.of();
        }
        List<GlPostingRule> rows = postingRuleMapper.selectEffectiveForEntity(tenantId, entityId);
        Map<String, GlPostingRule> map = new HashMap<>();
        if (rows != null) {
            for (GlPostingRule r : rows) {
                map.putIfAbsent(r.getRuleCode(), r);
            }
        }
        return map;
    }

    private static String ruleDebit(Map<String, GlPostingRule> rules, String code, String fallback) {
        GlPostingRule r = rules.get(code);
        return (r != null && r.getDebitAccountCode() != null && !r.getDebitAccountCode().isBlank())
                ? r.getDebitAccountCode() : fallback;
    }

    private static String ruleCredit(Map<String, GlPostingRule> rules, String code, String fallback) {
        GlPostingRule r = rules.get(code);
        return (r != null && r.getCreditAccountCode() != null && !r.getCreditAccountCode().isBlank())
                ? r.getCreditAccountCode() : fallback;
    }

    private static String ruleTaxCode(Map<String, GlPostingRule> rules, String code, String fallback) {
        GlPostingRule r = rules.get(code);
        return (r != null && r.getTaxCode() != null && !r.getTaxCode().isBlank())
                ? r.getTaxCode() : fallback;
    }

    /** 確定仕訳の元データ情報から正規の業務リンク種別を解決する（二重対応防止、#1573）。 */
    private record CanonicalTarget(String linkType, Long targetId) {
    }

    private static CanonicalTarget resolveCanonicalTarget(String sourceType, Long sourceId, String sourceEvent) {
        if (GlAutoPostingService.SRC_INVOICE_PAYMENT.equals(sourceType)
                && sourceEvent != null && sourceEvent.startsWith("PAYMENT:")) {
            try {
                return new CanonicalTarget(BankStatementLineLink.INVOICE_PAYMENT,
                        Long.parseLong(sourceEvent.substring("PAYMENT:".length())));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        if (GlAutoPostingService.SRC_BP_PAYMENT.equals(sourceType)
                && GlAutoPostingService.EVT_BP_PAID.equals(sourceEvent)
                && sourceId != null) {
            return new CanonicalTarget(BankStatementLineLink.BP_PAYMENT, sourceId);
        }
        if (GlAutoPostingService.SRC_EXPENSE_REQUEST.equals(sourceType)
                && GlAutoPostingService.EVT_EXPENSE_PAID.equals(sourceEvent)
                && sourceId != null) {
            return new CanonicalTarget(BankStatementLineLink.EXPENSE_REQUEST, sourceId);
        }
        return null;
    }

    private void assertGlEntryNotLinked(String tenantId, Long entryId) {
        if (entryId != null && lineMapper.countLinksForGlEntry(tenantId, entryId) > 0) {
            throw BusinessException.of(409, "error.gl.bank.targetAlreadyLinked");
        }
    }

    /**
     * 銀行残高（指定日時点）。最初の取込の始まり残高に、明細の入出金を積み上げる。
     * 続き残高の確認を通った取込だけが入るため、抜けがあればここで差として見える。
     */
    private BigDecimal bankBalanceAt(String tenantId, Long bankAccountId, LocalDate asOf) {
        return GlBankBalances.at(importMapper, lineMapper, tenantId, bankAccountId, asOf);
    }

    private BankStatementImport latestImport(String tenantId, Long bankAccountId) {
        return importMapper.selectOne(new LambdaQueryWrapper<BankStatementImport>()
                .eq(BankStatementImport::getTenantId, tenantId)
                .eq(BankStatementImport::getBankAccountId, bankAccountId)
                .orderByDesc(BankStatementImport::getPeriodTo)
                .orderByDesc(BankStatementImport::getId)
                .last("LIMIT 1"));
    }

    // ----------------------------------------------------------------
    // 共通
    // ----------------------------------------------------------------

    private void requireEnabled() {
        if (!properties.isEnabled()) {
            throw BusinessException.of(404, "error.gl.bank.disabled");
        }
    }

    private IssuerBankAccount requireAccount(Long bankAccountId) {
        if (bankAccountId == null) {
            throw BusinessException.of(400, "error.gl.bank.accountRequired");
        }
        IssuerBankAccount account = bankAccountMapper.selectById(bankAccountId);
        if (account == null || Integer.valueOf(1).equals(account.getDeletedFlag())) {
            throw BusinessException.of(404, "error.gl.bank.accountNotFound");
        }
        scopeService.requireLegalEntityAccess(account.getLegalEntityId());
        return account;
    }

    private BankStatementLine requireLineForUpdate(Long lineId) {
        BankStatementLine line = lineMapper.selectByIdForUpdate(lineId);
        if (line == null) {
            throw BusinessException.of(404, "error.gl.bank.lineNotFound");
        }
        scopeService.assertEntityAccess(line.getTenantId(), line.getLegalEntityId());
        return line;
    }

    private BankStatementLine reloadLine(Long lineId) {
        return lineMapper.selectById(lineId);
    }

    private void requireUnprocessed(BankStatementLine line) {
        if (!BankStatementLine.UNPROCESSED.equals(line.getStatus())) {
            throw BusinessException.of(409, "error.gl.bank.alreadyMatched");
        }
    }

    private List<BankStatementLineLink> linksOf(Long lineId) {
        return linkMapper.selectList(new LambdaQueryWrapper<BankStatementLineLink>()
                .eq(BankStatementLineLink::getLineId, lineId)
                .orderByAsc(BankStatementLineLink::getId));
    }

    private BankStatementLineLink findLink(Long lineId, String linkType) {
        return linksOf(lineId).stream()
                .filter(l -> linkType.equals(l.getLinkType())).findFirst().orElse(null);
    }

    private void assertNotLinked(String tenantId, String linkType, Long targetId) {
        Long count = linkMapper.selectCount(new LambdaQueryWrapper<BankStatementLineLink>()
                .eq(BankStatementLineLink::getTenantId, tenantId)
                .eq(BankStatementLineLink::getLinkType, linkType)
                .eq(BankStatementLineLink::getTargetId, targetId));
        if (count != null && count > 0) {
            throw BusinessException.of(409, "error.gl.bank.targetAlreadyLinked");
        }
    }

    private void insertLink(BankStatementLine line, String linkType, Long targetId,
                            BigDecimal amount, BigDecimal feeAmount, Long glEntryId,
                            boolean createdByStatement) {
        BankStatementLineLink link = new BankStatementLineLink();
        link.setTenantId(line.getTenantId());
        link.setLegalEntityId(line.getLegalEntityId());
        link.setLineId(line.getId());
        link.setLinkType(linkType);
        link.setTargetId(targetId);
        link.setAmount(amount);
        link.setFeeAmount(nz(feeAmount));
        link.setGlEntryId(glEntryId);
        link.setCreatedByStatement(createdByStatement ? 1 : 0);
        link.setCreatedBy(scopeService.currentUserId());
        link.setCreatedAt(LocalDateTime.now(clock));
        try {
            linkMapper.insert(link);
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(409, "error.gl.bank.targetAlreadyLinked");
        }
    }

    private void markPosted(BankStatementLine line, Long glEntryId) {
        UpdateWrapper<BankStatementLine> update = new UpdateWrapper<BankStatementLine>()
                .eq("id", line.getId())
                .eq("status", BankStatementLine.UNPROCESSED)
                .set("status", BankStatementLine.POSTED)
                .setSql("version = version + 1");
        if (glEntryId != null) {
            update.set("gl_entry_id", glEntryId);
        }
        if (lineMapper.update(null, update) == 0) {
            throw BusinessException.of(409, "error.gl.bank.alreadyMatched");
        }
    }

    private BankDeposit depositForLine(BankStatementLine line) {
        return bankDepositMapper.selectOne(new LambdaQueryWrapper<BankDeposit>()
                .eq(BankDeposit::getStatementLineId, line.getId()));
    }

    /** CSV由来の入金行（入金消込画面と共有）を冪等に用意する。 */
    private BankDeposit ensureDeposit(BankStatementLine line, IssuerBankAccount account) {
        BankDeposit existing = depositForLine(line);
        if (existing != null) {
            return existing;
        }
        BankDeposit deposit = new BankDeposit();
        deposit.setTenantId(line.getTenantId());
        deposit.setLegalEntityId(line.getLegalEntityId());
        deposit.setBankAccountId(account.getId());
        deposit.setStatementLineId(line.getId());
        deposit.setSourceType("CSV");
        deposit.setDepositDate(line.getTxDate());
        deposit.setAmount(line.getAmount());
        deposit.setPayerName(line.getCounterpartyName() != null
                ? line.getCounterpartyName() : line.getDescription());
        deposit.setStatus("未消込");
        deposit.setRemarks("銀行明細CSV");
        try {
            bankDepositMapper.insert(deposit);
            return deposit;
        } catch (DuplicateKeyException e) {
            return depositForLine(line);
        }
    }

    private GlAccount requireGlAccount(String tenantId, Long entityId, String code, LocalDate txDate) {
        GlAccount account = accountMapper.selectOne(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId)
                .eq(GlAccount::getCode, code == null ? "" : code.trim()));
        if (account == null || !Integer.valueOf(1).equals(account.getEnabled())
                || (account.getValidFrom() != null && txDate.isBefore(account.getValidFrom()))
                || (account.getValidTo() != null && txDate.isAfter(account.getValidTo()))) {
            throw BusinessException.of(400, "error.gl.bank.glAccountNotFound", code);
        }
        return account;
    }

    private String accountName(String tenantId, Long entityId, String code) {
        GlAccount account = accountMapper.selectOne(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId)
                .eq(GlAccount::getCode, code));
        return account == null ? code : account.getName();
    }

    private static LineRequest buildLine(GlAccount account, String side, BigDecimal amount,
                                         String taxCode, BigDecimal taxAmount,
                                         String subledgerType, Long subledgerId, String subledgerName,
                                         String description) {
        LineRequest line = new LineRequest();
        line.setSide(side);
        line.setAccountId(account.getId());
        line.setSubledgerType(subledgerType);
        line.setSubledgerId(subledgerId);
        line.setSubledgerName(subledgerName);
        line.setAmount(amount);
        line.setTaxCode(taxCode);
        line.setTaxAmount(taxAmount);
        line.setDescription(description == null ? null
                : description.length() > 500 ? description.substring(0, 500) : description);
        return line;
    }

    private static BigDecimal bpGross(BpPayment bp) {
        return bp.getTaxInclusiveAmount() != null ? bp.getTaxInclusiveAmount()
                : nz(bp.getAmount()).add(nz(bp.getTaxAmount()));
    }

    private static String bankLabel(IssuerBankAccount account) {
        String label = nzText(account.getBankName())
                + (account.getBranchName() == null || account.getBranchName().isBlank()
                        ? "" : " " + account.getBranchName())
                + (account.getAccountNumber() == null || account.getAccountNumber().isBlank()
                        ? "" : " " + account.getAccountNumber());
        return label.trim();
    }

    private AccountView toAccountView(IssuerBankAccount account) {
        AccountView view = new AccountView();
        view.setBankAccountId(account.getId());
        view.setLegalEntityId(account.getLegalEntityId());
        view.setBankName(account.getBankName());
        view.setBranchName(account.getBranchName());
        view.setBranchNumber(account.getBranchNumber());
        view.setAccountType(account.getAccountType());
        view.setAccountNumber(account.getAccountNumber());
        view.setDepositSource(account.getDepositSource() == null ? "FREEE" : account.getDepositSource());
        view.setFreeeWalletableId(account.getFreeeWalletableId());
        view.setDefaultFlag(account.getDefaultFlag());
        view.setFeeLimit(PaymentReconciliationServiceImpl.configuredFeeLimit(systemConfigService));
        return view;
    }

    private ImportView toImportView(BankStatementImport imp) {
        ImportView view = new ImportView();
        view.setImportId(imp.getId());
        view.setBankAccountId(imp.getBankAccountId());
        view.setFormatCode(imp.getFormatCode());
        view.setFileName(imp.getFileName());
        view.setFileSha256(imp.getFileSha256());
        view.setFileSize(imp.getFileSize());
        view.setPeriodFrom(imp.getPeriodFrom());
        view.setPeriodTo(imp.getPeriodTo());
        view.setOpeningBalance(imp.getOpeningBalance());
        view.setClosingBalance(imp.getClosingBalance());
        view.setLineCount(imp.getLineCount());
        view.setImportedLineCount(imp.getImportedLineCount());
        view.setDuplicateLineCount(imp.getDuplicateLineCount());
        view.setImportedAt(imp.getImportedAt());
        return view;
    }

    private LineView toLineView(BankStatementLine line, IssuerBankAccount account, boolean withCandidates) {
        List<BankStatementLineLink> links = BankStatementLine.UNPROCESSED.equals(line.getStatus())
                ? List.of() : linksOf(line.getId());
        CandidateContext ctx = withCandidates && BankStatementLine.UNPROCESSED.equals(line.getStatus())
                ? new CandidateContext(scopeService.requireTenantId(), account, line.getTxDate(), line.getTxDate())
                : null;
        return toLineView(line, account, withCandidates, links, ctx);
    }

    private LineView toLineView(BankStatementLine line, IssuerBankAccount account, boolean withCandidates,
                                List<BankStatementLineLink> links, CandidateContext ctx) {
        LineView view = new LineView();
        view.setLineId(line.getId());
        view.setBankAccountId(line.getBankAccountId());
        view.setImportId(line.getImportId());
        view.setLineNo(line.getLineNo());
        view.setTxDate(line.getTxDate());
        view.setDirection(line.getDirection());
        view.setAmount(line.getAmount());
        view.setBalanceAfter(line.getBalanceAfter());
        view.setDescription(line.getDescription());
        view.setCounterpartyName(line.getCounterpartyName());
        view.setStatus(line.getStatus());
        view.setExcludeReason(line.getExcludeReason());
        view.setGlEntryId(line.getGlEntryId());
        view.setLinks(links.stream().map(link -> {
            LinkView lv = new LinkView();
            lv.setLinkType(link.getLinkType());
            lv.setTargetId(link.getTargetId());
            lv.setAmount(link.getAmount());
            lv.setFeeAmount(link.getFeeAmount());
            lv.setGlEntryId(link.getGlEntryId());
            lv.setCreatedByStatement(link.getCreatedByStatement());
            return lv;
        }).toList());
        if (withCandidates && ctx != null && BankStatementLine.UNPROCESSED.equals(line.getStatus())) {
            CandidateResult result = candidatesFor(ctx, line.getTxDate(), line.getDirection(),
                    line.getAmount(), line.getDescription(), line.getCounterpartyName());
            view.setCandidates(result.candidates());
            view.setCandidatesTruncated(result.truncated());
        } else {
            view.setCandidates(List.of());
        }
        return view;
    }

    private LineView toLineView(Long lineId, IssuerBankAccount account, ParsedLine parsed) {
        LineView view = new LineView();
        view.setLineId(lineId);
        view.setBankAccountId(account.getId());
        view.setLineNo(parsed.lineNo());
        view.setTxDate(parsed.txDate());
        view.setDirection(parsed.direction());
        view.setAmount(parsed.amount());
        view.setBalanceAfter(parsed.balanceAfter());
        view.setDescription(parsed.description());
        view.setCounterpartyName(parsed.counterpartyName());
        view.setStatus(BankStatementLine.UNPROCESSED);
        view.setLinks(List.of());
        view.setCandidates(List.of());
        return view;
    }

    private RuleView toRuleView(String tenantId, BankRule rule) {
        RuleView view = new RuleView();
        view.setRuleId(rule.getId());
        view.setLegalEntityId(rule.getLegalEntityId());
        view.setBankAccountId(rule.getBankAccountId());
        view.setDirection(rule.getDirection());
        view.setMatchType(rule.getMatchType());
        view.setPattern(rule.getPattern());
        view.setAccountCode(rule.getAccountCode());
        view.setAccountName(accountName(tenantId, rule.getLegalEntityId(), rule.getAccountCode()));
        view.setTaxCode(rule.getTaxCode());
        view.setPriority(rule.getPriority());
        view.setEnabled(rule.getEnabled());
        return view;
    }

    private static List<Long> distinct(List<Long> ids) {
        if (ids == null) {
            return List.of();
        }
        return ids.stream().filter(Objects::nonNull).distinct().toList();
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static String nzText(String value) {
        return value == null ? "" : value;
    }

}
