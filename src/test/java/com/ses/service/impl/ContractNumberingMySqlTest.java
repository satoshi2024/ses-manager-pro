package com.ses.service.impl;

import com.ses.mapper.ContractMapper;
import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import org.apache.ibatis.annotations.Select;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Collections;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 契約番号の最後の番号（ENT-CONTRACT-NO）を、本番と同じ migration の列（{@code utf8mb4_unicode_ci}、DB 全体の UNIQUE）の
 * 実 MySQL で確かめる。mapper の SQL（{@code @Select} の文をそのまま使う）が、論理削除した契約を含め、接頭辞の後が4桁の数字だけの
 * 番号から最大を引き、手で入れた形の違う番号（英字・4文字に英字が混じる・後ろに文字・5桁・末尾の改行）を選ばないこと。{@code REGEXP} と
 * {@code CHAR_LENGTH} の振る舞いは H2 の MySQL mode と MySQL で違いうるため、H2 の {@code ContractNumberingScopeTest} とは別に置く。
 * <p>
 * 契約の INSERT が当たった一意の制約の取り出し（{@link ContractUniqueKey}）も、実 MySQL の driver の文言で確かめる（H2 の文言は
 * {@code ContractUniqueKeyTest}）。
 */
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class ContractNumberingMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_contract_numbering")
            .withUsername("root")
            .withPassword("ses");

    private static final String PREFIX = "C-209301-";

    private static JdbcTemplate jdbc;

    @BeforeAll
    static void migrate() {
        Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(),
                MYSQL.getPassword()));
    }

    @Test
    void 最後の番号は論理削除した契約を含め接頭辞の後が4桁の数字だけの番号から引く() throws Exception {
        String sql = String.join(" ", ContractMapper.class.getMethod("selectMaxContractNoIncludingDeleted", String.class)
                .getAnnotation(Select.class).value());
        // 前提: 列は V1 の通り utf8mb4_unicode_ci（大文字小文字を同一視する）
        assertThat(jdbc.queryForObject("SELECT COLLATION_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                + "AND TABLE_NAME = 't_contract' AND COLUMN_NAME = 'contract_no'", String.class))
                .isEqualTo("utf8mb4_unicode_ci");
        assertThat(max(sql)).as("その月の契約が無ければ null").isNull();

        insert(PREFIX + "0001", 0);
        insert(PREFIX + "0002", 1);
        insert(PREFIX + "ABC", 0);
        insert(PREFIX + "0A01", 0);
        insert(PREFIX + "0009x", 0);
        insert(PREFIX + "00010", 0);
        insert(PREFIX + "0007\n", 0);
        assertThat(max(sql)).as("論理削除した 0002 を含め、形の違う番号は選ばない").isEqualTo(PREFIX + "0002");

        // 照合順序が大文字小文字を同一視するので、小文字の番号も採番の番号と UNIQUE で当たる。LIKE も REGEXP も同じく同一視して数える
        insert("c-209301-0005", 0);
        assertThat(max(sql)).isEqualToIgnoringCase(PREFIX + "0005");
    }

    @Test
    void 実MySQLの一意制約違反から当たった制約を取り出す() throws Exception {
        try (Connection connection = DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())) {
            JdbcTemplate single = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            // 提案・元の契約・注文明細の行は作らず、外部キーの確かめだけを止める（一意の制約は止まらない）
            single.execute("SET FOREIGN_KEY_CHECKS = 0");
            Map<String, Object> refs = single.queryForMap(
                    "SELECT engineer_id, project_id, customer_id FROM t_contract WHERE contract_no = 'CON-2026-0001'");
            String insert = "INSERT INTO t_contract (contract_no, engineer_id, project_id, customer_id, start_date, selling_price, "
                    + "cost_price, status, proposal_id, renewed_from_contract_id, order_line_id) "
                    + "VALUES (?, ?, ?, ?, '2093-02-01', 600000, 400000, '準備中', ?, ?, ?)";
            single.update(insert, "C-209302-0001", refs.get("engineer_id"), refs.get("project_id"), refs.get("customer_id"),
                    2_093_020_001L, 2_093_020_002L, 2_093_020_003L);

            assertThat(violated(single, insert, refs, "C-209302-0001", null, null, null)).isEqualTo(ContractUniqueKey.CONTRACT_NO);
            assertThat(violated(single, insert, refs, "C-209302-0002", null, null, 2_093_020_003L)).isEqualTo(ContractUniqueKey.ORDER_LINE);
            assertThat(violated(single, insert, refs, "C-209302-0003", 2_093_020_001L, null, null))
                    .isEqualTo(ContractUniqueKey.ACTIVE_PROPOSAL);
            assertThat(violated(single, insert, refs, "C-209302-0004", null, 2_093_020_002L, null))
                    .isEqualTo(ContractUniqueKey.ACTIVE_RENEWAL_SOURCE);
            // 番号と注文明細の両方が重なる行（同じ注文明細の同時の契約化で、負けた方が勝者と同じ番号を作った形）は、InnoDB が先に
            // 確かめる contract_no（V1 の列の UNIQUE。uk_contract_order_line より前に並ぶ）が報告される。このため
            // saveWithBusinessRules は、報告された制約に関わらず注文明細の勝者を先に探す（review F1）
            assertThat(violated(single, insert, refs, "C-209302-0001", null, null, 2_093_020_003L))
                    .isEqualTo(ContractUniqueKey.CONTRACT_NO);
            // utf8mb4_unicode_ci は全角と半角の数字を等しく比べるので、全角の数字の番号は採番の番号と UNIQUE で当たる
            // （最後の番号の SQL は数えない。入口で正規化する理由。review F2）
            assertThat(violated(single, insert, refs, "C-209302-０００１", null, null, null))
                    .isEqualTo(ContractUniqueKey.CONTRACT_NO);
            single.execute("SET FOREIGN_KEY_CHECKS = 1");
        }
    }

    private static ContractUniqueKey violated(JdbcTemplate single, String insert, Map<String, Object> refs, String contractNo,
                                              Long proposalId, Long renewedFromId, Long orderLineId) {
        DataIntegrityViolationException failure = assertThrows(DataIntegrityViolationException.class, () -> single.update(insert, contractNo,
                refs.get("engineer_id"), refs.get("project_id"), refs.get("customer_id"), proposalId, renewedFromId, orderLineId));
        return ContractUniqueKey.violatedBy(failure);
    }

    private static String max(String sql) {
        int params = sql.split("#\\{prefix}", -1).length - 1;
        return jdbc.queryForObject(sql.replace("#{prefix}", "?"), String.class,
                Collections.nCopies(params, PREFIX).toArray());
    }

    private static void insert(String contractNo, int deletedFlag) {
        // V2 の初期の契約と同じ要員・案件・顧客を参照する（外部キーを満たすため）
        Map<String, Object> refs = jdbc.queryForMap(
                "SELECT engineer_id, project_id, customer_id FROM t_contract WHERE contract_no = 'CON-2026-0001'");
        jdbc.update("INSERT INTO t_contract (contract_no, engineer_id, project_id, customer_id, start_date, "
                        + "selling_price, cost_price, status, deleted_flag) VALUES (?, ?, ?, ?, '2093-01-15', 600000, 400000, '準備中', ?)",
                contractNo, refs.get("engineer_id"), refs.get("project_id"), refs.get("customer_id"), deletedFlag);
    }
}
