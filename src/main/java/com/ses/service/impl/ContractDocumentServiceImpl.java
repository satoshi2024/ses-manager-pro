package com.ses.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.exception.BusinessException;
import com.ses.common.form.EngineerDisplayNames;
import com.ses.common.util.TemplateRenderer;
import com.ses.entity.*;
import com.ses.mapper.*;
import com.ses.service.ContractDocumentService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

@lombok.extern.slf4j.Slf4j
@Service
@RequiredArgsConstructor
public class ContractDocumentServiceImpl extends ServiceImpl<ContractDocumentMapper, ContractDocument> implements ContractDocumentService {

    /** 書類IDの取得も、親契約・顧客のtenant ownershipを満たす専用SQLへ限定する。 */
    @Override
    public ContractDocument getById(java.io.Serializable id) {
        if (id == null) {
            return null;
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        return baseMapper.selectByIdForTenant(Long.valueOf(id.toString()), tenantId);
    }
    
    private final ContractTemplateMapper templates;
    private final com.ses.mapper.ContractMapper contracts;
    private final com.ses.common.util.PdfFontUtils pdfFontUtils;
    private final com.ses.config.CloudSignProperties cloudSignProperties;
    private final org.springframework.beans.factory.ObjectProvider<com.ses.mapper.FileSecurityMetadataMapper> metadataMapperProvider;
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.security.FileScanner> fileScannerProvider;
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.DocumentService> documentServiceProvider;
    
    @Value("${app.upload.base-path:./uploads}")
    private String uploadBase;

    /** backup の書込み静止の gate（RB-QUIESCE BWQ-015。upload root の下の file の変更の最後の防線）。無い context では何もしない。 */
    private com.ses.backup.quiesce.BackupWriteGate backupWriteGate;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setBackupWriteGate(com.ses.backup.quiesce.BackupWriteGate backupWriteGate) {
        this.backupWriteGate = backupWriteGate;
    }

    // 差し込み項目の解決先（#829）。既存の生成経路を壊さないよう任意注入にし、
    // 無い context（単体テスト等）では該当項目を未入力として扱う。
    private com.ses.mapper.CustomerMapper customerMapper;
    private com.ses.mapper.BpCompanyMapper bpCompanyMapper;
    private com.ses.mapper.EngineerMapper engineerMapper;
    private com.ses.service.EngineerBpAffiliationService engineerBpAffiliationService;
    private com.ses.service.IssuerProfileService issuerProfileService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCustomerMapper(com.ses.mapper.CustomerMapper customerMapper) {
        this.customerMapper = customerMapper;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setBpCompanyMapper(com.ses.mapper.BpCompanyMapper bpCompanyMapper) {
        this.bpCompanyMapper = bpCompanyMapper;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setEngineerMapper(com.ses.mapper.EngineerMapper engineerMapper) {
        this.engineerMapper = engineerMapper;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setEngineerBpAffiliationService(
            com.ses.service.EngineerBpAffiliationService engineerBpAffiliationService) {
        this.engineerBpAffiliationService = engineerBpAffiliationService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setIssuerProfileService(com.ses.service.IssuerProfileService issuerProfileService) {
        this.issuerProfileService = issuerProfileService;
    }

    /** upload root の下の file を変える前に呼ぶ（静止中に permit が無ければ BackupWriteQuiescedException）。 */
    private void assertUploadsWritable(String operation) {
        com.ses.backup.quiesce.BackupWriteGate gate = backupWriteGate;
        if (gate != null) {
            gate.assertUploadsMutationAllowed(operation);
        }
    }
    
    @Override
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public ContractDocument create(Long contractId, Long templateId, String name, String email) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        // DB列上限（宛先名100・メール200）超過や空白のみ・形式不正を保存時の500にせず、
        // 項目別の入力エラー（400）として返す（#417）。
        String recipientName = name == null ? null : name.trim();
        String recipientEmail = email == null ? null : email.trim();
        if (recipientName == null || recipientName.isEmpty() || recipientName.length() > 100) {
            throw BusinessException.of("error.contract.document.recipientNameInvalid");
        }
        if (recipientEmail == null || recipientEmail.isEmpty() || recipientEmail.length() > 200
                || !recipientEmail.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
            throw BusinessException.of("error.contract.document.recipientEmailInvalid");
        }
        
        ContractTemplate t = templates.selectById(templateId);
        if (t == null || !Integer.valueOf(1).equals(t.getActiveFlag())) {
            throw BusinessException.of("error.contract.document.templateNotFound");
        }
        
        Contract c = contracts.selectByIdForTenant(contractId, tenantId);
        if (c == null) {
            throw BusinessException.of("error.contract.notFound");
        }
        
        // 差し込み項目は種別で分ける（#829）。顧客向けで支払単価、BP向けで売単価を
        // 使うテンプレートは、保存時検証をすり抜けた既存行でも生成時に拒否する。
        String audience = com.ses.common.contract.ContractTemplateFields.normalizeAudience(t.getAudience());
        if (audience == null) {
            throw BusinessException.of("error.contractTemplate.audienceInvalid");
        }
        List<String> forbidden = com.ses.common.contract.ContractTemplateFields
                .forbiddenKeys(audience, t.getHtmlContent());
        if (!forbidden.isEmpty()) {
            throw BusinessException.of("error.contractTemplate.fieldNotAllowedForAudience",
                    String.join(",", forbidden));
        }
        List<String> unknown = com.ses.common.contract.ContractTemplateFields
                .unknownDoubleBraceKeys(t.getHtmlContent());
        if (!unknown.isEmpty()) {
            throw BusinessException.of("error.contractTemplate.unknownField", String.join(",", unknown));
        }

        ResolvedTemplateValues resolved = resolveTemplateValues(c, audience, tenantId);
        // 未入力の項目を差し込むテンプレートは、PDFを作る前に項目名を列挙して止める。
        List<String> missing = com.ses.common.contract.ContractTemplateFields.usedKeys(t.getHtmlContent())
                .stream()
                .filter(key -> {
                    String value = resolved.values().get(key);
                    return value == null || value.isBlank();
                })
                .toList();
        if (!missing.isEmpty()) {
            throw BusinessException.of("error.contractTemplate.missingFields", String.join(",", missing));
        }

        Map<String, String> p = new HashMap<>();
        resolved.values().forEach((key, value) -> p.put(key, escapeHtml(value)));

        String html = sanitize(TemplateRenderer.render(t.getHtmlContent(), p));
        
        ContractDocument d = new ContractDocument();
        d.setContractId(contractId);
        d.setTemplateId(templateId);
        d.setTemplateVersion(t.getVersion());
        d.setRenderedHtml(html);
        d.setStatus("下書き");
        d.setRecipientName(recipientName);
        d.setRecipientEmail(recipientEmail);
        
        assertUploadsWritable("contract-document.pdf");
        try {
            Path dir = Paths.get(uploadBase, "contracts", String.valueOf(contractId));
            Files.createDirectories(dir);
            Path pdf = dir.resolve("document-" + System.currentTimeMillis() + ".pdf");
            
            // 許可タグ（見出し・表・箇条書き・改ページ等）を保ったままPDF化し、
            // フッタ（契約番号・n/全体）と末尾の甲乙署名欄を付ける（#829）。
            // 生成時点は下書きのため電子署名表示は付けない（締結済みPDFはCloudSign artifact）。
            com.lowagie.text.pdf.BaseFont baseFont = pdfFontUtils.resolveCjkFont();
            // 署名欄ラベルは表示言語で解決するため、区切りコロンの書式も同じ言語で渡す
            ContractTemplatePdfRenderer renderer = new ContractTemplatePdfRenderer(
                    baseFont, c.getContractNo(), signatureLabels(),
                    org.springframework.context.i18n.LocaleContextHolder.getLocale());
            ContractTemplatePdfRenderer.Signature signature = new ContractTemplatePdfRenderer.Signature(
                    resolved.partyA(), resolved.partyB(), false, null);
            try (java.io.OutputStream out = Files.newOutputStream(pdf)) {
                renderer.renderTo(html, t.getPaperSize(), t.getName(), signature, out);
            }
            
            d.setPdfPath(pdf.toString());
            d.setPdfSha256(hex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(pdf))));
        } catch (Exception e) {
            log.error("契約書PDF生成に失敗しました: contractId={}", contractId, e);
            throw BusinessException.of("error.contract.document.pdfFailed");
        }
        
        save(d);
        if (d.getPdfPath() != null) {
            recordSelfGeneratedMetadata(Paths.get(d.getPdfPath()), d.getId(), tenantId);
            registerToDocumentLedger(d, c, tenantId);
        }
        return d;
    }

    /** 差し込み値と署名欄の当事者（甲乙は種別で入れ替わる）。 */
    private record ResolvedTemplateValues(Map<String, String> values,
                                          ContractTemplatePdfRenderer.Party partyA,
                                          ContractTemplatePdfRenderer.Party partyB) {
    }

    /**
     * 差し込み項目の値を契約・顧客・BP・要員・発行法人プロフィールから解決する（#829）。
     * 金額は種別で分離し、顧客向けには支払単価（原価）を値マップ自体へ入れない。
     * 超過・控除単価は種別に応じた単価へ契約の精算方式（#858）を適用して算出する（円未満切捨て）。
     */
    private ResolvedTemplateValues resolveTemplateValues(Contract c, String audience, String tenantId) {
        boolean customerAudience = com.ses.common.contract.ContractTemplateFields.AUDIENCE_CUSTOMER.equals(audience);
        Customer customer = null;
        if (customerMapper != null && c.getCustomerId() != null) {
            customer = customerMapper.selectByIdForTenant(c.getCustomerId(), tenantId);
        }
        Engineer engineer = null;
        if (engineerMapper != null && c.getEngineerId() != null) {
            engineer = engineerMapper.selectByIdForTenant(c.getEngineerId(), tenantId);
        }
        BpCompany bp = resolveBpCompany(c, tenantId);
        com.ses.dto.form.IssuerSnapshot issuer = issuerProfileService == null ? null
                : issuerProfileService.resolve(c.getLegalEntityId(), "CONTRACT");

        ContractTemplatePdfRenderer.Party issuerParty = issuer == null ? null
                : new ContractTemplatePdfRenderer.Party(issuer.legalName(),
                        joinLines(issuer.postalCode(), issuer.addressLine1(), issuer.addressLine2()),
                        issuer.representativeTitle(), issuer.representativeName());
        // 顧客の contactPerson は連絡担当者であり代表者ではない。代表者氏名・署名欄へ
        // 出すと担当者を代表者として表示してしまうため、顧客側の代表者は空にする
        // （顧客マスタに代表者列が無い。署名欄は会社名＋記名押印欄のみになる）。
        ContractTemplatePdfRenderer.Party customerParty = customer == null ? null
                : new ContractTemplatePdfRenderer.Party(customer.getCompanyName(), customer.getAddress(),
                        null, null);
        ContractTemplatePdfRenderer.Party bpParty = bp == null ? null
                : new ContractTemplatePdfRenderer.Party(bp.getLegalName(), bp.getAddress(),
                        null, bp.getRepresentative());
        // 甲: 顧客向け=顧客 / BP向け=当社、乙: 顧客向け=当社 / BP向け=BP
        ContractTemplatePdfRenderer.Party partyA = customerAudience ? customerParty : issuerParty;
        ContractTemplatePdfRenderer.Party partyB = customerAudience ? issuerParty : bpParty;
        String partyARegistration = customerAudience ? null
                : issuer == null ? null : issuer.registrationNumber();
        String partyBRegistration = customerAudience
                ? issuer == null ? null : issuer.registrationNumber()
                : bp == null ? null : bp.getInvoiceRegistrationNumber();

        Map<String, String> v = new HashMap<>();
        v.put("contractNo", c.getContractNo());
        v.put("contractType", c.getContractType());
        v.put("contractDate", formatDate(c.getContractDate()));
        v.put("startDate", formatDate(c.getStartDate()));
        v.put("endDate", formatDate(c.getEndDate()));
        v.put("workPeriod", c.getStartDate() == null || c.getEndDate() == null ? null
                : formatDate(c.getStartDate()) + "〜" + formatDate(c.getEndDate()));
        v.put("autoRenew", c.getAutoRenew() == null ? null
                : Integer.valueOf(1).equals(c.getAutoRenew())
                        ? com.ses.common.util.MessageUtils.getMessage("contractTemplate.value.autoRenewYes")
                        : com.ses.common.util.MessageUtils.getMessage("contractTemplate.value.autoRenewNo"));
        // 更新単位は契約・顧客に列が無いため未入力のまま（使うテンプレートは
        // 未入力検出で止まる。列が追加されたらここで解決する）。
        v.put("renewalUnit", null);
        v.put("jobDescription", c.getJobDescription());
        v.put("workLocation", c.getWorkLocation());
        v.put("settlementRange", c.getSettlementHoursMin() == null || c.getSettlementHoursMax() == null ? null
                : formatHours(c.getSettlementHoursMin()) + "〜" + formatHours(c.getSettlementHoursMax()));
        v.put("settlementHoursMin", formatHours(c.getSettlementHoursMin()));
        v.put("settlementHoursMax", formatHours(c.getSettlementHoursMax()));
        // 精算単位は専用列 settlement_unit_minutes（#845）から「15分」形式で出す。
        // 列が無い既存契約は従来どおり端数処理ルール欄の記載へ fallback する。
        v.put("settlementUnit", c.getSettlementUnitMinutes() != null
                ? c.getSettlementUnitMinutes() + "分"
                : c.getFractionRule());
        java.math.BigDecimal unitPrice = customerAudience ? c.getSellingPrice() : c.getCostPrice();
        // #858/#993: 顧客向けは売単価側の方式・直接指定単価、BP向けは原価側（原価単価が両方あれば直接指定）。
        com.ses.service.billing.SettlementMethod method =
                com.ses.service.billing.SettlementMethod.parseOrUpDown(c.getSettlementMethod());
        java.math.BigDecimal directOver = customerAudience ? c.getOverUnitPrice() : c.getCostOverUnitPrice();
        java.math.BigDecimal directUnder = customerAudience ? c.getUnderUnitPrice() : c.getCostUnderUnitPrice();
        if (!customerAudience) {
            method = com.ses.service.billing.SettlementCalculator.costMethod(
                    method, directOver, directUnder);
        }
        v.put("overUnitPrice", formatMoney(com.ses.service.billing.SettlementCalculator.overUnitPriceYen(
                unitPrice, c.getSettlementHoursMin(), c.getSettlementHoursMax(), method, directOver)));
        v.put("deductionUnitPrice", formatMoney(com.ses.service.billing.SettlementCalculator.underUnitPriceYen(
                unitPrice, c.getSettlementHoursMin(), c.getSettlementHoursMax(), method, directUnder)));
        v.put("paymentDueDate", formatDate(c.getPaymentDueDate()));
        v.put("paymentMethod", c.getPaymentMethod());
        v.put("inspectionDueDate", formatDate(c.getInspectionDueDate()));
        if (customerAudience) {
            v.put("sellingPrice", formatMoney(c.getSellingPrice()));
        } else {
            v.put("costPrice", formatMoney(c.getCostPrice()));
        }
        putParty(v, "partyA", partyA, partyARegistration);
        putParty(v, "partyB", partyB, partyBRegistration);
        v.put("engineerInitialName", engineer == null ? null : engineerInitialName(engineer));
        v.put("engineerFullName", engineer == null ? null : engineer.getFullName());
        v.put("issueDate", formatDate(java.time.LocalDate.now()));
        // 基本契約名・締結日は相手方マスタの列から解決する（顧客向け=顧客 #851、
        // BP向け=BP会社 #858 項目7）。相手でない側の基本契約を差し込まない。
        v.put("basicContractName", customerAudience
                ? customer == null ? null : customer.getBasicContractName()
                : bp == null ? null : bp.getBasicContractName());
        v.put("basicContractDate", customerAudience
                ? customer == null ? null : formatDate(customer.getBasicContractDate())
                : bp == null ? null : formatDate(bp.getBasicContractDate()));
        return new ResolvedTemplateValues(v, partyA, partyB);
    }

    private BpCompany resolveBpCompany(Contract c, String tenantId) {
        if (bpCompanyMapper == null || engineerBpAffiliationService == null || c.getEngineerId() == null) {
            return null;
        }
        java.time.LocalDate today = java.time.LocalDate.now();
        java.time.LocalDate asOf = c.getStartDate() != null && c.getStartDate().isAfter(today)
                ? c.getStartDate() : today;
        EngineerBpAffiliation affiliation =
                engineerBpAffiliationService.getActiveAffiliationAsOf(c.getEngineerId(), asOf);
        if (affiliation == null || affiliation.getBpCompanyId() == null) {
            return null;
        }
        Long legacyTenantId = legacyBpTenantId(tenantId);
        return legacyTenantId == null ? null
                : bpCompanyMapper.selectByIdForTenant(affiliation.getBpCompanyId(), legacyTenantId);
    }

    /** BP会社のtenant_idは数値（legacy）。BpAvailabilityServiceImpl と同じ対応付け。 */
    private static Long legacyBpTenantId(String tenantId) {
        if ("default".equals(tenantId)) {
            return 1L;
        }
        try {
            return Long.valueOf(tenantId);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static void putParty(Map<String, String> v, String prefix,
                                 ContractTemplatePdfRenderer.Party party, String registrationNumber) {
        v.put(prefix + "Name", party == null ? null : party.name());
        v.put(prefix + "Address", party == null ? null : party.address());
        v.put(prefix + "RepresentativeTitle", party == null ? null : party.representativeTitle());
        v.put(prefix + "RepresentativeName", party == null ? null : party.representativeName());
        v.put(prefix + "RegistrationNumber", registrationNumber);
    }

    /** 要員名イニシャル（未設定時はカナ／氏名の先頭1文字＋「.」。全帳票共通規則 #864）。 */
    private static String engineerInitialName(Engineer engineer) {
        return EngineerDisplayNames.of(engineer.getInitialName(),
                engineer.getFullNameKana(), engineer.getFullName());
    }

    private ContractTemplatePdfRenderer.SignatureLabels signatureLabels() {
        return new ContractTemplatePdfRenderer.SignatureLabels(
                com.ses.common.util.MessageUtils.getMessage("contractTemplate.signature.heading"),
                com.ses.common.util.MessageUtils.getMessage("contractTemplate.signature.partyA"),
                com.ses.common.util.MessageUtils.getMessage("contractTemplate.signature.partyB"),
                com.ses.common.util.MessageUtils.getMessage("contractTemplate.signature.line"),
                com.ses.common.util.MessageUtils.getMessage("contractTemplate.signature.electronicSigned"),
                com.ses.common.util.MessageUtils.getMessage("contractTemplate.signature.signedDate"));
    }

    private static String formatDate(java.time.LocalDate date) {
        return date == null ? null
                : date.format(java.time.format.DateTimeFormatter.ofPattern("yyyy年M月d日"));
    }

    private static String formatMoney(java.math.BigDecimal amount) {
        return amount == null ? null
                : java.text.NumberFormat.getIntegerInstance(java.util.Locale.JAPAN)
                        .format(amount.setScale(0, java.math.RoundingMode.DOWN)) + "円";
    }

    private static String formatHours(java.math.BigDecimal hours) {
        return hours == null ? null : hours.stripTrailingZeros().toPlainString() + "時間";
    }

    private static String joinLines(String postalCode, String line1, String line2) {
        StringBuilder out = new StringBuilder();
        if (postalCode != null && !postalCode.isBlank()) {
            out.append("〒").append(postalCode.trim()).append(' ');
        }
        if (line1 != null && !line1.isBlank()) {
            out.append(line1.trim());
        }
        if (line2 != null && !line2.isBlank()) {
            if (!out.isEmpty()) {
                out.append(' ');
            }
            out.append(line2.trim());
        }
        return out.isEmpty() ? null : out.toString();
    }

    /** 差し込み値由来のHTML注入を防ぐ（業務内容・住所などの自由入力）。 */
    private static String escapeHtml(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    /**
     * PDF生成前の防御としてのサニタイズ。
     * 外部リソース参照（http/https/file）を遮断し、XSSスクリプト・iframe等を完全除去する。
     */
    private String sanitize(String html) {
        if (html == null) {
            return "";
        }
        if (html.matches("(?is).*<(img|link)[^>]*(https?:|file:).*")) {
            throw BusinessException.of("error.contract.document.externalResource");
        }
        return html.replaceAll("(?i)<script[^>]*>[\\s\\S]*?</script>", "")
                   .replaceAll("(?i)<iframe[^>]*>[\\s\\S]*?</iframe>", "")
                   .replaceAll("(?i)on\\w+\\s*=\\s*\"[^\"]*\"", "")
                   .replaceAll("(?i)on\\w+\\s*=\\s*'[^']*'", "")
                   .replaceAll("(?i)javascript:", "");
    }

    private String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte v : b) {
            s.append(String.format("%02x", v));
        }
        return s.toString();
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public ContractDocument queueSend(Long id, com.ses.dto.cloudsign.ConfirmedSendRequest request) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        // kill switch: enabled=falseの間は新規queue受付も停止する（HFP-02-AC-12-03）
        if (!cloudSignProperties.isEnabled()) {
            throw BusinessException.of("error.contract.document.cloudsignNotConfigured");
        }
        ContractDocument d = getById(id);
        if (d == null) {
            throw BusinessException.of("error.contract.document.notFound");
        }
        // 業務状態が下書き以外、または締結済artifactがある行は再送不可（HFP-02-BUG-07）
        if (!"下書き".equals(d.getStatus()) || hasTerminalArtifact(d)) {
            throw BusinessException.of("error.contract.document.invalidState");
        }
        // 確認済みpayloadが現在の書類/契約と一致することを検証（HFP-02-AC-03-04/05）
        Contract c = contracts.selectByIdForTenant(d.getContractId(), tenantId);
        if (c == null) {
            throw BusinessException.of("error.contract.document.notFound");
        }
        if (c == null || !Objects.equals(c.getContractNo(), request.contractNo())) {
            throw BusinessException.of("error.contract.document.payloadChanged");
        }
        if (!Objects.equals(d.getTemplateVersion(), request.templateVersion())
                || !Objects.equals(d.getRecipientName(), request.recipientName())
                || !Objects.equals(d.getRecipientEmail(), request.recipientEmail())) {
            throw BusinessException.of("error.contract.document.payloadChanged");
        }
        // 件名はサーバ規則（契約形態＋契約番号。#1182）と一致するものだけ受付ける。
        // 画面表示と実際に送られる件名がずれないようにする。
        String expectedTitle = com.ses.service.cloudsign.CloudSignDocumentTitle.of(
                c.getContractType(), c.getContractNo());
        if (!expectedTitle.equals(request.title())) {
            throw BusinessException.of("error.contract.document.payloadChanged");
        }
        // 送信直前に原本PDFの存在・正規化path・magic/終端・size・保存hash一致を検査（HFP-02-AC-03-01）
        verifySourcePdf(d);

        String payloadHash = com.ses.service.cloudsign.CloudSignPayloadHasher.hash(request);
        String currentState = d.getDispatchState();
        if (com.ses.common.enums.DispatchState.QUEUED.name().equals(currentState)
                && Objects.equals(d.getSendPayloadSha256(), payloadHash)
                && d.getOperationId() != null) {
            // 同一payloadの再queue（二重クリック）は既存operationを返す（冪等）
            return d;
        }
        if (currentState != null && !com.ses.common.enums.DispatchState.NONE.name().equals(currentState)) {
            throw BusinessException.of("error.contract.document.invalidState");
        }
        if (d.getSendPayloadSha256() != null && !d.getSendPayloadSha256().equals(payloadHash)) {
            // queue後に原本/宛先が変わった（HFP-02-AC-03-05）
            throw BusinessException.of("error.contract.document.payloadChanged");
        }
        String operationId = d.getOperationId() != null ? d.getOperationId()
                : java.util.UUID.randomUUID().toString();
        int updated = baseMapper.casQueue(id, safeVersion(d), operationId, payloadHash);
        if (updated == 0) {
            // 並列requestが先にqueueした可能性: 再読込して同じoperationなら成功扱い
            ContractDocument reloaded = getById(id);
            if (reloaded != null
                    && com.ses.common.enums.DispatchState.QUEUED.name().equals(reloaded.getDispatchState())
                    && Objects.equals(reloaded.getSendPayloadSha256(), payloadHash)) {
                return reloaded;
            }
            throw BusinessException.of("error.contract.document.invalidState");
        }
        ContractDocument queued = getById(id);
        log.info("契約書の送信をqueue受付: docId={} operationId={} payloadHashPrefix={}",
                id, operationId, payloadHash.substring(0, 8));
        return queued;
    }

    private static int safeVersion(ContractDocument doc) {
        return doc.getVersion() == null ? 0 : doc.getVersion();
    }

    /** 締結済artifact（hash/台帳ID）がある行は再queue不可。 */
    private static boolean hasTerminalArtifact(ContractDocument d) {
        return (d.getSignedPdfSha256() != null && !d.getSignedPdfSha256().isBlank())
                || (d.getCertificateSha256() != null && !d.getCertificateSha256().isBlank())
                || d.getSignedArchiveDocumentId() != null
                || d.getCertificateArchiveDocumentId() != null;
    }

    /** 送信原本PDFの事前検証（存在・正規化path・PDF magic/EOF・size・保存hash一致）。 */
    private void verifySourcePdf(ContractDocument d) {
        if (d.getPdfPath() == null || d.getPdfSha256() == null) {
            throw BusinessException.of("error.contract.document.sourceMissing");
        }
        try {
            Path root = Paths.get(uploadBase).toAbsolutePath().normalize();
            Path target = Paths.get(d.getPdfPath()).toAbsolutePath().normalize();
            if (!target.startsWith(root)) {
                throw BusinessException.of("error.contract.document.sourceInvalid");
            }
            if (!Files.isRegularFile(target)) {
                throw BusinessException.of("error.contract.document.sourceMissing");
            }
            byte[] bytes = Files.readAllBytes(target);
            if (bytes.length == 0 || !isPdfBytes(bytes)) {
                throw BusinessException.of("error.contract.document.sourceInvalid");
            }
            String current = hex(MessageDigest.getInstance("SHA-256").digest(bytes));
            if (!current.equals(d.getPdfSha256())) {
                throw BusinessException.of("error.contract.document.sourceChanged");
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw BusinessException.of("error.contract.document.sourceInvalid");
        }
    }

    private static boolean isPdfBytes(byte[] data) {
        if (data.length < 8) {
            return false;
        }
        if (data[0] != 0x25 || data[1] != 0x50 || data[2] != 0x44 || data[3] != 0x46 || data[4] != 0x2D) {
            return false;
        }
        String tail = new String(data, Math.max(0, data.length - 1024), Math.min(data.length, 1024),
                java.nio.charset.StandardCharsets.ISO_8859_1);
        int eof = tail.lastIndexOf("%%EOF");
        return eof >= 0 && tail.substring(eof + 5).trim().isEmpty();
    }

    @Override
    public byte[] download(Long id) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        ContractDocument d = getById(id);
        if (d == null) {
            throw BusinessException.of("error.contract.document.notFound");
        }
        
        if (d.getContractId() == null || contracts.selectByIdForTenant(d.getContractId(), tenantId) == null) {
            throw BusinessException.of("error.contract.document.notFound");
        }
        // 送信原本（ローカル生成物）のみ。signed/certificateはCloudSignArtifactServiceが別経路で返す。
        String p = d.getPdfPath();
        if (p == null) {
            throw BusinessException.of("error.contract.document.fileNotFound");
        }
        
        try {
            Path root = Paths.get(uploadBase).toAbsolutePath().normalize();
            Path target = Paths.get(p).toAbsolutePath().normalize();
            if (!target.startsWith(root)) {
                throw new SecurityException("outside upload directory");
            }
            com.ses.mapper.FileSecurityMetadataMapper mapper = metadataMapperProvider.getIfAvailable();
            if (mapper != null) {
                String relativeName = relativeStoredName(target);
                FileSecurityMetadata metadata = mapper.selectByStoredName(tenantId, relativeName);
                if (metadata == null || !"PUBLISHED".equals(metadata.getStorageState())
                        || !"CLEAN".equals(metadata.getScanStatus())) {
                    throw BusinessException.of("error.contract.document.fileNotFound");
                }
            }
            return Files.readAllBytes(target);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw BusinessException.of("error.contract.document.fileNotFound");
        }
    }

    private Path safePath(Long id, String file) {
        Path root = Paths.get(uploadBase).toAbsolutePath().normalize();
        Path target = root.resolve("contracts").resolve(String.valueOf(id)).resolve(file).normalize();
        if (!target.startsWith(root)) {
            throw new SecurityException("invalid path");
        }
        return target;
    }

    private String relativeStoredName(Path filePath) {
        Path root = Paths.get(uploadBase).toAbsolutePath().normalize();
        Path fileAbs = filePath.toAbsolutePath().normalize();
        if (fileAbs.startsWith(root)) {
            return root.relativize(fileAbs).toString().replace('\\', '/');
        }
        return filePath.getFileName().toString();
    }

    private void recordSelfGeneratedMetadata(Path pdfPath, Long documentId, String tenantId) {
        com.ses.mapper.FileSecurityMetadataMapper mapper = metadataMapperProvider.getIfAvailable();
        if (mapper == null) {
            return;
        }
        String storedName = relativeStoredName(pdfPath);
        FileSecurityMetadata metadata = mapper.selectByStoredName(tenantId, storedName);
        if (metadata == null) {
            metadata = new FileSecurityMetadata();
            metadata.setTenantId(tenantId);
            metadata.setStoredName(storedName);
            metadata.setFileKind("CONTRACT_DOCUMENT");
            metadata.setStorageState("PUBLISHED");
            metadata.setScanStatus("CLEAN");
            metadata.setOwnerType("CONTRACT_DOCUMENT");
            metadata.setOwnerId(documentId);
            metadata.setCreatedBy(com.ses.common.util.SecurityUtils.currentUserId());
            metadata.setCreatedAt(java.time.LocalDateTime.now());
            metadata.setUpdatedAt(java.time.LocalDateTime.now());
            if (mapper.insert(metadata) != 1) {
                throw BusinessException.of("error.file.saveFailed");
            }
        }
    }

    private void registerToDocumentLedger(ContractDocument doc, Contract contract, String tenantId) {
        com.ses.service.DocumentService docService = documentServiceProvider.getIfAvailable();
        if (docService == null || doc.getPdfPath() == null) {
            return;
        }
        try {
            Path path = Paths.get(doc.getPdfPath());
            if (!Files.exists(path)) {
                return;
            }
            com.ses.dto.document.DocumentRegisterRequest req = com.ses.dto.document.DocumentRegisterRequest.builder()
                    .tenantId(tenantId)
                    .documentType("CONTRACT")
                    .title("契約書 PDF: " + Objects.toString(contract.getContractNo(), "ID:" + contract.getId()))
                    .documentNo(contract.getContractNo())
                    .counterpartyType("CUSTOMER")
                    .counterpartyId(contract.getCustomerId())
                    .transactionDate(contract.getStartDate())
                    .amount(contract.getSellingPrice())
                    .direction("OUTGOING")
                    .originalName(path.getFileName().toString())
                    .contentType("application/pdf")
                    .sourceType("GENERATED")
                    .businessKey("CONTRACT:" + contract.getId())
                    .versionDiscriminator(doc.getId() != null ? "doc-" + doc.getId() : "v1")
                    .targetType("CONTRACT")
                    .targetId(contract.getId())
                    .build();

            try (java.io.InputStream is = Files.newInputStream(path)) {
                com.ses.entity.Document registered = docService.registerGenerated(req, is);
                // 生成済み契約書は下書きのまま残さず確定する。保存期限は契約終了日+10年で、
                // 終了日未登録の間は未確定のまま保存期限jobが後日補う（#1470）。
                if (registered != null && registered.getId() != null) {
                    docService.confirmIfDraft(registered.getId());
                }
            }
        } catch (Exception e) {
            log.warn("[帳票連携] 法定文書台帳への自動登録に失敗しました: contractId={} error={}", contract.getId(), e.getMessage());
        }
    }
}
