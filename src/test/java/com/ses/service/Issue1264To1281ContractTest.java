package com.ses.service;

import com.ses.common.exception.BusinessException;
import com.ses.dto.dispatch.LaborAgreementSaveRequest;
import com.ses.entity.Contract;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 契約の期間の重なりの注意（#1274）と、労使協定の二重登録（#1121）。 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class Issue1264To1281ContractTest {

    @Autowired
    private ContractService contractService;
    @Autowired
    private LaborAgreementService laborAgreementService;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void bind() {
        TenantTestSecurity.bindAs("default", "管理者");
    }

    @AfterEach
    void clear() {
        TenantTestSecurity.clear();
    }

    @Test
    void 期間が重なる稼動中の契約だけを返す() {
        long engineer = engineer("架空要員1274甲");
        long target = contract(engineer, "2026-06-01", "2026-08-31", "準備中");
        long touching = contract(engineer, "2026-08-31", null, "稼動中");
        contract(engineer, "2026-09-01", "2026-12-31", "稼動中");
        contract(engineer, "2026-01-01", "2026-05-31", "稼動中");
        contract(engineer, "2026-06-01", "2026-08-31", "準備中");
        contract(engineer("架空要員1274乙"), "2026-06-01", "2026-08-31", "稼動中");
        assertThat(contractService.findOverlappingActive(target)).extracting(Contract::getId).containsExactly(touching);
    }

    @Test
    void 同じ事業所と期間と範囲の労使協定は2件目を409で断る() {
        jdbcTemplate.update("INSERT INTO m_dispatch_office (tenant_id, name, default_flag, status, version, deleted_flag) "
                + "VALUES ('default', '架空事業所1121', 0, 'ACTIVE', 0, 0)");
        LaborAgreementSaveRequest request = new LaborAgreementSaveRequest();
        request.setDispatchOfficeId(jdbcTemplate.queryForObject(
                "SELECT id FROM m_dispatch_office WHERE name='架空事業所1121'", Long.class));
        request.setTargetScope("架空の対象範囲");
        request.setValidFrom(LocalDate.of(2026, 4, 1));
        request.setValidTo(LocalDate.of(2028, 3, 31));
        request.setCounterpartyType("MAJORITY_REPRESENTATIVE");
        request.setCounterpartyName("架空の過半数代表者");
        request.setConcludedDate(LocalDate.of(2026, 3, 1));
        request.setNotifiedDate(LocalDate.of(2026, 3, 1));
        request.setNotificationMethod("社内掲示");
        request.setGeneralWageFiscalYear(2026);
        request.setStatus("ACTIVE");
        laborAgreementService.createAgreement(request);
        assertThatThrownBy(() -> laborAgreementService.createAgreement(request))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("laborAgreement.error.duplicate"));

        // 範囲の違う協定を、編集で同じ範囲へ変えることもできない。重複しない編集は通る。
        request.setTargetScope("別の対象範囲");
        var other = laborAgreementService.createAgreement(request);
        request.setVersion(other.getVersion());
        request.setTargetScope("架空の対象範囲");
        assertThatThrownBy(() -> laborAgreementService.updateAgreement(other.getId(), request))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("laborAgreement.error.duplicate"));
        request.setTargetScope("別の対象範囲");
        request.setCounterpartyName("架空の代表者（改）");
        assertThat(laborAgreementService.updateAgreement(other.getId(), request).getCounterpartyName())
                .isEqualTo("架空の代表者（改）");
    }

    private long contract(long engineerId, String start, String end, String status) {
        jdbcTemplate.update("INSERT INTO m_customer (tenant_id, company_name) VALUES ('default', '架空顧客1274')");
        Long customerId = jdbcTemplate.queryForObject("SELECT MAX(id) FROM m_customer", Long.class);
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id) VALUES ('架空案件1274', ?)", customerId);
        Long projectId = jdbcTemplate.queryForObject("SELECT MAX(id) FROM t_project", Long.class);
        jdbcTemplate.update("INSERT INTO t_contract (tenant_id, engineer_id, project_id, customer_id, contract_type, "
                + "start_date, end_date, status, selling_price, cost_price) "
                + "VALUES ('default', ?, ?, ?, '準委任', ?, ?, ?, 100, 50)", engineerId, projectId, customerId, start, end, status);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM t_contract", Long.class);
    }

    private long engineer(String name) {
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status) "
                + "VALUES ('default', ?, '正社員', '稼動中')", name);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM t_engineer", Long.class);
    }
}
