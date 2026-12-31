package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.config.AiConfig;
import com.ses.dto.projectingestion.ReviewedProjectDto;
import com.ses.entity.Customer;
import com.ses.entity.ProjectIngestion;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.ProjectIngestionMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.DocumentTextExtractor;
import com.ses.service.FileStorageService;
import com.ses.service.ProjectIngestionService;
import com.ses.service.ProjectService;
import com.ses.service.ProjectSkillService;
import com.ses.service.SkillTagResolver;
import com.ses.service.ai.ProjectParseService;
import com.ses.service.security.LegalEntityContextService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class ProjectIngestionServiceImplTest {

    @Mock private FileStorageService fileStorageService;
    @Mock private DocumentTextExtractor documentTextExtractor;
    @Mock private ProjectParseService projectParseService;
    @Mock private ProjectService projectService;
    @Mock private ProjectSkillService projectSkillService;
    @Mock private SkillTagResolver skillTagResolver;
    @Mock private AiConfig aiConfig;
    @Mock private ObjectMapper objectMapper;
    @Mock private ObjectProvider<ProjectIngestionService> selfProvider;
    @Mock private ProjectIngestionMapper projectIngestionMapper;
    @Mock private LegalEntityContextService legalEntityContextService;
    @Mock private CustomerMapper customerMapper;
    @Mock private com.ses.service.security.DataScopeService dataScopeService;

    @InjectMocks
    private ProjectIngestionServiceImpl service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        // 乱数順で Spring コンテキスト未起動のまま本クラスが先に走ると lambda cache が無く落ちる
        var configuration = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        var assistant = new org.apache.ibatis.builder.MapperBuilderAssistant(configuration, "");
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, ProjectIngestion.class);
        ReflectionTestUtils.setField(service, "baseMapper", projectIngestionMapper);
        ReflectionTestUtils.setField(service, "legalEntityContextService", legalEntityContextService);
        lenient().when(legalEntityContextService.requireCurrentLegalEntityId()).thenReturn(1L);
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void confirm_success() {
        Long jobId = 1L;
        ProjectIngestion job = new ProjectIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setTenantId("default");
        job.setStatus("要確認");
        job.setVersion(0);
        
        when(projectIngestionMapper.selectByIdForUpdateForTenant(jobId, "default")).thenReturn(job);
        when(projectIngestionMapper.confirmForTenant(eq(jobId), eq("default"), eq(100L), any(), eq(0)))
                .thenReturn(1);
        Customer customer = new Customer();
        customer.setId(10L);
        customer.setTenantId("default");
        when(customerMapper.selectByIdForTenant(10L, "default")).thenReturn(customer);

        ReviewedProjectDto dto = new ReviewedProjectDto();
        dto.setVersion(0);
        ReviewedProjectDto.ProjectPart projectPart = new ReviewedProjectDto.ProjectPart();
        projectPart.setCustomerId(10L);
        projectPart.setName("Test Project");
        projectPart.setCustomerId(10L);
        dto.setProject(projectPart);

        // Mock projectService.save to set an ID
        doAnswer(invocation -> {
            com.ses.entity.Project p = invocation.getArgument(0);
            p.setId(100L);
            return true;
        }).when(projectService).save(any(com.ses.entity.Project.class));

        Long newProjectId = service.confirm(jobId, dto);

        assertEquals(100L, newProjectId);
        verify(projectService).save(any(com.ses.entity.Project.class));
    }

    /** #1188: 解析に失敗した行も手入力した内容で確定できる。 */
    @Test
    void confirm_失敗行から手入力で確定できる() {
        Long jobId = 2L;
        ProjectIngestion job = new ProjectIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setTenantId("default");
        job.setStatus("失敗");
        job.setVersion(3);
        job.setErrorMessage("外部サービスを利用できません。");

        when(projectIngestionMapper.selectByIdForUpdateForTenant(jobId, "default")).thenReturn(job);
        when(projectIngestionMapper.confirmForTenant(eq(jobId), eq("default"), eq(100L), any(), eq(3)))
                .thenReturn(1);
        Customer customer = new Customer();
        customer.setId(10L);
        customer.setTenantId("default");
        when(customerMapper.selectByIdForTenant(10L, "default")).thenReturn(customer);
        doAnswer(invocation -> {
            com.ses.entity.Project p = invocation.getArgument(0);
            p.setId(100L);
            return true;
        }).when(projectService).save(any(com.ses.entity.Project.class));

        ReviewedProjectDto dto = new ReviewedProjectDto();
        dto.setVersion(0);
        ReviewedProjectDto.ProjectPart projectPart = new ReviewedProjectDto.ProjectPart();
        projectPart.setCustomerId(10L);
        dto.setVersion(3);
        projectPart.setName("手入力案件");
        dto.setProject(projectPart);

        assertEquals(100L, service.confirm(jobId, dto));
    }

    @Test
    void confirm_failsIfAlreadyConfirmed() {
        Long jobId = 1L;
        ProjectIngestion job = new ProjectIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setTenantId("default");
        job.setStatus("要確認");
        job.setVersion(0);
        job.setConvertedProjectId(100L); // Already confirmed
        
        when(projectIngestionMapper.selectByIdForUpdateForTenant(jobId, "default")).thenReturn(job);

        ReviewedProjectDto dto = new ReviewedProjectDto();
        dto.setVersion(0);
        ReviewedProjectDto.ProjectPart projectPart = new ReviewedProjectDto.ProjectPart();
        projectPart.setCustomerId(10L);
        projectPart.setName("Test Project");
        dto.setProject(projectPart);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.confirm(jobId, dto));
        assertTrue(ex.getMessage().contains("alreadyConfirmed"));
    }
    
    @Test
    void confirm_failsIfUpdateCountZero() {
        Long jobId = 1L;
        ProjectIngestion job = new ProjectIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setTenantId("default");
        job.setStatus("要確認");
        job.setVersion(0);
        
        when(projectIngestionMapper.selectByIdForUpdateForTenant(jobId, "default")).thenReturn(job);
        when(projectIngestionMapper.confirmForTenant(eq(jobId), eq("default"), eq(100L), any(), eq(0)))
                .thenReturn(0);
        Customer customer = new Customer();
        customer.setId(10L);
        customer.setTenantId("default");
        when(customerMapper.selectByIdForTenant(10L, "default")).thenReturn(customer);

        ReviewedProjectDto dto = new ReviewedProjectDto();
        dto.setVersion(0);
        ReviewedProjectDto.ProjectPart projectPart = new ReviewedProjectDto.ProjectPart();
        projectPart.setCustomerId(10L);
        projectPart.setName("Test Project");
        projectPart.setCustomerId(10L);
        dto.setProject(projectPart);

        // Mock projectService.save to set an ID
        doAnswer(invocation -> {
            com.ses.entity.Project p = invocation.getArgument(0);
            p.setId(100L);
            return true;
        }).when(projectService).save(any(com.ses.entity.Project.class));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.confirm(jobId, dto));
        assertTrue(ex.getMessage().contains("alreadyConfirmed"));
    }

    @Test
    void reject_success() {
        Long jobId = 1L;
        ProjectIngestion job = new ProjectIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setTenantId("default");
        job.setStatus("要確認");
        job.setVersion(0);
        
        when(projectIngestionMapper.selectByIdForUpdateForTenant(jobId, "default")).thenReturn(job);
        when(projectIngestionMapper.rejectForTenant(eq(jobId), eq("default"), eq("Not suitable"), eq(0)))
                .thenReturn(1);

        service.reject(jobId, "Not suitable");

        verify(projectIngestionMapper).rejectForTenant(eq(jobId), eq("default"), eq("Not suitable"), eq(0));
    }

    @Test
    void parseAsync_usesExplicitTenantAndClearsContextAfterWorkerReturns() {
        AccountingTenantContextHolder.clear();
        when(projectIngestionMapper.selectByIdForTenant(99L, "tenant-a")).thenReturn(null);

        service.parseAsync(99L, "tenant-a");

        verify(projectIngestionMapper).selectByIdForTenant(99L, "tenant-a");
        assertNull(AccountingTenantContextHolder.getExplicitTenantId());
    }

    @Test
    void parseAsync_succeedsWithoutSecurityContext_transitionsToReview() throws Exception {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();

        ProjectIngestion pending = new ProjectIngestion();
        pending.setId(20L);
        pending.setTenantId("default");
        pending.setLegalEntityId(1L);
        pending.setSourceType("PASTE");
        pending.setRawText("Java開発案件");
        pending.setStatus("取込待ち");
        pending.setVersion(0);

        ProjectIngestion parsing = new ProjectIngestion();
        parsing.setId(20L);
        parsing.setTenantId("default");
        parsing.setLegalEntityId(1L);
        parsing.setSourceType("PASTE");
        parsing.setRawText("Java開発案件");
        parsing.setStatus("抽出中");
        parsing.setVersion(1);

        com.ses.dto.projectingestion.ParsedProjectDto parsed = new com.ses.dto.projectingestion.ParsedProjectDto();
        when(projectIngestionMapper.selectByIdForTenant(20L, "default")).thenReturn(pending, parsing);
        when(projectIngestionMapper.casStatusForTenant(20L, "default", "取込待ち", "抽出中", 0)).thenReturn(1);
        when(projectParseService.parse("Java開発案件")).thenReturn(parsed);
        when(objectMapper.writeValueAsString(parsed)).thenReturn("{\"project\":{\"name\":\"Java開発案件\"}}");
        when(aiConfig.getProvider()).thenReturn("mock");
        when(aiConfig.getModel()).thenReturn("mock");
        when(projectIngestionMapper.saveParsedForTenant(eq(20L), eq("default"), eq("Java開発案件"),
                anyString(), eq("mock"), eq("mock"), eq(1))).thenReturn(1);

        service.parseAsync(20L, "default", 1L);

        verify(legalEntityContextService, never()).requireCurrentLegalEntityId();
        verify(legalEntityContextService, never()).assertCurrent(any());
        verify(legalEntityContextService, times(2)).assertSame(1L, 1L);
        verify(projectIngestionMapper).saveParsedForTenant(eq(20L), eq("default"), eq("Java開発案件"),
                anyString(), eq("mock"), eq("mock"), eq(1));
        assertNull(AccountingTenantContextHolder.getExplicitTenantId());
    }

    @Test
    void parseAsync_操作利用者が解析中のactorになり未指定時はjob作成者へ倒れる() throws Exception {
        // #819レビュー指摘: 非同期解析中のgateway呼出し（projectParseService経由）に
        // 操作利用者が渡ること。未指定時はjob作成者。
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
        java.util.List<Long> seenActorIds = new java.util.ArrayList<>();
        when(projectParseService.parse(anyString())).thenAnswer(invocation -> {
            var actor = com.ses.common.audit.ExecutionActorContext.current();
            seenActorIds.add(actor == null ? null : actor.humanUserId());
            return new com.ses.dto.projectingestion.ParsedProjectDto();
        });
        when(objectMapper.writeValueAsString(any())).thenReturn("{}");
        when(aiConfig.getProvider()).thenReturn("mock");
        when(aiConfig.getModel()).thenReturn("mock");

        for (long[] ids : new long[][] {{20L, 42L}, {21L, -1L}}) {
            long jobId = ids[0];
            ProjectIngestion pending = new ProjectIngestion();
            pending.setId(jobId);
            pending.setTenantId("default");
            pending.setLegalEntityId(1L);
            pending.setSourceType("PASTE");
            pending.setRawText("Java開発案件");
            pending.setStatus("取込待ち");
            pending.setVersion(0);
            pending.setCreatedBy(7L);
            ProjectIngestion parsing = new ProjectIngestion();
            parsing.setId(jobId);
            parsing.setTenantId("default");
            parsing.setLegalEntityId(1L);
            parsing.setSourceType("PASTE");
            parsing.setRawText("Java開発案件");
            parsing.setStatus("抽出中");
            parsing.setVersion(1);
            parsing.setCreatedBy(7L);
            when(projectIngestionMapper.selectByIdForTenant(jobId, "default"))
                    .thenReturn(pending, parsing);
            when(projectIngestionMapper.casStatusForTenant(jobId, "default", "取込待ち", "抽出中", 0))
                    .thenReturn(1);
            when(projectIngestionMapper.saveParsedForTenant(eq(jobId), eq("default"), anyString(),
                    anyString(), eq("mock"), eq("mock"), eq(1))).thenReturn(1);
            if (ids[1] > 0) {
                service.parseAsync(jobId, "default", 1L, ids[1]);
            } else {
                service.parseAsync(jobId, "default", 1L);
            }
            // 解析後はactorが残らないこと
            assertNull(com.ses.common.audit.ExecutionActorContext.current());
        }
        assertEquals(java.util.List.of(42L, 7L), seenActorIds);
    }

    @Test
    void confirm_寄せたスキル名はレビューメモに残る() {
        ProjectIngestion job = new ProjectIngestion();
        job.setId(1L);
        job.setLegalEntityId(1L);
        job.setTenantId("default");
        job.setStatus("要確認");
        job.setVersion(0);
        when(projectIngestionMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(job);
        org.mockito.ArgumentCaptor<String> note = org.mockito.ArgumentCaptor.forClass(String.class);
        when(projectIngestionMapper.confirmForTenant(eq(1L), eq("default"), eq(100L), note.capture(), eq(0)))
                .thenReturn(1);
        Customer customer = new Customer();
        customer.setId(10L);
        customer.setTenantId("default");
        when(customerMapper.selectByIdForTenant(10L, "default")).thenReturn(customer);
        when(skillTagResolver.resolveOrCreateDetailed("Java17")).thenReturn(
                new SkillTagResolver.ResolvedSkill(100L, "Java17", "Java", true));
        doAnswer(invocation -> {
            com.ses.entity.Project project = invocation.getArgument(0);
            project.setId(100L);
            return true;
        }).when(projectService).save(any(com.ses.entity.Project.class));

        ReviewedProjectDto dto = new ReviewedProjectDto();
        dto.setVersion(0);
        ReviewedProjectDto.ProjectPart projectPart = new ReviewedProjectDto.ProjectPart();
        projectPart.setCustomerId(10L);
        projectPart.setName("Test Project");
        dto.setProject(projectPart);
        ReviewedProjectDto.SkillPart skill = new ReviewedProjectDto.SkillPart();
        skill.setName("Java17");
        dto.setSkills(java.util.List.of(skill));

        assertEquals(100L, service.confirm(1L, dto));
        assertTrue(note.getValue().contains("スキル名の寄せ: 「Java17」→「Java」"));
    }

    @Test
    void confirm_顧客未選択は定義済みキーの400になる() {
        // #290: 画面に顧客欄が無く毎回汎用エラーになっていた。サーバー側は
        // messages*.properties に定義のあるキーで理由を返すこと。
        ProjectIngestion job = new ProjectIngestion();
        job.setId(1L);
        job.setLegalEntityId(1L);
        job.setTenantId("default");
        job.setStatus("要確認");
        job.setVersion(0);
        when(projectIngestionMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(job);

        ReviewedProjectDto dto = new ReviewedProjectDto();
        dto.setVersion(0);
        ReviewedProjectDto.ProjectPart projectPart = new ReviewedProjectDto.ProjectPart();
        projectPart.setName("Test Project");
        dto.setProject(projectPart);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.confirm(1L, dto));
        assertEquals(400, ex.getCode());
        assertEquals("error.project.validation.customerRequired", ex.getMessageKey());
        verify(projectService, never()).save(any(com.ses.entity.Project.class));
    }

    private ReviewedProjectDto reviewInReviewState(java.util.function.Consumer<ReviewedProjectDto.ProjectPart> edit) {
        ProjectIngestion job = new ProjectIngestion();
        job.setId(1L);
        job.setLegalEntityId(1L);
        job.setTenantId("default");
        job.setStatus("要確認");
        job.setVersion(0);
        when(projectIngestionMapper.selectByIdForUpdateForTenant(1L, "default")).thenReturn(job);
        ReviewedProjectDto dto = new ReviewedProjectDto();
        dto.setVersion(0);
        ReviewedProjectDto.ProjectPart projectPart = new ReviewedProjectDto.ProjectPart();
        projectPart.setName("Test Project");
        projectPart.setCustomerId(10L);
        edit.accept(projectPart);
        dto.setProject(projectPart);
        return dto;
    }

    private void assertRejected(ReviewedProjectDto dto, String expectedKey) {
        BusinessException ex = assertThrows(BusinessException.class, () -> service.confirm(1L, dto));
        assertEquals(400, ex.getCode());
        assertEquals(expectedKey, ex.getMessageKey());
        verify(projectService, never()).save(any(com.ses.entity.Project.class));
    }

    @Test
    void confirm_リモート可否の選択肢外は500でなく項目別の400になる() {
        // #554: t_project.remote_type は ENUM。自由文のまま保存すると DB 例外で500になっていた
        assertRejected(reviewInReviewState(p -> p.setRemoteAllowed("一部リモート")),
                "error.projectIngestion.validation.remoteTypeInvalid");
    }

    @Test
    void confirm_列長超過は500でなく項目別の400になる() {
        // #554: project_name VARCHAR(200) / commercial_flow VARCHAR(50) / work_location VARCHAR(200)
        assertRejected(reviewInReviewState(p -> p.setName("あ".repeat(201))),
                "error.projectIngestion.validation.nameTooLong");
    }

    @Test
    void confirm_商流と勤務地の列長超過も項目別の400になる() {
        assertRejected(reviewInReviewState(p -> p.setCommercialFlow("x".repeat(51))),
                "error.projectIngestion.validation.commercialFlowTooLong");
    }

    @Test
    void confirm_勤務地の列長超過は項目別の400になる() {
        assertRejected(reviewInReviewState(p -> p.setLocation("x".repeat(201))),
                "error.projectIngestion.validation.locationTooLong");
    }

    @Test
    void confirm_上限ちょうどと選択肢のリモート可否は保存できる() {
        ReviewedProjectDto dto = reviewInReviewState(p -> {
            p.setName("あ".repeat(200));
            p.setCommercialFlow("x".repeat(50));
            p.setLocation("x".repeat(200));
            p.setRemoteAllowed("ハイブリッド");
        });
        Customer customer = new Customer();
        customer.setId(10L);
        customer.setTenantId("default");
        when(customerMapper.selectByIdForTenant(10L, "default")).thenReturn(customer);
        when(projectIngestionMapper.confirmForTenant(eq(1L), eq("default"), eq(100L), any(), eq(0))).thenReturn(1);
        org.mockito.ArgumentCaptor<com.ses.entity.Project> saved =
                org.mockito.ArgumentCaptor.forClass(com.ses.entity.Project.class);
        doAnswer(invocation -> {
            com.ses.entity.Project p = invocation.getArgument(0);
            p.setId(100L);
            return true;
        }).when(projectService).save(saved.capture());

        assertEquals(100L, service.confirm(1L, dto));
        assertEquals("ハイブリッド", saved.getValue().getRemoteType());
    }

    @Test
    void confirm_負の単価は案件登録と同じキーの400になる() {
        // #555: 負の単価・募集人数0・期間の逆転がそのまま案件登録されていた
        assertRejected(reviewInReviewState(p -> p.setMinUnitPrice(new java.math.BigDecimal("-100000"))),
                "error.project.validation.unitPriceMinNegative");
    }

    @Test
    void confirm_負の単価上限は400になる() {
        assertRejected(reviewInReviewState(p -> p.setMaxUnitPrice(new java.math.BigDecimal("-50000"))),
                "error.project.validation.unitPriceMaxNegative");
    }

    @Test
    void confirm_単価の下限が上限を超えると400になる() {
        assertRejected(reviewInReviewState(p -> {
            p.setMinUnitPrice(new java.math.BigDecimal("800000"));
            p.setMaxUnitPrice(new java.math.BigDecimal("600000"));
        }), "error.project.validation.unitPriceRange");
    }

    @Test
    void confirm_単価の桁あふれは400になる() {
        assertRejected(reviewInReviewState(p -> p.setMaxUnitPrice(new java.math.BigDecimal("12345678901"))),
                "error.project.validation.unitPriceMaxDigits");
    }

    @Test
    void confirm_募集人数0は400になる() {
        assertRejected(reviewInReviewState(p -> p.setHeadCount(0)),
                "error.project.validation.requiredCountPositive");
    }

    @Test
    void confirm_開始日より前の終了日は400になる() {
        assertRejected(reviewInReviewState(p -> {
            p.setStartDate(java.time.LocalDate.of(2026, 12, 1));
            p.setEndDate(java.time.LocalDate.of(2026, 1, 1));
        }), "error.project.validation.dateRange");
    }

    @Test
    void confirm_dtoがnullならNPEでなく400になる() {
        reviewInReviewState(p -> { }); // 要確認ジョブのモックを用意する
        BusinessException ex = assertThrows(BusinessException.class, () -> service.confirm(1L, null));
        assertEquals(400, ex.getCode());
        assertEquals("error.project.nameRequired", ex.getMessageKey());
        verify(projectService, never()).save(any(com.ses.entity.Project.class));
    }

    @Test
    void confirm_スキルのnull要素は読み飛ばして確定できる() {
        // {"skills":[null]} のような入力で NPE にしない。
        ReviewedProjectDto dto = reviewInReviewState(p -> { });
        dto.setSkills(new java.util.ArrayList<>(java.util.Arrays.asList(
                (ReviewedProjectDto.SkillPart) null)));
        Customer customer = new Customer();
        customer.setId(10L);
        customer.setTenantId("default");
        when(customerMapper.selectByIdForTenant(10L, "default")).thenReturn(customer);
        when(projectIngestionMapper.confirmForTenant(eq(1L), eq("default"), eq(100L), any(), eq(0))).thenReturn(1);
        doAnswer(invocation -> {
            com.ses.entity.Project project = invocation.getArgument(0);
            project.setId(100L);
            return true;
        }).when(projectService).save(any(com.ses.entity.Project.class));

        assertEquals(100L, service.confirm(1L, dto));
        verify(projectSkillService, never()).replaceSkills(eq(100L), any(com.ses.dto.skill.SkillReplaceRequest.class));
    }

    // #1694: 古い画面（開いた時の version）からの一時保存は、直前に読んだ
    // サーバの版ではなく画面の版で CAS して 409 になる。
    @Test
    void saveReview_古いversionは409になる() throws Exception {
        ProjectIngestion job = new ProjectIngestion();
        job.setId(1L);
        job.setLegalEntityId(1L);
        job.setTenantId("default");
        job.setStatus("要確認");
        job.setVersion(1);
        when(projectIngestionMapper.selectByIdForTenant(1L, "default")).thenReturn(job);
        when(objectMapper.writeValueAsString(any())).thenReturn("{}");
        when(projectIngestionMapper.saveReviewForTenant(eq(1L), eq("default"), any(), any(), eq(0)))
                .thenReturn(0);

        ReviewedProjectDto dto = new ReviewedProjectDto();
        dto.setVersion(0);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.saveReview(1L, dto));
        assertEquals(409, ex.getCode());
        assertEquals("error.common.optimisticLock", ex.getMessageKey());
        verify(projectIngestionMapper).saveReviewForTenant(eq(1L), eq("default"), any(), any(), eq(0));
    }

    @Test
    void saveReview_version無しは409になる() {
        ProjectIngestion job = new ProjectIngestion();
        job.setId(1L);
        job.setLegalEntityId(1L);
        job.setTenantId("default");
        job.setStatus("要確認");
        job.setVersion(0);
        when(projectIngestionMapper.selectByIdForTenant(1L, "default")).thenReturn(job);

        ReviewedProjectDto dto = new ReviewedProjectDto();
        dto.setVersion(null);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.saveReview(1L, dto));
        assertEquals(409, ex.getCode());
        verify(projectIngestionMapper, never()).saveReviewForTenant(any(), any(), any(), any(), any());
    }

    // #1694: 古い画面からの確定で先の人の一時保存を消さない。
    @Test
    void confirm_古いversionは409で案件を作らない() {
        ReviewedProjectDto dto = reviewInReviewState(p -> { });
        dto.setVersion(9);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.confirm(1L, dto));
        assertEquals(409, ex.getCode());
        assertEquals("error.common.optimisticLock", ex.getMessageKey());
        verify(projectService, never()).save(any(com.ses.entity.Project.class));
    }
}
