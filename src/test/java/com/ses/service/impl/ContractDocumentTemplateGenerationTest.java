package com.ses.service.impl;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PdfFontUtils;
import com.ses.config.CloudSignProperties;
import com.ses.config.PdfProperties;
import com.ses.entity.Contract;
import com.ses.entity.ContractDocument;
import com.ses.entity.ContractTemplate;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.mapper.ContractDocumentMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.ContractTemplateMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.FileSecurityMetadataMapper;
import com.ses.service.DocumentService;
import com.ses.service.IssuerProfileService;
import com.ses.service.security.FileScanner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 契約書テンプレート生成の受け入れ条件（#829）: 未入力検出・金額分離・差し込み。 */
class ContractDocumentTemplateGenerationTest {

    private ContractTemplateMapper templateMapper;
    private ContractMapper contractMapper;
    private ContractDocumentServiceImpl service;
    private Customer customer;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("tenant-a");
        templateMapper = mock(ContractTemplateMapper.class);
        contractMapper = mock(ContractMapper.class);
        FileSecurityMetadataMapper metadataMapper = mock(FileSecurityMetadataMapper.class);
        when(metadataMapper.insert(any(com.ses.entity.FileSecurityMetadata.class))).thenReturn(1);
        ObjectProvider<FileSecurityMetadataMapper> metadataProvider = mock(ObjectProvider.class);
        when(metadataProvider.getIfAvailable()).thenReturn(metadataMapper);
        ObjectProvider<FileScanner> scannerProvider = mock(ObjectProvider.class);
        ObjectProvider<DocumentService> documentProvider = mock(ObjectProvider.class);
        CloudSignProperties cloudSignProperties = new CloudSignProperties();
        cloudSignProperties.setEnabled(true);

        service = new ContractDocumentServiceImpl(templateMapper, contractMapper,
                new PdfFontUtils(new PdfProperties()), cloudSignProperties,
                metadataProvider, scannerProvider, documentProvider);
        ReflectionTestUtils.setField(service, "baseMapper", mock(ContractDocumentMapper.class));
        ReflectionTestUtils.setField(service, "uploadBase", tempDir.toString());
        when(contractMapper.selectByIdForTenant(any(), eq("tenant-a")))
                .thenAnswer(invocation -> contractMapper.selectById(invocation.getArgument(0)));

        CustomerMapper customerMapper = mock(CustomerMapper.class);
        customer = new Customer();
        customer.setId(5L);
        customer.setCompanyName("株式会社顧客");
        customer.setAddress("東京都港区1-1");
        customer.setContactPerson("顧客担当者");
        customer.setBasicContractName("業務委託基本契約");
        customer.setBasicContractDate(LocalDate.of(2025, 4, 1));
        when(customerMapper.selectByIdForTenant(5L, "tenant-a")).thenReturn(customer);
        service.setCustomerMapper(customerMapper);

        EngineerMapper engineerMapper = mock(EngineerMapper.class);
        Engineer engineer = new Engineer();
        engineer.setId(7L);
        engineer.setFullName("山田太郎");
        engineer.setInitialName("Y.T");
        when(engineerMapper.selectByIdForTenant(7L, "tenant-a")).thenReturn(engineer);
        service.setEngineerMapper(engineerMapper);

        IssuerProfileService issuerProfileService = mock(IssuerProfileService.class);
        when(issuerProfileService.resolve(any(), eq("CONTRACT"))).thenReturn(
                new com.ses.dto.form.IssuerSnapshot(1L, "株式会社当社", "160-0001",
                        "東京都新宿区2-2", null, null, null, "代表取締役", "当社花子",
                        "T1234567890123", null, null, null, null, null, null,
                        null, null, null, null));
        service.setIssuerProfileService(issuerProfileService);
    }

    @AfterEach
    void tearDown() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    private Contract contract() {
        Contract contract = new Contract();
        contract.setId(1L);
        contract.setContractNo("C-202612-0001");
        contract.setContractType("準委任");
        contract.setCustomerId(5L);
        contract.setEngineerId(7L);
        contract.setContractDate(LocalDate.of(2026, 12, 1));
        contract.setStartDate(LocalDate.of(2026, 12, 1));
        contract.setEndDate(LocalDate.of(2027, 5, 31));
        contract.setJobDescription("システム開発支援");
        contract.setWorkLocation("東京都港区（顧客先）");
        contract.setSellingPrice(new BigDecimal("800000"));
        contract.setCostPrice(new BigDecimal("600000"));
        contract.setSettlementHoursMin(new BigDecimal("140"));
        contract.setSettlementHoursMax(new BigDecimal("180"));
        contract.setAutoRenew(1);
        contract.setPaymentDueDate(LocalDate.of(2027, 1, 31));
        contract.setPaymentMethod("銀行振込");
        contract.setInspectionDueDate(LocalDate.of(2027, 1, 10));
        return contract;
    }

    private ContractTemplate template(String audience, String html) {
        ContractTemplate template = new ContractTemplate();
        template.setId(100L);
        template.setName("個別契約書");
        template.setActiveFlag(1);
        template.setVersion(1);
        template.setAudience(audience);
        template.setPaperSize("A4");
        template.setHtmlContent(html);
        when(templateMapper.selectById(100L)).thenReturn(template);
        return template;
    }

    @Test
    void 作業場所が空だと項目名を出してPDFを作らない() throws Exception {
        Contract contract = contract();
        contract.setWorkLocation(null);
        when(contractMapper.selectById(1L)).thenReturn(contract);
        template("CUSTOMER", "<h2>第1条</h2><p>作業場所は{{workLocation}}とする。</p>");

        assertThatThrownBy(() -> service.create(1L, 100L, "顧客太郎", "taro@example.com"))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    BusinessException be = (BusinessException) e;
                    assertThat(be.getMessageKey()).isEqualTo("error.contractTemplate.missingFields");
                    assertThat(be.getArgs()).containsExactly("workLocation");
                });
        try (Stream<Path> files = Files.walk(tempDir)) {
            assertThat(files.filter(p -> p.toString().endsWith(".pdf")).toList()).isEmpty();
        }
    }

    @Test
    void 顧客向けテンプレートで支払単価を使うと生成時に拒否する() {
        when(contractMapper.selectById(1L)).thenReturn(contract());
        template("CUSTOMER", "<p>単価 {{costPrice}}</p>");

        assertThatThrownBy(() -> service.create(1L, 100L, "顧客太郎", "taro@example.com"))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.contractTemplate.fieldNotAllowedForAudience"));
    }

    @Test
    void 顧客向け生成では売単価と当事者とイニシャルが入り原価は入らない() throws Exception {
        when(contractMapper.selectById(1L)).thenReturn(contract());
        template("CUSTOMER", "<h1>個別契約書</h1>"
                + "<p>{{partyAName}}と{{partyBName}}は契約する。</p>"
                + "<table><tr><th>単価</th><td>{{sellingPrice}}</td></tr>"
                + "<tr><th>作業者</th><td>{{engineerInitialName}}</td></tr>"
                + "<tr><th>作業場所</th><td>{{workLocation}}</td></tr></table>");

        ContractDocument doc = service.create(1L, 100L, "顧客太郎", "taro@example.com");
        assertThat(doc.getPdfPath()).isNotNull();
        PdfReader reader = new PdfReader(Files.readAllBytes(Path.of(doc.getPdfPath())));
        String text;
        try {
            text = new PdfTextExtractor(reader).getTextFromPage(1);
        } finally {
            reader.close();
        }
        assertThat(text).contains("株式会社顧客").contains("株式会社当社")
                .contains("800,000円").contains("Y.T").contains("東京都港区（顧客先）")
                .contains("C-202612-0001").contains("1 / 1")
                .doesNotContain("600,000").doesNotContain("山田太郎");
    }

    @Test
    void 基本契約名と締結日と精算単位は列から入り連絡担当者は代表者として出ない() throws Exception {
        Contract contract = contract();
        contract.setSettlementUnitMinutes(15);
        contract.setFractionRule("端数処理ルール文");
        when(contractMapper.selectById(1L)).thenReturn(contract);
        template("CUSTOMER", "<h1>個別契約書</h1>"
                + "<p>{{partyAName}}と{{partyBName}}は、{{basicContractName}}"
                + "（{{basicContractDate}}締結）に基づき契約する。精算単位は{{settlementUnit}}とする。</p>");

        ContractDocument doc = service.create(1L, 100L, "顧客太郎", "taro@example.com");
        PdfReader reader = new PdfReader(Files.readAllBytes(Path.of(doc.getPdfPath())));
        String text;
        try {
            text = new PdfTextExtractor(reader).getTextFromPage(1);
        } finally {
            reader.close();
        }
        assertThat(text).contains("業務委託基本契約").contains("2025年4月1日")
                .contains("15分")
                .doesNotContain("端数処理ルール文")
                // 連絡担当者を甲代表者・署名欄に出さない
                .doesNotContain("顧客担当者");
    }

    @Test
    void 甲代表者氏名は連絡担当者で埋めず未入力として止まる() {
        when(contractMapper.selectById(1L)).thenReturn(contract());
        template("CUSTOMER", "<p>甲代表者 {{partyARepresentativeName}}</p>");

        assertThatThrownBy(() -> service.create(1L, 100L, "顧客太郎", "taro@example.com"))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    BusinessException be = (BusinessException) e;
                    assertThat(be.getMessageKey()).isEqualTo("error.contractTemplate.missingFields");
                    assertThat(be.getArgs()).containsExactly("partyARepresentativeName");
                });
    }

    @Test
    void 精算単位列が無い既存契約は端数処理ルールへfallbackする() throws Exception {
        Contract contract = contract();
        contract.setSettlementUnitMinutes(null);
        contract.setFractionRule("15分単位で四捨五入");
        when(contractMapper.selectById(1L)).thenReturn(contract);
        template("CUSTOMER", "<p>精算単位は{{settlementUnit}}とする。</p>");

        ContractDocument doc = service.create(1L, 100L, "顧客太郎", "taro@example.com");
        assertThat(doc.getRenderedHtml()).contains("15分単位で四捨五入");
    }

    @Test
    void 無効化されたテンプレートでは生成できない() {
        when(contractMapper.selectById(1L)).thenReturn(contract());
        ContractTemplate inactive = template("CUSTOMER", "<p>本文</p>");
        inactive.setActiveFlag(0);

        assertThatThrownBy(() -> service.create(1L, 100L, "顧客太郎", "taro@example.com"))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.contract.document.templateNotFound"));
    }
}
