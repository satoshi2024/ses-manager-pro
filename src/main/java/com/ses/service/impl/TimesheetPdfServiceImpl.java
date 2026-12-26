package com.ses.service.impl;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.ses.common.exception.BusinessException;
import com.ses.common.form.EngineerDisplayNames;
import com.ses.common.form.FormFormats;
import com.ses.common.form.FormLayout;
import com.ses.dto.form.AddresseeSnapshot;
import com.ses.dto.form.IssuerSnapshot;
import com.ses.entity.Acceptance;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.entity.WorkCalendar;
import com.ses.entity.WorkCalendarDay;
import com.ses.entity.WorkRecord;
import com.ses.entity.WorkRecordDaily;
import com.ses.mapper.AcceptanceMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.WorkCalendarDayMapper;
import com.ses.mapper.WorkCalendarMapper;
import com.ses.mapper.WorkRecordDailyMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.IssuerProfileService;
import com.ses.service.SystemConfigService;
import com.ses.service.TimesheetPdfService;
import com.ses.service.attendance.WorkCalendarDayTypes;
import com.ses.service.billing.SettlementCalculator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 作業報告書（月報）PDF生成（#823 共通レイアウト、#828 全日表示）。
 * 対象月の1日〜末日を全部並べ、曜日・勤務カレンダーの休日（網掛け＋休日名）、
 * 精算幅との差（超過・不足・範囲内）、検収・確定の承認情報を印字する。
 * 作業内容は日次備考と兼用（専用列は持たない）。要員名はイニシャル、
 * 所属は当社社員／協力会社のみで BP 会社名・単価・金額は出さない。
 * 合計は精算単位（契約）へ丸めた値を出し、請求明細の超過・控除時間と一致させる。
 * 文書台帳の検索3項目は amount=billingAmount・transactionDate=対象月末・counterparty=顧客。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TimesheetPdfServiceImpl implements TimesheetPdfService {

    private final WorkRecordMapper workRecordMapper;
    private final WorkRecordDailyMapper workRecordDailyMapper;
    private final ContractMapper contractMapper;
    private final EngineerMapper engineerMapper;
    private final ProjectMapper projectMapper;
    private final CustomerMapper customerMapper;
    private final com.ses.common.util.PdfFontUtils pdfFontUtils;
    private final ObjectProvider<com.ses.service.DocumentService> documentServiceProvider;

    /** 表ヘッダ前の余白（情報行・備考と黒色ヘッダの0pt接触防止 #872）。 */
    static final float TABLE_SPACING_BEFORE = 6f;
    /** 休日網掛け（モノクロ印刷でも平日と区別できる濃さ）。 */
    static final Color HOLIDAY_BG = new Color(206, 212, 218);
    /** 契約期間外の網掛け（休日より薄く区別する）。 */
    static final Color OUTSIDE_BG = new Color(240, 242, 245);

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<IssuerProfileService> issuerProfileServiceProvider;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SystemConfigService systemConfigService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.MessageSource messageSource;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<AcceptanceMapper> acceptanceMapperProvider;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<WorkCalendarMapper> workCalendarMapperProvider;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<WorkCalendarDayMapper> workCalendarDayMapperProvider;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ObjectProvider<FormIssueHistoryService> formIssueHistoryProvider;

    /** 日次1行の内容モデル（対象月の全日分）。 */
    public record Row(int day, String weekday, String start, String end, String breakMinutes,
                      String workedHours, String workContent,
                      boolean holiday, boolean outsidePeriod) {
    }

    /** 承認欄の内容モデル。未承認は approver/date/systemApproved が空で押印枠になる。 */
    public record Approval(String customerApprover, String customerDate, boolean customerSystemApproved,
                           String companyApprover, String companyDate,
                           boolean companySystemApproved) {

        /** 当社承認者名を持たない旧シグネチャ（既存テスト互換）。 */
        public Approval(String customerApprover, String customerDate, boolean customerSystemApproved,
                        String companyDate, boolean companySystemApproved) {
            this(customerApprover, customerDate, customerSystemApproved, null, companyDate,
                    companySystemApproved);
        }
    }

    /** 作業報告書PDFの内容モデル。 */
    public record Model(FormLayout.Header header, List<String> infoLines, List<Row> rows,
                        String summaryLine, String specialNotes, Approval approval,
                        String defaultRemarks) {
    }

    /** ラベル群（i18n 済み文字列）。buildModel を純粋関数に保つため呼び出し側で解決する。 */
    public record Labels(String contractNo, String worker, String project, String workLocation,
                         String period, String settlementRange, String affiliationOwn,
                         String affiliationPartner, String summaryTemplate, String over,
                         String under, String within, String rawTotalTemplate,
                         String specialNotes) {
    }

    @Override
    public byte[] generate(Long workRecordId) {
        return generate(workRecordId, Locale.JAPANESE);
    }

    @Override
    public byte[] generate(Long workRecordId, Locale locale) {
        Locale targetLocale = FormLayout.normalizeLocale(locale);
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        WorkRecord record = workRecordMapper.selectByIdForTenant(workRecordId, tenantId);
        if (record == null) {
            throw BusinessException.of("error.workRecord.notFound2");
        }
        Contract contract = contractMapper.selectByIdForTenant(record.getContractId(), tenantId);
        Engineer engineer = contract != null && contract.getEngineerId() != null
                ? engineerMapper.selectByIdForTenant(contract.getEngineerId(), tenantId) : null;
        Project project = contract != null && contract.getProjectId() != null
                ? projectMapper.selectByIdForTenant(contract.getProjectId(), tenantId) : null;
        Customer customer = contract != null && contract.getCustomerId() != null
                ? customerMapper.selectByIdForTenant(contract.getCustomerId(), tenantId) : null;
        List<WorkRecordDaily> dailies = workRecordDailyMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<WorkRecordDaily>()
                        .eq("work_record_id", workRecordId).orderByAsc("work_date"));
        Acceptance acceptance = resolveAcceptance(contract, record);
        Map<LocalDate, WorkCalendarDay> calendarDays = resolveCalendarDays(record, contract, engineer);
        IssuerSnapshot issuer = resolveIssuer(contract);

        FormIssueHistoryService history = formIssueHistoryProvider == null ? null
                : formIssueHistoryProvider.getIfAvailable();
        // 入力中・差戻しはプレビューであり発行ではないため数えない（#858項目4）
        boolean issued = "提出済".equals(record.getStatus()) || "確定".equals(record.getStatus());
        if (history == null || !issued) {
            return render(record, contract, engineer, project, customer, dailies, acceptance,
                    calendarDays, issuer, targetLocale, null);
        }
        return history.issue(tenantId, FormIssueHistoryService.WORK_REPORT, record.getId(),
                issuer == null ? null : issuer.staffName(), null, null,
                state -> render(record, contract, engineer, project, customer, dailies, acceptance,
                        calendarDays,
                        issuer == null ? null : issuer.withStaffName(state.staffName()),
                        targetLocale, state));
    }

    private byte[] render(WorkRecord record, Contract contract, Engineer engineer,
                          Project project, Customer customer, List<WorkRecordDaily> dailies,
                          Acceptance acceptance, Map<LocalDate, WorkCalendarDay> calendarDays,
                          IssuerSnapshot issuer, Locale locale,
                          FormIssueHistoryService.IssueState issueState) {
        Model model = buildModel(record, contract, engineer, project, customer, dailies,
                acceptance, calendarDays, issuer, LocalDate.now(),
                title(locale), labels(locale), locale);
        byte[][] issuerImages = IssuerImageLoader.load(documentServiceProvider, issuer);
        FormLayout.Header header = model.header().withImages(issuerImages[0], issuerImages[1])
                .withReissueDate(issueState == null ? null : issueState.reissueDate());

        BaseFont baseFont = pdfFontUtils.resolveCjkFont(locale);
        // 31日分を1枚に収めるため上下余白だけ42ptに詰める（フッタ28ptとは干渉しない）
        Document document = FormLayout.newDocument(42, 42);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            FormLayout.attach(document, baos, header, baseFont);
            document.open();
            FormLayout.addHeader(document, header, baseFont);
            for (String info : model.infoLines()) {
                Paragraph p = FormLayout.paragraph(info, FormLayout.smallFont(baseFont));
                p.setLeading(11);
                document.add(p);
            }
            document.add(buildDailyTable(model, baseFont, locale));
            Paragraph summary = FormLayout.paragraph(model.summaryLine(), FormLayout.boldFont(baseFont));
            summary.setLeading(13);
            summary.setSpacingBefore(4);
            document.add(summary);
            if (StringUtils.hasText(model.specialNotes())) {
                Paragraph notes = FormLayout.paragraph(model.specialNotes(), FormLayout.smallFont(baseFont));
                notes.setSpacingBefore(2);
                document.add(notes);
            }
            if (StringUtils.hasText(model.defaultRemarks())) {
                Paragraph remarks = FormLayout.paragraph(model.defaultRemarks(), FormLayout.smallFont(baseFont));
                remarks.setSpacingBefore(2);
                document.add(remarks);
            }
            document.add(buildApprovalTable(model.approval(), baseFont, locale));
            document.close();
            byte[] pdfBytes = baos.toByteArray();
            registerTimesheetToLedger(record, contract, customer, pdfBytes);
            return pdfBytes;
        } catch (DocumentException e) {
            log.error("作業報告書PDF生成に失敗しました: workRecordId={}", record.getId(), e);
            throw BusinessException.of("error.workRecord.pdfGenerateFailed");
        }
    }

    /** 表題。非日本語でも法定文言として日本語を併記する（#858項目9）。 */
    private String title(Locale locale) {
        String title = msg("timesheet.pdf.title", locale, "作業報告書");
        if (locale != null && !"ja".equals(locale.getLanguage())
                && !title.contains("作業報告書")) {
            return title + "（作業報告書）";
        }
        return title;
    }

    /** 内容モデル組み立て（純粋関数）。 */
    public static Model buildModel(WorkRecord record, Contract contract, Engineer engineer,
                                   Project project, Customer customer,
                                   List<WorkRecordDaily> dailies, Acceptance acceptance,
                                   Map<LocalDate, WorkCalendarDay> calendarDays,
                                   IssuerSnapshot issuer, LocalDate issueDate,
                                   String title, Labels labels, Locale locale) {
        AddresseeSnapshot addressee = customer == null ? null
                : new AddresseeSnapshot(customer.getCompanyName(), null, null, null, customer.getAddress());
        String subject = subjectOf(record.getWorkMonth(), locale);
        FormLayout.Header header = new FormLayout.Header(
                title, "WR-" + record.getId(), issueDate, addressee, issuer,
                subject, null, null, null, null, false, null, locale);

        YearMonth ym = parseYearMonth(record.getWorkMonth());
        List<String> info = new ArrayList<>();
        String sep = FormFormats.labelSeparator(locale);
        info.add(labels.contractNo() + sep + (contract != null ? nz(contract.getContractNo()) : "-")
                + "　" + labels.worker() + sep + initialOf(engineer)
                + "（" + affiliationOf(engineer, labels) + "）");
        info.add(labels.project() + sep + (project != null ? nz(project.getProjectName()) : "-")
                + "　" + labels.workLocation() + sep + workLocationOf(contract, project));
        info.add(labels.period() + sep + periodOf(contract, ym, locale)
                + "　" + labels.settlementRange() + sep + settlementRangeOf(contract, locale));

        Map<LocalDate, WorkRecordDaily> byDate = new HashMap<>();
        if (dailies != null) {
            for (WorkRecordDaily d : dailies) {
                if (d.getWorkDate() != null) {
                    byDate.put(d.getWorkDate(), d);
                }
            }
        }
        List<Row> rows = new ArrayList<>();
        int workDays = 0;
        if (ym != null) {
            for (int day = 1; day <= ym.lengthOfMonth(); day++) {
                LocalDate date = ym.atDay(day);
                WorkRecordDaily d = byDate.get(date);
                WorkCalendarDay cal = calendarDays == null ? null : calendarDays.get(date);
                boolean holiday = isHoliday(date, cal);
                boolean outside = isOutsidePeriod(date, contract);
                String content = d != null ? nz(d.getRemarks()) : "";
                if (cal != null && StringUtils.hasText(cal.getDayName())
                        && WorkCalendarDayTypes.isHoliday(cal.getDayType())) {
                    content = StringUtils.hasText(content)
                            ? cal.getDayName() + " " + content : cal.getDayName();
                }
                if (d != null && d.getWorkedHours() != null
                        && d.getWorkedHours().signum() > 0) {
                    workDays++;
                }
                rows.add(new Row(day,
                        date.getDayOfWeek().getDisplayName(TextStyle.NARROW, locale),
                        d != null && d.getStartTime() != null ? timeOf(d.getStartTime()) : "",
                        d != null && d.getEndTime() != null ? timeOf(d.getEndTime()) : "",
                        d != null && d.getBreakMinutes() != null ? String.valueOf(d.getBreakMinutes()) : "",
                        d != null && d.getWorkedHours() != null ? FormFormats.hours(d.getWorkedHours()) : "",
                        content, holiday, outside));
            }
        }

        BigDecimal rawTotal = record.getActualHours() == null ? BigDecimal.ZERO : record.getActualHours();
        BigDecimal settledTotal = SettlementCalculator.roundToUnit(rawTotal,
                contract == null ? null : contract.getSettlementUnitMinutes());
        String diff = diffLabel(settledTotal, contract, labels);
        String summary = java.text.MessageFormat.format(labels.summaryTemplate(),
                workDays, FormFormats.hours(settledTotal), diff);
        if (settledTotal.compareTo(rawTotal) != 0) {
            summary += "（" + java.text.MessageFormat.format(labels.rawTotalTemplate(),
                    FormFormats.hours(rawTotal)) + "）";
        }
        String specialNotes = StringUtils.hasText(record.getRemarks())
                ? labels.specialNotes() + FormFormats.labelSeparator(locale)
                        + record.getRemarks().trim() : null;
        return new Model(header, info, rows, summary, specialNotes,
                approvalOf(record, acceptance, locale),
                issuer == null ? null : issuer.defaultRemarks());
    }

    /** 精算幅との差。幅が無い固定契約は範囲内として差を出さない。 */
    static String diffLabel(BigDecimal settledTotal, Contract contract, Labels labels) {
        if (contract == null || contract.getSettlementHoursMin() == null
                || contract.getSettlementHoursMax() == null) {
            return labels.within();
        }
        if (settledTotal.compareTo(contract.getSettlementHoursMax()) > 0) {
            return "+" + FormFormats.hours(settledTotal.subtract(contract.getSettlementHoursMax()))
                    + "（" + labels.over() + "）";
        }
        if (settledTotal.compareTo(contract.getSettlementHoursMin()) < 0) {
            return "-" + FormFormats.hours(contract.getSettlementHoursMin().subtract(settledTotal))
                    + "（" + labels.under() + "）";
        }
        return labels.within();
    }

    private static Approval approvalOf(WorkRecord record, Acceptance acceptance, Locale locale) {
        String customerApprover = null;
        String customerDate = null;
        boolean customerApproved = acceptance != null && "検収済".equals(acceptance.getStatus());
        if (customerApproved) {
            customerApprover = nz(acceptance.getCustomerContactNameSnapshot());
            customerDate = acceptance.getAcceptedAt() == null ? ""
                    : FormFormats.date(acceptance.getAcceptedAt().toLocalDate(), locale);
        }
        boolean companyApproved = "確定".equals(record.getStatus());
        // 確定操作ユーザーと確定日時（#858項目8）。移行前に確定した行はNULLのため
        // 承認者名・確定日は出さず「システム承認済」のみ印字する（推測で埋めない）。
        String companyApprover = companyApproved ? nz(record.getConfirmedByName()) : null;
        String companyDate = companyApproved && record.getConfirmedAt() != null
                ? FormFormats.date(record.getConfirmedAt().toLocalDate(), locale) : null;
        return new Approval(customerApprover, customerDate, customerApproved,
                companyApprover, companyDate, companyApproved);
    }

    private static boolean isHoliday(LocalDate date, WorkCalendarDay cal) {
        // カレンダー定義がある日はその区分だけで判定する（土曜を通常と定めたら網掛けしない）。
        if (cal != null) {
            return WorkCalendarDayTypes.isHoliday(cal.getDayType());
        }
        DayOfWeek dow = date.getDayOfWeek();
        return dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY;
    }

    private static boolean isOutsidePeriod(LocalDate date, Contract contract) {
        if (contract == null) {
            return false;
        }
        return (contract.getStartDate() != null && date.isBefore(contract.getStartDate()))
                || (contract.getEndDate() != null && date.isAfter(contract.getEndDate()));
    }

    /** 客先提出物のため要員名はイニシャル表記にする（未設定時はカナ／氏名1文字。#864）。 */
    static String initialOf(Engineer engineer) {
        String display = engineer == null ? null : EngineerDisplayNames.of(
                engineer.getInitialName(), engineer.getFullNameKana(), engineer.getFullName());
        return display != null ? display : "-";
    }

    /** 所属は当社社員／協力会社のみ。BP 会社名は出さない。 */
    private static String affiliationOf(Engineer engineer, Labels labels) {
        return engineer != null && "BP".equals(engineer.getEmploymentType())
                ? labels.affiliationPartner() : labels.affiliationOwn();
    }

    private static String workLocationOf(Contract contract, Project project) {
        if (contract != null && StringUtils.hasText(contract.getWorkLocation())) {
            return contract.getWorkLocation();
        }
        if (project != null && StringUtils.hasText(project.getWorkLocation())) {
            return project.getWorkLocation();
        }
        return "-";
    }

    private static String periodOf(Contract contract, YearMonth ym, Locale locale) {
        if (ym == null) {
            return "-";
        }
        LocalDate from = ym.atDay(1);
        LocalDate to = ym.atEndOfMonth();
        if (contract != null && contract.getStartDate() != null && contract.getStartDate().isAfter(from)) {
            from = contract.getStartDate();
        }
        if (contract != null && contract.getEndDate() != null && contract.getEndDate().isBefore(to)) {
            to = contract.getEndDate();
        }
        return FormFormats.date(from, locale) + "〜" + FormFormats.date(to, locale);
    }

    private static String settlementRangeOf(Contract contract, Locale locale) {
        if (contract == null || contract.getSettlementHoursMin() == null
                || contract.getSettlementHoursMax() == null) {
            return "-";
        }
        String range = FormFormats.hours(contract.getSettlementHoursMin())
                + "〜" + FormFormats.hours(contract.getSettlementHoursMax());
        if (contract.getSettlementUnitMinutes() != null) {
            range += switch (locale == null ? "ja" : locale.getLanguage()) {
                case "en" -> " (" + contract.getSettlementUnitMinutes() + " min units)";
                case "zh" -> "（" + contract.getSettlementUnitMinutes() + "分钟单位）";
                case "ko" -> "（" + contract.getSettlementUnitMinutes() + "분 단위）";
                default -> "（" + contract.getSettlementUnitMinutes() + "分単位）";
            };
        }
        return range;
    }

    private Acceptance resolveAcceptance(Contract contract, WorkRecord record) {
        if (contract == null || acceptanceMapperProvider == null) {
            return null;
        }
        AcceptanceMapper mapper = acceptanceMapperProvider.getIfAvailable();
        if (mapper == null) {
            return null;
        }
        try {
            return mapper.selectByContractAndMonth(contract.getId(), record.getWorkMonth());
        } catch (Exception e) {
            log.warn("[帳票連携] 検収情報の取得に失敗（承認欄は空欄で生成）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 対象月の勤務カレンダー日別定義。解決優先は要員 &gt; 組織 &gt; 法人
     * （AttendanceCalculator と同じ）。解決できない場合は空（土日のみ網掛けし生成は止めない）。
     */
    private Map<LocalDate, WorkCalendarDay> resolveCalendarDays(WorkRecord record,
                                                                Contract contract, Engineer engineer) {
        YearMonth ym = parseYearMonth(record.getWorkMonth());
        if (ym == null || workCalendarMapperProvider == null || workCalendarDayMapperProvider == null) {
            return Map.of();
        }
        WorkCalendarMapper calendarMapper = workCalendarMapperProvider.getIfAvailable();
        WorkCalendarDayMapper dayMapper = workCalendarDayMapperProvider.getIfAvailable();
        if (calendarMapper == null || dayMapper == null) {
            return Map.of();
        }
        try {
            LocalDate monthStart = ym.atDay(1);
            LocalDate monthEnd = ym.atEndOfMonth();
            List<WorkCalendar> calendars = calendarMapper.selectList(
                    new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<WorkCalendar>()
                            .eq("status", "有効")
                            .le("valid_from", monthEnd)
                            .and(w -> w.isNull("valid_to").or().ge("valid_to", monthStart)));
            Long engineerId = engineer == null ? null : engineer.getId();
            Long organizationId = record.getOrganizationId() != null ? record.getOrganizationId()
                    : (engineer == null ? null : engineer.getOrganizationId());
            Long legalEntityId = contract == null ? null : contract.getLegalEntityId();
            WorkCalendar chosen = pickCalendar(calendars, c -> engineerId != null
                    && engineerId.equals(c.getEngineerId()));
            if (chosen == null) {
                chosen = pickCalendar(calendars, c -> organizationId != null
                        && organizationId.equals(c.getOrganizationId()) && c.getEngineerId() == null);
            }
            if (chosen == null) {
                chosen = pickCalendar(calendars, c -> legalEntityId != null
                        && legalEntityId.equals(c.getLegalEntityId())
                        && c.getEngineerId() == null && c.getOrganizationId() == null);
            }
            if (chosen == null) {
                return Map.of();
            }
            Map<LocalDate, WorkCalendarDay> days = new HashMap<>();
            for (WorkCalendarDay d : dayMapper.selectList(
                    new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<WorkCalendarDay>()
                            .eq("calendar_id", chosen.getId())
                            .ge("calendar_date", monthStart).le("calendar_date", monthEnd))) {
                days.put(d.getCalendarDate(), d);
            }
            return days;
        } catch (Exception e) {
            log.warn("[帳票連携] 勤務カレンダーの取得に失敗（土日のみ網掛けで生成）: {}", e.getMessage());
            return Map.of();
        }
    }

    private static WorkCalendar pickCalendar(List<WorkCalendar> calendars,
                                             java.util.function.Predicate<WorkCalendar> match) {
        return calendars.stream().filter(match)
                .max(Comparator.comparing(WorkCalendar::getValidFrom,
                        Comparator.nullsFirst(Comparator.naturalOrder())))
                .orElse(null);
    }

    private IssuerSnapshot resolveIssuer(Contract contract) {
        Long legalEntityId = contract == null ? null : contract.getLegalEntityId();
        IssuerProfileService svc = issuerProfileServiceProvider == null
                ? null : issuerProfileServiceProvider.getIfAvailable();
        if (svc != null) {
            IssuerSnapshot resolved = svc.resolveForDocument(null, legalEntityId, "TIMESHEET");
            if (resolved != null) {
                return resolved;
            }
        }
        if (systemConfigService == null) {
            return null;
        }
        return new IssuerSnapshot(legalEntityId,
                systemConfigService.getString("company.name", "SES Manager Pro"), null,
                systemConfigService.getString("company.address", ""), null,
                null, null, null, null,
                systemConfigService.getString("company.invoice-registration-number", ""),
                null, null, null, null, null, null, null, null, null, null);
    }

    /**
     * 文書台帳登録。検索3項目（#823）: amount=billingAmount、
     * transactionDate=対象月末、counterparty=顧客（ID＋名称snapshot）。
     * 金額は社内用台帳のみで、顧客向けPDFには出さない。
     */
    private void registerTimesheetToLedger(WorkRecord record, Contract contract,
                                           Customer customer, byte[] pdfBytes) {
        com.ses.service.DocumentService docService = documentServiceProvider.getIfAvailable();
        if (docService == null || record == null || pdfBytes == null || pdfBytes.length == 0) {
            return;
        }
        try {
            com.ses.dto.document.DocumentRegisterRequest req = com.ses.dto.document.DocumentRegisterRequest.builder()
                    .documentType("WORK_REPORT")
                    .title("作業報告書 PDF: " + record.getWorkMonth() + " ID:" + record.getId())
                    .documentNo("WR-" + record.getId())
                    .counterpartyType(contract != null && contract.getCustomerId() != null ? "CUSTOMER" : null)
                    .counterpartyId(contract != null ? contract.getCustomerId() : null)
                    .counterpartyNameSnapshot(customer == null ? null : customer.getCompanyName())
                    .legalEntityId(contract == null ? null : contract.getLegalEntityId())
                    .transactionDate(workMonthEnd(record))
                    .amount(record.getBillingAmount())
                    .direction("OUTGOING")
                    .originalName("timesheet_" + record.getWorkMonth() + "_" + record.getId() + ".pdf")
                    .contentType("application/pdf")
                    .sourceType("GENERATED")
                    .businessKey("WORK_RECORD:" + record.getId())
                    .versionDiscriminator("wr-" + record.getId())
                    .targetType("WORK_RECORD")
                    .targetId(record.getId())
                    .build();
            try (java.io.InputStream is = new java.io.ByteArrayInputStream(pdfBytes)) {
                com.ses.entity.Document doc = docService.registerGenerated(req, is);
                // 生成済み作業報告書も下書きのまま残さず確定し、保存期限を付ける（#1470同型）。
                if (doc != null && doc.getId() != null) {
                    docService.confirmIfDraft(doc.getId());
                }
            }
        } catch (Exception e) {
            log.warn("[帳票連携] 作業報告書PDFの法定文書台帳登録失敗: workRecordId={} error={}", record.getId(), e.getMessage());
        }
    }

    /** 対象月（yyyy-MM）の月末。形式不正時は更新日時→当日に倒す。 */
    static LocalDate workMonthEnd(WorkRecord record) {
        YearMonth ym = record == null ? null : parseYearMonth(record.getWorkMonth());
        if (ym != null) {
            return ym.atEndOfMonth();
        }
        if (record != null && record.getUpdatedAt() != null) {
            return record.getUpdatedAt().toLocalDate();
        }
        return LocalDate.now();
    }

    /** 31日でもA4縦1枚に収めるため、日次表は8pt・padding詰めで組む。 */
    private PdfPTable buildDailyTable(Model model, BaseFont baseFont, Locale locale)
            throws DocumentException {
        Font headFont = new Font(baseFont, 8, Font.BOLD, Color.WHITE);
        Font cellFont = new Font(baseFont, 8, Font.NORMAL);
        PdfPTable table = new PdfPTable(7);
        table.setWidthPercentage(100);
        table.setSpacingBefore(TABLE_SPACING_BEFORE);
        table.setWidths(new float[]{0.7f, 0.7f, 1.1f, 1.1f, 0.9f, 1.1f, 4.4f});
        table.setHeaderRows(1);
        String[] headers = {
                msg("timesheet.pdf.col.day", locale, "日"),
                msg("timesheet.pdf.col.weekday", locale, "曜"),
                msg("timesheet.pdf.col.start", locale, "開始"),
                msg("timesheet.pdf.col.end", locale, "終了"),
                msg("timesheet.pdf.col.break", locale, "休憩(分)"),
                msg("timesheet.pdf.col.hours", locale, "稼働(h)"),
                msg("timesheet.pdf.col.workContent", locale, "作業内容")};
        for (String h : headers) {
            PdfPCell cell = new PdfPCell(new Phrase(FormLayout.chunk(h, headFont)));
            cell.setBackgroundColor(new Color(52, 58, 64));
            cell.setHorizontalAlignment(Element.ALIGN_CENTER);
            cell.setPadding(1.5f);
            table.addCell(cell);
        }
        Color holidayBg = HOLIDAY_BG;
        Color outsideBg = OUTSIDE_BG;
        for (Row row : model.rows()) {
            Color bg = row.outsidePeriod() ? outsideBg : (row.holiday() ? holidayBg : null);
            table.addCell(compactCell(String.valueOf(row.day()), cellFont, Element.ALIGN_CENTER, bg));
            table.addCell(compactCell(row.weekday(), cellFont, Element.ALIGN_CENTER, bg));
            table.addCell(compactCell(row.start(), cellFont, Element.ALIGN_CENTER, bg));
            table.addCell(compactCell(row.end(), cellFont, Element.ALIGN_CENTER, bg));
            table.addCell(compactCell(row.breakMinutes(), cellFont, Element.ALIGN_RIGHT, bg));
            table.addCell(compactCell(row.workedHours(), cellFont, Element.ALIGN_RIGHT, bg));
            table.addCell(compactCell(row.workContent(), cellFont, Element.ALIGN_LEFT, bg));
        }
        return table;
    }

    private static PdfPCell compactCell(String text, Font font, int align, Color bg) {
        Phrase phrase = new Phrase(FormLayout.chunk(nz(text), font));
        // 31日＋角印・備考折返しでも1枚に収まるよう行高を詰める（旧: leading9.5+padding3）
        phrase.setLeading(9.2f);
        PdfPCell cell = new PdfPCell(phrase);
        cell.setPadding(1.2f);
        cell.setHorizontalAlignment(align);
        if (bg != null) {
            cell.setBackgroundColor(bg);
        }
        return cell;
    }

    private PdfPTable buildApprovalTable(Approval approval, BaseFont baseFont, Locale locale)
            throws DocumentException {
        PdfPTable table = new PdfPTable(2);
        table.setWidths(new float[]{1, 1});
        table.setHeaderRows(1);
        for (String h : new String[]{sealLabel("timesheet.pdf.customerSeal", locale, "客先確認印"),
                sealLabel("timesheet.pdf.companySeal", locale, "自社確認印")}) {
            PdfPCell cell = new PdfPCell(new Phrase(
                    FormLayout.chunk(h, FormLayout.headerFont(baseFont))));
            cell.setBackgroundColor(new Color(52, 58, 64));
            cell.setHorizontalAlignment(Element.ALIGN_CENTER);
            cell.setPadding(3);
            table.addCell(cell);
        }
        table.setWidthPercentage(70);
        table.setHorizontalAlignment(Element.ALIGN_RIGHT);
        // 備考と黒色ヘッダの接触防止＋確認印欄の分断防止
        table.setSpacingBefore(TABLE_SPACING_BEFORE);
        table.setKeepTogether(true);
        table.addCell(approvalCell(approval.customerApprover(), approval.customerDate(),
                approval.customerSystemApproved(), baseFont, locale));
        table.addCell(approvalCell(approval.companyApprover(), approval.companyDate(),
                approval.companySystemApproved(), baseFont, locale));
        return table;
    }

    private PdfPCell approvalCell(String approver, String date, boolean systemApproved,
                                  BaseFont baseFont, Locale locale) {
        StringBuilder text = new StringBuilder();
        if (StringUtils.hasText(approver)) {
            text.append(msg("timesheet.pdf.approver", locale, "承認者"))
                    .append(FormFormats.labelSeparator(locale))
                    .append(approver).append("\n");
        }
        if (StringUtils.hasText(date)) {
            text.append(msg("timesheet.pdf.approvalDate", locale, "承認日"))
                    .append(FormFormats.labelSeparator(locale))
                    .append(date).append("\n");
        }
        if (systemApproved) {
            text.append("（").append(msg("timesheet.pdf.systemApproved", locale, "システム承認済"))
                    .append("）");
        }
        PdfPCell cell = new PdfPCell(new Phrase(
                FormLayout.chunk(text.toString(), FormLayout.smallFont(baseFont))));
        cell.setFixedHeight(36);
        cell.setPadding(4);
        return cell;
    }

    private Labels labels(Locale locale) {
        return new Labels(
                msg("timesheet.pdf.info.contractNo", locale, "契約番号"),
                msg("timesheet.pdf.info.worker", locale, "作業者"),
                msg("timesheet.pdf.info.project", locale, "案件名"),
                msg("timesheet.pdf.info.workLocation", locale, "作業場所"),
                msg("timesheet.pdf.info.period", locale, "作業期間"),
                msg("timesheet.pdf.info.settlementRange", locale, "精算幅"),
                msg("timesheet.pdf.info.affiliation.own", locale, "当社社員"),
                msg("timesheet.pdf.info.affiliation.partner", locale, "協力会社"),
                msg("timesheet.pdf.summary", locale, "稼働日数 {0}日　合計 {1}　精算幅との差 {2}"),
                msg("timesheet.pdf.summary.over", locale, "超過"),
                msg("timesheet.pdf.summary.under", locale, "不足"),
                msg("timesheet.pdf.summary.within", locale, "範囲内"),
                msg("timesheet.pdf.summary.rawTotal", locale, "丸める前 {0}"),
                msg("timesheet.pdf.specialNotes", locale, "特記事項"));
    }

    private String msg(String key, Locale locale, String defaultText) {
        if (messageSource == null) {
            return defaultText;
        }
        return messageSource.getMessage(key, null, defaultText, locale);
    }

    /** 確認印欄の見出し。非日本語でも日本語を併記する（#858項目9）。 */
    private String sealLabel(String key, Locale locale, String japanese) {
        String label = msg(key, locale, japanese);
        if (locale != null && !"ja".equals(locale.getLanguage()) && !label.contains(japanese)) {
            return label + "（" + japanese + "）";
        }
        return label;
    }

    private static String subjectOf(String workMonth, Locale locale) {
        YearMonth ym = parseYearMonth(workMonth);
        if (ym == null) {
            return null;
        }
        return switch (locale == null ? "ja" : locale.getLanguage()) {
            case "en" -> ym + " Work Report";
            case "zh" -> ym.getYear() + "年" + ym.getMonthValue() + "月 作业报告书";
            case "ko" -> ym.getYear() + "년 " + ym.getMonthValue() + "월 작업 보고서";
            default -> ym.getYear() + "年" + ym.getMonthValue() + "月分 作業報告書";
        };
    }

    private static YearMonth parseYearMonth(String workMonth) {
        if (!StringUtils.hasText(workMonth)) {
            return null;
        }
        try {
            return YearMonth.parse(workMonth.trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String timeOf(java.time.LocalTime time) {
        return String.format("%d:%02d", time.getHour(), time.getMinute());
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
