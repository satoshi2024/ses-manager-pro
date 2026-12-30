package com.ses.service.gl;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 会計の元になる表の行を消す所を全て台帳に載せる（AC-15 #1579。{@code PrivacyHoldPathGuardTest} と同じ考え方）。
 *
 * <p>確定した請求・入金・BP支払・経費・仕訳の行は、画面・API・定時の処理のどこからも消せない。新しく消す所を足すと
 * 失敗するので、確定の前の行だけを消すことを確かめ、理由を書いて {@link #ALLOWED} に足すこと。</p>
 */
class AccountingRowDeletionGuardTest {

    private static final Path MAIN = Path.of("src/main/java");

    /** 会計の元になる業務の表と、そのmapper。{@code com.ses.mapper.gl} のmapperは全て対象に加える。 */
    private static final Map<String, String> BUSINESS_TABLES = Map.of(
            "InvoiceMapper", "t_invoice",
            "InvoiceItemMapper", "t_invoice_item",
            "InvoicePaymentMapper", "t_invoice_payment",
            "BpPaymentMapper", "t_bp_payment",
            "ExpenseRequestMapper", "t_expense_request",
            "BankDepositMapper", "t_bank_deposit",
            "WorkRecordMapper", "t_work_record");

    /** 「file: 呼出し」→ 消してよい理由。回数が変わっても失敗する。 */
    private static final Map<String, String> ALLOWED = Map.ofEntries(
            Map.entry("BpPaymentApiController: bpPaymentService.deleteLayer x1",
                    "画面の削除。支払済・子の層・仕訳のある行はserviceが拒否する"),
            Map.entry("BpPaymentServiceImpl: bpPaymentMapper.deleteById x1",
                    "deleteLayer。支払済・締め済みを拒否し、GlSourceDeletionGuard を通す"),
            Map.entry("ExpenseRequestServiceImpl: expenseRequestMapper.deleteById x1",
                    "deleteDraft。承認前だけ。GlSourceDeletionGuard を通す"),
            Map.entry("GlBankStatementServiceImpl: bankDepositMapper.delete x1",
                    "未消込のCSV入金候補だけ。元の銀行明細は残る"),
            Map.entry("GlBankStatementServiceImpl: linkMapper.delete x2",
                    "銀行明細の対応づけの解除。明細と仕訳は残る"),
            Map.entry("GlBankStatementServiceImpl: ruleMapper.deleteById x1",
                    "対応づけの規則。帳簿ではない"),
            Map.entry("GlBankStatementUnlinkService: linkMapper.delete x1",
                    "業務の取消に伴う対応づけの解除。明細と仕訳は残る"),
            Map.entry("GlEntryServiceImpl: draftLineMapper.delete x1",
                    "確定の前の下書きの明細の入れ替え"),
            Map.entry("GlEtaxDetailService: rowMapper.deleteById x1",
                    "内訳明細書に人が入れた補いの値（論理削除）。帳簿ではない"),
            Map.entry("GlFixedAssetServiceImpl: assetMapper.deleteById x1",
                    "償却・除却の記録が無い資産だけ（論理削除）。マスタ履歴に残る"),
            Map.entry("GlFixedAssetServiceImpl: deferralLineMapper.delete x1",
                    "確定した仕訳が無い前払・繰延の予定の行"),
            Map.entry("GlFixedAssetServiceImpl: deferralMapper.deleteById x1",
                    "確定した仕訳が無い前払・繰延の予定"),
            Map.entry("GlFoundationServiceImpl: accountMapper.deleteById x1",
                    "仕訳にも下書きにも使っていない科目だけ。マスタ履歴に残る"),
            Map.entry("GlFreeeComparisonServiceImpl: mappingMapper.deleteById x1",
                    "freeeとの比較の対応表。帳簿ではない"),
            Map.entry("InvoiceApiController: invoiceService.deleteManualItem x1",
                    "未送付の請求書の手入力行だけ。serviceが拒否する"),
            Map.entry("InvoiceApiController: invoiceService.deletePayment x1",
                    "名前は削除だが、入金行を消さず取消の印を付ける"),
            Map.entry("InvoiceServiceImpl: invoiceItemMapper.delete x1",
                    "voidInvoice。未送付だけ。続く removeById が仕訳のある請求書を拒否し全体を戻す"),
            Map.entry("InvoiceServiceImpl: invoiceItemMapper.deleteById x1",
                    "deleteManualItem。未送付だけ。GlSourceDeletionGuard を通す"),
            Map.entry("InvoiceServiceImpl: super.removeById x1",
                    "GlSourceDeletionGuard を通した後"),
            Map.entry("InvoiceServiceImpl: this.removeById x1",
                    "voidInvoice。上の removeById を通る"),
            Map.entry("MyExpenseApiController: expenseRequestService.deleteDraft x1",
                    "本人の画面の削除。承認前だけ"),
            Map.entry("MyTimesheetApiController: workRecordService.deleteDaily x1",
                    "勤怠の日ごとの行。確定後は変えられない"),
            Map.entry("PwaMutationApiController: workRecordService.deleteDaily x1",
                    "勤怠の日ごとの行。確定後は変えられない"),
            Map.entry("WorkRecordServiceImpl: bpPaymentMapper.delete x1",
                    "稼働の確定の取消。未払だけ。同じ処理で取消の仕訳を依頼する"));

    @Test
    void 会計の表の行を消す所は台帳にあるものだけ() throws IOException {
        Set<String> glTables = new java.util.TreeSet<>(BUSINESS_TABLES.values());
        Set<String> mappers = new java.util.TreeSet<>(BUSINESS_TABLES.keySet());
        try (Stream<Path> files = Files.list(MAIN.resolve("com/ses/mapper/gl"))) {
            files.map(p -> p.getFileName().toString().replace(".java", ""))
                    .filter(n -> n.endsWith("Mapper")).forEach(mappers::add);
        }
        try (Stream<Path> files = Files.list(MAIN.resolve("com/ses/entity/gl"))) {
            for (Path file : files.toList()) {
                Matcher table = Pattern.compile("@TableName\\(\"(\\w+)\"\\)").matcher(read(file));
                if (table.find()) {
                    glTables.add(table.group(1));
                }
            }
        }
        assertThat(mappers).contains("GlEntryMapper", "GlAuditExportMapper", "BankStatementLineMapper");
        assertThat(glTables).contains("t_gl_entry", "t_gl_audit_export", "t_fixed_asset");

        String mapperNames = String.join("|", mappers);
        Pattern field = Pattern.compile("\\b(?:" + mapperNames + ")\\s+(\\w+)\\s*[;,)=]");
        Pattern service = Pattern.compile("extends\\s+ServiceImpl<\\s*(?:" + mapperNames + ")\\b");
        Pattern sql = Pattern.compile("(?i)DELETE\\s+(?:\\w+\\s+)?FROM\\s+(" + String.join("|", glTables) + ")\\b");

        Map<String, Integer> found = new TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = read(file).replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
                String name = file.getFileName().toString().replace(".java", "");
                List<String> receivers = new ArrayList<>();
                Matcher fields = field.matcher(source);
                while (fields.find()) {
                    receivers.add(fields.group(1));
                }
                if (service.matcher(source).find()) {
                    receivers.addAll(List.of("baseMapper", "super", "this", "getBaseMapper\\(\\)"));
                }
                if (name.endsWith("Controller") || name.endsWith("Job") || name.endsWith("Scheduler")
                        || name.endsWith("Impl")) {
                    receivers.addAll(List.of("invoiceService", "expenseRequestService", "bpPaymentService", "workRecordService"));
                }
                if (!receivers.isEmpty()) {
                    count(found, name, Pattern.compile("\\b(" + String.join("|", new java.util.TreeSet<>(receivers))
                            + ")\\s*\\.\\s*((?:delete|remove|purge)\\w*)\\s*\\("), source, ".");
                }
                count(found, name, sql, source.replaceAll("\"\\s*\\+\\s*\"", ""), null);
            }
        }
        assertThat(found.entrySet().stream().map(e -> e.getKey() + " x" + e.getValue()).toList())
                .as("確定した会計の行を消さないことを確かめてから台帳に足すこと")
                .containsExactlyInAnyOrderElementsOf(ALLOWED.keySet());
        assertThat(ALLOWED.values()).allSatisfy(reason -> assertThat(reason).isNotBlank());
    }

    private static void count(Map<String, Integer> found, String file, Pattern pattern, String source, String joiner) {
        Matcher matcher = pattern.matcher(source);
        while (matcher.find()) {
            String call = joiner == null ? "DELETE FROM " + matcher.group(1) : matcher.group(1) + joiner + matcher.group(2);
            found.merge(file + ": " + call, 1, Integer::sum);
        }
    }

    private static String read(Path path) throws IOException {
        return Files.readString(path, StandardCharsets.UTF_8);
    }
}
