package com.ses.test;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 基線既存の順序依存（PR #663 本次起因ではない）の回帰テスト。
 *
 * <p>{@code ensureLegalEntity(100L)} が既定でユーザー1の主所属まで作っていたため、先行テストが
 * ユーザー1の主所属（法人1）を commit していると、主所属の一意制約で
 * {@code AssetApiRoleScopeIntegrationTest} の全件が失敗した。共有DBではなく使い捨てのH2で、
 * 一意制約ごと再現して確かめる。</p>
 */
class TenantTestSecurityTest {

    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:tenant_fixture_" + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                CREATE TABLE m_organization_unit (
                  id BIGINT AUTO_INCREMENT PRIMARY KEY,
                  tenant_id BIGINT, legal_entity_id BIGINT, code VARCHAR(50), name VARCHAR(200),
                  type VARCHAR(50), valid_from DATE, status VARCHAR(20), deleted_flag TINYINT DEFAULT 0
                )""");
        // 主担当一意は engineer-schema-h2.sql と同じ生成列＋一意制約で再現する。
        jdbc.execute("""
                CREATE TABLE t_user_organization (
                  id BIGINT AUTO_INCREMENT PRIMARY KEY,
                  tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
                  user_id BIGINT NOT NULL, organization_id BIGINT NOT NULL,
                  primary_flag TINYINT NOT NULL DEFAULT 0,
                  valid_from DATE NOT NULL, valid_to DATE, deleted_flag TINYINT NOT NULL DEFAULT 0,
                  active_primary_user_id BIGINT AS (CASE WHEN primary_flag = 1 AND valid_to IS NULL
                      AND deleted_flag = 0 THEN user_id ELSE NULL END),
                  UNIQUE (active_primary_user_id),
                  UNIQUE (user_id, organization_id, valid_from)
                )""");
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    @Test
    void 主所属が無ければ組織と主所属を作り再実行しても増えない() {
        TenantTestSecurity.ensureLegalEntity(jdbc, 1L);
        TenantTestSecurity.ensureLegalEntity(jdbc, 1L);

        assertThat(count("SELECT COUNT(*) FROM m_organization_unit WHERE legal_entity_id = 1")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM t_user_organization WHERE user_id = 1 AND primary_flag = 1"))
                .isEqualTo(1);
    }

    @Test
    void 先行テストの主所属が在っても別の法人を用意でき主所属を奪わない() {
        // 先行テストが commit した状態: ユーザー1の主所属は法人1。
        TenantTestSecurity.ensureLegalEntity(jdbc, 1L);
        Long primaryOrganization = jdbc.queryForObject(
                "SELECT organization_id FROM t_user_organization WHERE user_id = 1 AND primary_flag = 1",
                Long.class);

        // 資産の所有法人のように実在だけが要る法人は組織行だけ。
        TenantTestSecurity.ensureLegalEntityOrganization(jdbc, 100L);
        // 主所属まで求める呼び出しでも、2件目を入れて一意制約で落とさない。
        TenantTestSecurity.ensureLegalEntity(jdbc, 100L);

        assertThat(count("SELECT COUNT(*) FROM m_organization_unit WHERE legal_entity_id = 100")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM t_user_organization WHERE user_id = 1")).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT organization_id FROM t_user_organization WHERE user_id = 1 AND primary_flag = 1",
                Long.class)).isEqualTo(primaryOrganization);
    }

    @Test
    void 主所属の無い別のユーザーはその法人の主所属を持てる() {
        TenantTestSecurity.ensureLegalEntity(jdbc, 1L);
        TenantTestSecurity.ensureLegalEntity(jdbc, 100L, 7L);

        assertThat(count("""
                SELECT COUNT(*) FROM t_user_organization u
                JOIN m_organization_unit o ON o.id = u.organization_id
                WHERE u.user_id = 7 AND u.primary_flag = 1 AND o.legal_entity_id = 100""")).isEqualTo(1);
    }
}
