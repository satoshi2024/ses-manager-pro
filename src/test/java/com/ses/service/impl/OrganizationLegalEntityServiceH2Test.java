package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.organization.LegalEntityAssignmentPreview;
import com.ses.dto.organization.LegalEntityAssignmentRequest;
import com.ses.entity.CostCenter;
import com.ses.entity.OrganizationUnit;
import com.ses.service.CostCenterService;
import com.ses.service.OrganizationLegalEntityService;
import com.ses.service.OrganizationService;
import com.ses.service.security.LegalEntityContextService;
import com.ses.test.DisableDefaultLegalEntityTestFixture;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ENT-UI-A 1: 組織・原価部門の法人の設定。空の更新は変更しない、参照のある組織の個別の変更は拒む、全ての組織への一括の割当ては
 * 件数の一致・別の番号の記録・コードの重なりを確かめ、監査を書き、組織部分木epochを進めないことを確かめる。
 *
 * <p>一括の割当ては tenant の全ての組織と、全ての業務の表の「別の番号の記録」を数える（製品の仕様）。共有の H2 では、他の試験が
 * commit して残した記録で結果が変わる（CI の random の順で 2 件が赤くなった）ため、この class だけの DB を使う。</p>
 */
@SpringBootTest(properties = "spring.datasource.url="
        + "jdbc:h2:mem:org_legal_entity_h2;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL")
@ActiveProfiles("test")
@Transactional
@Sql("/sql/engineer-schema-h2.sql")
@DisableDefaultLegalEntityTestFixture
class OrganizationLegalEntityServiceH2Test {

    private static final LocalDate FROM = LocalDate.of(2026, 1, 1);

    @Autowired
    private OrganizationLegalEntityService service;
    @Autowired
    private OrganizationService organizationService;
    @Autowired
    private CostCenterService costCenterService;
    @Autowired
    private LegalEntityContextService legalEntityContextService;
    @Autowired
    private JdbcTemplate jdbc;

    private OrganizationUnit root;
    private OrganizationUnit child;
    private CostCenter costCenter;

    @BeforeEach
    void setUp() {
        TenantTestSecurity.bindAs(1L, "admin", "default", "管理者");
        root = organization("HQ", null, null);
        organizationService.save(root);
        child = organization("DEV", root.getId(), null);
        organizationService.save(child);
        costCenter = CostCenter.builder().code("CC-1").name("開発費").organizationId(child.getId())
                .validFrom(FROM).status("有効").version(0).build();
        costCenterService.save(costCenter);
    }

    @AfterEach
    void tearDown() {
        TenantTestSecurity.clear();
    }

    @Test
    void 件数の確認は書き込まず未設定と別の番号を分けて数える() {
        LegalEntityAssignmentPreview preview = service.preview(1L);

        assertThat(preview.organizationCount()).isEqualTo(2);
        assertThat(preview.organizationUnset()).isEqualTo(2);
        assertThat(preview.organizationDifferent()).isZero();
        assertThat(preview.organizationChange()).isEqualTo(2);
        assertThat(preview.costCenterChange()).isEqualTo(1);
        assertThat(preview.currentLegalEntityIds()).isEmpty();
        assertThat(legalEntityOf("m_organization_unit", root.getId())).isNull();
    }

    @Test
    void 割り当てると全ての組織と原価部門に同じ番号が付き版が進み監査を書き組織部分木epochは進めない() {
        long epochBefore = epoch(root.getId());

        LegalEntityAssignmentPreview preview = service.preview(1L);
        service.assign(request(preview));

        for (Long id : List.of(root.getId(), child.getId())) {
            Map<String, Object> row = jdbc.queryForMap(
                    "SELECT legal_entity_id, version FROM m_organization_unit WHERE id = ?", id);
            assertThat(((Number) row.get("legal_entity_id")).longValue()).isEqualTo(1L);
            assertThat(((Number) row.get("version")).intValue()).as("開いたままの編集画面は409になる").isEqualTo(1);
        }
        assertThat(legalEntityOf("m_cost_center", costCenter.getId())).isEqualTo(1L);
        assertThat(epoch(root.getId())).isEqualTo(epochBefore);
        assertThat(legalEntityContextService.administratorLegalEntityCount()).as("取込の開放の条件").isEqualTo(1);
        Map<String, Object> audit = jdbc.queryForMap("SELECT username, method, before_state, after_state, human_user_id "
                + "FROM t_audit_log WHERE application_code = 'ORGANIZATION_LEGAL_ENTITY_ASSIGNED'");
        assertThat(audit.get("username")).isEqualTo("admin");
        assertThat(audit.get("method")).isEqualTo("ORG_LEGAL");
        assertThat(String.valueOf(audit.get("before_state"))).isEqualTo("legalEntityIds=[];unset=2");
        assertThat(String.valueOf(audit.get("after_state")))
                .isEqualTo("legalEntityId=1;organizations=2;costCenters=1");
    }

    @Test
    void 確認の後に組織が増えていれば409で何も書かない() {
        LegalEntityAssignmentPreview preview = service.preview(1L);
        organizationService.save(organization("NEW", root.getId(), null));

        assertCode(() -> service.assign(request(preview)), 409, "error.organization.legalEntity.stale");

        assertThat(legalEntityOf("m_organization_unit", root.getId())).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log "
                + "WHERE application_code = 'ORGANIZATION_LEGAL_ENTITY_ASSIGNED'", Integer.class)).isZero();
    }

    /** 件数が同じでも、確認の後に別の番号が割り当てられていれば止める（件数だけを比べると後の割当てが通ってしまう）。 */
    @Test
    void 確認の後に別の番号が割り当てられていれば409で書き換えない() {
        LegalEntityAssignmentPreview late = service.preview(2L);
        service.assign(request(service.preview(1L)));

        assertCode(() -> service.assign(request(late)), 409, "error.organization.legalEntity.stale");

        assertThat(legalEntityOf("m_organization_unit", root.getId())).isEqualTo(1L);
    }

    @Test
    void 別の番号が付いた業務の記録があれば割り当てられない() {
        jdbc.update("INSERT INTO m_customer (company_name, legal_entity_id, deleted_flag) VALUES ('別法人の顧客', 7, 0)");

        LegalEntityAssignmentPreview preview = service.preview(1L);

        assertThat(preview.assignable()).isFalse();
        assertThat(preview.otherRecords()).anySatisfy(row -> {
            assertThat(row.getCategory()).isEqualTo("CUSTOMER");
            assertThat(row.getRecordCount()).isEqualTo(1L);
        });
        assertCode(() -> service.assign(request(preview)), 409, "error.organization.legalEntity.inUse");
        assertThat(legalEntityOf("m_organization_unit", root.getId())).isNull();
        assertThat(service.usedLegalEntityIds()).contains(7L);
    }

    @Test
    void 論理削除された業務の記録は妨げにならず番号の無い記録は案内だけにする() {
        jdbc.update("INSERT INTO m_customer (company_name, legal_entity_id, deleted_flag) VALUES ('削除済み', 7, 1)");
        jdbc.update("INSERT INTO m_customer (company_name, legal_entity_id, deleted_flag) VALUES ('番号なし', NULL, 0)");

        LegalEntityAssignmentPreview preview = service.preview(1L);

        assertThat(preview.assignable()).isTrue();
        assertThat(preview.recordsWithoutLegalEntity()).anySatisfy(row ->
                assertThat(row.getCategory()).isEqualTo("CUSTOMER"));
        service.assign(request(preview));
        assertThat(legalEntityOf("m_organization_unit", child.getId())).isEqualTo(1L);
    }

    /** ENT-UI-B P2-3: 資産の所有法人・文書（文字の番号）も「別の番号の記録」に数える。 */
    @Test
    void 資産と文書に別の番号が付いていれば割り当てられない() {
        jdbc.update("INSERT INTO m_asset (asset_tag, asset_name, category, owner_company_id) VALUES (?, '別法人の資産', 'PC', 7)",
                "ENTUIB-" + System.nanoTime());
        jdbc.update("INSERT INTO t_document (tenant_id, legal_entity_id, document_type, direction) "
                + "VALUES ('default', '7', 'CONTRACT', 'IN')");
        jdbc.update("INSERT INTO t_document (tenant_id, legal_entity_id, document_type, direction) "
                + "VALUES ('default', '1', 'CONTRACT', 'IN')");

        LegalEntityAssignmentPreview preview = service.preview(1L);

        assertThat(preview.otherRecords()).anySatisfy(row -> {
            assertThat(row.getCategory()).isEqualTo("ASSET");
            assertThat(row.getRecordCount()).isEqualTo(1L);
        }).anySatisfy(row -> {
            assertThat(row.getCategory()).isEqualTo("DOCUMENT");
            assertThat(row.getRecordCount()).isEqualTo(1L);
        });
        assertCode(() -> service.assign(request(preview)), 409, "error.organization.legalEntity.inUse");
    }

    /** ENT-UI-B P3-7: 誤った番号で作った法人の休日の表は、無効にすれば付け替えを妨げない（表は削除できない）。 */
    @Test
    void 無効にした法人の休日の表は付け替えを妨げない() {
        jdbc.update("INSERT INTO m_work_calendar (legal_entity_id, name, valid_from, valid_to, status) "
                + "VALUES (99, '誤った番号の表', '2026-04-01', '2027-03-31', '有効')");
        assertThat(service.preview(1L).otherRecords()).anySatisfy(row ->
                assertThat(row.getCategory()).isEqualTo("CALENDAR"));

        jdbc.update("UPDATE m_work_calendar SET status = '無効' WHERE legal_entity_id = 99");

        LegalEntityAssignmentPreview preview = service.preview(1L);
        assertThat(preview.otherRecords()).noneMatch(row -> "CALENDAR".equals(row.getCategory()));
        service.assign(request(preview));
        assertThat(legalEntityOf("m_organization_unit", root.getId())).isEqualTo(1L);
    }

    /** ENT-UI-B P3-4: 件数を確認した番号と違う番号には、その確認（指紋）を使えない。 */
    @Test
    void 別の番号の確認では割り当てられない() {
        LegalEntityAssignmentPreview confirmed = service.preview(1L);

        assertCode(() -> service.assign(new LegalEntityAssignmentRequest(2L, confirmed.fingerprint())), 409,
                "error.organization.legalEntity.stale");

        assertThat(legalEntityOf("m_organization_unit", root.getId())).isNull();
    }

    /** ENT-UI-B P3-2: 商談などの番号の無い記録も案内に数える（外部連携の開放の条件と同じ表）。 */
    @Test
    void 商談の番号の無い記録も案内に数える() {
        jdbc.update("INSERT INTO m_customer (company_name, legal_entity_id, deleted_flag) VALUES ('番号あり', 1, 0)");
        Long customerId = jdbc.queryForObject("SELECT MAX(id) FROM m_customer", Long.class);
        jdbc.update("INSERT INTO t_opportunity (customer_id, title, deleted_flag) VALUES (?, '番号なしの商談', 0)", customerId);

        assertThat(service.preview(1L).recordsWithoutLegalEntity()).anySatisfy(row ->
                assertThat(row.getCategory()).isEqualTo("SALES"));
    }

    @Test
    void 同じ番号にするとコードと期間が重なる組織があれば割り当てられない() {
        organizationService.save(organization("HQ", null, 5L));

        LegalEntityAssignmentPreview preview = service.preview(1L);

        assertThat(preview.organizationDifferent()).isEqualTo(1);
        assertThat(preview.codeConflicts()).containsExactly("HQ");
        assertThat(preview.assignable()).isFalse();
        assertCode(() -> service.assign(request(preview)), 409, "error.organization.legalEntity.codeConflict");
        assertThat(legalEntityOf("m_organization_unit", root.getId())).isNull();
    }

    @Test
    void 入力の誤りで付いた番号は業務の記録が無い間は付け替えられる() {
        service.assign(request(service.preview(99L)));
        assertThat(legalEntityOf("m_organization_unit", root.getId())).isEqualTo(99L);

        LegalEntityAssignmentPreview preview = service.preview(1L);
        assertThat(preview.organizationDifferent()).isEqualTo(2);
        service.assign(request(preview));

        assertThat(legalEntityOf("m_organization_unit", root.getId())).isEqualTo(1L);
        assertThat(legalEntityOf("m_cost_center", costCenter.getId())).isEqualTo(1L);
    }

    @Test
    void 番号は1から9桁までだけを受け付ける() {
        for (Long invalid : new Long[]{null, 0L, -1L, 1_000_000_000L}) {
            assertCode(() -> service.preview(invalid), 400, "error.organization.legalEntity.invalid");
            assertCode(() -> service.assign(new LegalEntityAssignmentRequest(invalid, "x")),
                    400, "error.organization.legalEntity.invalid");
        }
        assertThat(service.preview(999_999_999L).assignable()).isTrue();
    }

    @Test
    void 法人を空にした編集は番号を変えず参照のある組織の名称も直せる() {
        service.assign(request(service.preview(1L)));

        OrganizationUnit patch = organization("DEV", root.getId(), null);
        patch.setId(child.getId());
        patch.setName("開発部（改称）");
        organizationService.updateOrganization(patch, 1);

        Map<String, Object> row = jdbc.queryForMap("SELECT name, legal_entity_id FROM m_organization_unit WHERE id = ?",
                child.getId());
        assertThat(row.get("name")).isEqualTo("開発部（改称）");
        assertThat(((Number) row.get("legal_entity_id")).longValue()).isEqualTo(1L);

        CostCenter costCenterPatch = CostCenter.builder().code("CC-1").name("開発費（改称）")
                .organizationId(child.getId()).validFrom(FROM).status("有効").version(1).build();
        costCenterPatch.setId(costCenter.getId());
        assertThat(costCenterService.updateById(costCenterPatch)).isTrue();
        assertThat(legalEntityOf("m_cost_center", costCenter.getId())).isEqualTo(1L);
    }

    @Test
    void 参照のある組織の番号の個別の変更は従来どおり拒む() {
        service.assign(request(service.preview(1L)));
        OrganizationUnit patch = organization("HQ", null, 2L);
        patch.setId(root.getId());

        assertCode(() -> organizationService.updateOrganization(patch, 1), 400,
                "error.organization.legalEntityChangeReferenced");
    }

    @Test
    void 参照の無い組織の番号は編集で付けられる() {
        OrganizationUnit single = organization("SOLO", null, null);
        organizationService.save(single);
        OrganizationUnit patch = organization("SOLO", null, 3L);
        patch.setId(single.getId());

        organizationService.updateOrganization(patch, 0);

        assertThat(legalEntityOf("m_organization_unit", single.getId())).isEqualTo(3L);
    }

    private static LegalEntityAssignmentRequest request(LegalEntityAssignmentPreview preview) {
        return new LegalEntityAssignmentRequest(preview.legalEntityId(), preview.fingerprint());
    }

    private static OrganizationUnit organization(String code, Long parentId, Long legalEntityId) {
        OrganizationUnit unit = OrganizationUnit.builder().code(code).name(code + "の組織").type("部")
                .legalEntityId(legalEntityId).validFrom(FROM).status("有効").version(0).build();
        // builderではALWAYS列の出現記録が付かないため、更新patchとして使う時も親が伝わるようsetterで記録する。
        unit.setParentId(parentId);
        return unit;
    }

    private Long legalEntityOf(String table, Long id) {
        return jdbc.queryForObject("SELECT legal_entity_id FROM " + table + " WHERE id = ?", Long.class, id);
    }

    private long epoch(Long id) {
        Long value = jdbc.queryForObject("SELECT org_scope_epoch FROM m_organization_unit WHERE id = ?", Long.class, id);
        return value == null ? 0L : value;
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, int code, String key) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class, e -> {
            assertThat(e.getCode()).isEqualTo(code);
            assertThat(e.getMessage()).contains(key);
        });
    }
}
