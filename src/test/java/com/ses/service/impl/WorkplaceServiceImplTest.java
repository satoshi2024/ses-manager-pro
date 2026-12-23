package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.workplace.WorkplaceDto;
import com.ses.dto.workplace.WorkplaceLimitationNoticeCreateRequest;
import com.ses.dto.workplace.WorkplaceSaveRequest;
import com.ses.dto.workplace.WorkplaceUnitSaveRequest;
import com.ses.mapper.ComplianceResponsibleAssignmentMapper;
import com.ses.mapper.ContractComplianceProfileMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.WorkplaceLimitationNoticeMapper;
import com.ses.mapper.WorkplaceMapper;
import com.ses.mapper.WorkplaceUnitMapper;
import com.ses.service.WorkplaceService;
import com.ses.service.security.DataScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * 就業事業所・組織単位・抵触日通知（#1020）のH2テスト。
 * データスコープはモックし、ロール表と事業所まわりの規則をここで確かめる
 * （スコープ自体の判定は DataScopeService 側のテストが持つ）。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@com.ses.test.EnableDefaultTenantTestContext
class WorkplaceServiceImplTest {

    @Autowired private WorkplaceMapper workplaceMapper;
    @Autowired private WorkplaceUnitMapper workplaceUnitMapper;
    @Autowired private WorkplaceLimitationNoticeMapper limitationNoticeMapper;
    @Autowired private CustomerMapper customerMapper;
    @Autowired private ContractComplianceProfileMapper profileMapper;
    @Autowired private ComplianceResponsibleAssignmentMapper assignmentMapper;
    @Autowired private JdbcTemplate jdbcTemplate;

    private DataScopeService dataScopeService;
    private WorkplaceService service;
    private long customerId;
    private long otherCustomerId;

    @BeforeEach
    void setUp() {
        dataScopeService = mock(DataScopeService.class);
        service = new WorkplaceServiceImpl(workplaceMapper, workplaceUnitMapper, limitationNoticeMapper,
                customerMapper, profileMapper, assignmentMapper, dataScopeService);
        customerId = insertCustomer("架空顧客A");
        otherCustomerId = insertCustomer("架空顧客B");
        authenticate("管理者");
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 顧客1件へ事業所2件と組織単位2件を登録できる() {
        WorkplaceDto first = service.create(customerId, workplaceRequest("架空事業所1"));
        WorkplaceDto second = service.create(customerId, workplaceRequest("架空事業所2"));
        service.createUnit(customerId, first.getId(), unitRequest("架空組織1"));
        service.createUnit(customerId, first.getId(), unitRequest("架空組織2"));

        List<WorkplaceDto> list = service.list(customerId);
        assertEquals(2, list.size());
        WorkplaceDto listed = list.stream().filter(w -> w.getId().equals(first.getId()))
                .findFirst().orElseThrow();
        assertEquals(2, listed.getUnits().size());
        assertEquals("ACTIVE", listed.getStatus());
        assertTrue(list.stream().anyMatch(w -> w.getId().equals(second.getId())));
        verify(dataScopeService, org.mockito.Mockito.atLeastOnce()).assertAllowedCustomer(customerId);
    }

    @Test
    void 他顧客の事業所と組織単位のIDは404で漏らさない() {
        WorkplaceDto other = service.create(otherCustomerId, workplaceRequest("他顧客事業所"));
        var unit = service.createUnit(otherCustomerId, other.getId(), unitRequest("他顧客組織"));

        WorkplaceSaveRequest update = workplaceRequest("書き換え");
        update.setVersion(other.getVersion());
        assertEquals(404, assertThrows(BusinessException.class,
                () -> service.update(customerId, other.getId(), update)).getCode());
        assertEquals(404, assertThrows(BusinessException.class,
                () -> service.createUnit(customerId, other.getId(), unitRequest("混入組織"))).getCode());
        WorkplaceDto mine = service.create(customerId, workplaceRequest("自顧客事業所"));
        WorkplaceUnitSaveRequest unitUpdate = unitRequest("書き換え組織");
        unitUpdate.setVersion(unit.getVersion());
        assertEquals(404, assertThrows(BusinessException.class,
                () -> service.updateUnit(customerId, mine.getId(), unit.getId(), unitUpdate)).getCode());
        assertEquals(404, assertThrows(BusinessException.class,
                () -> service.list(999999999L)).getCode());
    }

    @Test
    void 使用中の事業所と組織単位は削除できず無効化だけできる() {
        WorkplaceDto workplace = service.create(customerId, workplaceRequest("使用中事業所"));
        var unit = service.createUnit(customerId, workplace.getId(), unitRequest("使用中組織"));
        insertProfileUsing(workplace.getId(), unit.getId());

        BusinessException workplaceError = assertThrows(BusinessException.class,
                () -> service.delete(customerId, workplace.getId(), workplace.getVersion()));
        assertEquals(409, workplaceError.getCode());
        assertEquals("error.workplace.inUseByProfile", workplaceError.getMessageKey());
        BusinessException unitError = assertThrows(BusinessException.class,
                () -> service.deleteUnit(customerId, workplace.getId(), unit.getId(), unit.getVersion()));
        assertEquals(409, unitError.getCode());
        assertEquals("error.workplace.unitInUseByProfile", unitError.getMessageKey());

        WorkplaceSaveRequest deactivate = workplaceRequest("使用中事業所");
        deactivate.setStatus("INACTIVE");
        deactivate.setVersion(workplace.getVersion());
        assertEquals("INACTIVE", service.update(customerId, workplace.getId(), deactivate).getStatus());
        // 無効化しても過去の参照のため行は残る
        assertEquals(1, service.list(customerId).size());
    }

    @Test
    void 有効な責任者割当がある事業所は削除できない() {
        WorkplaceDto workplace = service.create(customerId, workplaceRequest("割当事業所"));
        jdbcTemplate.update("INSERT INTO t_compliance_responsible_assignment "
                        + "(tenant_id, workplace_id, user_id, role_code, effective_from, active_slot, assigned_by) "
                        + "VALUES ('default', ?, 1, 'COMPLIANCE_RESPONSIBLE', '2026-01-01 00:00:00', 1, 1)",
                workplace.getId());

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.delete(customerId, workplace.getId(), workplace.getVersion()));
        assertEquals(409, error.getCode());
        assertEquals("error.workplace.inUseByAssignment", error.getMessageKey());
    }

    @Test
    void 未使用の事業所と組織単位は論理削除できる() {
        WorkplaceDto workplace = service.create(customerId, workplaceRequest("削除事業所"));
        var unit = service.createUnit(customerId, workplace.getId(), unitRequest("削除組織"));
        service.deleteUnit(customerId, workplace.getId(), unit.getId(), unit.getVersion());
        service.delete(customerId, workplace.getId(), workplace.getVersion());
        assertTrue(service.list(customerId).isEmpty());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT deleted_flag FROM m_workplace WHERE id = ?", Integer.class, workplace.getId()));
    }

    @Test
    void 削除した事業所と組織単位は同じ名前で登録し直せる() {
        WorkplaceDto kept = service.create(customerId, workplaceRequest("残す事業所"));
        // 2回くり返し、削除済みの行が複数あっても登録できることを確かめる
        for (int i = 0; i < 2; i++) {
            WorkplaceDto workplace = service.create(customerId, workplaceRequest("再登録事業所"));
            service.delete(customerId, workplace.getId(), workplace.getVersion());
            var unit = service.createUnit(customerId, kept.getId(), unitRequest("再登録組織"));
            service.deleteUnit(customerId, kept.getId(), unit.getId(), unit.getVersion());
        }
        service.create(customerId, workplaceRequest("再登録事業所"));
        service.createUnit(customerId, kept.getId(), unitRequest("再登録組織"));
        // 有効な行どうしの重複は今までどおり409
        assertEquals("error.workplace.duplicate", assertThrows(BusinessException.class,
                () -> service.create(customerId, workplaceRequest("再登録事業所"))).getMessageKey());
        assertEquals("error.workplace.unitDuplicate", assertThrows(BusinessException.class,
                () -> service.createUnit(customerId, kept.getId(), unitRequest("再登録組織"))).getMessageKey());
    }

    @Test
    void 抵触日の通知がある事業所は削除できない() {
        WorkplaceDto workplace = service.create(customerId, workplaceRequest("通知あり事業所"));
        service.createLimitationNotice(customerId, workplace.getId(), noticeRequest());
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.delete(customerId, workplace.getId(), workplace.getVersion()));
        assertEquals(409, error.getCode());
        assertEquals("error.workplace.hasLimitationNotice", error.getMessageKey());
        assertEquals(1, service.list(customerId).get(0).getLimitationNotices().size());
    }

    @Test
    void version必須で競合したら409になり上書きされない() {
        WorkplaceDto workplace = service.create(customerId, workplaceRequest("競合事業所"));
        WorkplaceSaveRequest noVersion = workplaceRequest("版なし");
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.update(customerId, workplace.getId(), noVersion)).getCode());

        WorkplaceSaveRequest first = workplaceRequest("先の保存");
        first.setVersion(workplace.getVersion());
        WorkplaceDto updated = service.update(customerId, workplace.getId(), first);

        WorkplaceSaveRequest stale = workplaceRequest("後の上書き");
        stale.setVersion(workplace.getVersion());
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.update(customerId, workplace.getId(), stale)).getCode());
        assertEquals("先の保存", service.list(customerId).get(0).getName());
        assertEquals(updated.getVersion(), service.list(customerId).get(0).getVersion());

        var unit = service.createUnit(customerId, workplace.getId(), unitRequest("競合組織"));
        WorkplaceUnitSaveRequest unitStale = unitRequest("組織の上書き");
        unitStale.setVersion(unit.getVersion() + 1);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.updateUnit(customerId, workplace.getId(), unit.getId(), unitStale)).getCode());
    }

    @Test
    void ロール表どおりに読取と書込を制限する() {
        WorkplaceDto workplace = service.create(customerId, workplaceRequest("ロール事業所"));

        for (String role : List.of("管理者", "HR", "マネージャー", "営業")) {
            authenticate(role);
            assertEquals(1, service.list(customerId).size(), role + "は読める");
        }
        authenticate("要員");
        assertEquals(403, assertThrows(BusinessException.class,
                () -> service.list(customerId)).getCode());

        for (String role : List.of("管理者", "HR", "マネージャー")) {
            authenticate(role);
            WorkplaceDto created = service.create(customerId, workplaceRequest(role + "事業所"));
            service.createUnit(customerId, created.getId(), unitRequest(role + "組織"));
            service.createLimitationNotice(customerId, created.getId(), noticeRequest());
        }
        for (String role : List.of("営業", "要員")) {
            authenticate(role);
            assertEquals(403, assertThrows(BusinessException.class,
                    () -> service.create(customerId, workplaceRequest(role + "不可"))).getCode(), role);
            assertEquals(403, assertThrows(BusinessException.class,
                    () -> service.createUnit(customerId, workplace.getId(), unitRequest("不可組織"))).getCode(), role);
            assertEquals(403, assertThrows(BusinessException.class,
                    () -> service.createLimitationNotice(customerId, workplace.getId(), noticeRequest())).getCode(), role);
            assertEquals(403, assertThrows(BusinessException.class,
                    () -> service.delete(customerId, workplace.getId(), workplace.getVersion())).getCode(), role);
        }
    }

    @Test
    void 抵触日通知は追記でき一覧に含まれる() {
        WorkplaceDto workplace = service.create(customerId, workplaceRequest("通知事業所"));
        var first = service.createLimitationNotice(customerId, workplace.getId(), noticeRequest());
        WorkplaceLimitationNoticeCreateRequest extension = noticeRequest();
        extension.setNoticeReceivedDate(LocalDate.now());
        extension.setLimitationDate(LocalDate.of(2029, 4, 1));
        extension.setExtensionFlag(1);
        service.createLimitationNotice(customerId, workplace.getId(), extension);

        assertEquals(2, service.listLimitationNotices(customerId, workplace.getId()).size());
        assertEquals(2, service.list(customerId).get(0).getLimitationNotices().size());
        assertEquals(LocalDate.of(2028, 4, 1), first.getLimitationDate());

        WorkplaceLimitationNoticeCreateRequest invalid = noticeRequest();
        invalid.setPeriodStartDate(LocalDate.of(2029, 1, 1));
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.createLimitationNotice(customerId, workplace.getId(), invalid)).getCode());

        // #1076: 通知を受けた日に未来の日付は指定できない（当日は可。上の延長通知が当日）
        WorkplaceLimitationNoticeCreateRequest future = noticeRequest();
        future.setNoticeReceivedDate(LocalDate.now().plusDays(1));
        BusinessException futureError = assertThrows(BusinessException.class,
                () -> service.createLimitationNotice(customerId, workplace.getId(), future));
        assertEquals(400, futureError.getCode());
        assertEquals("error.workplace.validation.noticeReceivedDateFuture", futureError.getMessageKey());
        assertEquals(2, service.listLimitationNotices(customerId, workplace.getId()).size(),
                "断った通知は増えない");
    }

    @Test
    void 入力検証はmessage_keyで返す() {
        WorkplaceSaveRequest blank = workplaceRequest(" ");
        assertEquals("error.workplace.validation.nameRequired", assertThrows(BusinessException.class,
                () -> service.create(customerId, blank)).getMessageKey());
        WorkplaceSaveRequest badPeriod = workplaceRequest("期間事業所");
        badPeriod.setValidFrom(LocalDate.of(2026, 4, 1));
        badPeriod.setValidTo(LocalDate.of(2026, 3, 31));
        assertEquals("error.workplace.validation.dateOrder", assertThrows(BusinessException.class,
                () -> service.create(customerId, badPeriod)).getMessageKey());
        WorkplaceSaveRequest badStatus = workplaceRequest("状態事業所");
        badStatus.setStatus("UNKNOWN");
        assertEquals("error.workplace.validation.statusInvalid", assertThrows(BusinessException.class,
                () -> service.create(customerId, badStatus)).getMessageKey());
    }

    private void authenticate(String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("workplace-test-user", null,
                        List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    private long insertCustomer(String companyName) {
        jdbcTemplate.update("INSERT INTO m_customer (company_name) VALUES (?)", companyName);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name = ?", Long.class, companyName);
    }

    private void insertProfileUsing(long workplaceId, long unitId) {
        jdbcTemplate.update("INSERT INTO t_engineer (full_name, employment_type, status) "
                + "VALUES ('架空要員', '正社員', 'Bench')");
        Long engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name = '架空要員'", Long.class);
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id) VALUES ('架空案件', ?)",
                customerId);
        Long projectId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name = '架空案件'", Long.class);
        jdbcTemplate.update("INSERT INTO t_contract "
                        + "(engineer_id, project_id, customer_id, contract_type, start_date, end_date, status, "
                        + "selling_price, cost_price) VALUES (?, ?, ?, '派遣', '2026-01-01', '2026-12-31', "
                        + "'稼動中', 100, 50)",
                engineerId, projectId, customerId);
        Long contractId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_contract WHERE engineer_id = ?", Long.class, engineerId);
        jdbcTemplate.update("INSERT INTO t_contract_compliance_profile "
                        + "(tenant_id, contract_id, workplace_id, workplace_unit_id) VALUES ('default', ?, ?, ?)",
                contractId, workplaceId, unitId);
    }

    private WorkplaceSaveRequest workplaceRequest(String name) {
        WorkplaceSaveRequest request = new WorkplaceSaveRequest();
        request.setName(name);
        request.setAddress("架空県架空市1-1");
        request.setPhone("000-0000-0000");
        request.setValidFrom(LocalDate.of(2026, 4, 1));
        return request;
    }

    private WorkplaceUnitSaveRequest unitRequest(String name) {
        WorkplaceUnitSaveRequest request = new WorkplaceUnitSaveRequest();
        request.setName(name);
        request.setHeadTitle("架空部長");
        request.setValidFrom(LocalDate.of(2026, 4, 1));
        return request;
    }

    private WorkplaceLimitationNoticeCreateRequest noticeRequest() {
        WorkplaceLimitationNoticeCreateRequest request = new WorkplaceLimitationNoticeCreateRequest();
        request.setNoticeReceivedDate(LocalDate.of(2026, 3, 1));
        request.setPeriodStartDate(LocalDate.of(2025, 4, 1));
        request.setLimitationDate(LocalDate.of(2028, 4, 1));
        request.setExtensionFlag(0);
        request.setNoticeMethod("書面");
        return request;
    }
}
