package com.ses.service.impl;

import com.ses.config.LoginUser;
import com.ses.dto.resume.ReviewedResumeDto;
import com.ses.entity.Engineer;
import com.ses.entity.SkillTag;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.SkillTagMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.ResumeIngestionService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.LegalEntityContextService;
import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 実 MySQL 8（STRICT_TRANS_TABLES + ENUM 制約）で、マスタ未登録スキルを含むスキルシート確定が
 * m_skill_tag.category の ENUM 違反にならず登録できることを検証する（Issue #508）。
 */
@SpringBootTest(properties = "app.security.oidc.tenant-id=")
@ActiveProfiles("test")
@Tag("mysql")
@Testcontainers
class ResumeIngestionConfirmUnknownSkillMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_resume_confirm_skill")
            .withUsername("root")
            .withPassword("ses");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.sql.init.mode", () -> "never");
    }

    @Autowired
    private ResumeIngestionService resumeIngestionService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SkillTagMapper skillTagMapper;

    @Autowired
    private EngineerMapper engineerMapper;

    @Autowired
    private SysUserMapper sysUserMapper;

    @Autowired
    private LegalEntityContextService legalEntityContextService;

    @BeforeEach
    void setUpContext() {
        AccountingTenantContextHolder.setTenantId("default");
        SysUser admin = sysUserMapper.selectByUsername("admin");
        List<SimpleGrantedAuthority> auths = List.of(new SimpleGrantedAuthority("ROLE_管理者"));
        LoginUser principal = new LoginUser(admin, auths, "default");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, "N/A", auths));
    }

    @AfterEach
    void clearContext() {
        AccountingTenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void マスタ未登録のスキル名を含むスキルシート確定が実MySQLで成功する() {
        String unknownSkill = "COBOL";
        String storedJson = "{\"engineer\":{\"fullName\":\"テスト 太郎\"},"
                + "\"skills\":[{\"name\":\"" + unknownSkill + "\",\"proficiency\":\"中級\",\"experienceYears\":3,"
                + "\"notes\":[{\"field\":\"proficiency\",\"status\":\"INFERRED\",\"raw\":\"○\","
                + "\"source\":\"スキルシート!B3\",\"message\":\"推定\",\"requiresConfirmation\":false}]}],"
                + "\"careers\":[],\"warnings\":[]}";

        jdbcTemplate.update(
                "INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                        + "VALUES (1, 'ORG-TEST', 'テスト組織', '事業部', '2020-01-01', '有効', 0)");
        Long legalEntityId = legalEntityContextService.requireCurrentLegalEntityId();
        KeyHolder keyHolder = new GeneratedKeyHolder();
        String storedFile = "resume-" + UUID.randomUUID() + ".xlsx";
        jdbcTemplate.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO t_resume_ingestion (tenant_id, legal_entity_id, original_file_name, stored_file_name, status, parsed_json, version, deleted_flag) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, 0)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, "default");
            ps.setLong(2, legalEntityId);
            ps.setString(3, "sample.xlsx");
            ps.setString(4, storedFile);
            ps.setString(5, "要確認");
            ps.setString(6, storedJson);
            ps.setInt(7, 0);
            return ps;
        }, keyHolder);
        long jobId = keyHolder.getKey().longValue();

        ReviewedResumeDto dto = new ReviewedResumeDto();
        ReviewedResumeDto.EngineerPart ep = new ReviewedResumeDto.EngineerPart();
        ep.setFullName("テスト 太郎");
        ep.setEmploymentType("正社員");
        dto.setEngineer(ep);
        ReviewedResumeDto.SkillPart sp = new ReviewedResumeDto.SkillPart();
        sp.setName(unknownSkill);
        sp.setProficiency("中級");
        sp.setExperienceYears(3);
        dto.setSkills(List.of(sp));

        Long engineerId = resumeIngestionService.confirm(jobId, dto);

        assertThat(engineerId).isNotNull();
        Engineer engineer = engineerMapper.selectById(engineerId);
        assertThat(engineer).isNotNull();
        assertThat(engineer.getFullName()).isEqualTo("テスト 太郎");

        SkillTag createdTag = skillTagMapper.selectList(null).stream()
                .filter(t -> unknownSkill.equals(t.getSkillName()))
                .findFirst()
                .orElse(null);
        assertThat(createdTag).isNotNull();
        assertThat(createdTag.getCategory()).isEqualTo("その他");
    }
}
