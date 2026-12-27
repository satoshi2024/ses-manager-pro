package com.ses.service.compliance;

import com.ses.service.SystemConfigService;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

/**
 * 抵触日算定（#1025 HK-06）。
 * 上限は個人単位（組織単位）・事業所単位とも既定36か月。抵触日は「働けなくなる最初の日」
 * ＝起点開始日＋上限月数。クーリングは月単位で、前の派遣の終了日の翌日＋設定月数
 * （既定3か月）より後に次が始まるときだけ数え直す
 * （例: 終了2027-03-31 → 再開2027-07-01は続き、2027-07-02は数え直し）。
 * 個人単位は同じ要員×同じ就業事業所×同じ組織単位（workplace_unit_id）。
 * 未登録の古い契約だけ同じ事業所の中で名前を比べ、別顧客の同名組織単位はつなげない。
 * 事業所単位の参考値は同じ事業所へ出した全要員の派遣で数える（派遣先の通知があればそちらが正）。
 * 数えるのは contract_type=派遣だけ。解約は実終了日まで、開始前解約は除く。
 * 準備中は先の警告のため数える。終了日が無い契約がある間はつながりが切れない。
 * 上限・クーリングは m_system_config 値（既定36・36・3）。既存値は migration で書き換えない。
 */
@Component
public class LimitationDateCalculator {

    /** クーリング期間（月）のconfig key。旧 compliance.cooling-period-days は読まない。 */
    public static final String CONFIG_COOLING_MONTHS = "compliance.cooling-period-months";
    /** 事業所単位の派遣可能期間上限（月）。 */
    public static final String CONFIG_WORKPLACE_LIMIT_MONTHS = "compliance.limitation.workplace-months";
    /** 個人単位（組織単位）の派遣可能期間上限（月）。 */
    public static final String CONFIG_ORGANIZATION_LIMIT_MONTHS = "compliance.limitation.organization-months";
    /** 上限の既定月数（個人・事業所とも36か月）。 */
    public static final int DEFAULT_LIMIT_MONTHS = 36;
    /** クーリングの既定月数。 */
    public static final int DEFAULT_COOLING_MONTHS = 3;

    private final SystemConfigService systemConfigService;

    public LimitationDateCalculator(SystemConfigService systemConfigService) {
        this.systemConfigService = systemConfigService;
    }

    /**
     * 契約chainの1契約分。start/endは派遣期間（profile優先、無ければ契約期間。解約は実終了日）。
     * organizationUnitは組織単位の名前（登録済みは m_workplace_unit.name、
     * 未登録の古い契約は就業事業所の旧 organization_unit）。
     */
    public record ChainContract(Long contractId, Long engineerId, String contractType, String status,
                                LocalDate start, LocalDate end,
                                Long customerId, Long workplaceId, Long workplaceUnitId,
                                String organizationUnit) {
        /** 旧呼び出し互換（派遣・稼動中として扱う）。 */
        public ChainContract(Long contractId, LocalDate start, LocalDate end,
                             Long customerId, Long workplaceId, String organizationUnit) {
            this(contractId, null, "派遣", "稼動中", start, end, customerId, workplaceId, null, organizationUnit);
        }
    }

    /** 算定結果。算定不能はnull。 */
    public record LimitationDates(LocalDate workplaceDate, LocalDate organizationDate) {
    }

    /** chainの算定結果と理由（起点の契約・日付・数えた契約）。 */
    public record ChainResult(LocalDate date, Long originContractId, LocalDate originStart,
                              List<Long> countedContractIds, List<ChainContract> countedContracts) {
        static ChainResult empty() {
            return new ChainResult(null, null, null, List.of(), List.of());
        }
    }

    /** 個人単位（組織単位）の抵触日。 */
    public ChainResult personalChain(ChainContract target, List<ChainContract> allContracts) {
        if (target == null || target.start() == null || target.workplaceId() == null
                || (target.workplaceUnitId() == null && isBlank(target.organizationUnit()))) {
            return ChainResult.empty();
        }
        List<ChainContract> chain = buildChain(target, c -> samePersonalScope(target, c), allContracts);
        return toResult(chain, configInt(CONFIG_ORGANIZATION_LIMIT_MONTHS, DEFAULT_LIMIT_MONTHS));
    }

    /** 事業所単位の参考値（全要員）。通知がある場合は呼び出し側が通知の日付を使う。 */
    public ChainResult workplaceReferenceChain(ChainContract target, List<ChainContract> allContracts) {
        if (target == null || target.start() == null || target.workplaceId() == null) {
            return ChainResult.empty();
        }
        List<ChainContract> chain = buildChain(target,
                c -> target.workplaceId().equals(c.workplaceId()), allContracts);
        return toResult(chain, configInt(CONFIG_WORKPLACE_LIMIT_MONTHS, DEFAULT_LIMIT_MONTHS));
    }

    /** 旧API互換。組織単位は同じ事業所の中でだけ名前を比べる。 */
    public LimitationDates compute(LocalDate contractStart, Long workplaceId, String organizationUnit,
                                   List<ChainContract> allContracts) {
        if (contractStart == null) {
            return new LimitationDates(null, null);
        }
        ChainContract target = allContracts == null ? null : allContracts.stream()
                .filter(c -> contractStart.equals(c.start())
                        && (workplaceId == null || workplaceId.equals(c.workplaceId())))
                .findFirst().orElse(null);
        if (target == null) {
            target = new ChainContract(null, null, "派遣", "稼動中", contractStart, null,
                    null, workplaceId, null, organizationUnit);
        } else if (!isBlank(organizationUnit) && target.workplaceUnitId() == null) {
            target = new ChainContract(target.contractId(), target.engineerId(), target.contractType(),
                    target.status(), target.start(), target.end(), target.customerId(),
                    target.workplaceId(), null, organizationUnit);
        }
        LocalDate workplaceDate = workplaceId == null ? null
                : workplaceReferenceChain(target, allContracts).date();
        LocalDate organizationDate = isBlank(organizationUnit) && target.workplaceUnitId() == null ? null
                : personalChain(target, allContracts).date();
        return new LimitationDates(workplaceDate, organizationDate);
    }

    /** 数える契約か。派遣のみ。開始前解約（実終了日が開始日より前）は除く。 */
    public static boolean isCountable(ChainContract contract) {
        if (contract == null || contract.start() == null || !"派遣".equals(contract.contractType())) {
            return false;
        }
        return contract.end() == null || !contract.end().isBefore(contract.start());
    }

    /** 個人単位で同じ組織単位の契約か。事業報告の「同じ職場」でも使う（#1521）。 */
    public static boolean samePersonalScope(ChainContract target, ChainContract candidate) {
        if (target.engineerId() != null && candidate.engineerId() != null
                && !target.engineerId().equals(candidate.engineerId())) {
            return false;
        }
        if (!target.workplaceId().equals(candidate.workplaceId())) {
            return false;
        }
        if (target.workplaceUnitId() != null && candidate.workplaceUnitId() != null) {
            return target.workplaceUnitId().equals(candidate.workplaceUnitId());
        }
        // どちらかが未登録の古い契約: 同じ事業所の中でだけ名前を比べる。
        return !isBlank(target.organizationUnit())
                && target.organizationUnit().trim().equals(
                        candidate.organizationUnit() == null ? null : candidate.organizationUnit().trim());
    }

    /**
     * 対象契約が属するchainを返す。前chainの実効終了日の翌日＋クーリング月数より後に
     * 次が始まるときだけ数え直す。終了日が無い契約がある間はつながりが切れない。
     */
    List<ChainContract> buildChain(ChainContract target, Predicate<ChainContract> sameScope,
                                   List<ChainContract> allContracts) {
        if (allContracts == null || allContracts.isEmpty()) {
            return null;
        }
        List<ChainContract> scoped = allContracts.stream()
                .filter(LimitationDateCalculator::isCountable)
                .filter(sameScope)
                .sorted(Comparator.comparing(ChainContract::start)
                        .thenComparing(c -> c.contractId() == null ? Long.MAX_VALUE : c.contractId()))
                .toList();
        if (scoped.isEmpty()) {
            return null;
        }
        int coolingMonths = Math.max(0, configInt(CONFIG_COOLING_MONTHS, DEFAULT_COOLING_MONTHS));
        List<List<ChainContract>> chains = new ArrayList<>();
        List<ChainContract> current = new ArrayList<>();
        LocalDate chainEffectiveEnd = null;
        boolean openEnded = false;
        for (ChainContract c : scoped) {
            boolean joins;
            if (current.isEmpty() || openEnded || chainEffectiveEnd == null) {
                joins = true;
            } else {
                LocalDate coolingUntil = chainEffectiveEnd.plusDays(1).plusMonths(coolingMonths);
                joins = !c.start().isAfter(coolingUntil);
            }
            if (!joins) {
                chains.add(current);
                current = new ArrayList<>();
                chainEffectiveEnd = null;
                openEnded = false;
            }
            current.add(c);
            if (c.end() == null) {
                openEnded = true;
            } else if (!openEnded && (chainEffectiveEnd == null || c.end().isAfter(chainEffectiveEnd))) {
                chainEffectiveEnd = c.end();
            }
        }
        if (!current.isEmpty()) {
            chains.add(current);
        }
        // 1契約が対象外の期間で分かれているとき（#1518）は、対象の区間そのものを含むつながりを先に選ぶ。
        for (List<ChainContract> chain : chains) {
            if (target.contractId() != null && chain.contains(target)) {
                return chain;
            }
        }
        for (List<ChainContract> chain : chains) {
            if (target.contractId() != null
                    && chain.stream().anyMatch(c -> target.contractId().equals(c.contractId()))) {
                return chain;
            }
        }
        for (List<ChainContract> chain : chains) {
            if (chain.stream().anyMatch(c -> c.start().equals(target.start()))) {
                return chain;
            }
        }
        for (List<ChainContract> chain : chains) {
            boolean covers = chain.stream().anyMatch(c -> !c.start().isAfter(target.start())
                    && (c.end() == null || !c.end().isBefore(target.start())));
            if (covers) {
                return chain;
            }
        }
        return null;
    }

    private ChainResult toResult(List<ChainContract> chain, int limitMonths) {
        if (chain == null || chain.isEmpty() || limitMonths <= 0) {
            return ChainResult.empty();
        }
        ChainContract origin = chain.get(0);
        return new ChainResult(origin.start().plusMonths(limitMonths), origin.contractId(), origin.start(),
                chain.stream().map(ChainContract::contractId).distinct().toList(), List.copyOf(chain));
    }

    private int configInt(String key, int defaultValue) {
        return systemConfigService.getInt(key, defaultValue);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
