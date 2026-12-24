package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.config.AiConfig;
import com.ses.dto.bpavailability.ParsedBpAvailabilityDto;
import com.ses.dto.bpavailability.ReviewedBpAvailabilityDto;
import com.ses.entity.BpAvailability;
import com.ses.entity.BpAvailabilityIngestion;
import com.ses.mapper.BpAvailabilityIngestionMapper;
import com.ses.service.BpAvailabilityService;
import com.ses.service.DocumentTextExtractor;
import com.ses.service.skillsheet.BpAvailabilityParseService;
import com.ses.service.security.LegalEntityContextService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.fasterxml.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class BpAvailabilityIngestionServiceImplTest {

    @InjectMocks
    private BpAvailabilityIngestionServiceImpl ingestionService;

    @Mock
    private BpAvailabilityIngestionMapper ingestionMapper;

    @Mock
    private BpAvailabilityService bpAvailabilityService;
    
    @Mock
    private ObjectMapper objectMapper;

    @Mock
    private LegalEntityContextService legalEntityContextService;

    @Mock
    private DocumentTextExtractor documentTextExtractor;

    @Mock
    private BpAvailabilityParseService parseService;

    @Mock
    private AiConfig aiConfig;

    @Mock
    private com.ses.mapper.BpCompanyMapper bpCompanyMapper;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(ingestionService, "baseMapper", ingestionMapper);
        ReflectionTestUtils.setField(ingestionService, "legalEntityContextService", legalEntityContextService);
        lenient().when(legalEntityContextService.requireCurrentLegalEntityId()).thenReturn(1L);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                BpAvailabilityIngestion.class);
        AccountingTenantContextHolder.setTenantId("default");
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void confirm_success() {
        Long jobId = 100L;
        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("要確認");

        when(ingestionMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);
        when(ingestionMapper.confirmForTenant(eq(jobId), eq("default"), eq(999L), any())).thenReturn(1);
        doAnswer(inv -> {
            BpAvailability arg = inv.getArgument(0);
            arg.setId(999L);
            return true;
        }).when(bpAvailabilityService).save(any(BpAvailability.class));

        ReviewedBpAvailabilityDto dto = new ReviewedBpAvailabilityDto();
        dto.setInitialName("M.M");

        Long resultId = ingestionService.confirm(jobId, dto);

        assertEquals(999L, resultId);
        verify(bpAvailabilityService, times(1)).save(any(BpAvailability.class));
        verify(ingestionMapper, times(1)).confirmForTenant(eq(jobId), eq("default"), eq(999L), any());
    }

    /** #1188: 解析に失敗した行も手入力した内容で確定できる。 */
    @Test
    void confirm_失敗行から手入力で確定できる() {
        Long jobId = 101L;
        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("失敗");
        job.setErrorMessage("外部サービスを利用できません。");

        when(ingestionMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);
        when(ingestionMapper.confirmForTenant(eq(jobId), eq("default"), eq(999L), any())).thenReturn(1);
        doAnswer(inv -> {
            BpAvailability arg = inv.getArgument(0);
            arg.setId(999L);
            return true;
        }).when(bpAvailabilityService).save(any(BpAvailability.class));

        ReviewedBpAvailabilityDto dto = new ReviewedBpAvailabilityDto();
        dto.setInitialName("K.S");
        dto.setUnitPrice(580_000L);

        assertEquals(999L, ingestionService.confirm(jobId, dto));
    }

    /** #1186: 複数名メールは初回解析で人数分の確認候補に分かれる。 */
    @Test
    void parseAsync_複数名メールは人数分の候補に分ける() throws Exception {
        Long jobId = 200L;
        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("取込待ち");
        job.setFileExt("PASTE");
        job.setCreatedBy(5L);
        job.setExtractedText("①M.T：AWS 5年、720,000円/月、2027年2月1日から\n"
                + "②H.N：COBOL 12年、600,000円/月、即日");

        when(ingestionMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);
        when(ingestionMapper.updateStatusForTenant(jobId, "default", "取込待ち", "抽出中")).thenReturn(1);
        var ruleParser = new com.ses.service.skillsheet.impl.MockBpAvailabilityParseServiceImpl();
        when(parseService.parse(anyString())).thenAnswer(inv -> ruleParser.parse(inv.getArgument(0)));
        when(objectMapper.writeValueAsString(any())).thenReturn("{}");

        ingestionService.parseAsync(jobId, "default", 1L, 5L);

        var siblingCaptor = org.mockito.ArgumentCaptor.forClass(BpAvailabilityIngestion.class);
        verify(ingestionMapper, times(1)).insert(siblingCaptor.capture());
        BpAvailabilityIngestion sibling = siblingCaptor.getValue();
        assertEquals("要確認", sibling.getStatus());
        assertTrue(sibling.getExtractedText().contains("H.N"));
        assertFalse(sibling.getExtractedText().contains("M.T"));
        verify(ingestionMapper, times(1)).updateParsedForTenant(
                eq(jobId), eq("default"), eq("要確認"), anyString(), eq("{}"), any(), any());
    }

    @Test
    void confirm_alreadyConfirmed_409() {
        Long jobId = 100L;
        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("要確認");
        job.setConvertedAvailabilityId(999L); // Already confirmed

        when(ingestionMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);

        ReviewedBpAvailabilityDto dto = new ReviewedBpAvailabilityDto();
        dto.setInitialName("M.M");

        BusinessException ex = assertThrows(BusinessException.class, () -> ingestionService.confirm(jobId, dto));
        assertEquals(409, ex.getCode());
        verify(bpAvailabilityService, never()).save(any());
    }

    @Test
    void reject_success() {
        Long jobId = 100L;
        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("取込待ち");

        when(ingestionMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);
        when(ingestionMapper.rejectForTenant(eq(jobId), eq("default"), eq("NG"))).thenReturn(1);

        ingestionService.reject(jobId, "NG");

        verify(ingestionMapper, times(1)).rejectForTenant(eq(jobId), eq("default"), eq("NG"));
    }

    @Test
    void reject_conflict_409() {
        Long jobId = 100L;
        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("確定済"); // Cannot reject completed job

        when(ingestionMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);
        when(ingestionMapper.rejectForTenant(eq(jobId), eq("default"), eq("NG"))).thenReturn(0);

        BusinessException ex = assertThrows(BusinessException.class, () -> ingestionService.reject(jobId, "NG"));
        assertEquals(409, ex.getCode());
    }

    @Test
    void parseAsync_succeedsWithoutSecurityContext_transitionsToReview() throws Exception {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();

        BpAvailabilityIngestion pending = new BpAvailabilityIngestion();
        pending.setId(30L);
        pending.setLegalEntityId(1L);
        pending.setFileExt("PASTE");
        pending.setExtractedText("要員A Java 5年 70万円");
        pending.setStatus("取込待ち");

        BpAvailabilityIngestion parsing = new BpAvailabilityIngestion();
        parsing.setId(30L);
        parsing.setLegalEntityId(1L);
        parsing.setFileExt("PASTE");
        parsing.setExtractedText("要員A Java 5年 70万円");
        parsing.setStatus("抽出中");

        ParsedBpAvailabilityDto parsed = new ParsedBpAvailabilityDto();
        when(ingestionMapper.selectByIdForTenant(30L, "default")).thenReturn(pending, parsing);
        when(ingestionMapper.updateStatusForTenant(30L, "default", "取込待ち", "抽出中")).thenReturn(1);
        when(parseService.parse("要員A Java 5年 70万円")).thenReturn(parsed);
        when(objectMapper.writeValueAsString(parsed)).thenReturn("{\"initialName\":\"A\"}");
        when(aiConfig.getProvider()).thenReturn("mock");
        when(aiConfig.getModel()).thenReturn("mock");
        when(ingestionMapper.updateParsedForTenant(eq(30L), eq("default"), eq("要確認"),
                eq("要員A Java 5年 70万円"), anyString(), eq("mock"), eq("mock"))).thenReturn(1);

        ingestionService.parseAsync(30L, "default", 1L);

        verify(legalEntityContextService, never()).requireCurrentLegalEntityId();
        verify(legalEntityContextService, never()).assertCurrent(any());
        verify(legalEntityContextService, times(2)).assertSame(1L, 1L);
        verify(ingestionMapper).updateParsedForTenant(eq(30L), eq("default"), eq("要確認"),
                eq("要員A Java 5年 70万円"), anyString(), eq("mock"), eq("mock"));
        assertNull(AccountingTenantContextHolder.getExplicitTenantId());
    }

    @Test
    void confirm_所属BPをBP会社IDで確定でき会社名はマスタ名になる() {
        // #292: 所属BPが入っていると確定できなかった回帰テスト。
        Long jobId = 100L;
        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("要確認");
        when(ingestionMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);
        when(ingestionMapper.confirmForTenant(eq(jobId), eq("default"), eq(999L), any())).thenReturn(1);
        com.ses.entity.BpCompany company = new com.ses.entity.BpCompany();
        company.setId(9L);
        company.setTenantId(1L);
        company.setStatus("ACTIVE");
        company.setLegalName("モックBP株式会社");
        when(bpCompanyMapper.selectByIdForTenant(9L, 1L)).thenReturn(company);
        org.mockito.ArgumentCaptor<BpAvailability> captor =
                org.mockito.ArgumentCaptor.forClass(BpAvailability.class);
        doAnswer(inv -> {
            BpAvailability arg = inv.getArgument(0);
            arg.setId(999L);
            return true;
        }).when(bpAvailabilityService).save(captor.capture());

        ReviewedBpAvailabilityDto dto = new ReviewedBpAvailabilityDto();
        dto.setInitialName("QA3-Q.A");
        dto.setBpCompanyId(9L);
        dto.setBpCompany("モックBP株式会社");

        assertEquals(999L, ingestionService.confirm(jobId, dto));
        assertEquals(9L, captor.getValue().getBpCompanyId());
        assertEquals("モックBP株式会社", captor.getValue().getBpCompany());
    }

    @Test
    void confirm_存在しないBP会社IDは404になる() {
        Long jobId = 100L;
        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("要確認");
        when(ingestionMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);
        when(bpCompanyMapper.selectByIdForTenant(404L, 1L)).thenReturn(null);

        ReviewedBpAvailabilityDto dto = new ReviewedBpAvailabilityDto();
        dto.setInitialName("QA3-Q.A");
        dto.setBpCompanyId(404L);
        dto.setBpCompany("存在しない会社");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> ingestionService.confirm(jobId, dto));
        assertEquals(404, ex.getCode());
        verify(bpAvailabilityService, never()).save(any());
        verify(bpCompanyMapper, never()).selectById(any());
    }

    @Test
    void confirm_他tenantのBP会社IDは404で名称も取り込まない() {
        Long jobId = 100L;
        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("要確認");
        when(ingestionMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);
        // 他tenantの会社は同一tenant検索では見つからない（selectById は使わない）
        when(bpCompanyMapper.selectByIdForTenant(9L, 1L)).thenReturn(null);

        ReviewedBpAvailabilityDto dto = new ReviewedBpAvailabilityDto();
        dto.setInitialName("QA3-Q.A");
        dto.setBpCompanyId(9L);
        dto.setBpCompany("他tenantの会社名");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> ingestionService.confirm(jobId, dto));
        assertEquals(404, ex.getCode());
        verify(bpAvailabilityService, never()).save(any());
        verify(bpCompanyMapper, never()).selectById(any());
    }

    @Test
    void confirm_取引停止のBP会社は404になる() {
        Long jobId = 100L;
        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("要確認");
        when(ingestionMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);
        com.ses.entity.BpCompany company = new com.ses.entity.BpCompany();
        company.setId(9L);
        company.setTenantId(1L);
        company.setStatus("SUSPENDED");
        company.setLegalName("モックBP株式会社");
        when(bpCompanyMapper.selectByIdForTenant(9L, 1L)).thenReturn(company);

        ReviewedBpAvailabilityDto dto = new ReviewedBpAvailabilityDto();
        dto.setInitialName("QA3-Q.A");
        dto.setBpCompanyId(9L);
        dto.setBpCompany("モックBP株式会社");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> ingestionService.confirm(jobId, dto));
        assertEquals(404, ex.getCode());
        verify(bpAvailabilityService, never()).save(any());
    }

    private BusinessException confirmRejected(java.util.function.Consumer<ReviewedBpAvailabilityDto> edit) {
        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        job.setId(100L);
        job.setLegalEntityId(1L);
        job.setStatus("要確認");
        when(ingestionMapper.selectByIdForTenant(100L, "default")).thenReturn(job);
        ReviewedBpAvailabilityDto dto = new ReviewedBpAvailabilityDto();
        dto.setInitialName("M.M");
        edit.accept(dto);
        BusinessException ex = assertThrows(BusinessException.class, () -> ingestionService.confirm(100L, dto));
        assertEquals(400, ex.getCode());
        verify(bpAvailabilityService, never()).save(any());
        return ex;
    }

    @Test
    void confirm_イニシャルの列長超過は500でなく項目別の400になる() {
        // #558: initial_name VARCHAR(50) を超えると DB 例外で500になっていた
        assertEquals("error.bpAvailability.validation.initialNameTooLong",
                confirmRejected(dto -> dto.setInitialName("A".repeat(100))).getMessageKey());
    }

    @Test
    void confirm_備考の列長超過は項目別の400になる() {
        assertEquals("error.bpAvailability.validation.remarksTooLong",
                confirmRejected(dto -> dto.setRemarks("あ".repeat(501))).getMessageKey());
    }

    @Test
    void confirm_負の単価は400になる() {
        // #559: 負の単価・経験年数のまま確定され在庫一覧に「-50,000」と表示されていた
        assertEquals("error.bpAvailability.validation.unitPriceNegative",
                confirmRejected(dto -> dto.setUnitPrice(-50000L)).getMessageKey());
    }

    @Test
    void confirm_負の経験年数は400になる() {
        assertEquals("error.bpAvailability.validation.experienceYearsNegative",
                confirmRejected(dto -> dto.setExperienceYears(-3)).getMessageKey());
    }
}
