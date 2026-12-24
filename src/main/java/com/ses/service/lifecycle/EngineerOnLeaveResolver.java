package com.ses.service.lifecycle;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.entity.LifecycleCase;
import com.ses.mapper.LifecycleCaseMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 休職中の要員判定（#1160）。
 *
 * <p>休職（LEAVE）案件が完了し、その後に復職（REINSTATEMENT）・入社（JOIN）・
 * 退社（RESIGNATION）の完了が無い要員を「休職中」とする。基準日（anchorDate）が
 * 将来の案件はまだ効力を生じない。提案・契約の候補除外と要員一覧の表示が共有する。</p>
 */
@Component
@RequiredArgsConstructor
public class EngineerOnLeaveResolver {

    private static final List<String> STATE_TYPES =
            List.of("LEAVE", "REINSTATEMENT", "JOIN", "RESIGNATION");

    private final LifecycleCaseMapper lifecycleCaseMapper;

    /** 指定要員のうち現在休職中のID集合。tenant・IDが無ければ空。 */
    public Set<Long> onLeaveEngineerIds(String tenantId, Collection<Long> engineerIds) {
        Set<Long> result = new HashSet<>();
        if (tenantId == null || tenantId.isBlank() || engineerIds == null || engineerIds.isEmpty()) {
            return result;
        }
        List<Long> ids = engineerIds.stream().filter(id -> id != null).distinct().toList();
        if (ids.isEmpty()) {
            return result;
        }
        List<LifecycleCase> cases = lifecycleCaseMapper.selectList(
                new LambdaQueryWrapper<LifecycleCase>()
                        .eq(LifecycleCase::getTenantId, tenantId)
                        .in(LifecycleCase::getEngineerId, ids)
                        .in(LifecycleCase::getLifecycleType, STATE_TYPES)
                        .eq(LifecycleCase::getStatus, "COMPLETED")
                        .le(LifecycleCase::getAnchorDate, LocalDate.now())
                        .orderByAsc(LifecycleCase::getAnchorDate)
                        .orderByAsc(LifecycleCase::getId));
        // 基準日順に上書きし、最後の確定状態だけを残す。
        java.util.Map<Long, String> latestType = new java.util.HashMap<>();
        for (LifecycleCase lifecycleCase : cases) {
            if (lifecycleCase.getEngineerId() != null) {
                latestType.put(lifecycleCase.getEngineerId(), lifecycleCase.getLifecycleType());
            }
        }
        latestType.forEach((engineerId, type) -> {
            if ("LEAVE".equals(type)) {
                result.add(engineerId);
            }
        });
        return result;
    }

    public boolean isOnLeave(String tenantId, Long engineerId) {
        return engineerId != null && onLeaveEngineerIds(tenantId, List.of(engineerId)).contains(engineerId);
    }
}
