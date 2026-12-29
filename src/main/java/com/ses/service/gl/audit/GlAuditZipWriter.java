package com.ses.service.gl.audit;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.CsvUtils;
import com.ses.dto.gl.GlBookDtos.GeneralLedgerResponse;
import com.ses.dto.gl.GlBookDtos.GeneralLedgerRow;
import com.ses.dto.gl.GlBookDtos.JournalFilter;
import com.ses.dto.gl.GlBookDtos.SubledgerGroup;
import com.ses.dto.gl.GlBookDtos.SubledgerResponse;
import com.ses.dto.gl.GlBookDtos.SubledgerRow;
import com.ses.dto.gl.GlBookDtos.TrialBalanceResponse;
import com.ses.dto.gl.GlBookDtos.TrialBalanceRow;
import com.ses.dto.gl.GlYearEndDtos.StatementVersionView;
import com.ses.entity.gl.GlAccount;
import com.ses.entity.gl.GlPeriod;
import com.ses.mapper.gl.GlAccountMapper;
import com.ses.mapper.gl.GlAuditExportDataset;
import com.ses.mapper.gl.GlAuditExportMapper;
import com.ses.mapper.gl.GlPeriodMapper;
import com.ses.service.gl.GlBookService;
import com.ses.service.gl.GlFixedAssetService;
import com.ses.service.gl.GlScopeService;
import com.ses.service.gl.GlYearEndService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 税務調査で渡すZIPを作る（AC-15 #1579）。システムを使わずに、CSVだけで元帳と元の業務データを追える形にする。
 *
 * <p>呼出側は、全部の表を同じ時点で読むために1つの読取transaction（REPEATABLE READ）の中で呼ぶこと。
 * 書いた仕訳帳を読み直して数え、試算表と1円でも違えばZIPを作らず失敗させる。</p>
 */
@Service
@RequiredArgsConstructor
public class GlAuditZipWriter {

    private static final String JOURNAL = "journal/journal.csv";
    private static final int PAGE_SIZE = 1000;
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final List<String[]> SUBLEDGERS = List.of(
            new String[]{"AR", "accounts_receivable", "売掛帳"},
            new String[]{"AP", "accounts_payable", "買掛帳・未払金帳"},
            new String[]{"BANK", "bank", "預金出納帳"},
            new String[]{"CASH", "cash", "現金出納帳"},
            new String[]{"SALES", "sales", "売上帳"},
            new String[]{"PURCHASE_EXPENSE", "purchase_expense", "仕入・経費帳"});

    private final GlScopeService scopeService;
    private final GlBookService bookService;
    private final GlFixedAssetService fixedAssetService;
    private final GlYearEndService yearEndService;
    private final GlAccountingDocumentService documentService;
    private final GlAccountMapper accountMapper;
    private final GlPeriodMapper periodMapper;
    private final GlAuditExportMapper exportMapper;
    private final Clock clock;

    /** 仕訳帳（CSV）を読み直して数えた値。 */
    public record JournalTotals(long entryCount, long lineCount, BigDecimal debit, BigDecimal credit) {
    }

    public JournalTotals write(Path target, Long legalEntityId, LocalDate from, LocalDate to) throws IOException {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        Path journal = Files.createTempFile("gl-journal-", ".csv");
        try {
            JournalFilter filter = new JournalFilter();
            filter.setLegalEntityId(entityId);
            filter.setDateFrom(from);
            filter.setDateTo(to);
            filter.setIncludeClosingAdj(true);
            try (OutputStream out = Files.newOutputStream(journal)) {
                bookService.writeJournalCsv(filter, "utf8bom", out);
            }
            JournalTotals totals;
            try (InputStream in = Files.newInputStream(journal)) {
                totals = readJournal(in);
            }
            TrialBalanceResponse trial = bookService.getTrialBalance(entityId, from, to, true);
            Map<String, Object> carryForward = exportMapper.sumCarryForward(tenantId, entityId, from, to);
            BigDecimal carryDebit = decimal(value(carryForward, "totalDebit"));
            BigDecimal carryCredit = decimal(value(carryForward, "totalCredit"));
            if (totals.debit().compareTo(totals.credit()) != 0
                    || totals.debit().compareTo(trial.getSumPeriodDebit().add(carryDebit)) != 0
                    || totals.credit().compareTo(trial.getSumPeriodCredit().add(carryCredit)) != 0) {
                throw BusinessException.of(409, "error.gl.audit.totalMismatch");
            }
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(target), StandardCharsets.UTF_8)) {
                Contents contents = new Contents(zip);
                contents.file(JOURNAL, "仕訳帳（1行が仕訳の1明細）", out -> Files.copy(journal, out));
                writeLedger(contents, tenantId, entityId, from, to);
                writeSubledgers(contents, entityId, from, to);
                writeTrialBalance(contents, trial);
                contents.file("books/fixed_assets.csv", "固定資産台帳（出力した時点）",
                        out -> fixedAssetService.writeFixedAssetCsv(entityId, null, "utf8bom", out));
                List<String> notes = writeStatements(contents, tenantId, entityId, from, to);
                for (GlAuditExportDataset dataset : GlAuditExportDataset.values()) {
                    writeDataset(contents, dataset, tenantId, entityId, from, to);
                }
                for (GlAccountingDocumentService.Code code : GlAccountingDocumentService.Code.values()) {
                    byte[] pdf = documentService.pdf(code);
                    contents.file("documents/" + code.fileName() + ".pdf", "会計の書類（この出力の時点の版）", out -> out.write(pdf));
                }
                writeColumns(contents);
                writeReadme(contents, entityId, from, to, totals, trial, carryDebit, notes);
            }
            return totals;
        } finally {
            Files.deleteIfExists(journal);
        }
    }

    private void writeLedger(Contents contents, String tenantId, Long entityId, LocalDate from, LocalDate to)
            throws IOException {
        List<GlAccount> accounts = accountMapper.selectList(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId)
                .orderByAsc(GlAccount::getSortOrder).orderByAsc(GlAccount::getCode));
        contents.csv("books/general_ledger.csv", "総勘定元帳（科目ごとに日付順。残高は科目の残高の側で書く）",
                List.of("科目コード", "科目名", "残高の側", "取引日", "仕訳番号", "仕訳種別", "相手科目", "補助名", "摘要",
                        "借方", "貸方", "残高", "元データの種類", "元データID"), csv -> {
                    for (GlAccount account : accounts) {
                        GeneralLedgerResponse ledger =
                                bookService.getGeneralLedger(entityId, account.getId(), from, to, true);
                        if (ledger.getRows().isEmpty() && ledger.getOpeningBalance().signum() == 0) {
                            continue;
                        }
                        String side = "DEBIT".equals(ledger.getNormalBalance()) ? "借方" : "貸方";
                        csv.accept(new Object[]{ledger.getAccountCode(), ledger.getAccountName(), side, from, "", "", "", "",
                                "前から繰越", "", "", ledger.getOpeningBalance(), "", ""});
                        for (GeneralLedgerRow row : ledger.getRows()) {
                            csv.accept(new Object[]{ledger.getAccountCode(), ledger.getAccountName(), side,
                                    row.getTransactionDate(), row.getEntryNumber(), row.getEntryType(),
                                    row.getCounterpartAccount(), row.getSubledgerName(), row.getSummary(),
                                    row.getDebit(), row.getCredit(), row.getBalance(), row.getSourceType(), row.getSourceId()});
                        }
                    }
                });
    }

    private void writeSubledgers(Contents contents, Long entityId, LocalDate from, LocalDate to) throws IOException {
        for (String[] kind : SUBLEDGERS) {
            SubledgerResponse ledger = bookService.getSubledger(entityId, kind[0], from, to, null);
            contents.csv("books/subledger_" + kind[1] + ".csv", kind[2],
                    List.of("科目コード", "科目名", "相手", "取引日", "仕訳番号", "仕訳種別", "摘要", "行摘要", "数量", "単価",
                            "借方", "貸方", "残高", "税区分コード", "税額", "登録番号", "元データの種類", "元データID"), csv -> {
                        for (SubledgerGroup group : ledger.getGroups()) {
                            csv.accept(new Object[]{group.getAccountCode(), group.getAccountName(), group.getPartnerName(),
                                    from, "", "", "前から繰越", "", "", "", "", "", group.getOpeningBalance(),
                                    "", "", "", "", ""});
                            for (SubledgerRow row : group.getRows()) {
                                csv.accept(new Object[]{group.getAccountCode(), group.getAccountName(), group.getPartnerName(),
                                        row.getTransactionDate(), row.getEntryNumber(), row.getEntryType(), row.getSummary(),
                                        row.getDescription(), row.getQuantity(), row.getUnitPrice(), row.getDebit(),
                                        row.getCredit(), row.getBalance(), row.getTaxCode(), row.getTaxAmount(),
                                        row.getCounterpartyRegNo(), row.getSourceType(), row.getSourceId()});
                            }
                        }
                    });
        }
    }

    private void writeTrialBalance(Contents contents, TrialBalanceResponse trial) throws IOException {
        contents.csv("books/trial_balance.csv", "合計残高試算表（損益振替を除く。画面の試算表と同じ）",
                List.of("科目コード", "科目名", "区分", "期首借方", "期首貸方", "発生借方", "発生貸方", "期末借方", "期末貸方"),
                csv -> {
                    for (TrialBalanceRow row : trial.getRows()) {
                        csv.accept(new Object[]{row.getAccountCode(), row.getAccountName(), row.getCategory(),
                                row.getOpeningDebit(), row.getOpeningCredit(), row.getPeriodDebit(),
                                row.getPeriodCredit(), row.getClosingDebit(), row.getClosingCredit()});
                    }
                    csv.accept(new Object[]{"合計", "", "", trial.getSumOpeningDebit(), trial.getSumOpeningCredit(),
                            trial.getSumPeriodDebit(), trial.getSumPeriodCredit(), trial.getSumClosingDebit(),
                            trial.getSumClosingCredit()});
                });
    }

    /** 範囲にかかる期ごとに、保存した最新の決算書を出す。まだ無い期は注記だけ残す。 */
    private List<String> writeStatements(Contents contents, String tenantId, Long entityId, LocalDate from, LocalDate to)
            throws IOException {
        List<String> notes = new ArrayList<>();
        List<GlPeriod> periods = periodMapper.selectList(new LambdaQueryWrapper<GlPeriod>()
                .eq(GlPeriod::getTenantId, tenantId)
                .eq(GlPeriod::getLegalEntityId, entityId)
                .le(GlPeriod::getStartDate, to)
                .ge(GlPeriod::getEndDate, from)
                .orderByAsc(GlPeriod::getStartDate));
        for (GlPeriod period : periods) {
            List<StatementVersionView> versions = yearEndService.listStatementVersions(entityId, period.getId());
            if (versions.isEmpty()) {
                notes.add("第" + period.getPeriodNumber() + "期（" + period.getStartDate() + "〜" + period.getEndDate()
                        + "）は、決算書をまだ保存していないため入っていません。");
                continue;
            }
            Long statementId = versions.get(0).getId();
            String base = "statements/period_" + period.getPeriodNumber();
            contents.file(base + "_statements.csv", "決算書（保存した最新の版）",
                    out -> yearEndService.writeStatementsCsv(entityId, period.getId(), statementId, "utf8bom", out));
            byte[] pdf = yearEndService.buildStatementsPdf(entityId, period.getId(), statementId);
            contents.file(base + "_statements.pdf", "決算書（保存した最新の版）", out -> out.write(pdf));
        }
        return notes;
    }

    private void writeDataset(Contents contents, GlAuditExportDataset dataset, String tenantId, Long entityId,
                              LocalDate from, LocalDate to) throws IOException {
        contents.csv(dataset.fileName(), dataset.title(),
                dataset.columns().stream().map(GlAuditExportDataset.Column::header).toList(), csv -> {
                    long afterId = 0;
                    List<Map<String, Object>> page;
                    do {
                        page = exportMapper.selectDatasetPage(dataset, tenantId, entityId, from, to, afterId, PAGE_SIZE);
                        for (Map<String, Object> row : page) {
                            csv.accept(dataset.columns().stream().map(c -> value(row, c.alias())).toArray());
                            afterId = ((Number) value(row, "row_id")).longValue();
                        }
                    } while (page.size() == PAGE_SIZE);
                });
    }

    private void writeColumns(Contents contents) throws IOException {
        List<String[]> rows = new ArrayList<>(contents.columns);
        for (String[] column : new String[][]{
                {"仕訳番号", "会計期間ごとの連番。欠番は無い"}, {"取引日", ""}, {"入力時刻", "確定した日時"},
                {"仕訳種別", "OPENING=開始残高、CLOSING_ADJ=決算整理、CARRY_FORWARD=損益振替、REVERSAL=取消。その他は通常の仕訳"},
                {"行番号", "仕訳の中の行"}, {"借貸", ""}, {"科目コード", ""}, {"科目名", "入力した時点の名前"},
                {"補助区分", "補助名が何の名前か（顧客・BP・口座など）"}, {"補助名", "取引先の名前（入力した時点）"},
                {"金額", "円"}, {"税区分コード", ""}, {"税区分名", ""}, {"税率", "%"},
                {"控除割合", "仕入税額控除に使える割合（%）"}, {"税額", "円"},
                {"相手方登録番号", "適格請求書発行事業者の登録番号（入力した時点）"}, {"摘要", ""}, {"行摘要", ""},
                {"元仕訳番号", "取消・訂正の元の仕訳。期をまたぐときは journal_links.csv の期番号も見る"},
                {"遅入力印", "業務処理の通常の期間を過ぎて入力した"}, {"前月分印", "前の月の分を後から入力した"},
                {"入力者", ""}, {"確定者", ""}, {"理由", "取消・訂正・遅い入力の理由"}}) {
            rows.add(new String[]{JOURNAL, column[0], column[1]});
        }
        contents.csv("columns.csv", "各CSVの列の説明", List.of("ファイル", "列", "説明"),
                csv -> rows.forEach(csv::accept));
    }

    private void writeReadme(Contents contents, Long entityId, LocalDate from, LocalDate to, JournalTotals totals,
                             TrialBalanceResponse trial, BigDecimal carryForward, List<String> notes) throws IOException {
        String entityName = scopeService.allowedLegalEntities().stream()
                .filter(e -> entityId.equals(e.legalEntityId()))
                .map(GlScopeService.LegalEntityOption::name).findFirst().orElse("法人 #" + entityId);
        StringBuilder text = new StringBuilder(CsvUtils.UTF8_BOM)
                .append("会計帳簿の出力\r\n\r\n")
                .append("法人: ").append(entityName).append("\r\n")
                .append("取引日: ").append(from).append(" 〜 ").append(to).append("\r\n")
                .append("出力日時: ").append(LocalDateTime.now(clock).format(TIMESTAMP)).append("\r\n")
                .append("出力した人: ").append(scopeService.currentUserName()).append("\r\n")
                .append("同梱した書類の版: ").append(GlAccountingDocumentService.BUNDLE_VERSION).append("\r\n\r\n")
                .append("仕訳の件数: ").append(totals.entryCount()).append("\r\n")
                .append("仕訳明細の行数: ").append(totals.lineCount()).append("\r\n")
                .append("仕訳帳の借方合計: ").append(totals.debit().toPlainString()).append("\r\n")
                .append("仕訳帳の貸方合計: ").append(totals.credit().toPlainString()).append("\r\n")
                .append("うち損益振替（試算表に入らない分）: ").append(carryForward.toPlainString()).append("\r\n")
                .append("試算表の発生借方合計: ").append(trial.getSumPeriodDebit().toPlainString()).append("\r\n\r\n")
                .append("元帳の追い方\r\n")
                .append("1. journal/journal.csv を科目コードで絞り、取引日・仕訳番号の順に並べると総勘定元帳になります。\r\n")
                .append("   books/general_ledger.csv は、それに繰越と残高を付けたものです。\r\n")
                .append("   仕訳番号は期ごとの連番です。2つ以上の期を出したときは、取引日が入る期（masters/periods.csv）と組にして見ます。\r\n")
                .append("2. journal/journal_links.csv で、仕訳番号から元の請求・支払・経費の行（business/）をたどれます。\r\n")
                .append("3. 列の意味は columns.csv にあります。文字コードはUTF-8（BOM付き）です。\r\n");
        if (!notes.isEmpty()) {
            text.append("\r\n注記\r\n");
            notes.forEach(note -> text.append("・").append(note).append("\r\n"));
        }
        text.append("\r\nファイルの一覧（ファイル / 内容 / 行数）\r\n");
        contents.files.forEach(line -> text.append(line).append("\r\n"));
        contents.file("README.txt", "", out -> out.write(text.toString().getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * 仕訳帳のCSVを先頭から1文字ずつ読み、行数・仕訳の件数・借方と貸方の合計を数える。
     * 仕訳は取引日・仕訳番号の順に並ぶため、期番号が無くても、取引日と仕訳番号の組で1件と分かる。
     */
    static JournalTotals readJournal(InputStream in) throws IOException {
        Reader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        long[] counts = new long[2];
        BigDecimal[] sums = {BigDecimal.ZERO, BigDecimal.ZERO};
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        String previous = null;
        boolean quoted = false;
        boolean header = true;
        for (int c = reader.read(); c >= 0; c = reader.read()) {
            if (c == '"') {
                // 引用符の中の "" は、閉じてすぐ開くため、引用の状態はそのまま続く（文字の " は数えるのに使わない）。
                quoted = !quoted;
            } else if (quoted || (c != ',' && c != '\n' && c != '\r')) {
                field.append((char) c);
            } else if (c != '\r') {
                row.add(field.toString());
                field.setLength(0);
                if (c == '\n') {
                    if (!header) {
                        String key = row.get(1) + "/" + row.get(0);
                        counts[0] += key.equals(previous) ? 0 : 1;
                        counts[1]++;
                        previous = key;
                        int side = "借方".equals(row.get(5)) ? 0 : 1;
                        sums[side] = sums[side].add(new BigDecimal(row.get(10)));
                    }
                    header = false;
                    row.clear();
                }
            }
        }
        return new JournalTotals(counts[0], counts[1], sums[0], sums[1]);
    }

    private static Object value(Map<String, Object> row, String key) {
        if (row == null) {
            return null;
        }
        Object value = row.get(key);
        return value != null ? value : row.get(key.toUpperCase(java.util.Locale.ROOT));
    }

    private static BigDecimal decimal(Object value) {
        return value == null ? BigDecimal.ZERO : new BigDecimal(value.toString());
    }

    private static String text(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof BigDecimal number) {
            return number.toPlainString();
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toLocalDateTime().format(TIMESTAMP);
        }
        if (value instanceof LocalDateTime time) {
            return time.format(TIMESTAMP);
        }
        if (value instanceof Boolean flag) {
            return flag ? "1" : "0";
        }
        return value.toString();
    }

    @FunctionalInterface
    private interface Body {
        void write(OutputStream out) throws IOException;
    }

    /** ZIPへ書いたfileの一覧と列を覚え、README と columns.csv に使う。 */
    private static final class Contents {
        private final ZipOutputStream zip;
        private final List<String> files = new ArrayList<>();
        private final Set<String> names = new LinkedHashSet<>();
        private final List<String[]> columns = new ArrayList<>();

        private Contents(ZipOutputStream zip) {
            this.zip = zip;
        }

        private void file(String name, String title, Body body) throws IOException {
            write(name, body);
            files.add(name + " / " + title);
        }

        private void csv(String name, String title, List<String> headers, Consumer<Consumer<Object[]>> rows)
                throws IOException {
            long[] count = new long[1];
            write(name, out -> {
                Writer writer = new OutputStreamWriter(out, StandardCharsets.UTF_8);
                writer.write(CsvUtils.UTF8_BOM);
                CsvUtils.appendLine(writer, headers.toArray(String[]::new));
                try {
                    rows.accept(row -> {
                        String[] fields = new String[row.length];
                        for (int i = 0; i < row.length; i++) {
                            fields[i] = text(row[i]);
                        }
                        try {
                            CsvUtils.appendLine(writer, fields);
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                        count[0]++;
                    });
                } catch (java.io.UncheckedIOException e) {
                    throw e.getCause();
                }
                writer.flush();
            });
            files.add(name + " / " + title + " / " + count[0] + "行");
            for (String header : headers) {
                columns.add(new String[]{name, header, descriptionOf(name, header)});
            }
        }

        private void write(String name, Body body) throws IOException {
            if (!names.add(name)) {
                throw new IllegalStateException("ZIPの中の名前が重なっています: " + name);
            }
            zip.putNextEntry(new ZipEntry(name));
            // 帳簿の出力処理がstreamを閉じても、ZIPは続けて書けるようにする。
            body.write(new FilterOutputStream(zip) {
                @Override
                public void write(byte[] bytes, int offset, int length) throws IOException {
                    out.write(bytes, offset, length);
                }

                @Override
                public void close() throws IOException {
                    flush();
                }
            });
            zip.closeEntry();
        }

        private static String descriptionOf(String file, String header) {
            for (GlAuditExportDataset dataset : GlAuditExportDataset.values()) {
                if (dataset.fileName().equals(file)) {
                    return dataset.columns().stream().filter(c -> c.header().equals(header))
                            .map(GlAuditExportDataset.Column::description).findFirst().orElse("");
                }
            }
            return "";
        }
    }
}
