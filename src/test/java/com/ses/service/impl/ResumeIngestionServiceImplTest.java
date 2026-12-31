package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.config.AiConfig;
import com.ses.dto.resume.ParsedResumeDto;
import com.ses.entity.Engineer;
import com.ses.entity.ResumeIngestion;
import com.ses.mapper.ResumeIngestionMapper;
import com.ses.service.DocumentTextExtractor;
import com.ses.service.EngineerService;
import com.ses.service.SkillTagResolver;
import com.ses.service.ai.ResumeParseService;
import com.ses.service.security.LegalEntityContextService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.context.SecurityContextHolder;


import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class ResumeIngestionServiceImplTest {

    @Mock
    private ResumeIngestionMapper baseMapper;

    @Mock
    private EngineerService engineerService;

    @Mock
    private SkillTagResolver skillTagResolver;
    
    @Mock
    private ObjectMapper objectMapper;

    @Mock
    private LegalEntityContextService legalEntityContextService;

    @InjectMocks
    private ResumeIngestionServiceImpl resumeIngestionService;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        org.springframework.test.util.ReflectionTestUtils.setField(resumeIngestionService, "baseMapper", baseMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(
                resumeIngestionService, "legalEntityContextService", legalEntityContextService);
        lenient().when(legalEntityContextService.requireCurrentLegalEntityId()).thenReturn(1L);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
            new org.apache.ibatis.builder.MapperBuilderAssistant(new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""), 
            ResumeIngestion.class
        );
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Test
    void reject_success() {
        Long jobId = 1L;
        ResumeIngestion job = new ResumeIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("要確認");

        when(baseMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);
        when(baseMapper.rejectForTenant(jobId, "default", "NG", 0)).thenReturn(1);

        resumeIngestionService.reject(jobId, "NG");

        verify(baseMapper).rejectForTenant(jobId, "default", "NG", 0);
    }

    @Mock
    private com.ses.service.EngineerSkillService engineerSkillService;

    @Mock
    private com.ses.service.EngineerCareerService engineerCareerService;

    @Mock
    private com.ses.service.CandidateService candidateService;

    @Mock
    private DocumentTextExtractor documentTextExtractor;

    @Mock
    private ResumeParseService resumeParseService;

    @Mock
    private AiConfig aiConfig;

    @Test
    void reject_conflict() {
        Long jobId = 1L;
        ResumeIngestion job = new ResumeIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("確定済");

        when(baseMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);
        when(baseMapper.rejectForTenant(jobId, "default", "NG", 0)).thenReturn(0); // conflict

        BusinessException ex = assertThrows(BusinessException.class, () -> {
            resumeIngestionService.reject(jobId, "NG");
        });
        assertEquals(409, ex.getCode());
    }


    /** 確定・中間保存は保存済み解析結果の JSON を実際に読むため、本物の ObjectMapper を使う。 */
    private void useRealObjectMapper() {
        org.springframework.test.util.ReflectionTestUtils.setField(resumeIngestionService, "objectMapper",
                new ObjectMapper().findAndRegisterModules()
                        .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS));
    }

    @Test
    void confirm_success() {
        useRealObjectMapper();
        Long jobId = 1L;
        ResumeIngestion job = new ResumeIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("要確認");
        job.setParsedJson("{}");

        when(baseMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);
        when(baseMapper.confirmForTenant(jobId, "default", 99L, null, 0)).thenReturn(1);

        com.ses.dto.resume.ReviewedResumeDto dto = new com.ses.dto.resume.ReviewedResumeDto();
        dto.setVersion(0);
        com.ses.dto.resume.ReviewedResumeDto.EngineerPart ep = new com.ses.dto.resume.ReviewedResumeDto.EngineerPart();
        ep.setFullName("Test User");
        ep.setEmploymentType("BP");
        dto.setEngineer(ep);

        java.util.List<com.ses.dto.resume.ReviewedResumeDto.SkillPart> skills = new java.util.ArrayList<>();
        com.ses.dto.resume.ReviewedResumeDto.SkillPart sp = new com.ses.dto.resume.ReviewedResumeDto.SkillPart();
        sp.setName("Java");
        skills.add(sp);
        dto.setSkills(skills);

        java.util.List<com.ses.dto.resume.ReviewedResumeDto.CareerPart> careers = new java.util.ArrayList<>();
        com.ses.dto.resume.ReviewedResumeDto.CareerPart cp = new com.ses.dto.resume.ReviewedResumeDto.CareerPart();
        cp.setProjectName("Project A");
        cp.setPeriodFrom(java.time.LocalDate.of(2020, 1, 1));
        cp.setPeriodTo(java.time.LocalDate.of(2021, 1, 1));
        careers.add(cp);
        dto.setCareers(careers);

        when(skillTagResolver.resolveOrCreateDetailed("Java")).thenReturn(
                new com.ses.service.SkillTagResolver.ResolvedSkill(100L, "Java", "Java", false));
        // engineerService.save modifies ID
        doAnswer(invocation -> {
            Engineer e = invocation.getArgument(0);
            e.setId(99L);
            return true;
        }).when(engineerService).save(any(Engineer.class));

        Long engId = resumeIngestionService.confirm(jobId, dto);
        assertEquals(99L, engId);

        verify(engineerService).save(any(Engineer.class));
        verify(engineerSkillService).replaceSkills(eq(99L), any(com.ses.dto.skill.SkillReplaceRequest.class));
        verify(engineerCareerService).save(any(com.ses.entity.EngineerCareer.class));
        verify(baseMapper).confirmForTenant(jobId, "default", 99L, null, 0);
    }

    /** #1188: 解析に失敗して解析結果が無い行も、手入力で一時保存・確定できる。 */
    @Test
    void confirmとsaveReview_失敗行から手入力で進められる() throws Exception {
        useRealObjectMapper();
        Long jobId = 7L;
        ResumeIngestion job = new ResumeIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("失敗");
        job.setParsedJson(null);
        job.setErrorMessage("テキスト抽出に失敗しました。");
        job.setVersion(2);

        when(baseMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);
        when(baseMapper.saveReviewForTenant(eq(jobId), eq("default"), any(), any(), eq(2))).thenReturn(1);
        when(baseMapper.confirmForTenant(jobId, "default", 99L, null, 2)).thenReturn(1);
        doAnswer(invocation -> {
            Engineer e = invocation.getArgument(0);
            e.setId(99L);
            return true;
        }).when(engineerService).save(any(Engineer.class));

        com.ses.dto.resume.ReviewedResumeDto dto = new com.ses.dto.resume.ReviewedResumeDto();
        dto.setVersion(0);
        com.ses.dto.resume.ReviewedResumeDto.EngineerPart ep =
                new com.ses.dto.resume.ReviewedResumeDto.EngineerPart();
        dto.setVersion(2);
        ep.setFullName("手入力 太郎");
        ep.setEmploymentType("BP");
        dto.setEngineer(ep);

        resumeIngestionService.saveReview(jobId, dto);
        assertEquals(99L, resumeIngestionService.confirm(jobId, dto));
        verify(baseMapper).saveReviewForTenant(eq(jobId), eq("default"), any(), any(), eq(2));
        verify(baseMapper).confirmForTenant(jobId, "default", 99L, null, 2);
    }

    @Test
    void confirm_alreadyConfirmed() {
        Long jobId = 1L;
        ResumeIngestion job = new ResumeIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("確定済");
        job.setConvertedEngineerId(99L);

        when(baseMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);

        com.ses.dto.resume.ReviewedResumeDto dto = new com.ses.dto.resume.ReviewedResumeDto();
        dto.setVersion(0);

        BusinessException ex = assertThrows(BusinessException.class, () -> {
            resumeIngestionService.confirm(jobId, dto);
        });
        assertEquals(409, ex.getCode());
        assertEquals("error.resume.alreadyConfirmed", ex.getMessage());
    }
    
    @Test
    void confirm_missingName() {
        Long jobId = 1L;
        ResumeIngestion job = new ResumeIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("要確認");

        when(baseMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);

        com.ses.dto.resume.ReviewedResumeDto dto = new com.ses.dto.resume.ReviewedResumeDto();
        dto.setVersion(0);
        com.ses.dto.resume.ReviewedResumeDto.EngineerPart ep = new com.ses.dto.resume.ReviewedResumeDto.EngineerPart();
        ep.setFullName(" ");
        dto.setEngineer(ep);

        BusinessException ex = assertThrows(BusinessException.class, () -> {
            resumeIngestionService.confirm(jobId, dto);
        });
        assertEquals("error.engineer.nameRequired", ex.getMessage());
    }

    private com.ses.dto.resume.ReviewedResumeDto reviewedWith(String employmentType) {
        useRealObjectMapper();
        Long jobId = 1L;
        ResumeIngestion job = new ResumeIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("要確認");
        job.setParsedJson("{}");
        when(baseMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);
        com.ses.dto.resume.ReviewedResumeDto dto = new com.ses.dto.resume.ReviewedResumeDto();
        dto.setVersion(0);
        com.ses.dto.resume.ReviewedResumeDto.EngineerPart ep = new com.ses.dto.resume.ReviewedResumeDto.EngineerPart();
        ep.setFullName("Test User");
        ep.setEmploymentType(employmentType);
        dto.setEngineer(ep);
        return dto;
    }

    @Test
    void confirm_requiresEmploymentType_noDefault() {
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWith(null);
        BusinessException ex = assertThrows(BusinessException.class, () -> resumeIngestionService.confirm(1L, dto));
        assertEquals("error.resume.employmentTypeRequired", ex.getMessage());
        verify(engineerService, never()).save(any(Engineer.class));
    }

    @Test
    void confirm_rejectsUncheckedInferredValue() {
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWith("BP");
        com.ses.dto.resume.ReviewedResumeDto.SkillPart sp = new com.ses.dto.resume.ReviewedResumeDto.SkillPart();
        sp.setName("Struts");
        com.ses.dto.resume.ParsedResumeDto.FieldNote note = com.ses.dto.resume.ParsedResumeDto.FieldNote
                .corrected("name", "Strtus2", "スキルシート!B3", "補正");
        sp.setNotes(new java.util.ArrayList<>(java.util.List.of(note)));
        dto.setSkills(java.util.List.of(sp));

        BusinessException ex = assertThrows(BusinessException.class, () -> resumeIngestionService.confirm(1L, dto));
        assertEquals("error.resume.unconfirmedFields", ex.getMessage());
        verify(engineerService, never()).save(any(Engineer.class));

        // 確認済みにすれば確定できる。読めなかった（UNREAD）注記は確認不要
        note.setConfirmed(true);
        sp.getNotes().add(com.ses.dto.resume.ParsedResumeDto.FieldNote.unread("experienceYears", "長い", "B4", "読めない"));
        doAnswer(invocation -> {
            Engineer e = invocation.getArgument(0);
            e.setId(99L);
            return true;
        }).when(engineerService).save(any(Engineer.class));
        when(skillTagResolver.resolveOrCreateDetailed("Struts")).thenReturn(
                new com.ses.service.SkillTagResolver.ResolvedSkill(5L, "Struts", "Struts", false));
        when(baseMapper.confirmForTenant(1L, "default", 99L, null, 0)).thenReturn(1);
        assertEquals(99L, resumeIngestionService.confirm(1L, dto));
    }

    @Test
    void confirm_rejectsCareerEndingBeforeStart_insteadOfDroppingIt() {
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWith("BP");
        com.ses.dto.resume.ReviewedResumeDto.CareerPart cp = new com.ses.dto.resume.ReviewedResumeDto.CareerPart();
        cp.setPeriodFrom(java.time.LocalDate.of(2022, 10, 1));
        cp.setPeriodTo(java.time.LocalDate.of(2021, 3, 31));
        dto.setCareers(java.util.List.of(cp));

        BusinessException ex = assertThrows(BusinessException.class, () -> resumeIngestionService.confirm(1L, dto));
        assertEquals("error.resume.careerPeriodInvalid", ex.getMessage());
        verify(engineerService, never()).save(any(Engineer.class));
    }

    @Test
    void parseAsync_succeedsWithoutSecurityContext_transitionsToReview() throws Exception {
        SecurityContextHolder.clearContext();
        com.ses.service.accounting.AccountingTenantContextHolder.clear();

        ResumeIngestion pending = new ResumeIngestion();
        pending.setId(10L);
        pending.setTenantId("default");
        pending.setLegalEntityId(1L);
        pending.setStatus("取込待ち");
        pending.setStoredFileName("resume.xlsx");
        pending.setFileExt("xlsx");
        pending.setVersion(0);

        ResumeIngestion parsing = new ResumeIngestion();
        parsing.setId(10L);
        parsing.setTenantId("default");
        parsing.setLegalEntityId(1L);
        parsing.setStatus("抽出中");
        parsing.setStoredFileName("resume.xlsx");
        parsing.setFileExt("xlsx");
        parsing.setVersion(1);

        ParsedResumeDto parsed = new ParsedResumeDto();
        when(baseMapper.selectByIdForTenant(10L, "default")).thenReturn(pending, parsing, parsing);
        when(baseMapper.casStatusForTenant(10L, "default", "取込待ち", "抽出中", 0)).thenReturn(1);
        when(documentTextExtractor.extract("resume.xlsx", "xlsx")).thenReturn("氏名: テスト太郎\nJava 5年");
        when(resumeParseService.parse("氏名: テスト太郎\nJava 5年")).thenReturn(parsed);
        when(objectMapper.writeValueAsString(parsed)).thenReturn("{\"engineer\":{\"fullName\":\"テスト太郎\"}}");
        when(aiConfig.getProvider()).thenReturn("mock");
        when(aiConfig.getModel()).thenReturn("mock");
        when(baseMapper.saveParsedForTenant(eq(10L), eq("default"), eq("要確認"),
                eq("氏名: テスト太郎\nJava 5年"), eq("{\"engineer\":{\"fullName\":\"テスト太郎\"}}"),
                eq("mock"), eq("mock"), eq(1))).thenReturn(1);

        resumeIngestionService.parseAsync(10L, "default", 1L);

        verify(legalEntityContextService, never()).requireCurrentLegalEntityId();
        verify(legalEntityContextService, never()).assertCurrent(any());
        verify(legalEntityContextService, times(2)).assertSame(1L, 1L);
        verify(baseMapper).saveParsedForTenant(eq(10L), eq("default"), eq("要確認"),
                anyString(), anyString(), eq("mock"), eq("mock"), eq(1));
        assertNull(com.ses.service.accounting.AccountingTenantContextHolder.getExplicitTenantId());
    }

    @Test
    void parseAsync_表の構造から解析できるときはその結果と解析元を保存する() throws Exception {
        ResumeIngestion pending = new ResumeIngestion();
        pending.setId(13L);
        pending.setTenantId("default");
        pending.setLegalEntityId(1L);
        pending.setStatus("取込待ち");
        pending.setStoredFileName("sheet.xls");
        pending.setFileExt("xls");
        pending.setVersion(0);
        ResumeIngestion parsing = new ResumeIngestion();
        parsing.setId(13L);
        parsing.setTenantId("default");
        parsing.setLegalEntityId(1L);
        parsing.setStatus("抽出中");
        parsing.setStoredFileName("sheet.xls");
        parsing.setFileExt("xls");
        parsing.setVersion(1);

        ParsedResumeDto parsed = new ParsedResumeDto();
        when(baseMapper.selectByIdForTenant(13L, "default")).thenReturn(pending, parsing, parsing);
        when(baseMapper.casStatusForTenant(13L, "default", "取込待ち", "抽出中", 0)).thenReturn(1);
        when(resumeParseService.parseDocument("sheet.xls", "xls")).thenReturn(java.util.Optional.of(
                new ResumeParseService.DocumentParse("氏名\tテスト次郎", parsed)));
        when(resumeParseService.providerLabel()).thenReturn("local-rule");
        when(resumeParseService.modelLabel()).thenReturn("resume-grid-v1");
        when(objectMapper.writeValueAsString(parsed)).thenReturn("{}");
        when(baseMapper.saveParsedForTenant(eq(13L), eq("default"), eq("要確認"), eq("氏名\tテスト次郎"), eq("{}"),
                eq("local-rule"), eq("resume-grid-v1"), eq(1))).thenReturn(1);

        resumeIngestionService.parseAsync(13L, "default", 1L);

        verify(baseMapper).saveParsedForTenant(eq(13L), eq("default"), eq("要確認"), eq("氏名\tテスト次郎"), eq("{}"),
                eq("local-rule"), eq("resume-grid-v1"), eq(1));
        verify(documentTextExtractor, never()).extract(anyString(), anyString());
        verify(resumeParseService, never()).parse(anyString());
    }

    @Test
    void parseAsync_legalEntityMismatch_doesNotLeaveParsing() {
        ResumeIngestion pending = new ResumeIngestion();
        pending.setId(11L);
        pending.setTenantId("default");
        pending.setLegalEntityId(2L);
        pending.setStatus("取込待ち");
        pending.setVersion(0);

        when(baseMapper.selectByIdForTenant(11L, "default")).thenReturn(pending);
        doThrow(BusinessException.of(403, "LEGAL_ENTITY_MISMATCH"))
                .when(legalEntityContextService).assertSame(1L, 2L);

        resumeIngestionService.parseAsync(11L, "default", 1L);

        verify(baseMapper, never()).casStatusForTenant(any(), any(), any(), any(), any());
    }

    @Test
    void parseAsync_extractorReturnsEmpty_marksFailed() {
        ResumeIngestion pending = new ResumeIngestion();
        pending.setId(12L);
        pending.setTenantId("default");
        pending.setLegalEntityId(1L);
        pending.setStatus("取込待ち");
        pending.setStoredFileName("empty.pdf");
        pending.setFileExt("pdf");
        pending.setVersion(0);

        ResumeIngestion parsing = new ResumeIngestion();
        parsing.setId(12L);
        parsing.setTenantId("default");
        parsing.setLegalEntityId(1L);
        parsing.setStatus("抽出中");
        parsing.setStoredFileName("empty.pdf");
        parsing.setFileExt("pdf");
        parsing.setVersion(1);

        when(baseMapper.selectByIdForTenant(12L, "default")).thenReturn(pending, parsing, parsing);
        when(baseMapper.casStatusForTenant(12L, "default", "取込待ち", "抽出中", 0)).thenReturn(1);
        when(documentTextExtractor.extract("empty.pdf", "pdf")).thenReturn("");

        resumeIngestionService.parseAsync(12L, "default", 1L);

        verify(baseMapper).updateFailedForTenant(eq(12L), eq("default"), anyString(), eq(1));
    }

    private static final String STORED_WITH_NOTE = "{\"engineer\":{\"fullName\":\"Test User\",\"experienceYears\":5,"
            + "\"notes\":[{\"field\":\"experienceYears\",\"status\":\"INFERRED\",\"raw\":\"60\","
            + "\"source\":\"スキルシート!B2\",\"message\":\"月数とみなしました\"}]},"
            + "\"skills\":[],\"careers\":[],\"warnings\":[\"辞書に無いスキル名です\"]}";

    private com.ses.dto.resume.ReviewedResumeDto reviewedWithStored(String parsedJson, Integer experienceYears) {
        ResumeIngestion job = new ResumeIngestion();
        job.setId(1L);
        job.setLegalEntityId(1L);
        job.setStatus("要確認");
        job.setParsedJson(parsedJson);
        when(baseMapper.selectByIdForTenant(1L, "default")).thenReturn(job);
        org.springframework.test.util.ReflectionTestUtils.setField(resumeIngestionService, "objectMapper",
                new ObjectMapper().findAndRegisterModules()
                        .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS));
        com.ses.dto.resume.ReviewedResumeDto dto = new com.ses.dto.resume.ReviewedResumeDto();
        dto.setVersion(0);
        com.ses.dto.resume.ReviewedResumeDto.EngineerPart ep = new com.ses.dto.resume.ReviewedResumeDto.EngineerPart();
        ep.setFullName("Test User");
        ep.setEmploymentType("BP");
        ep.setExperienceYears(experienceYears);
        dto.setEngineer(ep);
        return dto;
    }

    @Test
    void confirm_注記を送らなくても保存済みの未確認注記で拒否する() {
        // 注記を一切送らず、推定した値だけをそのまま確定しようとする提出
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWithStored(STORED_WITH_NOTE, 5);

        BusinessException ex = assertThrows(BusinessException.class, () -> resumeIngestionService.confirm(1L, dto));
        assertEquals("error.resume.unconfirmedFields", ex.getMessage());
        verify(engineerService, never()).save(any(Engineer.class));
    }

    @Test
    void confirm_確認済み注記を送るか値を書き換えれば確定できる() {
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWithStored(STORED_WITH_NOTE, 5);
        com.ses.dto.resume.ParsedResumeDto.FieldNote note = com.ses.dto.resume.ParsedResumeDto.FieldNote
                .inferred("experienceYears", "60", "スキルシート!B2", "月数とみなしました");
        note.setConfirmed(true);
        dto.getEngineer().setNotes(new java.util.ArrayList<>(java.util.List.of(note)));
        doAnswer(invocation -> {
            Engineer e = invocation.getArgument(0);
            e.setId(99L);
            return true;
        }).when(engineerService).save(any(Engineer.class));
        when(baseMapper.confirmForTenant(1L, "default", 99L, null, 0)).thenReturn(1);
        assertEquals(99L, resumeIngestionService.confirm(1L, dto));

        // 値を書き換えた提出は、確認者が見て直したものとして注記なしでも確定できる
        com.ses.dto.resume.ReviewedResumeDto edited = reviewedWithStored(STORED_WITH_NOTE, 6);
        assertEquals(99L, resumeIngestionService.confirm(1L, edited));
    }

    @Test
    void saveReview_警告と注記を落とさずに保存する() {
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWithStored(STORED_WITH_NOTE, 5);
        org.mockito.ArgumentCaptor<String> saved = org.mockito.ArgumentCaptor.forClass(String.class);
        when(baseMapper.saveReviewForTenant(eq(1L), eq("default"), saved.capture(), eq(null), eq(0))).thenReturn(1);

        resumeIngestionService.saveReview(1L, dto);

        assertTrue(saved.getValue().contains("辞書に無いスキル名です"));
        assertTrue(saved.getValue().contains("experienceYears"));
        assertTrue(saved.getValue().contains("INFERRED"));
    }

    @Test
    void confirmとsaveReview_保存済み解析結果が空か壊れていれば拒否する() {
        // 注記の照合ができないまま確定を通すと確認を飛ばせるため、再解析を促して止める。
        // 中間保存も同様で、壊れた内容を注記の無い提出で上書きして洗い替えさせない
        for (String broken : new String[] {null, "", "  ", "{壊れたJSON", "[1,2]", "\"文字列\""}) {
            com.ses.dto.resume.ReviewedResumeDto dto = reviewedWithStored(broken, 5);

            BusinessException confirmEx = assertThrows(BusinessException.class,
                    () -> resumeIngestionService.confirm(1L, dto));
            assertEquals("error.resume.parsedDataUnreadable", confirmEx.getMessage());

            BusinessException saveEx = assertThrows(BusinessException.class,
                    () -> resumeIngestionService.saveReview(1L, dto));
            assertEquals("error.resume.parsedDataUnreadable", saveEx.getMessage());
        }
        verify(engineerService, never()).save(any(Engineer.class));
        verify(baseMapper, never()).saveReviewForTenant(any(), any(), any(), any(), any());
    }

    private ResumeIngestion jobInStatus(Long id, String status, int version) {
        ResumeIngestion job = new ResumeIngestion();
        job.setId(id);
        job.setTenantId("default");
        job.setLegalEntityId(1L);
        job.setStatus(status);
        job.setStoredFileName("sheet.xlsx");
        job.setFileExt("xlsx");
        job.setVersion(version);
        return job;
    }

    @Test
    void parseAsync_StackOverflowErrorでも抽出中に残さず失敗にする() {
        when(baseMapper.selectByIdForTenant(20L, "default"))
                .thenReturn(jobInStatus(20L, "取込待ち", 0), jobInStatus(20L, "抽出中", 1));
        when(baseMapper.casStatusForTenant(20L, "default", "取込待ち", "抽出中", 0)).thenReturn(1);
        when(resumeParseService.parseDocument("sheet.xlsx", "xlsx")).thenThrow(new StackOverflowError());

        assertDoesNotThrow(() -> resumeIngestionService.parseAsync(20L, "default", 1L));

        verify(baseMapper).updateFailedForTenant(eq(20L), eq("default"), anyString(), eq(1));
        verify(baseMapper, never()).saveParsedForTenant(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void parseAsync_失敗の記録自体が失敗しても例外を外へ出さない() {
        when(baseMapper.selectByIdForTenant(21L, "default"))
                .thenReturn(jobInStatus(21L, "取込待ち", 0), jobInStatus(21L, "抽出中", 1));
        when(baseMapper.casStatusForTenant(21L, "default", "取込待ち", "抽出中", 0)).thenReturn(1);
        when(resumeParseService.parseDocument("sheet.xlsx", "xlsx")).thenThrow(new StackOverflowError());
        when(baseMapper.updateFailedForTenant(eq(21L), eq("default"), anyString(), eq(1)))
                .thenThrow(new RuntimeException("DB障害"));

        assertDoesNotThrow(() -> resumeIngestionService.parseAsync(21L, "default", 1L));
    }

    @Test
    void reparse_長時間抽出中のジョブは失敗に落としてから再解析する() {
        ResumeIngestion stuck = jobInStatus(22L, "抽出中", 3);
        stuck.setUpdatedAt(java.time.LocalDateTime.now().minusMinutes(11));
        when(baseMapper.selectByIdForTenant(22L, "default")).thenReturn(stuck);
        when(baseMapper.casStatusForTenant(22L, "default", "抽出中", "失敗", 3)).thenReturn(1);
        com.ses.service.ResumeIngestionService self = mock(com.ses.service.ResumeIngestionService.class);
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<com.ses.service.ResumeIngestionService> provider =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(self);
        org.springframework.test.util.ReflectionTestUtils.setField(resumeIngestionService, "selfProvider", provider);

        resumeIngestionService.reparse(22L);

        verify(baseMapper).casStatusForTenant(22L, "default", "抽出中", "失敗", 3);
        // #819 再解析者（このテストでは認証なしのためnull）を引き継ぐ4引数版を呼ぶ
        verify(self).parseAsync(22L, "default", 1L, null);
    }

    @Test
    void reparse_抽出中になって間もないジョブは再解析できない() {
        ResumeIngestion parsing = jobInStatus(23L, "抽出中", 3);
        parsing.setUpdatedAt(java.time.LocalDateTime.now().minusMinutes(1));
        when(baseMapper.selectByIdForTenant(23L, "default")).thenReturn(parsing);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> resumeIngestionService.reparse(23L));

        assertEquals("error.resume.invalidStatus", ex.getMessage());
        verify(baseMapper, never()).casStatusForTenant(any(), any(), any(), any(), any());
    }

    private static final String STORED_SKILL_NOTE = "{\"engineer\":{\"fullName\":\"Test User\"},"
            + "\"skills\":[{\"name\":\"Struts\",\"experienceYears\":3,"
            + "\"notes\":[{\"field\":\"experienceYears\",\"status\":\"INFERRED\",\"raw\":\"36\","
            + "\"source\":\"スキルシート!B3\",\"message\":\"月数とみなしました\"}]}],"
            + "\"careers\":[],\"warnings\":[]}";

    private com.ses.dto.resume.ReviewedResumeDto reviewedWithSkill(String storedJson, String skillName) {
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWithStored(storedJson, 5);
        com.ses.dto.resume.ReviewedResumeDto.SkillPart sp = new com.ses.dto.resume.ReviewedResumeDto.SkillPart();
        sp.setName(skillName);
        sp.setExperienceYears(3);
        dto.setSkills(new java.util.ArrayList<>(java.util.List.of(sp)));
        return dto;
    }

    @Test
    void saveReview_行を消して別の行を足しても注記を付け直さない() {
        // 保存済みは Struts（注記付き）と Java。Struts を消して Python を足し、件数は同じまま中間保存する
        String stored = "{\"engineer\":{\"fullName\":\"Test User\"},"
                + "\"skills\":[{\"name\":\"Struts\",\"experienceYears\":3,"
                + "\"notes\":[{\"field\":\"name\",\"status\":\"CORRECTED\",\"raw\":\"Strtus2\","
                + "\"source\":\"スキルシート!B3\",\"message\":\"補正しました\"}]},"
                + "{\"name\":\"Java\",\"experienceYears\":5}],\"careers\":[],\"warnings\":[]}";
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWithStored(stored, 5);
        com.ses.dto.resume.ReviewedResumeDto.SkillPart javaSkill = new com.ses.dto.resume.ReviewedResumeDto.SkillPart();
        javaSkill.setName("Java");
        javaSkill.setExperienceYears(5);
        com.ses.dto.resume.ReviewedResumeDto.SkillPart python = new com.ses.dto.resume.ReviewedResumeDto.SkillPart();
        python.setName("Python");
        python.setExperienceYears(3);
        dto.setSkills(new java.util.ArrayList<>(java.util.List.of(javaSkill, python)));
        org.mockito.ArgumentCaptor<String> saved = org.mockito.ArgumentCaptor.forClass(String.class);
        when(baseMapper.saveReviewForTenant(eq(1L), eq("default"), saved.capture(), eq(null), eq(0))).thenReturn(1);

        resumeIngestionService.saveReview(1L, dto);

        assertTrue(saved.getValue().contains("Python"));
        assertFalse(saved.getValue().contains("Strtus2"), "消した行の注記が別の行に付け直されている");
        assertFalse(saved.getValue().contains("CORRECTED"));
    }

    @Test
    void confirm_名前を書き換えて注記を落としても並び順の照合で拒否する() {
        // 確定時の照合は並び順の対応付けを残す。名前だけ変えて注記を落とし、
        // 推定した経験年数をそのまま確定しようとする提出は拒否する
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWithSkill(STORED_SKILL_NOTE, "Struts改");

        BusinessException ex = assertThrows(BusinessException.class, () -> resumeIngestionService.confirm(1L, dto));

        assertEquals("error.resume.unconfirmedFields", ex.getMessage());
        verify(engineerService, never()).save(any(Engineer.class));
    }

    private static final String STORED_CAREER_NOTE = "{\"engineer\":{\"fullName\":\"Test User\"},"
            + "\"skills\":[],\"careers\":[{\"periodFrom\":\"2020-04-01\",\"periodTo\":\"2021-03-31\","
            + "\"projectName\":\"受発注システム\",\"teamSize\":5,"
            + "\"notes\":[{\"field\":\"teamSize\",\"status\":\"INFERRED\",\"raw\":\"5名程度\","
            + "\"source\":\"スキルシート!F4\",\"message\":\"本文から拾いました\"}]}],\"warnings\":[]}";

    private static com.ses.dto.resume.ReviewedResumeDto.CareerPart career(
            String from, String to, String name, Integer teamSize) {
        com.ses.dto.resume.ReviewedResumeDto.CareerPart cp =
                new com.ses.dto.resume.ReviewedResumeDto.CareerPart();
        cp.setPeriodFrom(java.time.LocalDate.parse(from));
        cp.setPeriodTo(java.time.LocalDate.parse(to));
        cp.setProjectName(name);
        cp.setTeamSize(teamSize);
        return cp;
    }

    @Test
    void confirm_経歴の期間と案件名を変えて行数を増やしても注記を落とせない() {
        // 対応付けの鍵（開始期間・案件名）を両方変え、行を足して件数も変える提出。
        // 注記の付いた人数はそのままなので、未確認のまま確定できてはいけない
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWithStored(STORED_CAREER_NOTE, 5);
        dto.setCareers(new java.util.ArrayList<>(java.util.List.of(
                career("2019-04-01", "2020-03-31", "別の案件", 5),
                career("2022-04-01", "2023-03-31", "追加の案件", 3))));

        BusinessException ex = assertThrows(BusinessException.class, () -> resumeIngestionService.confirm(1L, dto));

        assertEquals("error.resume.unconfirmedFields", ex.getMessage());
        verify(engineerService, never()).save(any(Engineer.class));
    }

    @Test
    void confirm_注記の付いた経歴行を消すだけなら確定できる() {
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWithStored(STORED_CAREER_NOTE, 5);
        dto.setCareers(new java.util.ArrayList<>());
        doAnswer(invocation -> {
            Engineer e = invocation.getArgument(0);
            e.setId(99L);
            return true;
        }).when(engineerService).save(any(Engineer.class));
        when(baseMapper.confirmForTenant(1L, "default", 99L, null, 0)).thenReturn(1);

        assertEquals(99L, resumeIngestionService.confirm(1L, dto));
    }

    @Test
    void confirm_寄せたスキル名はレビューメモに残る() {
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWithStored(STORED_WITH_NOTE, 6);
        com.ses.dto.resume.ReviewedResumeDto.SkillPart sp = new com.ses.dto.resume.ReviewedResumeDto.SkillPart();
        sp.setName("Java17");
        dto.setSkills(java.util.List.of(sp));
        when(skillTagResolver.resolveOrCreateDetailed("Java17")).thenReturn(
                new com.ses.service.SkillTagResolver.ResolvedSkill(100L, "Java17", "Java", true));
        doAnswer(invocation -> {
            Engineer e = invocation.getArgument(0);
            e.setId(99L);
            return true;
        }).when(engineerService).save(any(Engineer.class));
        org.mockito.ArgumentCaptor<String> note = org.mockito.ArgumentCaptor.forClass(String.class);
        when(baseMapper.confirmForTenant(eq(1L), eq("default"), eq(99L), note.capture(), eq(0))).thenReturn(1);

        assertEquals(99L, resumeIngestionService.confirm(1L, dto));

        assertTrue(note.getValue().contains("スキル名の寄せ: 「Java17」→「Java」"));
    }

    @Test
    void レビューメモが上限を超えたら保存も確定も拒否する() {
        // 確定時に技能名の寄せを追記する分を空けるため、入力時点で止める（後から切り詰めない）
        com.ses.dto.resume.ReviewedResumeDto dto = new com.ses.dto.resume.ReviewedResumeDto();
        dto.setVersion(0);
        dto.setReviewNote("あ".repeat(com.ses.service.SkillTagResolver.REVIEW_NOTE_MAX_LENGTH + 1));

        BusinessException saveEx = assertThrows(BusinessException.class,
                () -> resumeIngestionService.saveReview(1L, dto));
        assertEquals("error.ingestion.reviewNoteTooLong", saveEx.getMessage());
        BusinessException confirmEx = assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, dto));
        assertEquals("error.ingestion.reviewNoteTooLong", confirmEx.getMessage());
    }

    @Test
    void confirm_参考注記は未確認でも確定でき必須注記はブロックする() {
        String storedInfoOnly = "{\"engineer\":{\"fullName\":\"Test User\"},"
                + "\"skills\":[{\"name\":\"Java\",\"experienceYears\":3,"
                + "\"notes\":[{\"field\":\"proficiency\",\"status\":\"INFERRED\",\"raw\":\"○\","
                + "\"source\":\"スキルシート!B3\",\"message\":\"推定\",\"requiresConfirmation\":false}]}],"
                + "\"careers\":[],\"warnings\":[]}";
        com.ses.dto.resume.ReviewedResumeDto dtoInfo = reviewedWithStored(storedInfoOnly, 5);
        com.ses.dto.resume.ReviewedResumeDto.SkillPart javaSkill = new com.ses.dto.resume.ReviewedResumeDto.SkillPart();
        javaSkill.setName("Java");
        javaSkill.setExperienceYears(3);
        dtoInfo.setSkills(new java.util.ArrayList<>(java.util.List.of(javaSkill)));
        when(skillTagResolver.resolveOrCreateDetailed("Java"))
                .thenReturn(new com.ses.service.SkillTagResolver.ResolvedSkill(1L, "Java", "Java", false));
        when(baseMapper.confirmForTenant(eq(1L), eq("default"), any(), any(), eq(0))).thenReturn(1);

        assertDoesNotThrow(() -> resumeIngestionService.confirm(1L, dtoInfo));

        // requiresConfirmation=true は未確認ならブロックされる
        String storedRequired = "{\"engineer\":{\"fullName\":\"Test User\"},"
                + "\"skills\":[{\"name\":\"Struts\",\"experienceYears\":3,"
                + "\"notes\":[{\"field\":\"name\",\"status\":\"CORRECTED\",\"raw\":\"Strtus2\","
                + "\"source\":\"スキルシート!B3\",\"message\":\"補正\",\"requiresConfirmation\":true}]}],"
                + "\"careers\":[],\"warnings\":[]}";
        com.ses.dto.resume.ReviewedResumeDto dtoReq = reviewedWithSkill(storedRequired, "Struts");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, dtoReq));
        assertEquals("error.resume.unconfirmedFields", ex.getMessage());
    }

    @Test
    void saveReview_クライアントがrequiresConfirmationをfalseに下げても保存済みのtrueを保持する() {
        String storedRequired = "{\"engineer\":{\"fullName\":\"Test User\"},"
                + "\"skills\":[{\"name\":\"Struts\",\"experienceYears\":3,"
                + "\"notes\":[{\"field\":\"name\",\"status\":\"CORRECTED\",\"raw\":\"Strtus2\","
                + "\"source\":\"スキルシート!B3\",\"message\":\"補正\",\"requiresConfirmation\":true}]}],"
                + "\"careers\":[],\"warnings\":[]}";
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWithSkill(storedRequired, "Struts");
        com.ses.dto.resume.ParsedResumeDto.FieldNote downgraded = new com.ses.dto.resume.ParsedResumeDto.FieldNote(
                "name", "CORRECTED", "Strtus2", "スキルシート!B3", "補正", false);
        dto.getSkills().get(0).setNotes(new java.util.ArrayList<>(java.util.List.of(downgraded)));
        org.mockito.ArgumentCaptor<String> saved = org.mockito.ArgumentCaptor.forClass(String.class);
        when(baseMapper.saveReviewForTenant(eq(1L), eq("default"), saved.capture(), eq(null), eq(0))).thenReturn(1);

        resumeIngestionService.saveReview(1L, dto);

        assertTrue(saved.getValue().contains("\"requiresConfirmation\":true"));
    }

    @Test
    void confirm_氏名や経歴の項目が列長を超えたら項目別の400で止め登録しない() {
        // #546: 桁あふれのまま INSERT して 500 にしない
        com.ses.dto.resume.ReviewedResumeDto nameDto = reviewedWith("正社員");
        nameDto.getEngineer().setFullName("あ".repeat(101));
        BusinessException nameEx = assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, nameDto));
        assertEquals(400, nameEx.getCode());
        assertEquals("error.engineer.validation.nameTooLong", nameEx.getMessage());

        com.ses.dto.resume.ReviewedResumeDto careerDto = reviewedWith("正社員");
        com.ses.dto.resume.ReviewedResumeDto.CareerPart cp = new com.ses.dto.resume.ReviewedResumeDto.CareerPart();
        cp.setProjectName("あ".repeat(201));
        careerDto.setCareers(java.util.List.of(cp));
        BusinessException careerEx = assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, careerDto));
        assertEquals("error.resume.validation.careerProjectNameTooLong", careerEx.getMessage());

        com.ses.dto.resume.ReviewedResumeDto techDto = reviewedWith("正社員");
        com.ses.dto.resume.ReviewedResumeDto.CareerPart tech = new com.ses.dto.resume.ReviewedResumeDto.CareerPart();
        tech.setTechStack("a".repeat(501));
        techDto.setCareers(java.util.List.of(tech));
        assertEquals("error.resume.validation.careerTechStackTooLong", assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, techDto)).getMessage());

        com.ses.dto.resume.ReviewedResumeDto skillDto = reviewedWith("正社員");
        com.ses.dto.resume.ReviewedResumeDto.SkillPart sp = new com.ses.dto.resume.ReviewedResumeDto.SkillPart();
        sp.setName("J".repeat(101));
        skillDto.setSkills(java.util.List.of(sp));
        assertEquals("error.resume.validation.skillNameTooLong", assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, skillDto)).getMessage());

        verify(engineerService, never()).save(any(Engineer.class));
    }

    @Test
    void confirm_経験年数や希望単価や人数が負なら400で止め登録しない() {
        // #547: 負の値のまま要員を登録しない
        com.ses.dto.resume.ReviewedResumeDto yearsDto = reviewedWith("正社員");
        yearsDto.getEngineer().setExperienceYears(-5);
        assertEquals("error.resume.validation.experienceYearsNegative", assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, yearsDto)).getMessage());

        com.ses.dto.resume.ReviewedResumeDto priceDto = reviewedWith("正社員");
        priceDto.getEngineer().setExpectedUnitPrice(new java.math.BigDecimal("-100000"));
        BusinessException priceEx = assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, priceDto));
        assertEquals(400, priceEx.getCode());
        assertEquals("error.engineer.validation.expectedUnitPriceNegative", priceEx.getMessage());

        com.ses.dto.resume.ReviewedResumeDto digitsDto = reviewedWith("正社員");
        digitsDto.getEngineer().setExpectedUnitPrice(new java.math.BigDecimal("12345678901"));
        assertEquals("error.engineer.validation.expectedUnitPriceDigits", assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, digitsDto)).getMessage());

        com.ses.dto.resume.ReviewedResumeDto skillDto = reviewedWith("正社員");
        com.ses.dto.resume.ReviewedResumeDto.SkillPart sp = new com.ses.dto.resume.ReviewedResumeDto.SkillPart();
        sp.setName("Java");
        sp.setExperienceYears(-1);
        skillDto.setSkills(java.util.List.of(sp));
        assertEquals("error.resume.validation.skillExperienceYearsNegative", assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, skillDto)).getMessage());

        com.ses.dto.resume.ReviewedResumeDto teamDto = reviewedWith("正社員");
        com.ses.dto.resume.ReviewedResumeDto.CareerPart cp = new com.ses.dto.resume.ReviewedResumeDto.CareerPart();
        cp.setTeamSize(-3);
        teamDto.setCareers(java.util.List.of(cp));
        assertEquals("error.resume.validation.careerTeamSizeNegative", assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, teamDto)).getMessage());

        verify(engineerService, never()).save(any(Engineer.class));
    }

    @Test
    void confirm_経歴の人数0は400で止め未入力と1人はそのまま保存する() {
        // 経歴APIは @Min(1)（#511）、変更申請も teamSize < 1 を拒否する。
        // 取込確定経由だけ0人の経歴が保存できないよう揃える（PR #614 review）。
        com.ses.dto.resume.ReviewedResumeDto zeroDto = reviewedWith("正社員");
        com.ses.dto.resume.ReviewedResumeDto.CareerPart zero = new com.ses.dto.resume.ReviewedResumeDto.CareerPart();
        zero.setTeamSize(0);
        zeroDto.setCareers(java.util.List.of(zero));
        BusinessException zeroEx = assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, zeroDto));
        assertEquals(400, zeroEx.getCode());
        assertEquals("error.resume.validation.careerTeamSizeNegative", zeroEx.getMessage());
        verify(engineerService, never()).save(any(Engineer.class));

        // 未入力（null）は任意項目のまま、1人は下限として通る
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWith("正社員");
        com.ses.dto.resume.ReviewedResumeDto.CareerPart unset = new com.ses.dto.resume.ReviewedResumeDto.CareerPart();
        unset.setProjectName("人数未入力の案件");
        com.ses.dto.resume.ReviewedResumeDto.CareerPart solo = new com.ses.dto.resume.ReviewedResumeDto.CareerPart();
        solo.setProjectName("1人の案件");
        solo.setTeamSize(1);
        dto.setCareers(java.util.List.of(unset, solo));
        doAnswer(invocation -> {
            Engineer e = invocation.getArgument(0);
            e.setId(99L);
            return true;
        }).when(engineerService).save(any(Engineer.class));
        when(baseMapper.confirmForTenant(1L, "default", 99L, null, 0)).thenReturn(1);

        assertEquals(99L, resumeIngestionService.confirm(1L, dto));
        org.mockito.ArgumentCaptor<com.ses.entity.EngineerCareer> careers =
                org.mockito.ArgumentCaptor.forClass(com.ses.entity.EngineerCareer.class);
        verify(engineerCareerService, times(2)).save(careers.capture());
        assertNull(careers.getAllValues().get(0).getTeamSize());
        assertEquals(1, careers.getAllValues().get(1).getTeamSize());
    }

    @Test
    void confirm_ENUM選択肢外の性別や雇用形態や習熟度は項目別の400で止め登録しない() {
        // t_engineer.gender / employment_type、t_engineer_skill.proficiency は ENUM（V1）。
        // 自由文のまま INSERT すると MySQL の ENUM 例外で 500 になる。
        com.ses.dto.resume.ReviewedResumeDto genderDto = reviewedWith("正社員");
        genderDto.getEngineer().setGender("その他");
        BusinessException genderEx = assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, genderDto));
        assertEquals(400, genderEx.getCode());
        assertEquals("error.resume.validation.genderInvalid", genderEx.getMessage());

        com.ses.dto.resume.ReviewedResumeDto employmentDto = reviewedWith("派遣社員");
        assertEquals("error.resume.validation.employmentTypeInvalid", assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, employmentDto)).getMessage());

        com.ses.dto.resume.ReviewedResumeDto proficiencyDto = reviewedWith("正社員");
        com.ses.dto.resume.ReviewedResumeDto.SkillPart sp = new com.ses.dto.resume.ReviewedResumeDto.SkillPart();
        sp.setName("Java");
        sp.setProficiency("熟練");
        proficiencyDto.setSkills(java.util.List.of(sp));
        assertEquals("error.resume.validation.proficiencyInvalid", assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, proficiencyDto)).getMessage());

        verify(engineerService, never()).save(any(Engineer.class));
    }

    @Test
    void confirm_経歴要約や業務内容がTEXT上限を超えたら項目別の400で止める() {
        // resume_summary / description は TEXT。案件取込の業務内容と同じ 10000 文字上限。
        com.ses.dto.resume.ReviewedResumeDto summaryDto = reviewedWith("正社員");
        summaryDto.getEngineer().setResumeSummary("あ".repeat(10001));
        assertEquals("error.resume.validation.resumeSummaryTooLong", assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, summaryDto)).getMessage());

        com.ses.dto.resume.ReviewedResumeDto careerDto = reviewedWith("正社員");
        com.ses.dto.resume.ReviewedResumeDto.CareerPart cp = new com.ses.dto.resume.ReviewedResumeDto.CareerPart();
        cp.setDescription("あ".repeat(10001));
        careerDto.setCareers(java.util.List.of(cp));
        assertEquals("error.resume.validation.careerDescriptionTooLong", assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, careerDto)).getMessage());

        verify(engineerService, never()).save(any(Engineer.class));
    }

    @Test
    void confirm_dtoがnullならNPEでなく400になる() {
        reviewedWith("正社員"); // 要確認ジョブのモックを用意する
        BusinessException ex = assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, null));
        assertEquals(400, ex.getCode());
        assertEquals("error.engineer.nameRequired", ex.getMessage());
        verify(engineerService, never()).save(any(Engineer.class));
    }

    @Test
    void confirm_スキルや経歴のnull要素は読み飛ばして確定できる() {
        // {"skills":[null],"careers":[null]} のような入力で NPE にしない。
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWith("正社員");
        dto.setSkills(new java.util.ArrayList<>(java.util.Arrays.asList(
                (com.ses.dto.resume.ReviewedResumeDto.SkillPart) null)));
        dto.setCareers(new java.util.ArrayList<>(java.util.Arrays.asList(
                (com.ses.dto.resume.ReviewedResumeDto.CareerPart) null)));
        doAnswer(invocation -> {
            Engineer e = invocation.getArgument(0);
            e.setId(99L);
            return true;
        }).when(engineerService).save(any(Engineer.class));
        when(baseMapper.confirmForTenant(1L, "default", 99L, null, 0)).thenReturn(1);

        assertEquals(99L, resumeIngestionService.confirm(1L, dto));
        verify(engineerSkillService, never()).replaceSkills(eq(99L), any(com.ses.dto.skill.SkillReplaceRequest.class));
        verify(engineerCareerService, never()).save(any(com.ses.entity.EngineerCareer.class));
    }

    @Test
    void confirm_未来の生年月日は拒否する() {
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWith("BP");
        dto.getEngineer().setBirthDate(java.time.LocalDate.now().plusDays(1));
        BusinessException ex = assertThrows(BusinessException.class, () -> resumeIngestionService.confirm(1L, dto));
        assertEquals("error.engineer.validation.birthDateFuture", ex.getMessage());
        verify(engineerService, never()).save(any(Engineer.class));
    }

    // #1694: 古い画面（開いた時の version）からの一時保存は画面の版で CAS して 409。
    @Test
    void saveReview_古いversionは409になる() {
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWithStored(STORED_WITH_NOTE, 5);
        dto.setVersion(9);
        when(baseMapper.saveReviewForTenant(eq(1L), eq("default"), any(), any(), eq(9))).thenReturn(0);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> resumeIngestionService.saveReview(1L, dto));
        assertEquals(409, ex.getCode());
        assertEquals("error.common.optimisticLock", ex.getMessage());
        verify(baseMapper).saveReviewForTenant(eq(1L), eq("default"), any(), any(), eq(9));
    }

    @Test
    void saveReview_version無しは409になる() {
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWithStored(STORED_WITH_NOTE, 5);
        dto.setVersion(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> resumeIngestionService.saveReview(1L, dto));
        assertEquals(409, ex.getCode());
        verify(baseMapper, never()).saveReviewForTenant(any(), any(), any(), any(), any());
    }

    // #1694: 古い画面からの確定で先の人の一時保存を消さない。
    @Test
    void confirm_古いversionは409で要員を作らない() {
        com.ses.dto.resume.ReviewedResumeDto dto = reviewedWith("BP");
        dto.setVersion(9);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> resumeIngestionService.confirm(1L, dto));
        assertEquals(409, ex.getCode());
        assertEquals("error.common.optimisticLock", ex.getMessage());
        verify(engineerService, never()).save(any(Engineer.class));
    }
}
