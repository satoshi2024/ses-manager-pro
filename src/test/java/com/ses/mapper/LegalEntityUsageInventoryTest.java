package com.ses.mapper;

import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-UI-B P2-3: 全ての組織へ別の番号を付け替える前に「別の番号の記録」を数える表の取りこぼしを防ぐ。
 *
 * <p>migration（{@code V*.sql}）を走査して {@code legal_entity_id}・{@code owner_company_id} の列（接頭辞の付いたものを含む）を持つ表を
 * 列挙し、{@code LegalEntityUsageMapper#countOtherLegalEntity} が数える表と突き合わせる。数えない表は理由つきで {@link #EXCLUDED} に書く。
 * 番号の列を持つ表を migration で足した時は、数えるか、数えない理由を書く。</p>
 */
class LegalEntityUsageInventoryTest {

    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migration");

    /** 数えない表と理由。 */
    private static final Map<String, String> EXCLUDED = Map.ofEntries(
            Map.entry("m_organization_unit", "付け替えの対象そのもの"),
            Map.entry("m_cost_center", "付け替えの対象そのもの（組織と同じ transaction で変える）"),
            Map.entry("m_integration_connection_backup_v106_1", "V106_1 の移行の時の控え。どの照会も読まない"),
            Map.entry("t_legal_entity_backfill_audit", "V158 の番号の補完の記録。業務の照会は読まない（前後の番号の事実を残すだけ）"),
            Map.entry("t_nf09_scope_repair_queue", "V182 の修復の候補（candidate_*）。記録の番号ではない"),
            Map.entry("t_digital_invoice_event", "親の t_digital_invoice を数える（同じ番号を写した履歴）"),
            Map.entry("t_api_read_snapshot", "外部 API の頁送りの短命な写し（期限で消える）。元の記録を数える"),
            Map.entry("t_bp_order_number_sequence", "BP注文書番号の発行法人×年連番の採番状態（tenant×法人×年）で業務記録ではない。"
                    + "法人未設定は legal_entity_id=0 の sentinel のため数えると付け替えが永久に止まる。"
                    + "元の注文書 t_bp_order を数え、付け替え後は ensureRow が既存番号の最大へ追随して衝突しない"),
            Map.entry("m_gl_master_history", "親マスタ（m_gl_setting / t_gl_period / m_gl_account / m_customer / t_issuer_profile など）を数える追記専用履歴"),
            Map.entry("t_gl_period_sequence", "仕訳番号の採番カウンタ。親の t_gl_period を数える"),
            Map.entry("t_gl_active_source_entry", "今の自動仕訳への一意キー。親の t_gl_entry を数える"),
            Map.entry("t_gl_direct_post_request", "即時確定の依頼番号。親の t_gl_entry を数える"),
            Map.entry("t_gl_period_event", "親の t_gl_period / t_gl_period_month を数える追記専用履歴"),
            Map.entry("t_gl_recurring_draft_log", "毎月下書き生成の重複防止記録。親の t_gl_draft / m_gl_template を数える"),
            Map.entry("t_gl_switch_event", "親の t_gl_ledger_switch / t_gl_switch_check を数える追記専用履歴"),
            Map.entry("t_attendance_sync_run", "外部勤怠同期の実行履歴。元の勤怠（t_attendance_month 等）と要員を別に数える。"
                    + "消えない履歴を数えると法人の付け替えが永久に止まる"),
            Map.entry("t_attendance_sync_person", "外部勤怠同期の人ごと結果（実行履歴）。元の勤怠と要員を別に数え、"
                    + "次回同期で法人の番号を書き換える。消えない履歴を数えると付け替えが永久に止まる"));

    private static final String COLUMN_NAME = "`?(\\w*legal_entity_id|owner_company_id)`?";
    private static final Pattern CREATE = Pattern.compile("(?i)CREATE TABLE\\s+(?:IF NOT EXISTS\\s+)?`?(\\w+)`?\\s*\\(");
    private static final Pattern ALTER = Pattern.compile("(?is)ALTER TABLE\\s+`?(\\w+)`?\\s+(.*?);");
    /** 表の本体の1項目の先頭が列の名前で、型（どの型でも）が続く。索引・制約は先頭の語が違うため拾わない。 */
    private static final Pattern COLUMN = Pattern.compile("(?i)^\\s*" + COLUMN_NAME + "\\s+[a-z]");
    /** {@code ADD [COLUMN] 列 型}（括弧で囲んだ複数列は項目ごとに見る）、{@code CHANGE [COLUMN] 前 後 型}。 */
    private static final Pattern ADD_COLUMN = Pattern.compile("(?i)\\bADD\\s+(?:COLUMN\\s+)?" + COLUMN_NAME + "\\s+[a-z]");
    private static final Pattern ADD_COLUMNS = Pattern.compile("(?i)\\bADD\\s+(?:COLUMN\\s+)?\\(");
    private static final Pattern CHANGE_COLUMN = Pattern.compile("(?i)\\bCHANGE\\s+(?:COLUMN\\s+)?`?\\w+`?\\s+" + COLUMN_NAME + "\\s+[a-z]");
    private static final Pattern RENAME_COLUMN = Pattern.compile("(?i)\\bRENAME\\s+COLUMN\\s+`?\\w+`?\\s+TO\\s+" + COLUMN_NAME);

    @Test
    void 法人の番号の列を持つ表は数えるか理由つきで除く() throws IOException {
        Map<String, Set<String>> columns = columnsByTable();
        assertThat(columns.keySet()).as("走査が空振りしていない").contains("m_customer", "t_engineer", "t_document",
                "t_import_job", "m_asset", "t_ai_recommendation_run", "m_retention_policy", "m_organization_unit");
        Set<String> counted = countedTables();

        Set<String> missing = new TreeSet<>(columns.keySet());
        missing.removeAll(counted);
        missing.removeAll(EXCLUDED.keySet());
        assertThat(missing).as("countOtherLegalEntity が数えず、除く理由も無い表: " + missing).isEmpty();
    }

    @Test
    void 数える表と除く表は実在の列だけで重ならない() throws IOException {
        Map<String, Set<String>> columns = columnsByTable();
        Set<String> counted = countedTables();

        assertThat(columns.keySet()).containsAll(counted).containsAll(EXCLUDED.keySet());
        assertThat(EXCLUDED.keySet()).doesNotContainAnyElementsOf(counted);
        EXCLUDED.forEach((table, reason) -> assertThat(reason).as(table).isNotBlank());
    }

    /**
     * 数える区分には割当ての画面の表示名がある。表示名の無い区分は「その他」と表示され、どの記録が付け替えを
     * 止めているのか分からなくなる（LABOR・BP_ORDER が実際に漏れていた）。区分を足した時は
     * {@code organization.js} の {@code recordCategoryLabel} と4言語の messages に表示名を足す。
     */
    @Test
    void 数える区分は全て表示名を持つ() throws IOException {
        Set<String> categories = new TreeSet<>();
        categories.addAll(categoriesOf("countOtherLegalEntity"));
        categories.addAll(categoriesOf("countWithoutLegalEntity"));
        assertThat(categories).as("走査が空振りしていない").contains("CUSTOMER", "BP_ORDER", "LABOR");

        String js = Files.readString(Path.of(
                "src/main/resources/static/js/modules/organization.js"), StandardCharsets.UTF_8);
        Map<String, String> labelKeys = new TreeMap<>();
        Matcher label = Pattern.compile("(?m)^\\s*([A-Z_]+):\\s*'(organization\\.legalEntity\\.record\\.[^']+)'")
                .matcher(js);
        while (label.find()) {
            labelKeys.put(label.group(1), label.group(2));
        }
        assertThat(labelKeys.keySet()).as("表示名の無い区分・数えない区分の表示名").isEqualTo(categories);

        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties")) {
            java.util.Properties messages = new java.util.Properties();
            try (var reader = Files.newBufferedReader(
                    Path.of("src/main/resources", bundle), StandardCharsets.UTF_8)) {
                messages.load(reader);
            }
            labelKeys.forEach((category, key) -> assertThat(messages.getProperty(key))
                    .as(bundle + " の " + category + "（" + key + "）").isNotBlank());
        }
    }

    /** mapper の SQL が返す区分（{@code SELECT '区分' [AS category],} の形だけを拾う）。 */
    private static Set<String> categoriesOf(String mapperMethod) {
        String sql = Stream.of(LegalEntityUsageMapper.class.getMethods())
                .filter(method -> method.getName().equals(mapperMethod))
                .map(method -> String.join(" ", method.getAnnotation(Select.class).value()))
                .findFirst().orElseThrow();
        Set<String> categories = new TreeSet<>();
        Matcher select = Pattern.compile("SELECT '([A-Z_]+)'(?: AS category)?,").matcher(sql);
        while (select.find()) {
            categories.add(select.group(1));
        }
        return categories;
    }

    /** P3-2: 番号の無い記録の案内は、外部連携の開放の条件（LegalEntityReadinessService）が見る表を全て数える。 */
    @Test
    void 番号の無い記録の案内は開放の条件が見る表を全て数える() throws IOException {
        String readiness = Files.readString(Path.of(
                "src/main/java/com/ses/service/security/LegalEntityReadinessService.java"), StandardCharsets.UTF_8);
        Set<String> required = new TreeSet<>();
        Matcher matcher = Pattern.compile("FROM (\\w+) WHERE deleted_flag = 0 AND legal_entity_id IS NULL").matcher(readiness);
        while (matcher.find()) {
            required.add(matcher.group(1));
        }
        assertThat(required).as("走査が空振りしていない").contains("m_customer", "t_lead", "t_bp_availability_ingestion");

        assertThat(tablesOf("countWithoutLegalEntity")).containsAll(required);
    }

    /** 走査の規則の mutation: 書き方を変えた DDL でも列を拾い、comment と写しの列名は拾わない。 */
    @Test
    void 走査の規則は書き方の違うDDLを拾う() {
        Map<String, Set<String>> columns = new TreeMap<>();
        scan("""
                -- CREATE TABLE t_comment (legal_entity_id BIGINT);
                CREATE TABLE t_a (
                  id BIGINT,
                  `legal_entity_id` BIGINT NULL
                );
                create table if not exists `t_b` (
                  id BIGINT,
                  owner_company_id BIGINT COMMENT '所有法人ID (m_organization_unit.legal_entity_id)'
                );
                ALTER TABLE t_c
                  ADD COLUMN tenant_id VARCHAR(100) NULL,
                  ADD COLUMN legal_entity_id BIGINT NULL;
                CREATE TABLE t_d (id BIGINT, note VARCHAR(10) COMMENT 'legal_entity_id INT は, owner_company_id INT も持たない',
                  KEY idx_d (id, note));
                ALTER TABLE t_e ADD legal_entity_id BIGINT NULL;
                ALTER TABLE t_f ADD COLUMN id BIGINT, ADD `candidate_legal_entity_id` INT UNSIGNED NULL;
                CREATE TABLE t_g (id BIGINT, legal_entity_id INT NOT NULL, KEY idx_g (id, legal_entity_id));
                CREATE TABLE t_h (legal_entity_id CHAR(36) NULL, id BIGINT);
                ALTER TABLE t_i ADD COLUMN (tenant_id VARCHAR(100), owner_company_id DECIMAL(10,0) NULL);
                ALTER TABLE t_j CHANGE COLUMN company_id legal_entity_id BIGINT NULL;
                ALTER TABLE t_k RENAME COLUMN company_id TO legal_entity_id;
                SET @sql = IF(@missing, 'ALTER TABLE t_l ADD COLUMN legal_entity_id BIGINT NULL AFTER id', 'SELECT 1');
                ALTER TABLE t_m ADD INDEX idx_m (id, legal_entity_id), ADD COLUMN note VARCHAR(10);
                CREATE TABLE t_n (id BIGINT, note VARCHAR(10), INDEX idx_n (note, legal_entity_id DESC));
                /* CREATE TABLE t_o (legal_entity_id BIGINT); */
                CREATE TABLE IF NOT EXISTS t_p (
                  id BIGINT, legal_entity_id SMALLINT
                );
                """, columns);
        assertThat(columns.keySet()).containsExactlyInAnyOrder("t_a", "t_b", "t_c", "t_e", "t_f", "t_g", "t_h", "t_i", "t_j",
                "t_k", "t_l", "t_p");
    }

    private static Map<String, Set<String>> columnsByTable() throws IOException {
        Map<String, Set<String>> columns = new TreeMap<>();
        List<Path> files;
        try (Stream<Path> stream = Files.list(MIGRATIONS)) {
            files = stream.filter(path -> path.getFileName().toString().matches("V.*\\.sql")).sorted().toList();
        }
        assertThat(files.size()).isGreaterThan(150);
        for (Path file : files) {
            scan(Files.readString(file, StandardCharsets.UTF_8), columns);
        }
        return columns;
    }

    private static void scan(String raw, Map<String, Set<String>> columns) {
        String sql = raw.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)--.*$", "");
        Matcher create = CREATE.matcher(sql);
        while (create.find()) {
            for (String item : items(body(sql, create.end()))) {
                add(COLUMN.matcher(item), create.group(1), columns);
            }
        }
        // 動的な DDL（文字列の中の ALTER TABLE）も拾うため、ALTER は文字列を除かずに見る。
        Matcher alter = ALTER.matcher(sql);
        while (alter.find()) {
            String change = alter.group(2);
            for (Pattern pattern : List.of(ADD_COLUMN, CHANGE_COLUMN, RENAME_COLUMN)) {
                add(pattern.matcher(change), alter.group(1), columns);
            }
            Matcher several = ADD_COLUMNS.matcher(change);
            while (several.find()) {
                for (String item : items(body(change, several.end()))) {
                    add(COLUMN.matcher(item), alter.group(1), columns);
                }
            }
        }
    }

    /** 開き括弧の直後から、対応する閉じ括弧の手前まで（文字列の中の括弧は数えない）。 */
    private static String body(String sql, int start) {
        int depth = 1;
        boolean quoted = false;
        for (int i = start; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'') {
                quoted = !quoted;
            } else if (!quoted && c == '(') {
                depth++;
            } else if (!quoted && c == ')' && --depth == 0) {
                return sql.substring(start, i);
            }
        }
        return sql.substring(start);
    }

    /** 最も外側のコンマで分けた項目（文字列と括弧の中のコンマでは分けない）。 */
    private static List<String> items(String body) {
        List<String> items = new java.util.ArrayList<>();
        int depth = 0;
        boolean quoted = false;
        int start = 0;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '\'') {
                quoted = !quoted;
            } else if (!quoted && c == '(') {
                depth++;
            } else if (!quoted && c == ')') {
                depth--;
            } else if (!quoted && c == ',' && depth == 0) {
                items.add(body.substring(start, i));
                start = i + 1;
            }
        }
        items.add(body.substring(start));
        return items;
    }

    private static void add(Matcher column, String table, Map<String, Set<String>> columns) {
        while (column.find()) {
            columns.computeIfAbsent(table.toLowerCase(Locale.ROOT), key -> new TreeSet<>())
                    .add(column.group(1).toLowerCase(Locale.ROOT));
        }
    }

    private static Set<String> countedTables() {
        return tablesOf("countOtherLegalEntity");
    }

    /** mapper の SQL の FROM の表。 */
    private static Set<String> tablesOf(String mapperMethod) {
        String sql = Stream.of(LegalEntityUsageMapper.class.getMethods())
                .filter(method -> method.getName().equals(mapperMethod))
                .map(method -> String.join(" ", method.getAnnotation(Select.class).value()))
                .findFirst().orElseThrow();
        Set<String> tables = new TreeSet<>();
        Matcher from = Pattern.compile("(?i)\\bFROM\\s+(\\w+)").matcher(sql);
        while (from.find()) {
            tables.add(from.group(1).toLowerCase(Locale.ROOT));
        }
        return tables;
    }
}
