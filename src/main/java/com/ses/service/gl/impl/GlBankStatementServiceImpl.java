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
import com.ses.dto.gl.GlBankStatementDtos.MatchInvoiceRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchPaymentsRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchTransferRequest;
import com.ses.dto.gl.GlBankStatementDtos.PreviewView;
import com.ses.dto.gl.GlBankStatementDtos.ReconciliationView;
import com.ses.dto.gl.GlBankStatementDtos.RuleSaveRequest;
import com.ses.dto.gl.GlBankStatementDtos.RuleView;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.dto.invoice.InvoiceBalanceDto;
import com.ses.dto.invoice.InvoicePaymentCreateRequest;
import com.ses.dto.invoice.InvoicePaymentResponse;
import com.ses.dto.reconciliation.ReconciliationCandidateDto;
import com.ses.entity.BankDeposit;
import com.ses.entity.BpPayment;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.IssuerBankAccount;
import com.ses.entity.gl.BankRule;
import com.ses.entity.gl.BankStatementImport;
import com.ses.entity.gl.BankStatementLine;
import com.ses.entity.gl.BankStatementLineLink;
import com.ses.entity.gl.GlAccount;
import com.ses.entity.gl.GlEntry;
import com.ses.entity.gl.GlSetting;
import com.ses.entity.gl.GlTaxCode;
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
        bankAccountMapper.update(null, new UpdateWrapper<IssuerBankAccount>()
                .eq("id", account.getId())
                .set("branch_number", branchNumber)
                .set("deposit_source", source));
        account.setBranchNumber(branchNumber);
        account.setDepositSource(source);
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
        List<LineView> lines = new ArrayList<>();
        Set<ParsedLine> newSet = new HashSet<>(check.newLines());
        for (ParsedLine line : parsed.lines()) {
            LineView lv = toLineView(null, account, line);
            lv.setDuplicate(!newSet.contains(line));
            lv.setCandidates(candidatesFor(account, line.txDate(), line.direction(), line.amount(),
                    line.description(), line.counterpartyName()));
            lines.add(lv);
        }
        lines.sort(Comparator.comparing((LineView l) -> l.getCandidates().isEmpty() ? 0 : 1)
                .thenComparing(LineView::getTxDate).thenComparing(LineView::getLineNo));
        view.setLines(lines);
        return view;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ImportView importStatement(Long bankAccountId, MultipartFile file) {
        requireEnabled();
        IssuerBankAccount account = requireAccount(bankAccountId);
        byte[] content = readFile(file);
        String sha = sha256(content);
        // 同時取込を口座ごとに直列化し、SHA拒否と件数比較の競合を防ぐ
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
            throw BusinessException.of(400, "error.gl.bank.accountMismatch",
                    parsed.branchNumber(), parsed.accountNumber());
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
                .orderByAsc(BankStatementImport::getPeriodFrom));
        List<String> warnings = new ArrayList<>();
        // 続きの期間: 前に取り込んだ最後の残高 = 今回の始まりの残高
        BankStatementImport previous = null;
        BankStatementImport next = null;
        for (BankStatementImport imp : imports) {
            if (imp.getPeriodTo().isBefore(parsed.periodFrom())) {
                if (previous == null || imp.getPeriodTo().isAfter(previous.getPeriodTo())) {
                    previous = imp;
                }
            }
            if (imp.getPeriodFrom().isAfter(parsed.periodTo())) {
                if (next == null || imp.getPeriodFrom().isBefore(next.getPeriodFrom())) {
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
        String detail = e.errors().stream()
                .map(err -> err.fileRow() + "行目: " + err.detail())
                .reduce((a, b) -> a + " / " + b).orElse("");
        return BusinessException.of(400, "error.gl.bank.parseFailed", detail);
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
        List<LineView> views = new ArrayList<>();
        for (BankStatementLine line : lines) {
            views.add(toLineView(line, account, true));
        }
        return views;
    }

    /**
     * 対応づけ候補。入金は未入金請求書（金額・名前カナ・日付）、出金は未払BP・経費、
     * どちらも摘要規則と口座間振替の相手明細を出す。候補は提示だけで自動確定しない。
     */
    private List<CandidateView> candidatesFor(IssuerBankAccount account, LocalDate txDate, String direction,
                                              BigDecimal amount, String description, String counterparty) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = account.getLegalEntityId();
        List<CandidateView> candidates = new ArrayList<>();

        // 45円の手数料戻り（初期値: 戻った日に支払手数料を減らす）
        if (BankStatementLine.DEPOSIT.equals(direction) && amount.compareTo(FEE_REFUND_AMOUNT) == 0
                && isFeeRefund(description)) {
            CandidateView c = new CandidateView();
            c.setType("ACCOUNT");
            c.setAccountCode(FEE_ACCOUNT_CODE);
            c.setAccountName(accountName(tenantId, entityId, FEE_ACCOUNT_CODE));
            c.setTaxCode("PUR_RETURN_10");
            c.setLabel("振込手数料の戻り（支払手数料の減額）");
            c.setAmount(amount);
            c.setDate(txDate);
            c.setScore(100);
            c.setAmountMatch(true);
            c.setNameMatch(true);
            c.setNote("FEE_REFUND");
            candidates.add(c);
        }
        // 摘要規則
        for (BankRule rule : matchingRules(tenantId, entityId, account.getId(), direction, description)) {
            CandidateView c = new CandidateView();
            c.setType("ACCOUNT");
            c.setTargetId(rule.getId());
            c.setAccountCode(rule.getAccountCode());
            c.setAccountName(accountName(tenantId, entityId, rule.getAccountCode()));
            c.setTaxCode(rule.getTaxCode());
            c.setLabel("規則「" + rule.getPattern() + "」→ " + c.getAccountName());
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
            for (InvoiceBalanceDto inv : invoiceMapper.selectOutstandingBalancesForTenant(tenantId, entityId)) {
                ReconciliationCandidateDto scored = PaymentReconciliationServiceImpl.score(probe, inv);
                if (scored == null) {
                    continue;
                }
                CandidateView c = new CandidateView();
                c.setType("INVOICE");
                c.setTargetId(inv.getInvoiceId());
                c.setLabel(inv.getInvoiceNo() + " " + inv.getCustomerName());
                c.setAmount(inv.getBalance());
                c.setDate(inv.getDueDate());
                c.setScore(scored.getScore());
                c.setAmountMatch(scored.isAmountMatch());
                c.setNameMatch(scored.isNameMatch());
                candidates.add(c);
            }
        } else {
            for (BpPayment bp : lineMapper.selectBpCandidates(tenantId, entityId, 200)) {
                BigDecimal gross = bpGross(bp);
                boolean amountMatch = gross.compareTo(amount) == 0
                        || gross.add(nz(bp.getBankTransferFee())).compareTo(amount) == 0;
                String bpName = bp.getBpCompanyNameSnapshot() != null ? bp.getBpCompanyNameSnapshot()
                        : bp.getPayeeCompanyName();
                boolean nameMatch = PaymentReconciliationServiceImpl.isNameMatch(bpName, counterparty)
                        || PaymentReconciliationServiceImpl.isKanaNameMatch(bpName, counterparty);
                if (!amountMatch && !nameMatch) {
                    continue;
                }
                CandidateView c = new CandidateView();
                c.setType("BP_PAYMENT");
                c.setTargetId(bp.getId());
                c.setLabel("BP支払 " + (bpName == null ? "#" + bp.getId() : bpName));
                c.setAmount(gross);
                c.setDate(bp.getPaidDate());
                c.setScore((amountMatch ? 50 : 0) + (nameMatch ? 30 : 0));
                c.setAmountMatch(amountMatch);
                c.setNameMatch(nameMatch);
                c.setAlreadyPaid("支払済".equals(bp.getStatus()));
                candidates.add(c);
            }
            for (ExpenseRequest ex : lineMapper.selectExpenseCandidates(tenantId, entityId, 200)) {
                boolean amountMatch = nz(ex.getAmount()).compareTo(amount) == 0;
                boolean nameMatch = PaymentReconciliationServiceImpl.isNameMatch(
                        ex.getCounterpartyName(), counterparty);
                if (!amountMatch && !nameMatch) {
                    continue;
                }
                CandidateView c = new CandidateView();
                c.setType("EXPENSE_REQUEST");
                c.setTargetId(ex.getId());
                c.setLabel("経費 " + nzText(ex.getExpenseNo()) + " " + nzText(ex.getCategory()));
                c.setAmount(ex.getAmount());
                c.setDate(ex.getPaidDate() != null ? ex.getPaidDate() : ex.getExpenseDate());
                c.setScore((amountMatch ? 50 : 0) + (nameMatch ? 30 : 0));
                c.setAmountMatch(amountMatch);
                c.setNameMatch(nameMatch);
                c.setAlreadyPaid("支払済".equals(ex.getStatus()));
                candidates.add(c);
            }
        }

        // 口座間振替の相手明細（別口座・逆向き・同額・±5日・未処理）
        String opposite = BankStatementLine.DEPOSIT.equals(direction)
                ? BankStatementLine.WITHDRAWAL : BankStatementLine.DEPOSIT;
        List<BankStatementLine> transfers = lineMapper.selectList(new LambdaQueryWrapper<BankStatementLine>()
                .eq(BankStatementLine::getTenantId, tenantId)
                .eq(BankStatementLine::getLegalEntityId, entityId)
                .ne(BankStatementLine::getBankAccountId, account.getId())
                .eq(BankStatementLine::getDirection, opposite)
                .eq(BankStatementLine::getAmount, amount)
                .eq(BankStatementLine::getStatus, BankStatementLine.UNPROCESSED)
                .ge(BankStatementLine::getTxDate, txDate.minusDays(5))
                .le(BankStatementLine::getTxDate, txDate.plusDays(5))
                .last("LIMIT 10"));
        for (BankStatementLine other : transfers) {
            CandidateView c = new CandidateView();
            c.setType("TRANSFER");
            c.setTargetId(other.getId());
            c.setLabel("口座間振替の相手明細（" + other.getTxDate() + " " + nzText(other.getDescription()) + "）");
            c.setAmount(other.getAmount());
            c.setDate(other.getTxDate());
            c.setScore(80);
            c.setAmountMatch(true);
            candidates.add(c);
        }

        candidates.sort(Comparator.comparingInt(CandidateView::getScore).reversed());
        return candidates.size() > 30 ? candidates.subList(0, 30) : candidates;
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
    @Transactional(rollbackFor = Exception.class)
    public LineView matchInvoice(Long lineId, MatchInvoiceRequest request) {
        requireEnabled();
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
        BigDecimal fee = nz(request.getFee());
        if (fee.signum() < 0 || fee.stripTrailingZeros().scale() > 0) {
            throw BusinessException.of(400, "error.gl.bank.feeInvalid");
        }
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
        insertLink(line, BankStatementLineLink.INVOICE_PAYMENT, payment.getId(), line.getAmount(), fee, null);
        markPosted(line, null);
        return toLineView(reloadLine(line.getId()), account, true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LineView matchPayments(Long lineId, MatchPaymentsRequest request) {
        requireEnabled();
        BankStatementLine line = requireLineForUpdate(lineId);
        IssuerBankAccount account = requireAccount(line.getBankAccountId());
        if (!BankStatementLine.WITHDRAWAL.equals(line.getDirection())) {
            throw BusinessException.of(400, "error.gl.bank.notWithdrawal");
        }
        List<Long> bpIds = distinct(request.getBpPaymentIds());
        List<Long> expenseIds = distinct(request.getExpenseIds());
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
        String tenantId = scopeService.requireTenantId();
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
            if (!"未払".equals(bp.getStatus()) && !"支払済".equals(bp.getStatus())) {
                throw BusinessException.of(400, "error.gl.bank.bpPaymentStatusInvalid", bp.getStatus());
            }
            assertNotLinked(tenantId, BankStatementLineLink.BP_PAYMENT, bpId);
            if ("支払済".equals(bp.getStatus()) && bp.getPaidBankAccountId() != null
                    && !bp.getPaidBankAccountId().equals(account.getId())) {
                throw BusinessException.of(400, "error.gl.bank.paidAccountMismatch");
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
            assertNotLinked(tenantId, BankStatementLineLink.EXPENSE_REQUEST, expenseId);
            if ("支払済".equals(ex.getStatus()) && ex.getPaidBankAccountId() != null
                    && !ex.getPaidBankAccountId().equals(account.getId())) {
                throw BusinessException.of(400, "error.gl.bank.paidAccountMismatch");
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
            if ("未払".equals(bp.getStatus())) {
                BigDecimal assignFee = bp == firstUnpaidBp && feeRemainder.signum() > 0
                        ? nz(bp.getBankTransferFee()).add(feeRemainder) : null;
                invoiceService.changeBpPaymentStatus(bp.getId(), "支払済", line.getTxDate(),
                        account.getId(), assignFee);
            }
            // リンクの手数料額は、遷移で割り当てた残りも含めた実際の負担額にする
            BigDecimal linkFee = bp == firstUnpaidBp && feeRemainder.signum() > 0
                    ? nz(bp.getBankTransferFee()).add(feeRemainder) : nz(bp.getBankTransferFee());
            insertLink(line, BankStatementLineLink.BP_PAYMENT, bp.getId(), bpGross(bp),
                    linkFee, null);
        }
        for (ExpenseRequest ex : expenses) {
            if ("会計連携済".equals(ex.getStatus())) {
                expenseRequestService.markPaid(ex.getId(), line.getTxDate(), account.getId());
            }
            insertLink(line, BankStatementLineLink.EXPENSE_REQUEST, ex.getId(), nz(ex.getAmount()),
                    BigDecimal.ZERO, null);
        }
        // 手数料の残り（経費だけ・支払済だけのとき）は手数料行の仕訳を足す
        Long feeEntryId = null;
        if (feeRemainder.signum() > 0 && firstUnpaidBp == null) {
            feeEntryId = postFeeEntry(line, account, feeRemainder).getId();
            insertLink(line, BankStatementLineLink.GL_ENTRY, feeEntryId, feeRemainder, feeRemainder, feeEntryId);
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
                BigDecimal.ZERO, entry.getId());
        markPosted(line, entry.getId());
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
                BigDecimal.ZERO, entry.getId());
        insertLink(other, BankStatementLineLink.TRANSFER_LINE, line.getId(), other.getAmount(),
                BigDecimal.ZERO, entry.getId());
        markPosted(line, entry.getId());
        markPosted(other, entry.getId());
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
        return toLineView(reloadLine(line.getId()), account, true);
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
        String taxCode = requestedTaxCode != null && !requestedTaxCode.isBlank()
                ? requestedTaxCode.trim() : target.getDefaultTaxCode();
        boolean deposit = BankStatementLine.DEPOSIT.equals(line.getDirection());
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

    /** 振込手数料だけの仕訳（借方 支払手数料+仮払消費税等 / 貸方 普通預金）。 */
    private GlEntry postFeeEntry(BankStatementLine line, IssuerBankAccount account, BigDecimal fee) {
        String tenantId = line.getTenantId();
        Long entityId = line.getLegalEntityId();
        LocalDate txDate = line.getTxDate();
        GlSetting setting = foundationService.getCurrentSetting(entityId, txDate);
        boolean exclusive = setting != null && "TAXABLE".equals(setting.getTaxPayerType())
                && "EXCLUSIVE".equals(setting.getTaxAccountingMethod());
        RoundingMode mode = GlTaxCalculator.parseRoundingMode(
                setting == null ? null : setting.getTaxRoundingMode());
        GlAccount feeAcct = requireGlAccount(tenantId, entityId, FEE_ACCOUNT_CODE, txDate);
        GlAccount bankAcct = requireGlAccount(tenantId, entityId, GlDefaultAccounts.CODE_BANK, txDate);
        List<LineRequest> lines = new ArrayList<>();
        if (exclusive) {
            GlTaxCode tax = foundationService.resolveTaxCode(tenantId, "PUR_10_INV", txDate);
            GlTaxCalculator.TaxBreakdown split = GlTaxCalculator.fromInclusive(fee, tax, mode);
            GlAccount inTax = requireGlAccount(tenantId, entityId,
                    GlDefaultAccounts.CODE_INPUT_TAX, txDate);
            lines.add(buildLine(feeAcct, "DEBIT", split.expenseAmount(), "PUR_10_INV",
                    split.deductibleTaxAmount(), "NONE", null, null, "振込手数料（銀行明細）"));
            if (split.deductibleTaxAmount().signum() > 0) {
                lines.add(buildLine(inTax, "DEBIT", split.deductibleTaxAmount(), "PUR_10_INV",
                        BigDecimal.ZERO, "NONE", null, null, "仮払消費税等（振込手数料）"));
            }
        } else {
            lines.add(buildLine(feeAcct, "DEBIT", fee,
                    setting != null && "TAXABLE".equals(setting.getTaxPayerType())
                            ? "PUR_10_INV" : "OUT_OF_SCOPE",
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
        requireGlAccount(tenantId, entityId, request.getAccountCode(), LocalDate.now(clock));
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
        rule.setTaxCode(request.getTaxCode() == null || request.getTaxCode().isBlank()
                ? null : request.getTaxCode().trim());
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

    private List<BankRule> matchingRules(String tenantId, Long entityId, Long bankAccountId,
                                         String direction, String description) {
        if (description == null || description.isBlank()) {
            return List.of();
        }
        String normalized = normalizeForRule(description);
        return ruleMapper.selectList(new LambdaQueryWrapper<BankRule>()
                        .eq(BankRule::getTenantId, tenantId)
                        .eq(BankRule::getLegalEntityId, entityId)
                        .eq(BankRule::getEnabled, 1)
                        .in(BankRule::getDirection, direction, "BOTH")
                        .in(BankRule::getBankAccountId, 0L, bankAccountId)
                        .orderByAsc(BankRule::getPriority).orderByAsc(BankRule::getId))
                .stream()
                .filter(rule -> switch (rule.getMatchType()) {
                    case "EXACT" -> normalized.equals(rule.getNormalizedPattern());
                    case "PREFIX" -> normalized.startsWith(rule.getNormalizedPattern());
                    default -> normalized.contains(rule.getNormalizedPattern());
                })
                .limit(5)
                .toList();
    }

    /** 規則照合用の正規化（全角半角・空白・カナの違いをそろえる）。 */
    static String normalizeForRule(String value) {
        if (value == null) {
            return "";
        }
        String nfkc = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC);
        String kana = PaymentReconciliationServiceImpl.normalizeKana(nfkc);
        if (!kana.isEmpty() && kana.chars().allMatch(c -> c >= 'ァ' && c <= 'ヺ')) {
            return kana;
        }
        return nfkc.replaceAll("[\\s　]+", "").toLowerCase();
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

        // 銀行にだけある: まだ仕訳になっていない明細（未処理・対象外）
        List<BankStatementLine> bankOnlyLines = lineMapper.selectList(new LambdaQueryWrapper<BankStatementLine>()
                .eq(BankStatementLine::getTenantId, tenantId)
                .eq(BankStatementLine::getBankAccountId, account.getId())
                .ne(BankStatementLine::getStatus, BankStatementLine.POSTED)
                .le(BankStatementLine::getTxDate, date)
                .orderByAsc(BankStatementLine::getTxDate).orderByAsc(BankStatementLine::getId)
                .last("LIMIT 200"));
        long bankOnlyCount = lineMapper.selectCount(new LambdaQueryWrapper<BankStatementLine>()
                .eq(BankStatementLine::getTenantId, tenantId)
                .eq(BankStatementLine::getBankAccountId, account.getId())
                .ne(BankStatementLine::getStatus, BankStatementLine.POSTED)
                .le(BankStatementLine::getTxDate, date));

        // 会計にだけある: 明細へ対応づいていない預金仕訳
        Set<Long> linkedEntryIds = linkedEntryIds(tenantId, account);
        List<GlOnlyView> glOnly = new ArrayList<>();
        long glOnlyCount = 0;
        for (Map<String, Object> rawRow : lineMapper.selectGlBankLines(
                tenantId, account.getLegalEntityId(), account.getId(), date, 1000)) {
            // H2は列名を大文字で返すため、キーを小文字へそろえてから読む
            Map<String, Object> row = new java.util.HashMap<>();
            rawRow.forEach((k, v) -> row.put(k.toLowerCase(java.util.Locale.ROOT), v));
            Long entryId = ((Number) row.get("entryid")).longValue();
            if (linkedEntryIds.contains(entryId)) {
                continue;
            }
            GlOnlyView view = new GlOnlyView();
            view.setEntryId(entryId);
            view.setEntryNumber(row.get("entrynumber") == null ? null
                    : ((Number) row.get("entrynumber")).intValue());
            Object txDate = row.get("txdate");
            view.setTxDate(txDate instanceof LocalDate d ? d
                    : txDate instanceof java.sql.Date d ? d.toLocalDate() : null);
            view.setSummary((String) row.get("summary"));
            view.setSide((String) row.get("side"));
            view.setAmount(new BigDecimal(row.get("amount").toString()));
            view.setSourceType((String) row.get("sourcetype"));
            view.setSourceId(row.get("sourceid") == null ? null
                    : ((Number) row.get("sourceid")).longValue());
            // 一覧は200件まで。件数は走査した範囲（1000件まで）の実数にする
            glOnlyCount++;
            if (glOnly.size() < 200) {
                glOnly.add(view);
            }
        }

        ReconciliationView view = new ReconciliationView();
        view.setBankAccountId(account.getId());
        view.setAsOf(date);
        view.setBankBalance(bank);
        view.setGlBalance(gl);
        view.setDiff(bank == null ? null : bank.subtract(gl));
        view.setMatched(bank != null && bank.compareTo(gl) == 0);
        view.setBankOnlyCount(bankOnlyCount);
        view.setGlOnlyCount(glOnlyCount);
        view.setBankOnly(bankOnlyLines.stream().map(l -> toLineView(l, account, false)).toList());
        view.setGlOnly(glOnly);
        return view;
    }

    /** 明細へ対応づいた確定仕訳IDの集合（自動仕訳分は元データから解決する）。 */
    private Set<Long> linkedEntryIds(String tenantId, IssuerBankAccount account) {
        Set<Long> entryIds = new HashSet<>();
        List<BankStatementLine> posted = lineMapper.selectList(new LambdaQueryWrapper<BankStatementLine>()
                .eq(BankStatementLine::getTenantId, tenantId)
                .eq(BankStatementLine::getBankAccountId, account.getId())
                .eq(BankStatementLine::getStatus, BankStatementLine.POSTED));
        for (BankStatementLine line : posted) {
            if (line.getGlEntryId() != null) {
                entryIds.add(line.getGlEntryId());
            }
        }
        List<BankStatementLineLink> links = linkMapper.selectList(new LambdaQueryWrapper<BankStatementLineLink>()
                .eq(BankStatementLineLink::getTenantId, tenantId)
                .eq(BankStatementLineLink::getLegalEntityId, account.getLegalEntityId()));
        for (BankStatementLineLink link : links) {
            if (link.getGlEntryId() != null) {
                entryIds.add(link.getGlEntryId());
            }
            switch (link.getLinkType()) {
                case BankStatementLineLink.INVOICE_PAYMENT -> entryService
                        .findActiveEntriesBySourceEvent(tenantId, account.getLegalEntityId(),
                                GlAutoPostingService.SRC_INVOICE_PAYMENT, "PAYMENT:" + link.getTargetId())
                        .forEach(e -> entryIds.add(e.getId()));
                case BankStatementLineLink.BP_PAYMENT -> entryIds.addAll(entryService
                        .findActiveEntryIdsBySource(tenantId, account.getLegalEntityId(),
                                GlAutoPostingService.SRC_BP_PAYMENT, link.getTargetId(),
                                List.of(GlAutoPostingService.EVT_BP_PAID)));
                case BankStatementLineLink.EXPENSE_REQUEST -> entryIds.addAll(entryService
                        .findActiveEntryIdsBySource(tenantId, account.getLegalEntityId(),
                                GlAutoPostingService.SRC_EXPENSE_REQUEST, link.getTargetId(),
                                List.of(GlAutoPostingService.EVT_EXPENSE_PAID)));
                default -> {
                }
            }
        }
        return entryIds;
    }

    /**
     * 銀行残高（指定日時点）。最初の取込の始まり残高に、明細の入出金を積み上げる。
     * 続き残高の確認を通った取込だけが入るため、抜けがあればここで差として見える。
     */
    private BigDecimal bankBalanceAt(String tenantId, Long bankAccountId, LocalDate asOf) {
        BankStatementImport first = importMapper.selectOne(new LambdaQueryWrapper<BankStatementImport>()
                .eq(BankStatementImport::getTenantId, tenantId)
                .eq(BankStatementImport::getBankAccountId, bankAccountId)
                .orderByAsc(BankStatementImport::getPeriodFrom)
                .orderByAsc(BankStatementImport::getId)
                .last("LIMIT 1"));
        if (first == null || asOf.isBefore(first.getPeriodFrom())) {
            return null;
        }
        BigDecimal balance = first.getOpeningBalance();
        List<BankStatementLine> lines = lineMapper.selectList(new LambdaQueryWrapper<BankStatementLine>()
                .eq(BankStatementLine::getTenantId, tenantId)
                .eq(BankStatementLine::getBankAccountId, bankAccountId)
                .le(BankStatementLine::getTxDate, asOf));
        for (BankStatementLine line : lines) {
            balance = BankStatementLine.DEPOSIT.equals(line.getDirection())
                    ? balance.add(line.getAmount()) : balance.subtract(line.getAmount());
        }
        return balance;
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
                            BigDecimal amount, BigDecimal feeAmount, Long glEntryId) {
        BankStatementLineLink link = new BankStatementLineLink();
        link.setTenantId(line.getTenantId());
        link.setLegalEntityId(line.getLegalEntityId());
        link.setLineId(line.getId());
        link.setLinkType(linkType);
        link.setTargetId(targetId);
        link.setAmount(amount);
        link.setFeeAmount(nz(feeAmount));
        link.setGlEntryId(glEntryId);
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
        view.setDefaultFlag(account.getDefaultFlag());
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
        view.setLinks(linksOf(line.getId()).stream().map(link -> {
            LinkView lv = new LinkView();
            lv.setLinkType(link.getLinkType());
            lv.setTargetId(link.getTargetId());
            lv.setAmount(link.getAmount());
            lv.setFeeAmount(link.getFeeAmount());
            lv.setGlEntryId(link.getGlEntryId());
            return lv;
        }).toList());
        if (withCandidates && BankStatementLine.UNPROCESSED.equals(line.getStatus())) {
            view.setCandidates(candidatesFor(account, line.getTxDate(), line.getDirection(),
                    line.getAmount(), line.getDescription(), line.getCounterpartyName()));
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
