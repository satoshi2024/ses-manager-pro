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

    @Mock
    private com.ses.service.FileStorageService fileStorageService;

    @Mock
    private org.springframework.beans.factory.ObjectProvider<
            com.ses.service.BpAvailabilityIngestionService> selfProvider;

    @Mock
    private org.springframework.context.MessageSource messageSource;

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
        when(ingestionMapper.confirmForTenant(eq(jobId), eq("default"), eq(999L), any(), eq(0))).thenReturn(1);
        doAnswer(inv -> {
            BpAvailability arg = inv.getArgument(0);
            arg.setId(999L);
            return true;
        }).when(bpAvailabilityService).save(any(BpAvailability.class));

        ReviewedBpAvailabilityDto dto = new ReviewedBpAvailabilityDto();
        dto.setVersion(0);
        dto.setInitialName("M.M");

        Long resultId = ingestionService.confirm(jobId, dto);

        assertEquals(999L, resultId);
        verify(bpAvailabilityService, times(1)).save(any(BpAvailability.class));
        verify(ingestionMapper, times(1)).confirmForTenant(eq(jobId), eq("default"), eq(999L), any(), eq(0));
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
        when(ingestionMapper.confirmForTenant(eq(jobId), eq("default"), eq(999L), any(), eq(0))).thenReturn(1);
        doAnswer(inv -> {
            BpAvailability arg = inv.getArgument(0);
            arg.setId(999L);
            return true;
        }).when(bpAvailabilityService).save(any(BpAvailability.class));

        ReviewedBpAvailabilityDto dto = new ReviewedBpAvailabilityDto();
        dto.setVersion(0);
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
        dto.setVersion(0);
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
        when(ingestionMapper.confirmForTenant(eq(jobId), eq("default"), eq(999L), any(), eq(0))).thenReturn(1);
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
        dto.setVersion(0);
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
        dto.setVersion(0);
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
        dto.setVersion(0);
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
        dto.setVersion(0);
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
        dto.setVersion(0);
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

    /** #1447: 同一本文の再貼付は409で止め、二重ジョブを作らない。改行コード差も同一とみなす。 */
    @Test
    void createJobFromPaste_同一本文は409で既存ジョブを案内する() {
        BpAvailabilityIngestion existing = new BpAvailabilityIngestion();
        existing.setId(25L);
        when(ingestionMapper.selectDuplicateForTenant(eq("default"), eq(1L), anyString()))
                .thenReturn(existing);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> ingestionService.createJobFromPaste("ZD10-DUP-UNIQUE-KEY\r\nA.Z Java 70万円"));

        assertEquals(409, ex.getCode());
        assertEquals("error.bpAvailabilityIngestion.duplicate", ex.getMessageKey());
        assertEquals(25L, ex.getArgs()[0]);
        verify(ingestionMapper, never()).insert(any(BpAvailabilityIngestion.class));
    }

    /** #1447: 新規貼付は正規化した本文とハッシュを持ち、同じ正規化結果は同じハッシュになる。 */
    @Test
    void createJobFromPaste_新規は正規化本文とハッシュを保存する() {
        when(ingestionMapper.selectDuplicateForTenant(eq("default"), eq(1L), anyString()))
                .thenReturn(null);
        when(ingestionMapper.insert(any(BpAvailabilityIngestion.class))).thenReturn(1);

        BpAvailabilityIngestion job = ingestionService.createJobFromPaste("  A.Z Java\r\n70万円  ");

        assertEquals("A.Z Java\n70万円", job.getExtractedText());
        assertEquals(BpAvailabilityIngestionServiceImpl.pasteContentHash("A.Z Java\n70万円"),
                job.getContentHash());
        assertEquals(64, job.getContentHash().length());
    }

    /**
     * #1447: 正規化は改行コード統一に加え、タブ・改行・全角空白など
     * strip() の空白集合を前後から除く。V276 の回填も TRIM ではなく
     * 同じ集合の REGEXP_REPLACE でなければならない（末尾改行・先頭全角空白の
     * 既存行で hash が Java 側とずれるため）。
     */
    @Test
    void normalizePasteText_前後の空白集合を除きV276も同じ規則() throws Exception {
        assertEquals("A.Z Java\n70万円", BpAvailabilityIngestionServiceImpl.normalizePasteText(
                "　\t\r\n A.Z Java\r\n70万円 \t\n　"));
        assertEquals(
                BpAvailabilityIngestionServiceImpl.pasteContentHash("A.Z Java\n70万円"),
                BpAvailabilityIngestionServiceImpl.pasteContentHash(
                        BpAvailabilityIngestionServiceImpl.normalizePasteText(
                                "　A.Z Java\n70万円\n")));
        // U+00A0 は strip() の対象外。V276 の文字集合にも含めない。
        assertEquals("\u00A0A.Z\u00A0",
                BpAvailabilityIngestionServiceImpl.normalizePasteText("\u00A0A.Z\u00A0"));

        String v276 = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/resources/db/migration/V276__bp_availability_ingestion_content_hash.sql"),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(v276.contains("REGEXP_REPLACE"));
        assertTrue(v276.contains("\\\\x{3000}"));
        assertTrue(v276.contains("\\\\t"));
        assertFalse(v276.contains("TRIM("));
    }

    /**
     * #1447（第5回レビュー高1）: V276 の末尾空白除去は、本文途中の長い空白の
     * 並びで開始位置を1文字ずつずらして試すと二乗の手間になり、MySQL の
     * regexp_time_limit 超過（ERROR 3699）で migration が失敗する。末尾側の式の
     * 直前に「直前が空白でない」否定の後読みを付け、SET と WHERE の両方で
     * 開始位置を並びの先頭だけに絞ること。あわせて、V276 に書かれた式そのものを
     * 取り出して Java の正規化と結果（＝hash）が一致することを確かめる
     * （実MySQLでの回填は FlywayV276BpAvailabilityContentHashMySqlTest）。
     */
    @Test
    void V276の末尾空白式は負後読みを持ちJavaの正規化と一致する() throws Exception {
        String v276 = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/resources/db/migration/V276__bp_availability_ingestion_content_hash.sql"),
                java.nio.charset.StandardCharsets.UTF_8);

        // SET と WHERE の2か所とも後読み付きで、後読みなしの末尾式が残っていない。
        assertEquals(2, v276.split("\\(\\?<\\!\\[", -1).length - 1,
                "否定の後読みはSETとWHEREの両方に必要");
        assertFalse(v276.contains("]+|["), "後読みなしの末尾空白式が残っている");

        // V276 の式（SQL文字列リテラルなので \\ は1本に戻す）をそのまま使う。
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("'\\^\\[.*\\]\\+\\$',")
                .matcher(v276);
        assertTrue(matcher.find(), "V276の正規化式が見つからない");
        String sqlPattern = matcher.group();
        sqlPattern = sqlPattern.substring(1, sqlPattern.length() - 2).replace("\\\\", "\\");
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(sqlPattern);

        String[] samples = {
                "　\t\r\n A.Z Java\r\n70万円 \t\n　",
                // 本文途中に空白800個（レビューで ERROR 3699 になった形）
                "A.Z Java" + " ".repeat(800) + "70万円",
                // 空白80個の行が100行（同上）
                ("要員 Java" + " ".repeat(80) + "60万円\n").repeat(100),
                // U+00A0 は strip() の対象外なので前後とも残る
                "\u00A0A.Z\u00A0",
                // 全角空白だけの末尾・先頭
                "　　A.Z Java　　",
                // 空白だけの本文は空になる（V276 の WHERE で回填対象外）
                " \t\n　",
                // 末尾が空白1文字だけ／空白なし
                "A.Z Java ",
                "A.Z Java",
        };
        for (String sample : samples) {
            String sqlNormalized = pattern.matcher(
                    sample.replace("\r\n", "\n").replace('\r', '\n')).replaceAll("");
            String javaNormalized = BpAvailabilityIngestionServiceImpl.normalizePasteText(sample);
            assertEquals(javaNormalized, sqlNormalized);
            assertEquals(BpAvailabilityIngestionServiceImpl.pasteContentHash(javaNormalized),
                    BpAvailabilityIngestionServiceImpl.pasteContentHash(sqlNormalized));
        }
    }

    /** #1447: 同一ファイルの再アップロードは保存前に409で止める。 */
    @Test
    void createJob_同一ファイルは保存前に409で止める() {
        BpAvailabilityIngestion existing = new BpAvailabilityIngestion();
        existing.setId(26L);
        when(ingestionMapper.selectDuplicateForTenant(eq("default"), eq(1L), anyString()))
                .thenReturn(existing);
        var file = new org.springframework.mock.web.MockMultipartFile(
                "file", "mail.eml", "message/rfc822", "same-mail".getBytes(
                        java.nio.charset.StandardCharsets.UTF_8));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> ingestionService.createJob(file));

        assertEquals(409, ex.getCode());
        verify(fileStorageService, never()).store(any(), any());
        verify(ingestionMapper, never()).insert(any(BpAvailabilityIngestion.class));
    }

    /** #1447: 30人分のメールは1人目だけ黙って残さず、空欄＋複数名警告になる。 */
    @Test
    void parseAsync_30人分は空欄と複数名警告になる() throws Exception {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 30; i++) {
            char first = (char) ('A' + (i % 26));
            char second = (char) ('A' + (i / 26));
            text.append("【要員").append(i + 1).append("】イニシャル：")
                    .append(first).append('.').append(second)
                    .append(" Java 5年、単価").append(50 + i).append("万円、即日\n");
        }
        ParsedBpAvailabilityDto parsed = parseWithWarningCapture(300L, text.toString());

        assertNull(parsed.getAvailability().getInitialName());
        assertNull(parsed.getAvailability().getUnitPrice());
        assertTrue(parsed.getWarnings().stream().anyMatch(w -> w.contains("複数名")));
        verify(ingestionMapper, never()).insert(any(BpAvailabilityIngestion.class));
    }

    /** #1447: 区切れない複数名（1行に並ぶ）も規則解析で警告し、混ざった値を残さない。 */
    @Test
    void parseAsync_区切れない複数名も警告して空欄にする() throws Exception {
        ParsedBpAvailabilityDto parsed = parseWithWarningCapture(301L,
                "イニシャル：A.Z、Java 5年、単価70万円、イニシャル：B.Y、COBOL 9年、単価60万円");

        assertNull(parsed.getAvailability().getInitialName());
        assertNull(parsed.getAvailability().getUnitPrice());
        assertTrue(parsed.getWarnings().stream().anyMatch(w -> w.contains("複数名")));
    }

    private ParsedBpAvailabilityDto parseWithWarningCapture(Long jobId, String text) throws Exception {
        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        job.setId(jobId);
        job.setLegalEntityId(1L);
        job.setStatus("取込待ち");
        job.setFileExt("PASTE");
        job.setCreatedBy(5L);
        job.setExtractedText(text);
        when(ingestionMapper.selectByIdForTenant(jobId, "default")).thenReturn(job);
        when(ingestionMapper.updateStatusForTenant(jobId, "default", "取込待ち", "抽出中")).thenReturn(1);
        var ruleParser = new com.ses.service.skillsheet.impl.MockBpAvailabilityParseServiceImpl();
        when(parseService.parse(anyString())).thenAnswer(inv -> ruleParser.parse(inv.getArgument(0)));
        var captor = org.mockito.ArgumentCaptor.forClass(ParsedBpAvailabilityDto.class);
        when(objectMapper.writeValueAsString(captor.capture())).thenReturn("{}");

        ingestionService.parseAsync(jobId, "default", 1L, 5L);

        return captor.getValue();
    }

    // #1694: 古い画面からの一時保存は CAS 0 件で 409 になり、成功扱いにしない。
    @Test
    void saveReview_古いversionは409になる() throws Exception {
        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        job.setId(100L);
        job.setLegalEntityId(1L);
        job.setStatus("要確認");
        job.setVersion(1);
        when(ingestionMapper.selectByIdForTenant(100L, "default")).thenReturn(job);
        when(objectMapper.writeValueAsString(any())).thenReturn("{}");
        when(ingestionMapper.updateReviewForTenant(eq(100L), eq("default"), any(), any(), eq(0)))
                .thenReturn(0);

        ReviewedBpAvailabilityDto dto = new ReviewedBpAvailabilityDto();
        dto.setVersion(0);
        dto.setInitialName("M.M");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> ingestionService.saveReview(100L, dto));
        assertEquals(409, ex.getCode());
        assertEquals("error.common.optimisticLock", ex.getMessageKey());
    }

    @Test
    void saveReview_version無しは409になる() {
        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        job.setId(100L);
        job.setLegalEntityId(1L);
        job.setStatus("要確認");
        job.setVersion(0);
        when(ingestionMapper.selectByIdForTenant(100L, "default")).thenReturn(job);

        ReviewedBpAvailabilityDto dto = new ReviewedBpAvailabilityDto();
        dto.setVersion(null);
        dto.setInitialName("M.M");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> ingestionService.saveReview(100L, dto));
        assertEquals(409, ex.getCode());
        verify(ingestionMapper, never()).updateReviewForTenant(any(), any(), any(), any(), any());
    }

    // #1694: 確定・却下の後に届いたレビュー保存は成功にならない。
    @Test
    void saveReview_確定済と却下済は成功にならない() {
        for (String status : new String[] {"確定済", "却下"}) {
            BpAvailabilityIngestion job = new BpAvailabilityIngestion();
            job.setId(100L);
            job.setLegalEntityId(1L);
            job.setStatus(status);
            job.setVersion(2);
            when(ingestionMapper.selectByIdForTenant(100L, "default")).thenReturn(job);

            ReviewedBpAvailabilityDto dto = new ReviewedBpAvailabilityDto();
            dto.setVersion(2);
            dto.setInitialName("M.M");

            assertThrows(BusinessException.class, () -> ingestionService.saveReview(100L, dto),
                    status);
        }
        verify(ingestionMapper, never()).updateReviewForTenant(any(), any(), any(), any(), any());
    }

    // #1694: 古い画面からの確定で先の人の一時保存を消さない。
    @Test
    void confirm_古いversionは409で在庫を作らない() {
        BpAvailabilityIngestion job = new BpAvailabilityIngestion();
        job.setId(100L);
        job.setLegalEntityId(1L);
        job.setStatus("要確認");
        job.setVersion(1);
        when(ingestionMapper.selectByIdForTenant(100L, "default")).thenReturn(job);

        ReviewedBpAvailabilityDto dto = new ReviewedBpAvailabilityDto();
        dto.setVersion(0);
        dto.setInitialName("M.M");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> ingestionService.confirm(100L, dto));
        assertEquals(409, ex.getCode());
        assertEquals("error.common.optimisticLock", ex.getMessageKey());
        verify(bpAvailabilityService, never()).save(any(BpAvailability.class));
    }
}
