package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.dispatch.DispatchOfficeSaveRequest;
import com.ses.entity.DispatchOffice;
import com.ses.service.DispatchOfficeService;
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
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 派遣元事業所マスタ（#1020）: 管理者・HRだけの読み書き、既定の法人内一意、
 * version競合409、使用中削除409。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class DispatchOfficeServiceImplTest {

    /** 他の試験の行と混ざらないよう、この試験だけの法人IDを使う。 */
    private static final Long LEGAL_ENTITY_ID = 987_102_001L;
    private static final Long OTHER_LEGAL_ENTITY_ID = 987_102_002L;

    @Autowired
    private DispatchOfficeService dispatchOfficeService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        for (Long id : List.of(LEGAL_ENTITY_ID, OTHER_LEGAL_ENTITY_ID)) {
            jdbcTemplate.update("INSERT INTO t_issuer_profile (legal_entity_id, legal_name) VALUES (?, ?)",
                    id, "架空法人" + id);
        }
    }

    @AfterEach
    void tearDown() {
        TenantTestSecurity.clear();
    }

    @Test
    void HRと管理者は登録一覧変更削除ができる() {
        TenantTestSecurity.bindAs("default", "HR");
        DispatchOffice created = dispatchOfficeService.createOffice(request("本社事業所", LEGAL_ENTITY_ID, false));
        assertThat(created.getId()).isNotNull();
        assertThat(created.getStatus()).isEqualTo("ACTIVE");
        assertThat(created.getDefaultFlag()).isZero();
        assertThat(created.getLicenseNumber()).isEqualTo("派13-000000");
        assertThat(created.getLicenseValidTo()).isEqualTo(LocalDate.of(2030, 3, 31));
        assertThat(created.getFiscalYearEndMonth()).isEqualTo(3);

        assertThat(dispatchOfficeService.listOffices())
                .extracting(DispatchOffice::getId).contains(created.getId());

        DispatchOfficeSaveRequest update = request("本社事業所（改）", LEGAL_ENTITY_ID, false);
        update.setVersion(created.getVersion());
        update.setLicenseNumber("  ");
        DispatchOffice updated = dispatchOfficeService.updateOffice(created.getId(), update);
        assertThat(updated.getName()).isEqualTo("本社事業所（改）");
        // 空白で保存した任意項目はNULLに戻る（古い許可番号を残さない）。
        assertThat(updated.getLicenseNumber()).isNull();
        assertThat(updated.getVersion()).isEqualTo(created.getVersion() + 1);

        TenantTestSecurity.bindAs("default", "管理者");
        dispatchOfficeService.deleteOffice(created.getId(), updated.getVersion());
        assertThat(dispatchOfficeService.listOffices())
                .extracting(DispatchOffice::getId).doesNotContain(created.getId());
    }

    @Test
    void 名前の変更でも同じ法人の同名の事業所は作れない() {
        TenantTestSecurity.bindAs("default", "HR");
        dispatchOfficeService.createOffice(request("重複元事業所", LEGAL_ENTITY_ID, false));
        DispatchOffice second = dispatchOfficeService.createOffice(request("重複先事業所", LEGAL_ENTITY_ID, false));
        DispatchOfficeSaveRequest rename = request("重複元事業所", LEGAL_ENTITY_ID, false);
        rename.setVersion(second.getVersion());
        assertThatThrownBy(() -> dispatchOfficeService.updateOffice(second.getId(), rename))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("dispatchMgmt.error.duplicateOffice"));
        // 以前から同名の行も、名前と法人を変えなければ他の項目を直せる。
        jdbcTemplate.update("UPDATE m_dispatch_office SET name='重複元事業所' WHERE id=?", second.getId());
        rename.setPhone("03-0000-0000");
        assertThat(dispatchOfficeService.updateOffice(second.getId(), rename).getPhone()).isEqualTo("03-0000-0000");
    }

    @Test
    void マネージャーと営業と要員は読み書きとも403() {
        TenantTestSecurity.bindAs("default", "HR");
        DispatchOffice created = dispatchOfficeService.createOffice(request("権限確認用事業所", LEGAL_ENTITY_ID, false));

        for (String role : List.of("マネージャー", "営業", "要員")) {
            TenantTestSecurity.bindAs("default", role);
            assertThatThrownBy(() -> dispatchOfficeService.listOffices())
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getCode()).isEqualTo(403));
            assertThatThrownBy(() -> dispatchOfficeService.createOffice(
                    request("作れない事業所", LEGAL_ENTITY_ID, false)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getCode()).isEqualTo(403));
            DispatchOfficeSaveRequest update = request("変えられない事業所", LEGAL_ENTITY_ID, false);
            update.setVersion(created.getVersion());
            assertThatThrownBy(() -> dispatchOfficeService.updateOffice(created.getId(), update))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getCode()).isEqualTo(403));
            assertThatThrownBy(() -> dispatchOfficeService.deleteOffice(created.getId(), created.getVersion()))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getCode()).isEqualTo(403));
        }
    }

    @Test
    void 既定は同一法人で1件だけになり法人未設定同士も同一とみなす() {
        TenantTestSecurity.bindAs("default", "HR");
        DispatchOffice first = dispatchOfficeService.createOffice(request("第一事業所", LEGAL_ENTITY_ID, true));
        DispatchOffice second = dispatchOfficeService.createOffice(request("第二事業所", LEGAL_ENTITY_ID, true));
        // 別法人の既定は落とさない。
        DispatchOffice other = dispatchOfficeService.createOffice(request("別法人事業所", OTHER_LEGAL_ENTITY_ID, true));
        // 法人未設定（NULL）同士も同一法人として既定は1件だけ。
        DispatchOffice nullFirst = dispatchOfficeService.createOffice(request("法人未設定の第一", null, true));
        DispatchOffice nullSecond = dispatchOfficeService.createOffice(request("法人未設定の第二", null, true));

        List<DispatchOffice> offices = dispatchOfficeService.listOffices();
        assertThat(defaultFlagOf(offices, first.getId())).isZero();
        assertThat(defaultFlagOf(offices, second.getId())).isEqualTo(1);
        assertThat(defaultFlagOf(offices, other.getId())).isEqualTo(1);
        assertThat(defaultFlagOf(offices, nullFirst.getId())).isZero();
        assertThat(defaultFlagOf(offices, nullSecond.getId())).isEqualTo(1);
        // 既定を落とされた行はversionが進み、古い画面からの保存が競合になる。
        assertThat(versionOf(offices, first.getId())).isEqualTo(first.getVersion() + 1);
    }

    @Test
    void 変更で既定にすると同じ法人の他の既定が落ち既定なしも許す() {
        TenantTestSecurity.bindAs("default", "HR");
        // 最初の1件も自動では既定にしない。既定が無い状態を許す。
        DispatchOffice first = dispatchOfficeService.createOffice(request("既定なし第一", LEGAL_ENTITY_ID, false));
        DispatchOffice second = dispatchOfficeService.createOffice(request("既定なし第二", LEGAL_ENTITY_ID, false));
        assertThat(dispatchOfficeService.listOffices())
                .filteredOn(o -> LEGAL_ENTITY_ID.equals(o.getLegalEntityId()))
                .allSatisfy(o -> assertThat(o.getDefaultFlag()).isZero());

        DispatchOfficeSaveRequest makeDefault = request("既定なし第一", LEGAL_ENTITY_ID, true);
        makeDefault.setVersion(first.getVersion());
        dispatchOfficeService.updateOffice(first.getId(), makeDefault);

        DispatchOfficeSaveRequest moveDefault = request("既定なし第二", LEGAL_ENTITY_ID, true);
        moveDefault.setVersion(second.getVersion());
        dispatchOfficeService.updateOffice(second.getId(), moveDefault);

        List<DispatchOffice> offices = dispatchOfficeService.listOffices();
        assertThat(defaultFlagOf(offices, first.getId())).isZero();
        assertThat(defaultFlagOf(offices, second.getId())).isEqualTo(1);
    }

    @Test
    void 古いversionやversionなしの保存は409で上書きされない() {
        TenantTestSecurity.bindAs("default", "HR");
        DispatchOffice created = dispatchOfficeService.createOffice(request("競合確認用事業所", LEGAL_ENTITY_ID, false));

        DispatchOfficeSaveRequest firstSave = request("先に保存した名称", LEGAL_ENTITY_ID, false);
        firstSave.setVersion(created.getVersion());
        dispatchOfficeService.updateOffice(created.getId(), firstSave);

        DispatchOfficeSaveRequest staleSave = request("古い画面の名称", LEGAL_ENTITY_ID, false);
        staleSave.setVersion(created.getVersion());
        assertThatThrownBy(() -> dispatchOfficeService.updateOffice(created.getId(), staleSave))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(409));

        DispatchOfficeSaveRequest noVersion = request("versionなしの名称", LEGAL_ENTITY_ID, false);
        assertThatThrownBy(() -> dispatchOfficeService.updateOffice(created.getId(), noVersion))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(409));

        assertThat(dispatchOfficeService.listOffices())
                .filteredOn(o -> o.getId().equals(created.getId()))
                .singleElement()
                .extracting(DispatchOffice::getName).isEqualTo("先に保存した名称");
    }

    @Test
    void 古いversionやversionなしの削除は409で消えない() {
        TenantTestSecurity.bindAs("default", "HR");
        DispatchOffice created = dispatchOfficeService.createOffice(request("削除競合事業所", LEGAL_ENTITY_ID, false));
        DispatchOfficeSaveRequest save = request("先に直した名称", LEGAL_ENTITY_ID, false);
        save.setVersion(created.getVersion());
        dispatchOfficeService.updateOffice(created.getId(), save);

        for (Integer version : java.util.Arrays.asList(created.getVersion(), null)) {
            assertThatThrownBy(() -> dispatchOfficeService.deleteOffice(created.getId(), version))
                    .isInstanceOfSatisfying(BusinessException.class, e -> {
                        assertThat(e.getCode()).isEqualTo(409);
                        assertThat(e.getMessageKey()).isEqualTo("dispatchMgmt.error.versionConflict");
                    });
        }
        assertThat(dispatchOfficeService.listOffices())
                .extracting(DispatchOffice::getId).contains(created.getId());
    }

    @Test
    void 法人は登録済みの発行法人だけを選べる() {
        TenantTestSecurity.bindAs("default", "HR");
        assertThat(dispatchOfficeService.listLegalEntities())
                .anySatisfy(o -> {
                    assertThat(o.getId()).isEqualTo(LEGAL_ENTITY_ID);
                    assertThat(o.getName()).isEqualTo("架空法人" + LEGAL_ENTITY_ID);
                });
        assertThatThrownBy(() -> dispatchOfficeService.createOffice(request("誤った法人", 987_102_999L, false)))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(400);
                    assertThat(e.getMessageKey()).isEqualTo("dispatchMgmt.validation.legalEntityNotFound");
                });
        TenantTestSecurity.bindAs("default", "マネージャー");
        assertThatThrownBy(() -> dispatchOfficeService.listLegalEntities())
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(403));
    }

    @Test
    void profileが使っている事業所は削除できず409で理由が返る() {
        TenantTestSecurity.bindAs("default", "HR");
        DispatchOffice office = dispatchOfficeService.createOffice(request("使用中事業所", LEGAL_ENTITY_ID, false));
        long contractId = insertContract();
        jdbcTemplate.update("INSERT INTO t_contract_compliance_profile "
                        + "(tenant_id, contract_id, dispatch_office_id, version, deleted_flag) "
                        + "VALUES ('default', ?, ?, 0, 0)",
                contractId, office.getId());

        assertThatThrownBy(() -> dispatchOfficeService.deleteOffice(office.getId(), office.getVersion()))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(409);
                    assertThat(e.getMessageKey()).isEqualTo("dispatchMgmt.error.officeInUse");
                });
        // 削除されずに残り、無効化はできる。
        DispatchOfficeSaveRequest deactivate = request("使用中事業所", LEGAL_ENTITY_ID, false);
        deactivate.setStatus("INACTIVE");
        deactivate.setVersion(office.getVersion());
        assertThat(dispatchOfficeService.updateOffice(office.getId(), deactivate).getStatus())
                .isEqualTo("INACTIVE");
    }

    /** #1817: 許可番号の形式。以前から別の形で入っている行は、番号を変えない限り直せる。 */
    @Test
    void 許可番号の形が違う登録を断り_前から入っている番号は妨げない() {
        TenantTestSecurity.bindAs("default", "HR");
        DispatchOfficeSaveRequest invalid = request("形式違い事業所", LEGAL_ENTITY_ID, false);
        invalid.setLicenseNumber("invalid");
        assertThatThrownBy(() -> dispatchOfficeService.createOffice(invalid))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(400);
                    assertThat(e.getMessageKey()).isEqualTo("dispatchMgmt.validation.licenseNumberFormat");
                });

        DispatchOfficeSaveRequest fullWidth = request("全角番号事業所", LEGAL_ENTITY_ID, false);
        fullWidth.setLicenseNumber("派１３－１２３４５６");
        DispatchOffice office = dispatchOfficeService.createOffice(fullWidth);
        assertThat(office.getLicenseNumber()).isEqualTo("派13-123456");

        jdbcTemplate.update("UPDATE m_dispatch_office SET license_number = ? WHERE id = ?", "旧番号", office.getId());
        DispatchOfficeSaveRequest keep = request("全角番号事業所", LEGAL_ENTITY_ID, false);
        keep.setLicenseNumber("旧番号");
        keep.setStatus("INACTIVE");
        keep.setVersion(office.getVersion());
        assertThat(dispatchOfficeService.updateOffice(office.getId(), keep).getStatus()).isEqualTo("INACTIVE");
    }

    private DispatchOfficeSaveRequest request(String name, Long legalEntityId, boolean defaultFlag) {
        DispatchOfficeSaveRequest request = new DispatchOfficeSaveRequest();
        request.setLegalEntityId(legalEntityId);
        request.setName(name);
        request.setAddress("東京都千代田区1-1");
        request.setPhone("03-0000-0000");
        request.setLicenseNumber("派13-000000");
        request.setLicenseValidTo(LocalDate.of(2030, 3, 31));
        request.setFiscalYearEndMonth(3);
        request.setDefaultFlag(defaultFlag);
        request.setStatus("ACTIVE");
        return request;
    }

    private Integer defaultFlagOf(List<DispatchOffice> offices, Long id) {
        return offices.stream().filter(o -> o.getId().equals(id)).findFirst()
                .orElseThrow().getDefaultFlag();
    }

    private Integer versionOf(List<DispatchOffice> offices, Long id) {
        return offices.stream().filter(o -> o.getId().equals(id)).findFirst()
                .orElseThrow().getVersion();
    }

    /** profileのFKを満たす最小の契約行を作る（実在の会社・個人のデータは使わない）。 */
    private long insertContract() {
        jdbcTemplate.update("INSERT INTO m_customer (tenant_id, legal_entity_id, company_name) "
                + "VALUES ('default', 1, 'dispatch office test customer')");
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name='dispatch office test customer'", Long.class);
        jdbcTemplate.update("INSERT INTO t_engineer "
                + "(tenant_id, legal_entity_id, full_name, employment_type, status) "
                + "VALUES ('default', 1, 'dispatch office test engineer', '正社員', 'Bench')");
        Long engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name='dispatch office test engineer'", Long.class);
        jdbcTemplate.update("INSERT INTO t_project (legal_entity_id, project_name, customer_id) "
                + "VALUES (1, 'dispatch office test project', ?)", customerId);
        Long projectId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name='dispatch office test project'", Long.class);
        jdbcTemplate.update("INSERT INTO t_contract "
                        + "(tenant_id, legal_entity_id, engineer_id, project_id, customer_id, contract_type, "
                        + "start_date, end_date, status, selling_price, cost_price, contract_no) "
                        + "VALUES ('default', 1, ?, ?, ?, '派遣', '2026-01-01', '2026-12-31', "
                        + "'稼動中', 100, 50, 'C-DISPATCH-OFFICE-1')",
                engineerId, projectId, customerId);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM t_contract WHERE engineer_id=?", Long.class, engineerId);
    }

    @Test
    void 同じ内容の事業所を2回登録すると409になる() {
        TenantTestSecurity.bindAs("default", "HR");
        dispatchOfficeService.createOffice(request("二重登録の事業所", LEGAL_ENTITY_ID, false));
        assertThatThrownBy(() -> dispatchOfficeService.createOffice(request("二重登録の事業所", LEGAL_ENTITY_ID, false)))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(409);
                    assertThat(e.getMessageKey()).isEqualTo("dispatchMgmt.error.duplicateOffice");
                });
        // 別の法人なら同じ名前で登録できる。
        assertThat(dispatchOfficeService.createOffice(request("二重登録の事業所", OTHER_LEGAL_ENTITY_ID, false)).getId())
                .isNotNull();
    }
}
