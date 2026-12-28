package com.ses.service.impl;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPTable;
import com.ses.common.exception.BusinessException;
import com.ses.common.form.EngineerDisplayNames;
import com.ses.common.form.FormFormats;
import com.ses.common.form.FormLayout;
import com.ses.dto.form.AddresseeSnapshot;
import com.ses.dto.form.IssuerSnapshot;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.Quotation;
import com.ses.entity.QuotationLine;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.IssuerProfileService;
import com.ses.service.QuotationPdfService;
import com.ses.service.SystemConfigService;
import com.ses.service.billing.SettlementCalculator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 見積書PDF生成（#823 共通レイアウト＋#825 明細・取引条件）。
 * 発行者は issuer snapshot 優先（提出済遷移での凍結は QuotationService 側）・
 * 無ければ profile／legacy設定。自社担当は salesUserId 指定時にその氏名を優先する。
 * 宛名は提出時点の snapshot 優先、無ければ contact／会社名+御中。
 * 金額枠は月額・税込（税抜合計へ billing.tax-rate を1回、端数は請求と同じ
 * billing.tax-rounding-mode）。発行日は issuedDate（未設定なら生成時に当日を保存）。
 * 下書き（status=下書き）は DRAFT 透かし。要員名はイニシャルのみ（年齢・性別は
 * showAgeGender の見積だけ）で、原価・BP名・フルネームは出さない。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QuotationPdfServiceImpl implements QuotationPdfService {

    private final SystemConfigService systemConfigService;
    private final CustomerMapper customerMapper;
    private final EngineerMapper engineerMapper;
    private final com.ses.common.util.PdfFontUtils pdfFontUtils;
    private final ObjectProvider<com.ses.service.DocumentService> documentServiceProvider;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.MessageSource messageSource;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<IssuerProfileService> issuerProfileServiceProvider;
    /** 見積明細（#825）。無い場合は親項目から1行で描く。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.QuotationLineMapper quotationLineMapper;
    /** 発行日の保存（#825）。無い場合は保存せず当日で描く。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.QuotationMapper quotationMapper;
    /** 宛名担当者（#825）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.CustomerContactMapper customerContactMapper;
    /** 自社担当者（#825）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.SysUserMapper sysUserMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<FormIssueHistoryService> formIssueHistoryProvider;

    /** 帳票ラベル（既存 quotation.pdf.* キー優先、無いものはロケール既定）。 */
    public record Labels(String title, String amountLabel, String dueLabel, String remarksLabel,
                         String taxNote, String colEngineer, String colTitle,
                         String colUnitPrice, String colSettlementRange,
                         String colNo, String subtotalLabel, String taxLabel, String totalLabel,
                         String periodTotalLabel, String termsTitle, String contractTypeLabel,
                         String workPeriodLabel, String workLocationLabel,
                         String settlementUnitLabel, String paymentTermsLabel,
                         String periodMonthsLabel) {

        /** #825 以前の9項目コンストラクタ（既存テスト・呼出互換）。 */
        public Labels(String title, String amountLabel, String dueLabel, String remarksLabel,
                      String taxNote, String colEngineer, String colTitle,
                      String colUnitPrice, String colSettlementRange) {
            this(title, amountLabel, dueLabel, remarksLabel, taxNote, colEngineer, colTitle,
                    colUnitPrice, colSettlementRange,
                    "No", "小計（税抜）", "消費税", "合計（税込）", "期間全体額（税込）",
                    "取引条件", "契約形態", "作業期間", "作業場所", "精算単位", "支払条件",
                    "（{0}か月）");
        }
    }

    /** 明細1行の表示モデル。 */
    public record LineModel(int no, String engineerLabel, String workDescription,
                            String skillSummary, String unitPrice, String settlementText) {
    }

    /** 見積書PDFの内容モデル。先頭4項目（engineerInitial等）は先頭行の値（互換）。 */
    public record Model(FormLayout.Header header, Labels labels, String engineerInitial,
                        String itemTitle, String unitPrice, String settlementRange, String remarks,
                        List<LineModel> lines, BigDecimal subtotal, BigDecimal taxAmount,
                        BigDecimal totalInclTax, BigDecimal periodTotal, Integer periodMonths,
                        List<String> terms) {

        /** #825 以前のコンストラクタ（既存テスト互換）。 */
        public Model(FormLayout.Header header, Labels labels, String engineerInitial,
                     String itemTitle, String unitPrice, String settlementRange, String remarks) {
            this(header, labels, engineerInitial, itemTitle, unitPrice, settlementRange, remarks,
                    List.of(), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, null, null,
                    List.of());
        }
    }

    private String msg(String key, Locale locale, String defaultText) {
        if (messageSource == null) {
            return defaultText;
        }
        return messageSource.getMessage(key, null, defaultText,
                locale == null ? Locale.JAPANESE : locale);
    }

    @Override
    public byte[] generate(Quotation q) {
        return generate(q, Locale.JAPANESE);
    }

    @Override
    public byte[] generate(Quotation q, Locale locale) {
        if (q == null) {
            throw BusinessException.of("error.quotation.notFound");
        }
        Locale targetLocale = FormLayout.normalizeLocale(locale);
        ensureIssuedDate(q);
        Customer customer = q.getCustomerId() != null ? customerMapper.selectById(q.getCustomerId()) : null;
        List<QuotationLine> lines = loadLines(q);
        Map<Long, Engineer> engineers = loadEngineers(lines, q);
        IssuerSnapshot issuer = applySalesUserName(q, resolveIssuer(q, customer));
        AddresseeSnapshot addressee = resolveAddressee(q, customer);
        FormIssueHistoryService history = formIssueHistoryProvider == null ? null
                : formIssueHistoryProvider.getIfAvailable();
        // 下書きはプレビューであり発行ではないため数えない（#858項目4）。
        if (history == null || q.getId() == null || "下書き".equals(q.getStatus())) {
            return render(q, targetLocale, customer, lines, engineers, issuer, addressee, null);
        }
        String tenantId = customer == null ? null : customer.getTenantId();
        return history.issue(tenantId, FormIssueHistoryService.QUOTATION, q.getId(),
                issuer == null ? null : issuer.staffName(), null, null,
                state -> render(q, targetLocale, customer, lines, engineers,
                        issuer == null ? null : issuer.withStaffName(state.staffName()),
                        addressee, state));
    }

    private byte[] render(Quotation q, Locale targetLocale, Customer customer,
                          List<QuotationLine> lines, Map<Long, Engineer> engineers,
                          IssuerSnapshot issuer, AddresseeSnapshot addressee,
                          FormIssueHistoryService.IssueState issueState) {
        BigDecimal taxRate = systemConfigService.getDecimal("billing.tax-rate", new BigDecimal("0.10"));
        if (taxRate == null) {
            taxRate = new BigDecimal("0.10");
        }
        RoundingMode taxMode = SettlementCalculator.taxRoundingMode(
                systemConfigService.getString("billing.tax-rounding-mode", "DOWN"));
        Model model = buildModel(q, customer, lines, engineers, issuer, addressee,
                labels(targetLocale), targetLocale, taxRate, taxMode);
        byte[][] issuerImages = IssuerImageLoader.load(documentServiceProvider, issuer);
        FormLayout.Header header = model.header().withImages(issuerImages[0], issuerImages[1])
                .withReissueDate(issueState == null ? null : issueState.reissueDate());

        BaseFont baseFont = pdfFontUtils.resolveCjkFont(targetLocale);
        Document document = FormLayout.newDocument();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            FormLayout.attach(document, baos, header, baseFont);
            document.open();
            FormLayout.addHeader(document, header, baseFont);
            document.add(FormLayout.spacer(baseFont));
            document.add(buildItemsTable(model, baseFont));
            document.add(buildTotalsTable(model, targetLocale, baseFont));
            // 取引条件・備考・税注記は改ページで分断させない（#873）
            List<com.lowagie.text.Element> closing = new ArrayList<>();
            if (!model.terms().isEmpty()) {
                closing.add(FormLayout.spacer(baseFont));
                closing.add(FormLayout.paragraph(model.labels().termsTitle(), FormLayout.boldFont(baseFont)));
                for (String term : model.terms()) {
                    closing.add(FormLayout.paragraph(term, FormLayout.normalFont(baseFont)));
                }
            }
            closing.add(FormLayout.spacer(baseFont));
            if (StringUtils.hasText(model.remarks())) {
                closing.add(FormLayout.paragraph(
                        FormLayout.labelled(model.labels().remarksLabel(), model.remarks()),
                        FormLayout.normalFont(baseFont)));
            }
            closing.add(FormLayout.paragraph(model.labels().taxNote(), FormLayout.normalFont(baseFont)));
            document.add(FormLayout.keepTogether(closing));
            document.close();
            byte[] pdfBytes = baos.toByteArray();
            registerQuotationToLedger(q, customer, lines, model, pdfBytes);
            return pdfBytes;
        } catch (DocumentException e) {
            log.error("見積書PDF生成に失敗しました: quotationNo={}", q.getQuotationNo(), e);
            throw BusinessException.of("error.quotation.pdfGenerateFailed");
        }
    }

    /**
     * 発行日の固定（#825）。未設定なら当日を保存して使う。
     * 保存に失敗してもPDF生成は止めない（当日で描く）。
     */
    private void ensureIssuedDate(Quotation q) {
        if (q.getIssuedDate() != null) {
            return;
        }
        LocalDate today = LocalDate.now();
        q.setIssuedDate(today);
        // 下書きプレビューでは保存しない（当日で描くだけ。固定は提出済遷移／下書き以外の生成）。
        if ("下書き".equals(q.getStatus()) || quotationMapper == null || q.getId() == null) {
            return;
        }
        try {
            int updated = quotationMapper.updateIssuedDateIfNull(q.getId(), today);
            if (updated == 0) {
                // 並行して先に固定されていた場合は保存済みの発行日を使う。
                Quotation current = quotationMapper.selectById(q.getId());
                if (current != null && current.getIssuedDate() != null) {
                    q.setIssuedDate(current.getIssuedDate());
                }
            }
        } catch (Exception e) {
            log.warn("[見積書] 発行日の保存に失敗しました（当日で生成）: quotationId={} error={}",
                    q.getId(), e.getMessage());
        }
    }

    /** 明細取得。明細が無い旧データ（商機変換等）は親項目から1行を作る。 */
    private List<QuotationLine> loadLines(Quotation q) {
        if (quotationLineMapper != null && q.getId() != null) {
            try {
                List<QuotationLine> lines = quotationLineMapper.selectByQuotationId(q.getId());
                if (lines != null && !lines.isEmpty()) {
                    return lines;
                }
            } catch (Exception e) {
                log.warn("[見積書] 明細取得に失敗しました（親項目で生成）: quotationId={} error={}",
                        q.getId(), e.getMessage());
            }
        }
        return List.of(synthesizedLine(q));
    }

    private static QuotationLine synthesizedLine(Quotation q) {
        QuotationLine line = new QuotationLine();
        line.setQuotationId(q.getId());
        line.setLineNo(1);
        line.setEngineerId(q.getEngineerId());
        line.setWorkDescription(q.getTitle());
        line.setUnitPrice(q.getUnitPrice());
        line.setSettlementMin(q.getSettlementHoursMin());
        line.setSettlementMax(q.getSettlementHoursMax());
        return line;
    }

    private Map<Long, Engineer> loadEngineers(List<QuotationLine> lines, Quotation q) {
        Map<Long, Engineer> engineers = new LinkedHashMap<>();
        for (QuotationLine line : lines) {
            Long engineerId = line.getEngineerId();
            if (engineerId != null && !engineers.containsKey(engineerId)) {
                Engineer engineer = engineerMapper.selectById(engineerId);
                if (engineer != null) {
                    engineers.put(engineerId, engineer);
                }
            }
        }
        if (q.getEngineerId() != null && !engineers.containsKey(q.getEngineerId())) {
            Engineer engineer = engineerMapper.selectById(q.getEngineerId());
            if (engineer != null) {
                engineers.put(q.getEngineerId(), engineer);
            }
        }
        return engineers;
    }

    /** 宛名: 提出時点snapshot優先、無ければcontact、無ければ会社名+御中（#825）。 */
    private AddresseeSnapshot resolveAddressee(Quotation q, Customer customer) {
        AddresseeSnapshot snapshot = parseAddressee(q.getCustomerContactSnapshotJson());
        if (snapshot != null) {
            return snapshot;
        }
        if (customer == null) {
            return null;
        }
        if (q.getContactId() != null && customerContactMapper != null) {
            com.ses.entity.CustomerContact contact = customerContactMapper.selectById(q.getContactId());
            if (contact != null && q.getCustomerId() != null
                    && q.getCustomerId().equals(contact.getCustomerId())
                    && StringUtils.hasText(contact.getName())) {
                return new AddresseeSnapshot(customer.getCompanyName(), contact.getDepartment(),
                        contact.getName(), null, customer.getAddress());
            }
        }
        return new AddresseeSnapshot(customer.getCompanyName(), null, null, null, customer.getAddress());
    }

    private static AddresseeSnapshot parseAddressee(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper()
                    .readValue(json, AddresseeSnapshot.class);
        } catch (Exception e) {
            return null;
        }
    }

    /** 自社担当は salesUserId 指定時にその氏名、無ければ発行者profileの担当名（#825）。 */
    private IssuerSnapshot applySalesUserName(Quotation q, IssuerSnapshot issuer) {
        if (issuer == null || q.getSalesUserId() == null || sysUserMapper == null) {
            return issuer;
        }
        com.ses.entity.SysUser user = sysUserMapper.selectById(q.getSalesUserId());
        if (user == null || !StringUtils.hasText(user.getRealName())) {
            return issuer;
        }
        return new IssuerSnapshot(issuer.legalEntityId(), issuer.legalName(), issuer.postalCode(),
                issuer.addressLine1(), issuer.addressLine2(), issuer.phone(), issuer.fax(),
                issuer.representativeTitle(), issuer.representativeName(),
                issuer.registrationNumber(), issuer.bankName(), issuer.branchName(),
                issuer.accountType(), issuer.accountNumber(), issuer.accountHolderKana(),
                issuer.bankInfoLegacy(), issuer.logoDocumentId(), issuer.sealDocumentId(),
                issuer.defaultRemarks(), user.getRealName().trim(),
                issuer.logoVersionNo(), issuer.sealVersionNo());
    }

    /** 内容モデル組み立て（#825 以前の単行シグネチャ。税率10%・切捨て）。 */
    public static Model buildModel(Quotation q, Customer customer, Engineer engineer,
                                   IssuerSnapshot issuer, Labels labels, Locale locale) {
        Map<Long, Engineer> engineers = new LinkedHashMap<>();
        QuotationLine line = synthesizedLine(q);
        if (engineer != null) {
            Long key = q.getEngineerId() != null ? q.getEngineerId() : 0L;
            engineers.put(key, engineer);
            line.setEngineerId(key);
        }
        AddresseeSnapshot addressee = customer == null ? null
                : new AddresseeSnapshot(customer.getCompanyName(), null, null, null, customer.getAddress());
        return buildModel(q, customer, List.of(line), engineers, issuer, addressee,
                labels, locale, new BigDecimal("0.10"), RoundingMode.DOWN);
    }

    /** 内容モデル組み立て（純粋関数）。金額枠は月額・税込合計。 */
    public static Model buildModel(Quotation q, Customer customer, List<QuotationLine> lines,
                                   Map<Long, Engineer> engineers, IssuerSnapshot issuer,
                                   AddresseeSnapshot addressee, Labels labels, Locale locale,
                                   BigDecimal taxRate, RoundingMode taxMode) {
        Locale targetLocale = locale == null ? Locale.JAPANESE : locale;
        List<QuotationLine> effectiveLines = lines == null || lines.isEmpty()
                ? List.of(synthesizedLine(q)) : lines;
        LocalDate issueDate = q.getIssuedDate();
        LocalDate ageBaseDate = issueDate != null ? issueDate : LocalDate.now();

        BigDecimal subtotal = effectiveLines.stream()
                .map(line -> line.getUnitPrice() == null ? BigDecimal.ZERO : line.getUnitPrice())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal taxAmount = SettlementCalculator.taxAmount(subtotal, taxRate, taxMode);
        BigDecimal totalInclTax = subtotal.add(taxAmount);

        Integer periodMonths = null;
        BigDecimal periodTotal = null;
        if (Integer.valueOf(1).equals(q.getShowPeriodTotal())
                && q.getWorkPeriodFrom() != null && q.getWorkPeriodTo() != null
                && !q.getWorkPeriodTo().isBefore(q.getWorkPeriodFrom())) {
            // 端数月は日割せず、開始月〜終了月の月数で数える（#825 判断確定）。
            periodMonths = (q.getWorkPeriodTo().getYear() - q.getWorkPeriodFrom().getYear()) * 12
                    + q.getWorkPeriodTo().getMonthValue() - q.getWorkPeriodFrom().getMonthValue() + 1;
            periodTotal = totalInclTax.multiply(BigDecimal.valueOf(periodMonths));
        }

        FormLayout.Header header = new FormLayout.Header(
                labels.title(), q.getQuotationNo(), issueDate, addressee, issuer,
                q.getTitle(), labels.amountLabel(), totalInclTax,
                labels.dueLabel(), q.getValidUntil(),
                "下書き".equals(q.getStatus()), null, targetLocale);
        String remarks = joinRemarks(issuer == null ? null : issuer.defaultRemarks(), q.getRemarks());

        List<LineModel> lineModels = new ArrayList<>();
        int no = 1;
        for (QuotationLine line : effectiveLines) {
            Engineer engineer = line.getEngineerId() == null || engineers == null
                    ? null : engineers.get(line.getEngineerId());
            lineModels.add(new LineModel(no++,
                    engineerLabel(q, engineer, ageBaseDate, targetLocale),
                    StringUtils.hasText(line.getWorkDescription())
                            ? line.getWorkDescription().trim() : nz(q.getTitle()),
                    StringUtils.hasText(line.getSkillSummary()) ? line.getSkillSummary().trim() : null,
                    FormFormats.yenPlain(line.getUnitPrice()),
                    settlementText(q, line, targetLocale)));
        }
        LineModel first = lineModels.get(0);
        return new Model(header, labels, first.engineerLabel(), first.workDescription(),
                first.unitPrice(), first.settlementText(), remarks,
                List.copyOf(lineModels), subtotal, taxAmount, totalInclTax,
                periodTotal, periodMonths, terms(q, labels, targetLocale));
    }

    /** 作業者表示。イニシャルのみ。年齢・性別は showAgeGender の見積だけ発行日時点で出す。 */
    private static String engineerLabel(Quotation q, Engineer engineer, LocalDate ageBaseDate,
                                        Locale locale) {
        String initial = initialOf(engineer);
        if (!Integer.valueOf(1).equals(q.getShowAgeGender()) || engineer == null) {
            return initial;
        }
        List<String> parts = new ArrayList<>();
        if (engineer.getBirthDate() != null && ageBaseDate != null
                && !engineer.getBirthDate().isAfter(ageBaseDate)) {
            int age = Period.between(engineer.getBirthDate(), ageBaseDate).getYears();
            parts.add("en".equals(locale.getLanguage()) ? age + " yrs" : age + "歳");
        }
        if (StringUtils.hasText(engineer.getGender())) {
            String gender = engineer.getGender().trim();
            if ("en".equals(locale.getLanguage())) {
                gender = switch (gender) {
                    case "男性" -> "Male";
                    case "女性" -> "Female";
                    default -> gender;
                };
            }
            parts.add(gender);
        }
        return parts.isEmpty() ? initial : initial + "\n" + String.join(" ", parts);
    }

    /** 精算条件（幅・精算方式・超過/控除単価。#858）。単価は保存値を優先し、無ければ方式で算出する。 */
    private static String settlementText(Quotation q, QuotationLine line, Locale locale) {
        if (line.getSettlementMin() == null && line.getSettlementMax() == null) {
            return "-";
        }
        String range = (line.getSettlementMin() == null
                        ? "" : FormFormats.quantity(line.getSettlementMin()) + "h")
                + "〜"
                + (line.getSettlementMax() == null
                        ? "" : FormFormats.quantity(line.getSettlementMax()) + "h");
        com.ses.service.billing.SettlementMethod method =
                com.ses.service.billing.SettlementMethod.parseOrUpDown(
                        q == null ? null : q.getSettlementMethod());
        StringBuilder text = new StringBuilder(range)
                .append(" / ").append(method.label(locale));
        BigDecimal over = line.getOverUnitPrice() != null ? line.getOverUnitPrice()
                : SettlementCalculator.overUnitPriceYen(line.getUnitPrice(),
                        line.getSettlementMin(), line.getSettlementMax(), method, null);
        BigDecimal under = line.getUnderUnitPrice() != null ? line.getUnderUnitPrice()
                : SettlementCalculator.underUnitPriceYen(line.getUnitPrice(),
                        line.getSettlementMin(), line.getSettlementMax(), method, null);
        List<String> unitPrices = new ArrayList<>();
        if (over != null) {
            unitPrices.add(switch (locale.getLanguage()) { case "en" -> "Over "; case "ko" -> "초과 "; case "zh" -> "超过 "; default -> "超過 "; } + FormFormats.yenPlain(over)
                    + switch (locale.getLanguage()) { case "en" -> " JPY/h"; case "ko" -> "엔/h"; case "zh" -> "日元/h"; default -> "円/h"; });
        }
        if (under != null) {
            unitPrices.add(switch (locale.getLanguage()) { case "en" -> "Under "; case "ko" -> "공제 "; case "zh" -> "扣除 "; default -> "控除 "; } + FormFormats.yenPlain(under)
                    + switch (locale.getLanguage()) { case "en" -> " JPY/h"; case "ko" -> "엔/h"; case "zh" -> "日元/h"; default -> "円/h"; });
        }
        if (!unitPrices.isEmpty()) {
            text.append("\n").append(String.join("ja".equals(locale.getLanguage()) ? "・" : " / ", unitPrices));
        }
        return text.toString();
    }

    /** 取引条件の行（契約形態／作業期間+更新／作業場所+リモート／精算単位／支払条件）。 */
    private static List<String> terms(Quotation q, Labels labels, Locale locale) {
        List<String> terms = new ArrayList<>();
        String sep = FormFormats.labelSeparator(locale);
        if (StringUtils.hasText(q.getContractType())) {
            terms.add(labels.contractTypeLabel() + sep + q.getContractType().trim());
        }
        if (q.getWorkPeriodFrom() != null || q.getWorkPeriodTo() != null) {
            String period = FormFormats.date(q.getWorkPeriodFrom(), locale) + " 〜 "
                    + FormFormats.date(q.getWorkPeriodTo(), locale);
            if (StringUtils.hasText(q.getRenewalNote())) {
                period += "（" + q.getRenewalNote().trim() + "）";
            }
            terms.add(labels.workPeriodLabel() + sep + period);
        } else if (StringUtils.hasText(q.getRenewalNote())) {
            terms.add(labels.workPeriodLabel() + sep + q.getRenewalNote().trim());
        }
        if (StringUtils.hasText(q.getWorkLocation()) || StringUtils.hasText(q.getRemoteNote())) {
            String location = StringUtils.hasText(q.getWorkLocation())
                    ? q.getWorkLocation().trim() : "";
            if (StringUtils.hasText(q.getRemoteNote())) {
                location += (location.isEmpty() ? "" : "（") + q.getRemoteNote().trim()
                        + (location.isEmpty() ? "" : "）");
            }
            terms.add(labels.workLocationLabel() + sep + location);
        }
        if (q.getSettlementUnitMinutes() != null) {
            terms.add(labels.settlementUnitLabel() + sep + q.getSettlementUnitMinutes()
                    + switch (locale.getLanguage()) { case "en" -> " min units, fractions truncated"; case "ko" -> "분 단위, 엔 미만 절사"; case "zh" -> "分钟单位，不足1日元舍去"; default -> "分単位・円未満切捨て"; });
        }
        if (StringUtils.hasText(q.getPaymentTerms())) {
            terms.add(labels.paymentTermsLabel() + sep + q.getPaymentTerms().trim());
        }
        return List.copyOf(terms);
    }

    private PdfPTable buildItemsTable(Model model, BaseFont baseFont) throws DocumentException {
        PdfPTable table = FormLayout.styledTable(new float[]{0.6f, 1.6f, 3.2f, 1.8f, 2.4f},
                new String[]{model.labels().colNo(), model.labels().colEngineer(),
                        model.labels().colTitle(), model.labels().colUnitPrice(),
                        model.labels().colSettlementRange()},
                FormLayout.headerFont(baseFont), FormLayout.normalFont(baseFont));
        for (LineModel line : model.lines()) {
            table.addCell(FormLayout.centerCell(String.valueOf(line.no()),
                    FormLayout.normalFont(baseFont)));
            table.addCell(FormLayout.textCell(line.engineerLabel(), FormLayout.normalFont(baseFont)));
            String work = line.skillSummary() == null
                    ? line.workDescription()
                    : line.workDescription() + "\n" + line.skillSummary();
            table.addCell(FormLayout.textCell(work, FormLayout.normalFont(baseFont)));
            table.addCell(FormLayout.rightCell(line.unitPrice(), FormLayout.boldFont(baseFont)));
            table.addCell(FormLayout.textCell(line.settlementText(), FormLayout.normalFont(baseFont)));
        }
        return table;
    }

    /** 税抜小計・消費税・税込合計（＋期間全体額）の表。 */
    private PdfPTable buildTotalsTable(Model model, Locale locale, BaseFont baseFont)
            throws DocumentException {
        PdfPTable table = new PdfPTable(2);
        table.setWidthPercentage(45);
        table.setHorizontalAlignment(com.lowagie.text.Element.ALIGN_RIGHT);
        table.setWidths(new float[]{1.6f, 1f});
        table.setKeepTogether(true);
        addTotalRow(table, model.labels().subtotalLabel(),
                FormFormats.yen(model.subtotal(), locale), baseFont, false);
        addTotalRow(table, model.labels().taxLabel(),
                FormFormats.yen(model.taxAmount(), locale), baseFont, false);
        addTotalRow(table, model.labels().totalLabel(),
                FormFormats.yen(model.totalInclTax(), locale), baseFont, true);
        if (model.periodTotal() != null) {
            String label = model.labels().periodTotalLabel()
                    + (model.periodMonths() == null ? ""
                            : java.text.MessageFormat.format(
                                    model.labels().periodMonthsLabel(), model.periodMonths()));
            addTotalRow(table, label, FormFormats.yen(model.periodTotal(), locale), baseFont, true);
        }
        return table;
    }

    private void addTotalRow(PdfPTable table, String label, String amount, BaseFont baseFont,
                             boolean bold) {
        com.lowagie.text.Font font = bold
                ? FormLayout.boldFont(baseFont) : FormLayout.normalFont(baseFont);
        table.addCell(FormLayout.textCell(label, font));
        table.addCell(FormLayout.rightCell(amount, font));
    }

    private IssuerSnapshot resolveIssuer(Quotation q, Customer customer) {
        Long legalEntityId = customer == null ? null : customer.getLegalEntityId();
        IssuerProfileService svc = issuerProfileServiceProvider == null
                ? null : issuerProfileServiceProvider.getIfAvailable();
        if (svc != null) {
            IssuerSnapshot resolved = svc.resolveForDocument(
                    q.getIssuerSnapshotJson(), legalEntityId, "QUOTATION");
            if (resolved != null) {
                return resolved;
            }
        }
        return new IssuerSnapshot(legalEntityId,
                systemConfigService.getString("company.name", "SES Manager Pro"), null,
                systemConfigService.getString("company.address", ""), null,
                null, null, null, null,
                systemConfigService.getString("company.invoice-registration-number", ""),
                null, null, null, null, null,
                systemConfigService.getString("company.bank-info", ""), null, null, null, null);
    }

    /** 文書台帳（検索3項目: 取引年月日=発行日・取引金額=月額税込合計・取引先=顧客）。 */
    private void registerQuotationToLedger(Quotation q, Customer customer, List<QuotationLine> lines, Model model,
                                           byte[] pdfBytes) {
        com.ses.service.DocumentService docService = documentServiceProvider.getIfAvailable();
        if (docService == null || q == null || pdfBytes == null || pdfBytes.length == 0) {
            return;
        }
        // 下書きはプレビューで発行ではない。台帳へ入れると確定・10年保存になり、廃棄もできなくなる。
        if ("下書き".equals(q.getStatus())) {
            return;
        }
        try {
            com.ses.dto.document.DocumentRegisterRequest req = com.ses.dto.document.DocumentRegisterRequest.builder()
                    .documentType("QUOTATION")
                    .title("見積書 PDF: " + (q.getQuotationNo() != null ? q.getQuotationNo() : "ID:" + q.getId()))
                    .documentNo(q.getQuotationNo())
                    .counterpartyType("CUSTOMER")
                    .counterpartyId(q.getCustomerId())
                    .counterpartyNameSnapshot(customer == null ? null : customer.getCompanyName())
                    .legalEntityId(customer == null ? null : customer.getLegalEntityId())
                    .transactionDate(q.getIssuedDate() != null ? q.getIssuedDate() : LocalDate.now())
                    .amount(model.totalInclTax())
                    .direction("OUTGOING")
                    .originalName("quotation_" + (q.getQuotationNo() != null ? q.getQuotationNo() : q.getId()) + ".pdf")
                    .contentType("application/pdf")
                    .sourceType("GENERATED")
                    .businessKey("QUOTATION:" + q.getId())
                    .targetType("QUOTATION")
                    .targetId(q.getId())
                    .build();
            try (java.io.InputStream is = new java.io.ByteArrayInputStream(pdfBytes)) {
                com.ses.entity.Document doc = docService.registerGeneratedRevision(req, contentFingerprint(q, lines, model), is);
                // 発行済み見積書も下書きのまま残さず確定し、保存期限を付ける（#1470同型）。
                if (doc != null && doc.getId() != null) {
                    docService.confirmIfDraft(doc.getId());
                }
            }
        } catch (Exception e) {
            log.warn("[帳票連携] 見積書PDFの法定文書台帳登録失敗: quotationId={} error={}", q.getId(), e.getMessage());
        }
    }

    /**
     * 見積の内容の指紋。提出後に金額・明細などを直して出し直した時に、台帳へ新しい版を残すために使う。
     * 出力言語と再発行日は内容の変更ではないため含めない。
     */
    static String contentFingerprint(Quotation q, List<QuotationLine> lines, Model model) {
        StringBuilder sb = new StringBuilder();
        java.util.function.Consumer<Object> add = v -> sb.append(
                v instanceof BigDecimal d ? d.stripTrailingZeros().toPlainString() : String.valueOf(v)).append('\u001f');
        java.util.stream.Stream.of(q.getTitle(), q.getCustomerId(), q.getProjectId(), q.getContactId(),
                q.getSalesUserId(), q.getUnitPrice(), q.getSettlementHoursMin(), q.getSettlementHoursMax(),
                q.getSettlementUnitMinutes(), q.getSettlementMethod(), q.getContractType(),
                q.getWorkPeriodFrom(), q.getWorkPeriodTo(), q.getRenewalNote(), q.getWorkLocation(),
                q.getRemoteNote(), q.getPaymentTerms(), q.getValidUntil(), q.getRemarks(),
                q.getShowAgeGender(), q.getShowPeriodTotal(), q.getIssuedDate(),
                model.subtotal(), model.taxAmount(), model.totalInclTax(), model.periodTotal()).forEach(add);
        for (QuotationLine line : lines == null ? List.<QuotationLine>of() : lines) {
            java.util.stream.Stream.of(line.getEngineerId(), line.getWorkDescription(), line.getSkillSummary(),
                    line.getUnitPrice(), line.getSettlementMin(), line.getSettlementMax(),
                    line.getOverUnitPrice(), line.getUnderUnitPrice()).forEach(add);
        }
        return "quo-" + com.ses.service.impl.DocumentServiceImpl.computeSha256(
                sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private Labels labels(Locale locale) {
        boolean en = "en".equals(locale.getLanguage());
        return new Labels(
                msg("quotation.pdf.title", locale, en ? "Quotation" : "見積書"),
                msg("quotation.pdf.amountLabel", locale,
                        en ? "Quoted Amount (monthly, incl. tax)" : "お見積金額（月額・税込）"),
                msg("quotation.pdf.validUntil", locale, en ? "Valid Until:" : "有効期限:"),
                msg("quotation.pdf.remarks", locale, en ? "Remarks: " : "備考: "),
                msg("quotation.pdf.taxNote", locale,
                        en ? "Monthly unit prices exclude consumption tax; tax is added as shown above."
                                : "月額単価は税抜表記です。消費税は上記のとおり加算しています。"),
                msg("quotation.pdf.col.engineer", locale, en ? "Engineer" : "作業者"),
                msg("quotation.pdf.col.title", locale, en ? "Work Description" : "作業内容"),
                msg("quotation.pdf.col.unitPrice", locale,
                        en ? "Monthly Unit Price (excl. tax)" : "月額単価(税抜)"),
                msg("quotation.pdf.col.settlementRange", locale,
                        en ? "Settlement Terms" : "精算条件"),
                msg("quotation.pdf.col.no", locale, "No"),
                msg("quotation.pdf.subtotal", locale, en ? "Subtotal (excl. tax)" : "小計（税抜）"),
                msg("quotation.pdf.tax", locale, en ? "Consumption Tax" : "消費税"),
                msg("quotation.pdf.total", locale, en ? "Total (incl. tax)" : "合計（税込）"),
                msg("quotation.pdf.periodTotal", locale,
                        en ? "Period Total (incl. tax)" : "期間全体額（税込）"),
                msg("quotation.pdf.termsTitle", locale, en ? "Terms" : "取引条件"),
                msg("quotation.pdf.contractType", locale, en ? "Contract Type" : "契約形態"),
                msg("quotation.pdf.workPeriod", locale, en ? "Work Period" : "作業期間"),
                msg("quotation.pdf.workLocation", locale, en ? "Work Location" : "作業場所"),
                msg("quotation.pdf.settlementUnit", locale, en ? "Settlement Unit" : "精算単位"),
                msg("quotation.pdf.paymentTerms", locale, en ? "Payment Terms" : "支払条件"),
                msg("quotation.pdf.periodMonths", locale, switch (locale.getLanguage()) {
                    case "en" -> " ({0} months)";
                    case "ko" -> " ({0}개월)";
                    case "zh" -> "（{0}个月）";
                    default -> "（{0}か月）";
                }));
    }

    /** 客先提出物のため要員名はイニシャル表記にする（未設定時はカナ／氏名1文字。#864）。 */
    static String initialOf(Engineer engineer) {
        String display = engineer == null ? null : EngineerDisplayNames.of(
                engineer.getInitialName(), engineer.getFullNameKana(), engineer.getFullName());
        return display != null ? display : "-";
    }

    private static String joinRemarks(String defaultRemarks, String remarks) {
        List<String> parts = new ArrayList<>();
        if (StringUtils.hasText(defaultRemarks)) {
            parts.add(defaultRemarks.trim());
        }
        if (StringUtils.hasText(remarks)) {
            parts.add(remarks.trim());
        }
        return parts.isEmpty() ? null : String.join("\n", parts);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
