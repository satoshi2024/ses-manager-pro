package com.ses.service.certificationlearninggap;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.config.LoginUser;
import com.ses.dto.certificationlearninggap.CertificationLearningGapFilter;
import com.ses.dto.certificationlearninggap.CertificationLearningGapRow;
import com.ses.entity.Engineer;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.LifecycleCaseMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 資格・学習gapのEngineer母集団が明示的tenant ownershipで分離されることをH2で検証する。 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class CertificationLearningGapTenantOwnershipIntegrationTest {

    @Autowired
    private CertificationLearningGapQueryService queryService;

    @Autowired
    private EngineerMapper engineerMapper;

    @Autowired
    private LifecycleCaseMapper lifecycleCaseMapper;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void fullAccessでも現在tenantのEngineerだけをlistDetailCountExportする() {
        Engineer tenantA = insertEngineer("tenant-a", "資格なしA");
        Engineer tenantB = insertEngineer("tenant-b", "資格なしB");
        Authentication authentication = authentication("tenant-a");
        SecurityContextHolder.getContext().setAuthentication(authentication);
        AccountingTenantContextHolder.setTenantId("tenant-a");

        CertificationLearningGapFilter filter = new CertificationLearningGapFilter(
                null, null, null, null, null, LocalDate.now(), null, null);
        Page<CertificationLearningGapRow> page = queryService.page(filter, 1, 100, authentication);

        assertEquals(List.of(tenantA.getId()), page.getRecords().stream()
                .map(CertificationLearningGapRow::engineerId).toList());
        assertEquals(1, queryService.count(filter, authentication));
        assertEquals(List.of(tenantA.getId()), queryService.export(filter, authentication).stream()
                .map(CertificationLearningGapRow::engineerId).toList());
        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> queryService.detail(tenantB.getId(), filter, authentication));
    }

    @Test
    void 退職絞り込みで退社要員の資格記録が管理者とHRに見え営業には見えない() {
        // #766: 母集団が退社者を外していたため「退職」絞り込みが常に0件だった。
        String tenantId = "tenant-resigned-" + System.nanoTime();
        LocalDate resignedOn = LocalDate.of(2026, 12, 20);
        Engineer resigned = Engineer.builder()
                .tenantId(tenantId)
                .fullName("退社資格要員")
                .status("Bench")
                .employmentType("正社員")
                .resignedAt(resignedOn)
                .build();
        engineerMapper.insert(resigned);
        Engineer active = insertEngineer(tenantId, "在籍資格要員");
        insertResignationCase(tenantId, resigned.getId(), resignedOn);
        insertCertificationRecord(tenantId, resigned.getId());

        AccountingTenantContextHolder.setTenantId(tenantId);
        CertificationLearningGapFilter resignedFilter = new CertificationLearningGapFilter(
                null, null, null, "RESIGNED", null, resignedOn.plusDays(1), null, null);
        CertificationLearningGapFilter allFilter = new CertificationLearningGapFilter(
                null, null, null, null, null, resignedOn.plusDays(1), null, null);

        for (String role : List.of("管理者", "HR")) {
            Authentication authentication = authentication(tenantId, role);
            SecurityContextHolder.getContext().setAuthentication(authentication);
            Page<CertificationLearningGapRow> page = queryService.page(resignedFilter, 1, 100, authentication);
            assertEquals(List.of(resigned.getId()), page.getRecords().stream()
                    .map(CertificationLearningGapRow::engineerId).toList(), role + "の退職絞り込み");
            assertEquals("RESIGNED", page.getRecords().get(0).lifecycleState());
            assertEquals(1, page.getRecords().get(0).certifications().size(), role + "に資格記録が見える");
            assertEquals("退社者ベンダー認定", page.getRecords().get(0).certifications().get(0).certificationDisplayName());
            assertTrue(queryService.page(allFilter, 1, 100, authentication).getRecords().stream()
                    .anyMatch(row -> resigned.getId().equals(row.engineerId())), role + "のすべてにも出る");
            assertEquals(resigned.getId(),
                    queryService.detail(resigned.getId(), allFilter, authentication).engineerId());
        }

        Authentication sales = authentication(tenantId, "営業");
        SecurityContextHolder.getContext().setAuthentication(sales);
        assertTrue(queryService.page(resignedFilter, 1, 100, sales).getRecords().isEmpty(),
                "営業には退社者を見せない");
        assertTrue(queryService.page(allFilter, 1, 100, sales).getRecords().stream()
                .noneMatch(row -> resigned.getId().equals(row.engineerId())), "営業のすべてにも退社者は出ない");
        assertTrue(queryService.page(allFilter, 1, 100, sales).getRecords().stream()
                .anyMatch(row -> active.getId().equals(row.engineerId())), "在籍者は営業にも従来どおり出る");
    }

    private void insertResignationCase(String tenantId, Long engineerId, LocalDate anchorDate) {
        com.ses.entity.LifecycleCase lifecycleCase = new com.ses.entity.LifecycleCase();
        lifecycleCase.setTenantId(tenantId);
        lifecycleCase.setCaseNo("LC-766-" + System.nanoTime());
        lifecycleCase.setLifecycleType("RESIGNATION");
        lifecycleCase.setEngineerId(engineerId);
        lifecycleCase.setTemplateId(1L);
        lifecycleCase.setTemplateVersion(1);
        lifecycleCase.setAnchorDate(anchorDate);
        lifecycleCase.setStatus("COMPLETED");
        lifecycleCase.setTitle("退社");
        lifecycleCase.setApplicantUserId(1L);
        lifecycleCase.setEngineerSnapshotJson("{}");
        lifecycleCase.setCompletedAt(anchorDate.atTime(10, 0));
        lifecycleCase.setCompletedBy(1L);
        lifecycleCaseMapper.insert(lifecycleCase);
    }

    private void insertCertificationRecord(String tenantId, Long engineerId) {
        String suffix = String.valueOf(System.nanoTime());
        jdbcTemplate.update("INSERT INTO m_certification (tenant_id, issuer_key, name_key, identity_key, display_name) "
                        + "VALUES (?, ?, ?, ?, ?)",
                tenantId, "issuer-" + suffix, "name-" + suffix, "identity-" + suffix, "退社者ベンダー認定");
        Long certificationId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_certification WHERE tenant_id = ? AND identity_key = ?",
                Long.class, tenantId, "identity-" + suffix);
        long continuityGroupId = System.nanoTime();
        jdbcTemplate.update("INSERT INTO t_certification_continuity_group "
                        + "(tenant_id, engineer_id, certification_id, continuity_group_id) VALUES (?, ?, ?, ?)",
                tenantId, engineerId, certificationId, continuityGroupId);
        jdbcTemplate.update("INSERT INTO t_engineer_certification "
                        + "(tenant_id, engineer_id, certification_id, continuity_group_id, acquired_on, record_state, current_flag, current_holder_key) "
                        + "VALUES (?, ?, ?, ?, ?, 'DRAFT', 1, ?)",
                tenantId, engineerId, certificationId, continuityGroupId, LocalDate.of(2026, 1, 10), continuityGroupId);
    }

    private Engineer insertEngineer(String tenantId, String name) {
        Engineer engineer = Engineer.builder()
                .tenantId(tenantId)
                .fullName(name)
                .status("稼動中")
                .employmentType("正社員")
                .build();
        engineerMapper.insert(engineer);
        return engineer;
    }

    private Authentication authentication(String tenantId) {
        return authentication(tenantId, "管理者");
    }

    private Authentication authentication(String tenantId, String role) {
        SysUser user = SysUser.builder()
                .username("nf03-" + role + "-" + tenantId)
                .tenantId(tenantId)
                .role(role)
                .status(1)
                .build();
        LoginUser principal = new LoginUser(user,
                List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        return new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
    }
}
