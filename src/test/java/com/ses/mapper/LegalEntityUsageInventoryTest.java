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
    private static final Map<String, String> EXCLUDED = Map.of(
            "m_organization_unit", "付け替えの対象そのもの",
            "m_cost_center", "付け替えの対象そのもの（組織と同じ transaction で変える）",
            "m_integration_connection_backup_v106_1", "V106_1 の移行の時の控え。どの照会も読まない",
            "t_legal_entity_backfill_audit", "V158 の番号の補完の記録。業務の照会は読まない（前後の番号の事実を残すだけ）",
            "t_nf09_scope_repair_queue", "V182 の修復の候補（candidate_*）。記録の番号ではない",
            "t_digital_invoice_event", "親の t_digital_invoice を数える（同じ番号を写した履歴）",
            "t_api_read_snapshot", "外部 API の頁送りの短命な写し（期限で消える）。元の記録を数える");

    private static final Pattern CREATE = Pattern.compile("(?i)CREATE TABLE\\s+(?:IF NOT EXISTS\\s+)?`?(\\w+)`?\\s*\\(");
    private static final Pattern ALTER = Pattern.compile("(?is)ALTER TABLE\\s+`?(\\w+)`?\\s+(.*?);");
    private static final Pattern COLUMN = Pattern.compile("(?im)^\\s*`?(\\w*legal_entity_id|owner_company_id)`?\\s+(?:BIGINT|VARCHAR)");
    private static final Pattern ADD_COLUMN = Pattern.compile("(?i)ADD COLUMN\\s+`?(\\w*legal_entity_id|owner_company_id)`?\\s");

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
                CREATE TABLE t_d (id BIGINT, note VARCHAR(10) COMMENT 'legal_entity_id は持たない');
                """, columns);
        assertThat(columns).containsOnlyKeys("t_a", "t_b", "t_c");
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
        String sql = raw.replaceAll("(?m)--.*$", "");
        Matcher create = CREATE.matcher(sql);
        while (create.find()) {
            int depth = 1;
            int end = create.end();
            while (end < sql.length() && depth > 0) {
                char c = sql.charAt(end++);
                depth += c == '(' ? 1 : c == ')' ? -1 : 0;
            }
            add(COLUMN.matcher(sql.substring(create.end(), Math.max(create.end(), end - 1))), create.group(1), columns);
        }
        Matcher alter = ALTER.matcher(sql);
        while (alter.find()) {
            add(ADD_COLUMN.matcher(alter.group(2)), alter.group(1), columns);
        }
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
