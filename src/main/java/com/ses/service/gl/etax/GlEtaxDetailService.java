package com.ses.service.gl.etax;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.gl.GlEtaxDtos.ColumnView;
import com.ses.dto.gl.GlEtaxDtos.DetailFormView;
import com.ses.dto.gl.GlEtaxDtos.DetailRowRequest;
import com.ses.dto.gl.GlEtaxDtos.DetailRowView;
import com.ses.dto.gl.GlEtaxDtos.DetailSectionView;
import com.ses.dto.gl.GlEtaxDtos.DetailView;
import com.ses.dto.gl.GlYearEndDtos.BalanceSheetView;
import com.ses.dto.gl.GlYearEndDtos.IncomeStatementView;
import com.ses.dto.gl.GlYearEndDtos.StatementLine;
import com.ses.dto.gl.GlYearEndDtos.StatementsBundleView;
import com.ses.entity.BpCompany;
import com.ses.entity.Customer;
import com.ses.entity.IssuerBankAccount;
import com.ses.entity.gl.EtaxFormColumn;
import com.ses.entity.gl.GlAccount;
import com.ses.entity.gl.GlEtaxCode;
import com.ses.entity.gl.GlEtaxExport;
import com.ses.entity.gl.GlEtaxFormRow;
import com.ses.entity.gl.GlPeriod;
import com.ses.entity.gl.GlStatement;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.IssuerBankAccountMapper;
import com.ses.mapper.gl.EtaxFormColumnMapper;
import com.ses.mapper.gl.GlAccountMapper;
import com.ses.mapper.gl.GlEtaxCodeMapper;
import com.ses.mapper.gl.GlEtaxExportMapper;
import com.ses.mapper.gl.GlEtaxFormRowMapper;
import com.ses.mapper.gl.GlPeriodMapper;
import com.ses.service.gl.GlScopeService;
import com.ses.service.gl.GlYearEndService;
import com.ses.service.gl.etax.EtaxIssue.Code;
import com.ses.service.gl.etax.GlEtaxStatementService.ExportFile;
import com.ses.service.gl.etax.HoiBuilder.Account;
import com.ses.service.gl.etax.HoiBuilder.Balance;
import com.ses.service.gl.etax.HoiBuilder.Input;
import com.ses.service.gl.etax.HoiBuilder.Result;
import com.ses.service.gl.etax.HoiBuilder.Status;
import com.ses.service.gl.etax.HoiRules.Rule;
import com.ses.service.gl.etax.HoiRules.SectionRule;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 勘定科目内訳明細書CSV（AC-14 #1578）。帳簿の相手先ごとの残高と、人が入れた値から作り、決算書の科目の額と
 * 1円まで合うときだけ出す。
 */
@Service
@RequiredArgsConstructor
public class GlEtaxDetailService {

    /** 作らない様式（会社に当たる取引が無い）。残高があるときに知らせる。 */
    private static final List<TypeHint> NOT_MADE = List.of(
            new TypeHint("HOI020", "ASSET", List.of("受取手形")),
            new TypeHint("HOI050", "ASSET", List.of("商品", "製品", "仕掛品", "原材料", "貯蔵品")),
            new TypeHint("HOI060", "ASSET", List.of("有価証券", "株式", "出資金")),
            new TypeHint("HOI070", "ASSET", List.of("土地", "建物")),
            new TypeHint("HOI080", "LIABILITY", List.of("支払手形")),
            new TypeHint("HOI120", "REVENUE", List.of("土地売上", "不動産売上")));
    /** 名前に対象の語を含んでも、その様式に書く科目ではないもの。 */
    private static final List<String> HINT_EXCLUDED = List.of("引当金", "減価償却累計額", "株式交付費", "建物附属設備");
    /**
     * 作る様式に当たる科目の名前。対象を付けていない科目は決算書と比べる中に入らないため、残高があれば知らせる。
     * 会社が足した科目もあるので、科目名か国税庁のコードの名前に含まれるかで見る。
     */
    private static final List<TypeHint> TYPE_HINTS = List.of(
            new TypeHint("HOI010", "ASSET", List.of("当座預金", "普通預金", "定期預金")),
            new TypeHint("HOI030", "ASSET", List.of("売掛金", "未収入金")),
            new TypeHint("HOI040", "ASSET", List.of("仮払金", "前渡金", "貸付金")),
            new TypeHint("HOI090", "LIABILITY", List.of("買掛金", "未払金", "未払費用")),
            new TypeHint("HOI100", "LIABILITY", List.of("仮受金", "前受金", "預り金")),
            new TypeHint("HOI110", "LIABILITY", List.of("借入金")),
            new TypeHint("HOI141", "EXPENSE", List.of("役員報酬")),
            new TypeHint("HOI150", "EXPENSE", List.of("地代家賃")),
            new TypeHint("HOI160", "REVENUE", List.of("雑収入", "雑益")),
            new TypeHint("HOI160", "EXPENSE", List.of("雑損失")));
    /** 前の期から写さない区分。期ごとに中身が変わる支払の内訳。 */
    private static final List<String> NOT_COPIED = List.of("9-2", "9-3", "10-2", "15-2");
    /** 帳簿の相手先の番号が、顧客マスタ・BP会社マスタを指す科目。 */
    private static final List<String> CUSTOMER_ACCOUNTS = List.of("1130", "1135");
    private static final String BP_ACCOUNT = "2110";
    private static final String SUBLEDGER_ASSET = "FIXED_ASSET";
    private static final String INTEREST_EXPENSE_ACCOUNT = "7110";
    private static final int VALUE_MAX = 500;
    private static final List<String> MEMO_COLUMNS = List.of("摘要", "取引の内容");
    /** 摘要・取引の内容の列の長さ。 */
    private static final int MEMO_MAX = 30;
    private static final TypeReference<TreeMap<Integer, String>> VALUES = new TypeReference<>() {
    };

    /** 科目名か、国税庁のコードの名前に names のどれかを含む科目。 */
    private record TypeHint(String form, String category, List<String> names) {

        private boolean matches(GlAccount a, String label) {
            return category.equals(a.getCategory()) && Stream.of(a.getName(), label).anyMatch(n ->
                    names.stream().anyMatch(n::contains) && HINT_EXCLUDED.stream().noneMatch(n::contains));
        }
    }

    /** 全ての様式を作った結果。 */
    record Prepared(GlPeriod period, GlStatement statement, List<Result> results,
                    List<EtaxIssue> notices) {

        boolean clean() {
            return results.stream().allMatch(r -> r.issues().isEmpty());
        }
    }

    private final GlScopeService scopeService;
    private final GlYearEndService yearEndService;
    private final GlEtaxStatementService statementService;
    private final GlEtaxChecklistPdf checklistPdf;
    private final GlPeriodMapper periodMapper;
    private final GlAccountMapper accountMapper;
    private final GlEtaxCodeMapper codeMapper;
    private final GlEtaxExportMapper exportMapper;
    private final GlEtaxFormRowMapper rowMapper;
    private final EtaxFormColumnMapper formMapper;
    private final IssuerBankAccountMapper bankAccountMapper;
    private final BpCompanyMapper bpCompanyMapper;
    private final CustomerMapper customerMapper;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public DetailView view(Long periodId) {
        Prepared p = prepare(period(periodId));
        return new DetailView(p.period().getId(), p.statement() == null ? null : p.statement().getId(),
                p.statement() == null ? null : p.statement().getVersionNo(), p.statement() != null && p.clean(),
                GlEtaxStatementService.views(p.notices()), p.results().stream().map(this::formView).toList());
    }

    private DetailFormView formView(Result r) {
        List<DetailSectionView> sections = r.sections().stream().map(s -> {
            SectionRule rule = HoiRules.of(r.form().code(), s.section().code());
            boolean payroll = "14-3".equals(s.section().code());
            return new DetailSectionView(s.section().code(), s.section().name(),
                    !payroll && (rule.rule() == Rule.MANUAL || "15-1".equals(rule.section())), rule.detailType() != null,
                    s.section().columns().stream().map(c -> new ColumnView(c.getColumnNo(), c.getColumnName(),
                            c.getDataType(), c.getMaxLength(), c.getAllowedValues(),
                            c.getColumnNo() > 2 && (!payroll || c.getColumnName().endsWith("家族分")
                                    && !c.getColumnName().startsWith("計")))).toList(),
                    s.rows().stream().map(row -> new DetailRowView(row.status().name(), row.id(), row.version(),
                            row.sourceKey(), row.values(), row.amount().toPlainString(), row.always(), row.route()))
                            .toList());
        }).toList();
        return new DetailFormView(r.form().code(), formName(r), r.form().version(), r.form().fileName(), r.hasRows(),
                r.checkedTotal().toPlainString(), r.accountTotal().toPlainString(),
                GlEtaxStatementService.views(r.issues()), GlEtaxStatementService.views(r.notices()), sections);
    }

    /** 画面とPDFに出す様式の名前。値は様式の区分名から作る。 */
    static String formName(Result r) {
        return switch (r.form().code()) {
            case "HOI010" -> "預貯金等の内訳書";
            case "HOI030" -> "売掛金（未収入金）の内訳書";
            case "HOI040" -> "仮払金（前渡金）・貸付金及び受取利息の内訳書";
            case "HOI090" -> "買掛金（未払金・未払費用）の内訳書";
            case "HOI100" -> "仮受金（前受金・預り金）・源泉所得税預り金の内訳書";
            case "HOI110" -> "借入金及び支払利子の内訳書";
            case "HOI141" -> "役員給与等の内訳書";
            case "HOI150" -> "地代家賃等・工業所有権等の使用料の内訳書";
            case "HOI160" -> "雑益、雑損失等の内訳書";
            default -> r.form().code();
        };
    }

    // ---- 作る ----

    Prepared prepare(GlPeriod period) {
        String tenantId = period.getTenantId();
        GlStatement statement = statementService.finalizedStatement(period);
        List<GlAccount> accounts = accountMapper.selectList(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, period.getLegalEntityId())
                .orderByAsc(GlAccount::getSortOrder).orderByAsc(GlAccount::getCode));
        Map<String, HoiForm> forms = forms(period.getEndDate());
        StatementsBundleView bundle = statement != null ? yearEndService.getStatementVersion(statement.getId())
                : yearEndService.previewStatements(period.getLegalEntityId(), period.getId());
        Map<String, BigDecimal> amounts = statementAmounts(bundle);

        List<GlAccount> targets = accounts.stream().filter(a -> a.getDetailStatementType() != null
                && forms.keySet().stream().anyMatch(f -> a.getDetailStatementType().startsWith(f))).toList();
        List<Balance> balances = balances(period, targets);
        List<Account> list = targets.stream().map(a -> new Account(a.getCode(), a.getName(), a.getDetailStatementType(),
                balances.stream().filter(b -> b.accountCode().equals(a.getCode())).map(Balance::amount)
                        .reduce(BigDecimal.ZERO, BigDecimal::add),
                amounts.getOrDefault(a.getCode(), BigDecimal.ZERO))).toList();
        Map<String, List<Input>> inputs = rows(period).stream().collect(Collectors.groupingBy(GlEtaxFormRow::getFormCode,
                Collectors.mapping(this::input, Collectors.toList())));

        List<Result> results = new ArrayList<>();
        for (HoiForm form : forms.values()) {
            Result r = HoiBuilder.build(form, list, balances, inputs.getOrDefault(form.code(), List.of()),
                    period.getStartDate(), period.getEndDate());
            results.add(r.issues().isEmpty() ? verified(r) : r);
        }
        return new Prepared(period, statement, results, notices(accounts, amounts, bundle, results));
    }

    /** 出来たfileを読み直し、決まりと額に合わなければ直す所に足す。 */
    private static Result verified(Result r) {
        byte[] csv = r.csv();
        BigDecimal omitted = r.sections().stream().flatMap(s -> s.rows().stream())
                .filter(x -> x.status() == Status.OMITTED).map(HoiBuilder.Row::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        // 役員給与は、使用人職務分を給料手当に付けることがあるため、作る側が確かめた計と比べる
        BigDecimal expected = "HOI141".equals(r.form().code()) ? r.checkedTotal() : r.accountTotal().subtract(omitted);
        List<EtaxIssue> found = csv == null
                ? expected.signum() == 0 ? List.of() : List.of(EtaxIssue.of(Code.DETAIL_TOTAL_MISMATCH, r.form().code(),
                        "0", expected.toPlainString()))
                : HoiReader.verify(csv, r.form(), expected);
        return found.isEmpty() ? r : new Result(r.form(), r.accounts(), r.sections(), found, r.notices(),
                r.checkedTotal(), r.accountTotal());
    }

    /** その日以後に終わる事業年度に使う、いちばん新しい版の様式。 */
    private Map<String, HoiForm> forms(LocalDate periodEnd) {
        List<EtaxFormColumn> all = formMapper.selectList(new LambdaQueryWrapper<EtaxFormColumn>()
                .le(EtaxFormColumn::getEffectiveFrom, periodEnd)
                .orderByAsc(EtaxFormColumn::getId));
        Map<String, LocalDate> latest = new HashMap<>();
        all.forEach(c -> latest.merge(c.getFormCode(), c.getEffectiveFrom(), (a, b) -> a.isAfter(b) ? a : b));
        Map<String, HoiForm> forms = HoiForm.of(all.stream()
                .filter(c -> c.getEffectiveFrom().equals(latest.get(c.getFormCode()))).toList());
        if (forms.isEmpty()) {
            throw BusinessException.of(409, "error.gl.etax.noForm");
        }
        return forms;
    }

    private static Map<String, BigDecimal> statementAmounts(StatementsBundleView b) {
        BalanceSheetView bs = b.getBalanceSheet();
        IncomeStatementView pl = b.getIncomeStatement();
        return Stream.of(bs.getCurrentAssets(), bs.getFixedAssets(), bs.getDeferredAssets(), bs.getCurrentLiabilities(),
                        bs.getFixedLiabilities(), bs.getEquityRows(), pl.getRevenueRows(), pl.getCostOfSalesRows(),
                        pl.getSgaRows(), pl.getNonOperatingIncomeRows(), pl.getNonOperatingExpenseRows(),
                        pl.getExtraordinaryIncomeRows(), pl.getExtraordinaryExpenseRows(), pl.getIncomeTaxRows())
                .flatMap(List::stream)
                .collect(Collectors.toMap(StatementLine::getAccountCode, StatementLine::getAmount, BigDecimal::add));
    }

    /** 帳簿の、科目と相手先ごとの残高（損益の科目は期の合計）。 */
    private List<Balance> balances(GlPeriod period, List<GlAccount> accounts) {
        if (accounts.isEmpty()) {
            return List.of();
        }
        Map<Long, GlAccount> byId = accounts.stream().collect(Collectors.toMap(GlAccount::getId, Function.identity()));
        Map<String, Group> groups = new LinkedHashMap<>();
        for (Map<String, Object> raw : rowMapper.aggregateByPartner(period.getTenantId(), period.getLegalEntityId(),
                new ArrayList<>(byId.keySet()), period.getStartDate(), period.getEndDate())) {
            GlAccount a = byId.get(((Number) value(raw, "accountId")).longValue());
            boolean pl = "REVENUE".equals(a.getCategory()) || "EXPENSE".equals(a.getCategory());
            BigDecimal debit = (BigDecimal) value(raw, pl ? "movement" : "balance");
            BigDecimal amount = List.of("ASSET", "EXPENSE").contains(a.getCategory()) ? debit : debit.negate();
            LocalDate last = LocalDate.parse(String.valueOf(value(raw, "lastDate")).substring(0, 10));
            if (pl && last.isBefore(period.getStartDate())) {
                continue;
            }
            Object id = value(raw, "subledgerId");
            String type = String.valueOf(value(raw, "subledgerType"));
            // 固定資産の売却・除却の仕訳は、補助の番号が資産を指す。資産の名前は相手先ではない。
            // 売却益などの科目は補助の種類が固定資産のため、番号の無い行の名前は、人が入れた相手先として使う
            boolean asset = SUBLEDGER_ASSET.equals(type) && id != null;
            String name = asset ? "" : String.valueOf(value(raw, "subledgerName")).strip();
            String summary = String.valueOf(value(raw, "summary")).strip();
            boolean misc = a.getDetailStatementType().startsWith("HOI160");
            if (asset && !misc) {
                // 売却代金の行。口座や相手を選んだ仕訳へ振り替えれば消えるよう、相手の無い残高にまとめる
                id = null;
            }
            // 雑益・雑損失は、相手の名前が無いとき、取引の内容ごとに分ける
            boolean byContent = misc && id == null && name.isEmpty();
            Number number = (Number) id;
            String key = a.getCode() + "|" + (id != null ? type + ":" + id : byContent
                    ? "S:" + GlEtaxStatementService.sha256(summary.getBytes(StandardCharsets.UTF_8)).substring(0, 32)
                    : "N:" + name);
            Group g = groups.computeIfAbsent(key, k -> new Group(a, key, type, number));
            g.amount = g.amount.add(amount);
            g.name = name.isEmpty() ? g.name : name;
            g.addSummary(summary);
        }
        // 自動仕訳（番号あり）と手入力（名前だけ）が混ざる相手は、同じ名前なら1つにする
        for (Group g : List.copyOf(groups.values())) {
            if (g.id != null || g.name.isEmpty()) {
                continue;
            }
            List<Group> same = groups.values().stream()
                    .filter(x -> x.id != null && x.account == g.account && x.name.equals(g.name)).toList();
            if (same.size() == 1) {
                same.get(0).amount = same.get(0).amount.add(g.amount);
                if (g.refund || same.get(0).summary.isEmpty()) {
                    same.get(0).addSummary(g.summary);
                }
                groups.remove(g.key);
            }
        }
        return groups.values().stream()
                .map(g -> new Balance(g.account.getCode(), g.key, text(period, g), g.amount, g.refund,
                        usesMemo(rule(g), g) && !memoFits(g.summary) ? g.summary : "")).toList();
    }

    private static final class Group {
        private final GlAccount account;
        private final String key;
        /** 番号が指すマスタの種類。違う種類の同じ番号は別の相手。 */
        private final String type;
        private final Number id;
        private String name = "";
        private String summary = "";
        private boolean refund;
        private BigDecimal amount = BigDecimal.ZERO;

        private Group(GlAccount account, String key, String type, Number id) {
            this.account = account;
            this.key = key;
            this.type = type;
            this.id = id;
        }

        /** 最後の摘要を残す。税金の還付金の摘要があれば、金額によらず書く理由になるため、そちらを優先する。 */
        private void addSummary(String text) {
            boolean found = text.contains(HoiRules.REFUND);
            if (!text.isEmpty() && (found || !refund)) {
                summary = text;
            }
            refund |= found;
        }
    }

    private static SectionRule rule(Group g) {
        return HoiRules.SECTIONS.stream().filter(r -> g.account.getDetailStatementType().equals(r.detailType()))
                .findFirst().orElse(null);
    }

    /** 買掛金は科目名で取引が分かるため、摘要は入れない。 */
    private static boolean usesMemo(SectionRule rule, Group g) {
        return rule != null && rule.memo() != null && !BP_ACCOUNT.equals(g.account.getCode());
    }

    private static boolean memoFits(String summary) {
        String wide = EtaxText.fullWidth(summary);
        return EtaxText.length(wide) <= MEMO_MAX && EtaxText.unusable(wide).isEmpty();
    }

    /** 相手の名前・所在地などの初期値。マスタに無い値は推測しない。 */
    private Map<String, String> text(GlPeriod period, Group g) {
        SectionRule rule = rule(g);
        Map<String, String> text = new HashMap<>();
        if (rule == null) {
            return text;
        }
        if (rule.name() != null) {
            text.put(rule.name(), g.name);
        }
        if (usesMemo(rule, g) && memoFits(g.summary)) {
            text.put(rule.memo(), g.summary);
        }
        if (g.id == null) {
            return text;
        }
        if ("BANK_ACCOUNT".equals(g.type)) {
            IssuerBankAccount bank = bankAccountMapper.selectById(g.id.longValue());
            if (bank != null && period.getLegalEntityId().equals(bank.getLegalEntityId())) {
                text.put("金融機関名", bank.getBankName());
                text.put("支店名", bank.getBranchName());
                text.put("種類", bank.getAccountType());
                text.put("口座番号", bank.getAccountNumber());
            }
        } else if (!"PARTNER".equals(g.type)) {
            return text;
        } else if (BP_ACCOUNT.equals(g.account.getCode())) {
            BpCompany bp = bpCompanyMapper.selectById(g.id.longValue());
            if (bp != null) {
                text.put(HoiRules.REG_NO, bp.getInvoiceRegistrationNumber());
                text.put(HoiRules.CORP_NO, bp.getCorporateNumber());
                text.put(rule.address(), bp.getAddress());
            }
        } else if (CUSTOMER_ACCOUNTS.contains(g.account.getCode())) {
            Customer customer = customerMapper.selectById(g.id.longValue());
            if (customer != null) {
                text.put(rule.address(), customer.getAddress());
            }
        }
        return text;
    }

    private List<EtaxIssue> notices(List<GlAccount> accounts, Map<String, BigDecimal> amounts, StatementsBundleView b,
                                    List<Result> results) {
        Map<String, String> labels = codeMapper.selectList(new LambdaQueryWrapper<GlEtaxCode>()
                        .eq(GlEtaxCode::getTableVersion, GlEtaxStatementService.CODE_TABLE_VERSION)
                        .in(GlEtaxCode::getStatementType, List.of("BS", "PL"))).stream()
                .collect(Collectors.toMap(GlEtaxCode::getCode, GlEtaxCode::getLabel, (x, y) -> x));
        List<EtaxIssue> notices = new ArrayList<>();
        for (GlAccount a : accounts) {
            BigDecimal amount = amounts.getOrDefault(a.getCode(), BigDecimal.ZERO);
            if (amount.signum() == 0) {
                continue;
            }
            EtaxCodeTable.Parsed code = a.getEtaxAccountCode() == null ? null
                    : EtaxCodeTable.parse(a.getEtaxAccountCode());
            String label = code == null ? "" : labels.getOrDefault(code.base(), "");
            NOT_MADE.forEach(h -> {
                if (h.form().equals(a.getDetailStatementType()) || a.getDetailStatementType() == null
                        && h.matches(a, label)) {
                    notices.add(EtaxIssue.of(Code.DETAIL_NOT_APPLICABLE, h.form(), a.getCode(), a.getName(),
                            amount.toPlainString()));
                }
            });
            if (a.getDetailStatementType() == null) {
                TYPE_HINTS.stream().filter(h -> h.matches(a, label)).findFirst()
                        .ifPresent(h -> notices.add(EtaxIssue.of(Code.DETAIL_TYPE_MISSING, h.form(), a.getCode(),
                                a.getName(), amount.toPlainString())));
            }
        }
        if (b.getIncomeStatement().getTotalRevenue().signum() != 0) {
            notices.add(EtaxIssue.of(Code.DETAIL_BUSINESS_OFFICE, "HOI130"));
        }
        BigDecimal interest = amounts.getOrDefault(INTEREST_EXPENSE_ACCOUNT, BigDecimal.ZERO);
        results.stream().filter(r -> "HOI110".equals(r.form().code())).findFirst().ifPresent(r -> {
            HoiForm.Section s = r.form().sections().get(0);
            BigDecimal written = r.sections().get(0).rows().stream().filter(x -> x.status() == Status.TOTAL)
                    .map(x -> HoiBuilder.number(x.values().get(s.index("期中の支払利子額"))))
                    .findFirst().orElse(BigDecimal.ZERO);
            if (written.compareTo(interest) != 0) {
                notices.add(EtaxIssue.of(Code.DETAIL_INTEREST_DIFFERENT, "HOI110", written.toPlainString(),
                        interest.toPlainString()));
            }
        });
        return notices;
    }

    // ---- 人が入れる値 ----

    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void saveRow(Long periodId, DetailRowRequest request) {
        GlPeriod period = locked(periodId);
        HoiForm form = forms(period.getEndDate()).get(request.getFormCode());
        HoiForm.Section section = form == null ? null : form.section(request.getSectionCode());
        if (section == null) {
            throw BusinessException.of(400, "error.gl.etax.rowInvalid");
        }
        SectionRule rule = HoiRules.of(form.code(), section.code());
        String key = request.getSourceKey() == null || request.getSourceKey().isBlank() ? null : request.getSourceKey();
        String route = request.getRoute() == null || request.getRoute().isBlank() ? null : request.getRoute();
        boolean payroll = "14-3".equals(section.code());
        if (payroll != HoiBuilder.PAYROLL_KEY.equals(key)
                || (key == null && rule.rule() != Rule.MANUAL && !"15-1".equals(section.code()))
                || (key != null && !payroll && rule.detailType() == null)
                || (route != null && !routes(form, rule).contains(route))) {
            throw BusinessException.of(400, "error.gl.etax.rowInvalid");
        }
        GlEtaxFormRow row = key == null ? null : rows(period).stream().filter(r -> key.equals(r.getSourceKey())
                && r.getFormCode().equals(form.code()) && r.getSectionCode().equals(section.code())).findFirst().orElse(null);
        if (row != null && !row.getId().equals(request.getId())) {
            // 別の人が先に補いを入れた
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if (row == null && request.getId() != null) {
            row = own(period, request.getId());
        }
        boolean insert = row == null;
        Map<Integer, String> saved = insert ? Map.of() : values(row);
        if (insert) {
            row = new GlEtaxFormRow();
            row.setTenantId(period.getTenantId());
            row.setLegalEntityId(period.getLegalEntityId());
            row.setPeriodId(period.getId());
            row.setFormCode(form.code());
            row.setSectionCode(section.code());
            row.setRowKind(key == null ? GlEtaxFormRow.KIND_MANUAL : GlEtaxFormRow.KIND_SUPPLEMENT);
            row.setSourceKey(key);
            row.setCreatedBy(scopeService.currentUserId());
        } else if (!row.getSectionCode().equals(section.code()) || !row.getFormCode().equals(form.code())
                || !Objects.equals(row.getSourceKey(), key)) {
            throw BusinessException.of(400, "error.gl.etax.rowInvalid");
        }
        row.setValuesJson(json(clean(section, rule, key != null, request.getValues(), saved,
                shown(period, form, section, key, request.getId()))));
        row.setAlwaysList(key != null && request.isAlways() ? 1 : 0);
        row.setRouteSection(route);
        row.setUpdatedBy(scopeService.currentUserId());
        row.setUpdatedAt(LocalDateTime.now(clock));
        if (insert) {
            rowMapper.insert(row);
        } else {
            row.setVersion(request.getVersion());
            if (request.getVersion() == null || rowMapper.updateById(row) != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        }
    }

    /** 相手の額を、人が足した行で内訳にできる区分。 */
    static List<String> routes(HoiForm form, SectionRule rule) {
        if (rule.detailType() == null) {
            return List.of();
        }
        return "HOI090".equals(form.code()) ? List.of("9-2", "9-3") : "HOI100".equals(form.code()) ? List.of("10-2")
                : "15-1".equals(rule.section()) ? List.of("15-1") : List.of();
    }

    /** 保存する前に画面に出ている、その行の値（項番ごと）。まだ無い行は null。 */
    private Map<Integer, String> shown(GlPeriod period, HoiForm form, HoiForm.Section section, String key, Long rowId) {
        if (key == null && rowId == null) {
            return null;
        }
        List<GlAccount> targets = accountMapper.selectList(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, period.getTenantId())
                .eq(GlAccount::getLegalEntityId, period.getLegalEntityId())
                .likeRight(GlAccount::getDetailStatementType, form.code()));
        List<Account> list = targets.stream().map(a -> new Account(a.getCode(), a.getName(), a.getDetailStatementType(),
                BigDecimal.ZERO, BigDecimal.ZERO)).toList();
        List<Input> inputs = rows(period).stream().filter(r -> r.getFormCode().equals(form.code())).map(this::input).toList();
        return HoiBuilder.build(form, list, balances(period, targets), inputs, period.getStartDate(), period.getEndDate())
                .sections().stream().filter(s -> s.section().code().equals(section.code())).flatMap(s -> s.rows().stream())
                .filter(r -> key != null ? key.equals(r.sourceKey()) : rowId.equals(r.id())).findFirst().map(r -> {
                    Map<Integer, String> values = new HashMap<>();
                    for (int i = 0; i < r.values().size(); i++) {
                        values.put(section.columns().get(i).getColumnNo(), r.values().get(i));
                    }
                    return values;
                }).orElse(null);
    }

    /**
     * 人が変えた列だけを残す。帳簿・マスタからの初期値を空にしたときは、空の値を残して初期値が戻らないようにする。
     * 知らない項番と、人が変えられない帳簿の額は除く。長すぎる値は検査で知らせるため、ここでは切らない。
     *
     * @param saved 今まで保存していた値
     * @param shown 画面に出ていた値。行がまだ無いときは null
     */
    private static Map<Integer, String> clean(HoiForm.Section section, SectionRule rule, boolean supplement,
                                              Map<Integer, String> values, Map<Integer, String> saved,
                                              Map<Integer, String> shown) {
        Map<Integer, String> result = new TreeMap<>();
        for (EtaxFormColumn c : section.columns()) {
            String value = values == null ? null : values.get(c.getColumnNo());
            if (c.getColumnNo() <= 2 || value == null || (shown == null && value.isBlank())
                    || (supplement && c.getColumnName().equals(rule.amount()))) {
                continue;
            }
            if (value.length() > VALUE_MAX) {
                throw BusinessException.of(400, "error.gl.etax.rowInvalid");
            }
            if (shown != null && HoiValues.normalize(c, value).equals(shown.get(c.getColumnNo()))) {
                if (saved.containsKey(c.getColumnNo())) {
                    result.put(c.getColumnNo(), saved.get(c.getColumnNo()));
                }
            } else {
                result.put(c.getColumnNo(), value.strip());
            }
        }
        return result;
    }

    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void deleteRow(Long periodId, Long rowId, Integer version) {
        GlPeriod period = locked(periodId);
        GlEtaxFormRow row = own(period, rowId);
        // 古い画面から、他人が直した後の行を消さない。画面が持った version と違うときは409
        // （未送信の旧クライアントは互換のため通す。保存は従来どおり version 必須）。
        if (version != null && !Objects.equals(row.getVersion(), version)) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        rowMapper.deleteById(row.getId());
    }

    /**
     * 前の期に入れた値を写す。今の期に値がある区分は変えない。額・支払の年月・摘要は期ごとに違うため写さない
     * （役員給与の額だけは写し、役員報酬の科目と合わなければ検査で止まる）。
     */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public int copyPrevious(Long periodId) {
        GlPeriod period = locked(periodId);
        GlPeriod previous = periodMapper.selectOne(new LambdaQueryWrapper<GlPeriod>()
                .eq(GlPeriod::getTenantId, period.getTenantId())
                .eq(GlPeriod::getLegalEntityId, period.getLegalEntityId())
                .lt(GlPeriod::getEndDate, period.getStartDate())
                .orderByDesc(GlPeriod::getEndDate).last("LIMIT 1"));
        if (previous == null) {
            throw BusinessException.of(409, "error.gl.etax.noPreviousPeriod");
        }
        Map<String, HoiForm> forms = forms(period.getEndDate());
        List<String> filled = rows(period).stream().map(GlEtaxFormRow::getSectionCode).distinct().toList();
        int count = 0;
        for (GlEtaxFormRow old : rows(previous)) {
            HoiForm form = forms.get(old.getFormCode());
            HoiForm.Section section = form == null ? null : form.section(old.getSectionCode());
            if (section == null || filled.contains(old.getSectionCode()) || NOT_COPIED.contains(old.getSectionCode())) {
                continue;
            }
            Map<Integer, String> values = values(old);
            section.columns().stream().filter(c -> perPeriod(section.code(), c))
                    .forEach(c -> values.remove(c.getColumnNo()));
            if (old.getSourceKey() != null && values.isEmpty() && !Integer.valueOf(1).equals(old.getAlwaysList())
                    && old.getRouteSection() == null) {
                continue;
            }
            GlEtaxFormRow row = new GlEtaxFormRow();
            row.setTenantId(period.getTenantId());
            row.setLegalEntityId(period.getLegalEntityId());
            row.setPeriodId(period.getId());
            row.setFormCode(old.getFormCode());
            row.setSectionCode(old.getSectionCode());
            row.setRowKind(old.getRowKind());
            row.setSourceKey(old.getSourceKey());
            row.setValuesJson(json(values));
            row.setAlwaysList(old.getAlwaysList());
            row.setRouteSection(old.getRouteSection());
            row.setCreatedBy(scopeService.currentUserId());
            row.setUpdatedBy(scopeService.currentUserId());
            rowMapper.insert(row);
            count++;
        }
        return count;
    }

    private static boolean perPeriod(String section, EtaxFormColumn c) {
        if ("AMOUNT".equals(c.getDataType())) {
            return !List.of("14-1", "14-2").contains(section);
        }
        // 取引の内容は期ごとに違う。写すと、今の期の帳簿の摘要を前の期の文で隠してしまう
        if (MEMO_COLUMNS.contains(c.getColumnName())) {
            return true;
        }
        return List.of("ERA", "YEAR", "MONTH", "DAY").contains(c.getDataType())
                && !c.getColumnName().startsWith("契約期間");
    }

    // ---- 出力 ----

    /** target は様式ID、または ALL（ZIP）。 */
    @Transactional(rollbackFor = Exception.class)
    public ExportFile export(Long periodId, String target) {
        Prepared p = prepare(period(periodId));
        if (p.statement() == null) {
            throw BusinessException.of(409, "error.gl.etax.notFinalized");
        }
        boolean all = GlEtaxStatementService.TARGET_ALL.equals(target);
        List<Result> targets = p.results().stream().filter(r -> all || r.form().code().equals(target)).toList();
        if (targets.isEmpty()) {
            throw BusinessException.of(400, "error.gl.etax.targetInvalid");
        }
        int issues = targets.stream().mapToInt(r -> r.issues().size()).sum();
        if (issues > 0) {
            throw BusinessException.of(409, "error.gl.etax.hasIssues", issues);
        }
        List<Result> files = targets.stream().filter(Result::hasRows).toList();
        if (files.isEmpty()) {
            throw BusinessException.of(409, "error.gl.etax.noRows");
        }
        ExportFile file = all ? new ExportFile("HOI_ALL.zip", zip(files))
                : new ExportFile(files.get(0).form().fileName(), files.get(0).csv());
        GlEtaxExport row = new GlEtaxExport();
        row.setTenantId(p.period().getTenantId());
        row.setLegalEntityId(p.period().getLegalEntityId());
        row.setPeriodId(p.period().getId());
        row.setStatementId(p.statement().getId());
        row.setExportKind(GlEtaxExport.KIND_DETAIL);
        row.setTargetCode(all ? target : files.get(0).form().code());
        row.setFormatVersion(all ? "ALL" : files.get(0).form().version());
        row.setFileName(file.fileName());
        row.setFileSha256(GlEtaxStatementService.sha256(file.content()));
        row.setFileSize((long) file.content().length);
        row.setExportedBy(scopeService.currentUserId());
        row.setExportedByName(scopeService.currentUserName());
        row.setExportedAt(LocalDateTime.now(clock));
        exportMapper.insert(row);
        return file;
    }

    private static byte[] zip(List<Result> results) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            for (Result r : results) {
                ZipEntry entry = new ZipEntry(r.form().fileName());
                // 同じ中身のZIPが同じSHA-256になるよう、時刻を固定する
                entry.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0));
                zip.putNextEntry(entry);
                zip.write(r.csv());
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /** 全ての様式の、行数・合計・決算書との差・直す所の確認表。 */
    public ExportFile checklist(Long periodId) {
        Prepared p = prepare(period(periodId));
        return new ExportFile("HOI_checklist.pdf", checklistPdf.build(p));
    }

    // ---- 部品 ----

    private GlPeriod period(Long id) {
        GlPeriod period = id == null ? null : periodMapper.selectById(id);
        if (period == null) {
            throw BusinessException.of(404, "error.gl.period.notFound");
        }
        scopeService.assertEntityAccess(period.getTenantId(), period.getLegalEntityId());
        return period;
    }

    /**
     * 期の行をlockする。lockを待つ間にほかの人が足した行を後の読取りで見るため、呼ぶ側は READ COMMITTED で動かす
     * （既定の REPEATABLE READ では、lockの前の読取りの時点の行しか見えず、同じ行を二重に作る）。
     */
    private GlPeriod locked(Long id) {
        GlPeriod period = period(id);
        return periodMapper.selectByIdForUpdate(period.getId(), period.getTenantId());
    }

    private List<GlEtaxFormRow> rows(GlPeriod period) {
        return rowMapper.selectList(new LambdaQueryWrapper<GlEtaxFormRow>()
                .eq(GlEtaxFormRow::getTenantId, period.getTenantId())
                .eq(GlEtaxFormRow::getLegalEntityId, period.getLegalEntityId())
                .eq(GlEtaxFormRow::getPeriodId, period.getId())
                .orderByAsc(GlEtaxFormRow::getId));
    }

    private GlEtaxFormRow own(GlPeriod period, Long rowId) {
        return rows(period).stream().filter(r -> r.getId().equals(rowId)).findFirst()
                .orElseThrow(() -> BusinessException.of(404, "error.gl.etax.rowNotFound"));
    }

    private Input input(GlEtaxFormRow r) {
        return new Input(r.getId(), r.getVersion(), r.getSectionCode(), r.getSourceKey(), values(r),
                Integer.valueOf(1).equals(r.getAlwaysList()), r.getRouteSection());
    }

    private Map<Integer, String> values(GlEtaxFormRow row) {
        try {
            return objectMapper.readValue(row.getValuesJson(), VALUES);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("内訳明細書の行を読めませんでした: id=" + row.getId(), e);
        }
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** MySQL と H2 で違う列名の大文字小文字を吸収する。 */
    private static Object value(Map<String, Object> row, String key) {
        Object v = row.get(key);
        return v != null ? v : row.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(key))
                .map(Map.Entry::getValue).filter(Objects::nonNull).findFirst().orElse(null);
    }
}
