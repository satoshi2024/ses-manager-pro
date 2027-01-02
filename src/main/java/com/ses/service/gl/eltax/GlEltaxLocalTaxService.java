package com.ses.service.gl.eltax;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.MessageUtils;
import com.ses.dto.gl.GlEtaxDtos.LocalTaxOffice;
import com.ses.dto.gl.GlEtaxDtos.LocalTaxView;
import com.ses.dto.form.IssuerSnapshot;
import com.ses.entity.Engineer;
import com.ses.entity.OrganizationUnit;
import com.ses.entity.gl.GlAccount;
import com.ses.entity.gl.GlPeriod;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.OrganizationUnitMapper;
import com.ses.mapper.gl.GlAccountMapper;
import com.ses.mapper.gl.GlBookMapper;
import com.ses.mapper.gl.GlPeriodMapper;
import com.ses.service.IssuerProfileService;
import com.ses.service.gl.GlScopeService;
import com.ses.service.gl.etax.GlEtaxStatementService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 法人住民税・事業税の申告書へ写すための入力用一覧（AC-16 #1580、段7）。
 *
 * <p>eLTAXへは送信しない。所得金額・税額は別表から人が写すため空欄（null）で返す。
 * 各項目の出所は次のとおりで、取れない項目は推測で埋めず null と注記で返す。</p>
 * <ul>
 *   <li>会社名・住所: 発行者情報（{@link IssuerProfileService#resolve}。有効期間内の
 *       プロフィールを優先し、無ければ legacy 設定へ落とす）。無ければ組織マスタの名称。</li>
 *   <li>法人番号: 発行者情報の適格請求書登録番号（T+13桁）から T を除いた13桁。
 *       法人の登録番号は T+法人番号である前提のため、注記で明示し税理士確認の対象とする。</li>
 *   <li>事業年度・月数: 会計期間（{@code t_gl_period}）。事業年度の月数は法人事業税の数え方
 *       （暦に従い、1か月に満たない端数は切り上げ）。事業所の保有月数は法人住民税均等割の
 *       数え方（地方税法52条3項・312条4項。端数は切り捨て、全部で1か月に満たないときは1か月）。
 *       同じ期間でも両者は1か月ずれることがある（例: 11月10日設立・3月31日決算は
 *       事業年度5か月、均等割の保有月数4か月）。分割基準の存在月数（切り上げ）とは別物。</li>
 *   <li>資本金・資本金等: 期末時点の確定仕訳残高（試算表と同じ集計）。資本金は科目コード3110
 *       （または名称「資本金」）、資本金等は資本金＋資本準備金（3120）＋その他資本剰余金。
 *       仕訳が無い科目は null（0円と区別する）。</li>
 *   <li>期末従業者数: 要員台帳で期末日に在籍する自社雇用者（雇用形態 BP を除く）。
 *       台帳に入社日が無いため登録日（created_at）を入社日の代わりに使い、退社日が期末日より後の人を数える。
 *       役員・事務職など要員台帳に無い人は含まれないため注記で明示する。</li>
 *   <li>事業所: 発行者情報の所在地を主たる事業所とし、組織マスタの支店・営業所・事業所も並べる。
 *       組織マスタに本社があるときは発行者行を重ねず、本社の住所を発行者住所で補う。
 *       組織画面では支店などを登録できないため、その旨を注記する。
 *       組織マスタに住所が無い事業所は住所 null。保有月数は有効期間と事業年度の重なり（不明は事業年度の月数）。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class GlEltaxLocalTaxService {

    /** 資本金等の額に含める科目（コード→必須か）。名称でも引く。 */
    private static final Set<String> OFFICE_TYPES = Set.of("本社", "支店", "営業所", "事業所", "事務所");

    private final GlScopeService scopeService;
    private final GlPeriodMapper periodMapper;
    private final GlAccountMapper accountMapper;
    private final GlBookMapper bookMapper;
    private final IssuerProfileService issuerProfileService;
    private final OrganizationUnitMapper organizationUnitMapper;
    private final EngineerMapper engineerMapper;
    private final GlEltaxLocalTaxPdf pdf;

    public LocalTaxView localTax(Long legalEntityId, Long periodId) {
        String tenantId = scopeService.requireTenantId();
        if (periodId == null) {
            throw BusinessException.of(400, "error.gl.eltax.periodRequired");
        }
        GlPeriod period = periodMapper.selectById(periodId);
        if (period == null || !tenantId.equals(period.getTenantId())) {
            throw BusinessException.of(404, "error.gl.period.notFound");
        }
        Long entityId = scopeService.requireLegalEntityAccess(
                legalEntityId == null ? period.getLegalEntityId() : legalEntityId);
        if (!entityId.equals(period.getLegalEntityId())) {
            throw BusinessException.of(403, "LEGAL_ENTITY_MISMATCH");
        }
        List<String> notes = new ArrayList<>();
        // 有効期間外のプロフィールを使わず、legacy設定への落とし方も
        // 帳票と同じ解決（IssuerProfileService.resolve）にそろえる。
        IssuerSnapshot profile = issuerProfileService.resolve(entityId, null);
        // 組織マスタの tenant_id は旧来の BIGINT 列で会計の tenant 文字列とは別物のため条件にしない。
        // 法人スコープは requireLegalEntityAccess で確かめた法人IDで絞る。
        List<OrganizationUnit> units = organizationUnitMapper.selectList(
                new LambdaQueryWrapper<OrganizationUnit>()
                        .eq(OrganizationUnit::getLegalEntityId, entityId)
                        .orderByAsc(OrganizationUnit::getId));
        if (units == null) {
            units = List.of();
        }

        String companyName = profile != null && profile.legalName() != null
                && !profile.legalName().isBlank() ? profile.legalName().strip()
                : units.stream().map(OrganizationUnit::getName).filter(n -> n != null && !n.isBlank())
                        .findFirst().orElse(null);
        if (companyName == null) {
            notes.add(note("companyNameMissing"));
        } else if (profile == null || profile.legalName() == null || profile.legalName().isBlank()) {
            notes.add(note("companyNameFromOrganization"));
        }

        String corporateNumber = corporateNumber(profile, notes);
        int months = monthsCeil(period.getStartDate(), period.getEndDate());
        BigDecimal[] capital = capital(tenantId, entityId, period, notes);
        long employees = employeeCount(tenantId, entityId, period.getEndDate(), notes);
        notes.add(note("employeeDefinition"));
        List<LocalTaxOffice> offices = offices(profile, companyName, units, period, notes);
        notes.add(note("monthsDefinition"));
        notes.add(note("incomeAndTaxBlank"));

        return new LocalTaxView(entityId, companyName, corporateNumber, period.getStartDate(),
                period.getEndDate(), months, capital[0], capital[1], employees, offices, null, null,
                List.copyOf(notes));
    }

    /** 同じ内容のPDF。所得金額・税額は空欄のまま出す。 */
    public GlEtaxStatementService.ExportFile localTaxPdf(Long legalEntityId, Long periodId) {
        LocalTaxView view = localTax(legalEntityId, periodId);
        return new GlEtaxStatementService.ExportFile(
                "local-tax-" + view.periodStart() + "_" + view.periodEnd() + ".pdf", pdf.build(view));
    }

    private String corporateNumber(IssuerSnapshot profile, List<String> notes) {
        String reg = profile == null ? null : profile.registrationNumber();
        if (reg != null && reg.strip().matches("T\\d{13}")) {
            notes.add(note("corporateNumberFromRegistration"));
            return reg.strip().substring(1);
        }
        notes.add(note("corporateNumberMissing"));
        return null;
    }

    /** [資本金, 資本金等]。仕訳の無い科目は null。 */
    private BigDecimal[] capital(String tenantId, Long entityId, GlPeriod period, List<String> notes) {
        List<GlAccount> accounts = accountMapper.selectList(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId));
        Map<Long, BigDecimal> balances = new java.util.HashMap<>();
        for (Map<String, Object> row : bookMapper.aggregateTrialBalance(tenantId, entityId,
                period.getStartDate(), period.getEndDate(), true)) {
            long accountId = ((Number) col(row, "accountId")).longValue();
            BigDecimal debit = amount(col(row, "priorDebit")).add(amount(col(row, "periodDebit")));
            BigDecimal credit = amount(col(row, "priorCredit")).add(amount(col(row, "periodCredit")));
            balances.put(accountId, credit.subtract(debit));
        }
        BigDecimal capital = balanceOf(accounts, balances, "3110", "資本金");
        BigDecimal reserve = balanceOf(accounts, balances, "3120", "資本準備金");
        BigDecimal otherSurplus = balanceOf(accounts, balances, null, "その他資本剰余金");
        if (capital == null) {
            notes.add(note("capitalMissing"));
            return new BigDecimal[]{null, null};
        }
        BigDecimal capitalEtc = capital
                .add(reserve == null ? BigDecimal.ZERO : reserve)
                .add(otherSurplus == null ? BigDecimal.ZERO : otherSurplus);
        notes.add(note("capitalEtcDefinition"));
        if (reserve == null || otherSurplus == null) {
            // 科目が無い・仕訳が無い構成要素を黙って0円にしない。
            notes.add(note("capitalComponentMissing"));
        }
        return new BigDecimal[]{capital, capitalEtc};
    }

    /**
     * コードが合う科目を先に探し、無ければ名称で探す（名称だけ合う別科目を先に拾わない）。
     * 同じコード（無ければ同じ名称）の科目が複数あれば残高を合算する。
     * 該当科目に仕訳残高が1つも無ければ null（0円と区別する）。
     */
    static BigDecimal balanceOf(List<GlAccount> accounts, Map<Long, BigDecimal> balances,
                                String code, String name) {
        if (accounts == null) {
            return null;
        }
        List<GlAccount> matched = code == null ? List.of()
                : accounts.stream().filter(a -> code.equals(a.getCode())).toList();
        if (matched.isEmpty()) {
            matched = accounts.stream().filter(a -> name.equals(a.getName())).toList();
        }
        BigDecimal total = null;
        for (GlAccount a : matched) {
            BigDecimal balance = balances.get(a.getId());
            if (balance != null) {
                total = total == null ? balance : total.add(balance);
            }
        }
        return total;
    }

    private long employeeCount(String tenantId, Long entityId, LocalDate periodEnd,
                               List<String> notes) {
        List<Engineer> engineers = engineerMapper.selectList(new LambdaQueryWrapper<Engineer>()
                .eq(Engineer::getTenantId, tenantId)
                .eq(Engineer::getLegalEntityId, entityId)
                .apply(com.ses.common.constant.StatusConstants.ENGINEER_NOT_INTERNAL_SQL));
        if (engineers == null) {
            return 0;
        }
        List<Engineer> counted = engineers.stream()
                .filter(e -> !"BP".equals(e.getEmploymentType()))
                .filter(e -> e.getCreatedAt() == null || !e.getCreatedAt().toLocalDate().isAfter(periodEnd))
                .filter(e -> e.getResignedAt() == null || e.getResignedAt().isAfter(periodEnd))
                .toList();
        // 雇用形態が空の人はBPと断定できないため数え、登録日が無い人は
        // 期末以前から在籍していたものとして数える。どちらも黙って数えず注記する。
        if (counted.stream().anyMatch(e -> e.getEmploymentType() == null
                || e.getEmploymentType().isBlank() || e.getCreatedAt() == null)) {
            notes.add(note("employeeUnknownIncluded"));
        }
        return counted.size();
    }

    private List<LocalTaxOffice> offices(IssuerSnapshot profile, String companyName,
                                         List<OrganizationUnit> units, GlPeriod period,
                                         List<String> notes) {
        List<LocalTaxOffice> offices = new ArrayList<>();
        String issuerAddress = profile == null ? null : joinAddress(profile);
        // 組織マスタに本社（事業年度と重なるもの）があるときは、それが主たる
        // 事業所そのものなので、発行者行を別に足して二重に数えない。
        // 本社に住所が無い（組織マスタに住所列が無い）ため、発行者住所で補う。
        boolean hasHeadOffice = units.stream().anyMatch(unit -> isOfficeType(unit, "本社")
                && overlaps(unit, period));
        if (!hasHeadOffice && profile != null
                && (profile.addressLine1() != null || profile.legalName() != null)) {
            // 主たる事業所の保有月数は、事業年度の月数（切り上げ）ではなく
            // 均等割の数え方（切り捨て）で事業年度の期間から出す。
            offices.add(new LocalTaxOffice(companyName, issuerAddress,
                    monthsFloor(period.getStartDate(), period.getEndDate())));
            notes.add(note("officeMonthsAssumed"));
            if (issuerAddress == null) {
                notes.add(note("officeAddressMissing", companyName));
            }
        }
        boolean headOfficeAddressUsed = false;
        // 主たる事業所（本社）を先頭に出す（組織マスタの登録順に引きずられない）。
        List<OrganizationUnit> ordered = new ArrayList<>(units);
        ordered.sort(java.util.Comparator.comparing(unit -> !isOfficeType(unit, "本社")));
        for (OrganizationUnit unit : ordered) {
            if (unit.getType() == null || !OFFICE_TYPES.contains(unit.getType().strip())) {
                continue;
            }
            LocalDate from = unit.getValidFrom() == null ? period.getStartDate()
                    : max(unit.getValidFrom(), period.getStartDate());
            LocalDate to = unit.getValidTo() == null ? period.getEndDate()
                    : min(unit.getValidTo(), period.getEndDate());
            if (to.isBefore(from)) {
                continue;
            }
            String address = null;
            if (isOfficeType(unit, "本社") && !headOfficeAddressUsed) {
                address = issuerAddress;
                headOfficeAddressUsed = true;
                if (unit.getValidFrom() == null && unit.getValidTo() == null) {
                    notes.add(note("officeMonthsAssumed"));
                }
            }
            offices.add(new LocalTaxOffice(unit.getName(), address, monthsFloor(from, to)));
            if (address == null) {
                notes.add(note("officeAddressMissing", unit.getName()));
            }
        }
        if (offices.isEmpty()) {
            notes.add(note("officeMissing"));
        }
        // 組織画面の種別は事業部・部・課・チームだけで、支店・営業所などの
        // 事業所を登録できない。主たる事業所以外が漏れうることを明示する。
        notes.add(note("branchOfficeNotRegistrable"));
        return List.copyOf(offices);
    }

    private static boolean isOfficeType(OrganizationUnit unit, String type) {
        return unit.getType() != null && type.equals(unit.getType().strip());
    }

    private static boolean overlaps(OrganizationUnit unit, GlPeriod period) {
        LocalDate from = unit.getValidFrom() == null ? period.getStartDate()
                : max(unit.getValidFrom(), period.getStartDate());
        LocalDate to = unit.getValidTo() == null ? period.getEndDate()
                : min(unit.getValidTo(), period.getEndDate());
        return !to.isBefore(from);
    }

    private static String joinAddress(IssuerSnapshot profile) {
        List<String> parts = new ArrayList<>();
        if (profile.postalCode() != null && !profile.postalCode().isBlank()) {
            parts.add("〒" + profile.postalCode().strip());
        }
        if (profile.addressLine1() != null && !profile.addressLine1().isBlank()) {
            parts.add(profile.addressLine1().strip());
        }
        if (profile.addressLine2() != null && !profile.addressLine2().isBlank()) {
            parts.add(profile.addressLine2().strip());
        }
        return parts.isEmpty() ? null : String.join(" ", parts);
    }

    /**
     * 開始日から終了日（両端含む）の月数。法人事業税の事業年度の月数用で、
     * 暦に従い（起算日の応当日の前日に満了し、応当日が無い月はその月末日に満了）、
     * 1か月に満たない端数は切り上げる。
     *
     * <p>月末始期でも月末から月末が常にちょうどとは限らない。応当日が存在する月は
     * その前日に満了するため、例えば1月31日〜3月31日は2か月の満了（3月30日）を
     * 1日過ぎて3か月、8月31日〜翌3月31日は8か月になる。ちょうど diff か月なのは、
     * 応当日が終了月に無く月末日に満了する場合だけ（例: 1月31日〜2月28日、
     * 8月31日〜翌2月28日、2月29日〜翌2月28日はいずれも端数なし）。
     * 減価償却の {@code GlDepreciationCalculator.countCalendarMonths} とは数え方が
     * 違う（8月31日〜翌2月28日はあちらでは7か月）ため流用しない。</p>
     */
    static int monthsCeil(LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from)) {
            return 0;
        }
        int diff = (to.getYear() - from.getYear()) * 12 + to.getMonthValue() - from.getMonthValue();
        LocalDate anniversary = from.plusMonths(diff);
        if (anniversary.isAfter(to)) {
            return Math.max(diff, 1);
        }
        // plusMonths が月末へ丸めて応当日が終了日に一致し、かつ起算日の日が
        // 終了月の日数を超える（応当日が無い）ときだけ、月末日にちょうど満了する。
        if (anniversary.equals(to) && from.getDayOfMonth() > to.lengthOfMonth()) {
            return Math.max(diff, 1);
        }
        return diff + 1;
    }

    /**
     * 事業所を有していた月数。法人住民税均等割の数え方（地方税法52条3項・312条4項）で、
     * 1か月に満たない端数は切り捨て、全部で1か月に満たないときは1か月とする。
     */
    static int monthsFloor(LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from)) {
            return 0;
        }
        Period p = Period.between(from, to.plusDays(1));
        return Math.max(p.getYears() * 12 + p.getMonths(), 1);
    }

    private static LocalDate max(LocalDate a, LocalDate b) {
        return a.isAfter(b) ? a : b;
    }

    private static LocalDate min(LocalDate a, LocalDate b) {
        return a.isBefore(b) ? a : b;
    }

    /** 集計行の列名はDBにより大文字になるため、大小文字を区別せずに引く。 */
    private static Object col(Map<String, Object> row, String key) {
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static BigDecimal amount(Object value) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        return value instanceof BigDecimal bd ? bd : new BigDecimal(value.toString());
    }

    private static String note(String key, Object... args) {
        // 事業所名などが null のとき、注記へ字面の "null" を出さない。
        Object[] safe = args == null ? new Object[0]
                : java.util.Arrays.stream(args).map(a -> a == null ? "" : a).toArray();
        return MessageUtils.getMessage("gl.eltax.note." + key, safe);
    }
}
