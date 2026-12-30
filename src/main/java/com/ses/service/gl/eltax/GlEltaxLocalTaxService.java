package com.ses.service.gl.eltax;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.MessageUtils;
import com.ses.dto.gl.GlEtaxDtos.LocalTaxOffice;
import com.ses.dto.gl.GlEtaxDtos.LocalTaxView;
import com.ses.entity.Engineer;
import com.ses.entity.IssuerProfile;
import com.ses.entity.OrganizationUnit;
import com.ses.entity.gl.GlAccount;
import com.ses.entity.gl.GlPeriod;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.IssuerProfileMapper;
import com.ses.mapper.OrganizationUnitMapper;
import com.ses.mapper.gl.GlAccountMapper;
import com.ses.mapper.gl.GlBookMapper;
import com.ses.mapper.gl.GlPeriodMapper;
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
 *   <li>会社名・住所: 発行者情報（{@code t_issuer_profile.legal_name} ほか）。無ければ組織マスタの名称。</li>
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
 *   <li>事業所: 発行者情報の所在地を主たる事業所とし、組織マスタの支店・営業所・事業所・本社も並べる。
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
    private final IssuerProfileMapper issuerProfileMapper;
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
        IssuerProfile profile = issuerProfileMapper.selectOne(new LambdaQueryWrapper<IssuerProfile>()
                .eq(IssuerProfile::getLegalEntityId, entityId).last("LIMIT 1"));
        // 組織マスタの tenant_id は旧来の BIGINT 列で会計の tenant 文字列とは別物のため条件にしない。
        // 法人スコープは requireLegalEntityAccess で確かめた法人IDで絞る。
        List<OrganizationUnit> units = organizationUnitMapper.selectList(
                new LambdaQueryWrapper<OrganizationUnit>()
                        .eq(OrganizationUnit::getLegalEntityId, entityId)
                        .orderByAsc(OrganizationUnit::getId));
        if (units == null) {
            units = List.of();
        }

        String companyName = profile != null && profile.getLegalName() != null
                && !profile.getLegalName().isBlank() ? profile.getLegalName().strip()
                : units.stream().map(OrganizationUnit::getName).filter(n -> n != null && !n.isBlank())
                        .findFirst().orElse(null);
        if (companyName == null) {
            notes.add(note("companyNameMissing"));
        } else if (profile == null || profile.getLegalName() == null || profile.getLegalName().isBlank()) {
            notes.add(note("companyNameFromOrganization"));
        }

        String corporateNumber = corporateNumber(profile, notes);
        int months = monthsCeil(period.getStartDate(), period.getEndDate());
        BigDecimal[] capital = capital(tenantId, entityId, period, notes);
        long employees = employeeCount(tenantId, entityId, period.getEndDate());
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

    private String corporateNumber(IssuerProfile profile, List<String> notes) {
        String reg = profile == null ? null : profile.getRegistrationNumber();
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
        return new BigDecimal[]{capital, capitalEtc};
    }

    /** コードが合う科目を先に探し、無ければ名称で探す（名称だけ合う別科目を先に拾わない）。 */
    static BigDecimal balanceOf(List<GlAccount> accounts, Map<Long, BigDecimal> balances,
                                String code, String name) {
        if (accounts == null) {
            return null;
        }
        if (code != null) {
            for (GlAccount a : accounts) {
                if (code.equals(a.getCode())) {
                    return balances.get(a.getId());
                }
            }
        }
        for (GlAccount a : accounts) {
            if (name.equals(a.getName())) {
                return balances.get(a.getId());
            }
        }
        return null;
    }

    private long employeeCount(String tenantId, Long entityId, LocalDate periodEnd) {
        List<Engineer> engineers = engineerMapper.selectList(new LambdaQueryWrapper<Engineer>()
                .eq(Engineer::getTenantId, tenantId)
                .eq(Engineer::getLegalEntityId, entityId));
        if (engineers == null) {
            return 0;
        }
        return engineers.stream()
                .filter(e -> !"BP".equals(e.getEmploymentType()))
                .filter(e -> e.getCreatedAt() == null || !e.getCreatedAt().toLocalDate().isAfter(periodEnd))
                .filter(e -> e.getResignedAt() == null || e.getResignedAt().isAfter(periodEnd))
                .count();
    }

    private List<LocalTaxOffice> offices(IssuerProfile profile, String companyName,
                                         List<OrganizationUnit> units, GlPeriod period,
                                         List<String> notes) {
        List<LocalTaxOffice> offices = new ArrayList<>();
        if (profile != null && (profile.getAddressLine1() != null || profile.getLegalName() != null)) {
            String address = joinAddress(profile);
            // 主たる事業所の保有月数は、事業年度の月数（切り上げ）ではなく
            // 均等割の数え方（切り捨て）で事業年度の期間から出す。
            offices.add(new LocalTaxOffice(companyName, address,
                    monthsFloor(period.getStartDate(), period.getEndDate())));
            notes.add(note("officeMonthsAssumed"));
            if (address == null) {
                notes.add(note("officeAddressMissing", companyName));
            }
        }
        for (OrganizationUnit unit : units) {
            if (unit.getType() == null || !OFFICE_TYPES.contains(unit.getType().strip())) {
                continue;
            }
            if (companyName != null && companyName.equals(unit.getName()) && !offices.isEmpty()) {
                continue;
            }
            LocalDate from = unit.getValidFrom() == null ? period.getStartDate()
                    : max(unit.getValidFrom(), period.getStartDate());
            LocalDate to = unit.getValidTo() == null ? period.getEndDate()
                    : min(unit.getValidTo(), period.getEndDate());
            if (to.isBefore(from)) {
                continue;
            }
            offices.add(new LocalTaxOffice(unit.getName(), null, monthsFloor(from, to)));
            notes.add(note("officeAddressMissing", unit.getName()));
        }
        if (offices.isEmpty()) {
            notes.add(note("officeMissing"));
        }
        return List.copyOf(offices);
    }

    private static String joinAddress(IssuerProfile profile) {
        List<String> parts = new ArrayList<>();
        if (profile.getPostalCode() != null && !profile.getPostalCode().isBlank()) {
            parts.add("〒" + profile.getPostalCode().strip());
        }
        if (profile.getAddressLine1() != null && !profile.getAddressLine1().isBlank()) {
            parts.add(profile.getAddressLine1().strip());
        }
        if (profile.getAddressLine2() != null && !profile.getAddressLine2().isBlank()) {
            parts.add(profile.getAddressLine2().strip());
        }
        return parts.isEmpty() ? null : String.join(" ", parts);
    }

    /**
     * 開始日から終了日（両端含む）の月数。法人事業税の事業年度の月数用で、
     * 1か月に満たない端数は切り上げる。
     */
    static int monthsCeil(LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from)) {
            return 0;
        }
        Period p = Period.between(from, to.plusDays(1));
        int months = p.getYears() * 12 + p.getMonths();
        return p.getDays() > 0 ? months + 1 : Math.max(months, 1);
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
        return MessageUtils.getMessage("gl.eltax.note." + key, args);
    }
}
