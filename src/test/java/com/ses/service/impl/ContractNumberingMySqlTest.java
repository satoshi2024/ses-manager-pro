package com.ses.service.impl;

import com.ses.mapper.ContractMapper;
import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import org.apache.ibatis.annotations.Select;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Collections;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 契約番号の最後の番号（ENT-CONTRACT-NO）を、本番と同じ migration の列（{@code utf8mb4_unicode_ci}、DB 全体の UNIQUE）の
 * 実 MySQL で確かめる。mapper の SQL（{@code @Select} の文をそのまま使う）が、論理削除した契約を含め、接頭辞の後が4桁の数字だけの
 * 番号から最大を引き、手で入れた形の違う番号（英字・4文字に英字が混じる・後ろに文字・5桁・末尾の改行）を選ばないこと。{@code REGEXP} と
 * {@code CHAR_LENGTH} の振る舞いは H2 の MySQL mode と MySQL で違いうるため、H2 の {@code ContractNumberingScopeTest} とは別に置く。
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
