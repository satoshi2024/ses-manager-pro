package com.ses.service.impl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.DuplicateKeyException;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 契約の INSERT が当たった一意の制約の取り出し（{@link ContractUniqueKey}、ENT-CONTRACT-NO）。H2 は実際の driver の文言（試験の JVM の
 * locale＝ja_JP で訳された物）を、MySQL は driver の文言の形を確かめる（実 MySQL の文言は {@code ContractNumberingMySqlTest}）。
 */
class ContractUniqueKeyTest {

    /**
     * H2 の一意制約違反を、試験の application と同じ 2 つの書き方の DDL で起こす。V1 は列の {@code UNIQUE} と表の中の
     * {@code UNIQUE KEY uk_contract_order_line}、試験の H2 の schema（{@code engineer-schema-h2.sql} など）は
     * {@code CREATE UNIQUE INDEX}。V18 の生成列の一意は H2 の schema に無いので、同じ名前・同じ列の形で作る。
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource({"表の中のUNIQUE_KEY, true", "CREATE_UNIQUE_INDEX, false"})
    void H2の一意制約違反の文言から当たった制約を取り出す(String style, boolean inline) throws Exception {
        try (Connection connection = DriverManager.getConnection(
                "jdbc:h2:mem:contract-unique-" + UUID.randomUUID() + ";MODE=MySQL", "sa", "")) {
            sql(connection, "CREATE TABLE t_contract (id BIGINT AUTO_INCREMENT PRIMARY KEY, contract_no VARCHAR(50) UNIQUE, "
                    + "proposal_id BIGINT, renewed_from_contract_id BIGINT, order_line_id BIGINT, deleted_flag TINYINT DEFAULT 0"
                    + (inline ? ", UNIQUE KEY uk_contract_order_line (order_line_id)" : "") + ")");
            if (!inline) {
                sql(connection, "CREATE UNIQUE INDEX IF NOT EXISTS uk_contract_order_line ON t_contract(order_line_id)");
            }
            sql(connection, "ALTER TABLE t_contract ADD COLUMN active_proposal_id BIGINT "
                    + "GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN proposal_id END)");
            sql(connection, "ALTER TABLE t_contract ADD COLUMN active_renewed_from_contract_id BIGINT "
                    + "GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN renewed_from_contract_id END)");
            sql(connection, "CREATE UNIQUE INDEX uk_contract_active_proposal ON t_contract(active_proposal_id)");
            sql(connection, "CREATE UNIQUE INDEX uk_contract_active_renewal_source ON t_contract(active_renewed_from_contract_id)");
            sql(connection, "INSERT INTO t_contract (id, contract_no, proposal_id, renewed_from_contract_id, order_line_id) "
                    + "VALUES (1, 'C-209301-0001', 10, 20, 30)");

            assertThat(violated(connection, "INSERT INTO t_contract (contract_no) VALUES ('C-209301-0001')"))
                    .isEqualTo(ContractUniqueKey.CONTRACT_NO);
            assertThat(violated(connection, "INSERT INTO t_contract (contract_no, order_line_id) VALUES ('C-209301-0002', 30)"))
                    .isEqualTo(ContractUniqueKey.ORDER_LINE);
            assertThat(violated(connection, "INSERT INTO t_contract (contract_no, proposal_id) VALUES ('C-209301-0003', 10)"))
                    .isEqualTo(ContractUniqueKey.ACTIVE_PROPOSAL);
            assertThat(violated(connection, "INSERT INTO t_contract (contract_no, renewed_from_contract_id) VALUES ('C-209301-0004', 20)"))
                    .isEqualTo(ContractUniqueKey.ACTIVE_RENEWAL_SOURCE);
            assertThat(violated(connection, "INSERT INTO t_contract (id, contract_no) VALUES (1, 'C-209301-0005')"))
                    .as("主キーは取り出せない物として扱う（呼ぶ側は以前の通り番号の衝突として再試行する）")
                    .isEqualTo(ContractUniqueKey.UNKNOWN);

            // 手で入れた番号が index の説明に似た文字を含んでも、値より前にある本当の index の説明だけを読む
            String lookalike = "X\" ON PUBLIC.T_CONTRACT(ORDER_LINE_ID";
            sql(connection, "INSERT INTO t_contract (contract_no) VALUES ('" + lookalike + "')");
            assertThat(violated(connection, "INSERT INTO t_contract (contract_no) VALUES ('" + lookalike + "')"))
                    .isEqualTo(ContractUniqueKey.CONTRACT_NO);
        }
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "Duplicate entry 'C-209301-0001' for key 't_contract.contract_no'|CONTRACT_NO",
            "Duplicate entry 'C-209301-0001' for key 'contract_no'|CONTRACT_NO",
            "Duplicate entry '30' for key 't_contract.uk_contract_order_line'|ORDER_LINE",
            "Duplicate entry '10' for key 't_contract.uk_contract_active_proposal'|ACTIVE_PROPOSAL",
            "Duplicate entry '20' for key 't_contract.uk_contract_active_renewal_source'|ACTIVE_RENEWAL_SOURCE",
            "Duplicate entry '20' for key 'UK_CONTRACT_ACTIVE_RENEWAL_SOURCE'|ACTIVE_RENEWAL_SOURCE",
            "Duplicate entry '1' for key 't_contract.PRIMARY'|UNKNOWN",
            "Duplicate entry 'x' for key 't_other.contract_no'|UNKNOWN",
            // 手で入れた番号が for key '...' を含んでも、文言の末尾の制約だけを読む
            "Duplicate entry 'x' for key 't_contract.uk_contract_order_line' for key 't_contract.contract_no'|CONTRACT_NO",
            "Duplicate entry|UNKNOWN"
    })
    void MySQLの一意制約違反の文言から当たった制約を取り出す(String message, ContractUniqueKey expected) {
        DuplicateKeyException translated = new DuplicateKeyException("### SQL: INSERT INTO t_contract (contract_no, order_line_id) VALUES (?, ?)",
                new SQLIntegrityConstraintViolationException(message, "23000", 1062));
        assertThat(ContractUniqueKey.violatedBy(translated)).isEqualTo(expected);
    }

    @Test
    void driverの例外の文言だけを読みSQLの文や包む例外の文言は読まない() {
        // MyBatis・Spring の文言は SQL の文（列の名前）を含むので、そこに制約の名前があっても取り出さない
        assertThat(ContractUniqueKey.violatedBy(new DuplicateKeyException(
                "Duplicate entry '30' for key 't_contract.uk_contract_order_line'"))).isEqualTo(ContractUniqueKey.UNKNOWN);
        assertThat(ContractUniqueKey.violatedBy(new DuplicateKeyException("### SQL: INSERT INTO t_contract (order_line_id) VALUES (?)",
                new RuntimeException("PUBLIC.UK_CONTRACT_ORDER_LINE ON PUBLIC.T_CONTRACT(ORDER_LINE_ID)")))).isEqualTo(ContractUniqueKey.UNKNOWN);
        assertThat(ContractUniqueKey.violatedBy(null)).isEqualTo(ContractUniqueKey.UNKNOWN);
    }

    private static ContractUniqueKey violated(Connection connection, String insert) {
        SQLException failure = assertThrows(SQLException.class, () -> sql(connection, insert));
        assertThat(failure.getSQLState()).isEqualTo("23505");
        // MyBatis-Spring の翻訳と同じく、SQL の文を含む文言の例外が driver の例外を包む
        return ContractUniqueKey.violatedBy(new DuplicateKeyException("### SQL: " + insert, failure));
    }

    private static void sql(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
