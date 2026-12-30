package com.ses.service.approval;

import com.ses.entity.BpPayment;
import com.ses.entity.Invoice;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

/** 請求書・BP支払の承認で、原価部門の組織が先に使われること（#1623）。組織の tenant_id は画面から作った時と同じ NULL。 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class ApprovalOrganizationResolverH2Test {

    private static final long ORG_A = 916_231L;
    private static final long ORG_B = 916_232L;
    private static final long COST_CENTER = 916_233L;
    private static final long CREATOR = 916_234L;

    @Autowired private ApprovalOrganizationResolver resolver;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        for (long id : new long[]{ORG_A, ORG_B}) {
            jdbc.update("INSERT INTO m_organization_unit (id, legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                    + "VALUES (?, 1, ?, '架空の組織', '事業部', '2020-01-01', '有効', 0)", id, "ORG-" + id);
        }
        jdbc.update("INSERT INTO m_cost_center (id, legal_entity_id, code, name, organization_id, valid_from) "
                + "VALUES (?, 1, 'CC-1623', '架空の原価部門', ?, '2020-01-01')", COST_CENTER, ORG_A);
        jdbc.update("INSERT INTO sys_user (id, username, password, real_name, role, status) "
                + "VALUES (?, 'cc1623', 'x', '架空 作成者', '営業', 1)", CREATOR);
        jdbc.update("INSERT INTO t_user_organization (tenant_id, user_id, organization_id, primary_flag, valid_from) "
                + "VALUES ('default', ?, ?, 1, '2020-01-01')", CREATOR, ORG_B);
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 原価部門がある請求書は作成者の所属より原価部門の組織を使う() {
        assertThat(resolver.forInvoice(invoice(COST_CENTER))).isEqualTo(ORG_A);
    }

    @Test
    void 勤務実績の無いBP支払でも原価部門の組織を使う() {
        BpPayment payment = new BpPayment();
        payment.setCostCenterId(COST_CENTER);
        assertThat(resolver.forBpPayment(payment)).isEqualTo(ORG_A);
    }

    @Test
    void 原価部門が無い時や組織が削除済みの時は今までどおり次の候補を使う() {
        assertThat(resolver.forInvoice(invoice(null))).isEqualTo(ORG_B);
        assertThat(resolver.forBpPayment(new BpPayment())).isNull();
        jdbc.update("UPDATE m_organization_unit SET deleted_flag = 1 WHERE id = ?", ORG_A);
        assertThat(resolver.forInvoice(invoice(COST_CENTER))).isEqualTo(ORG_B);
    }

    private static Invoice invoice(Long costCenterId) {
        Invoice invoice = new Invoice();
        invoice.setCostCenterId(costCenterId);
        invoice.setCreatedBy(CREATOR);
        return invoice;
    }
}
