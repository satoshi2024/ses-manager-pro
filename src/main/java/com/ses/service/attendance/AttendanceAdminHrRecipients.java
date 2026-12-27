package com.ses.service.attendance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 勤怠に関するお知らせ（客先工数差異・時間外コンプライアンス・外部勤怠更新拒否）の
 * 管理者・HR 宛先解決（#1534 RT-1508-02）。
 *
 * <p>画面の判定と同じく、HR には対象月の勤怠行の法人IDが所属法人に含まれるときだけ届ける
 * （勤怠行の法人が空のときは HR に届けない）。管理者はこれまでどおり全員に届ける。
 * 定期処理・非同期処理から呼ばれるため、ログイン中の利用者は参照しない。</p>
 *
 * <p>1 か月ぶんにつき 1 インスタンスを作り、HR 1 人ごとの所属法人はキャッシュして
 * 要員ごとに繰り返さない。</p>
 */
public final class AttendanceAdminHrRecipients {

    private final List<SysUser> candidates;
    private final AttendanceScopeResolver attendanceScopeResolver;
    private final LocalDate asOf;
    private final Map<Long, Set<Long>> hrLegalEntityCache = new HashMap<>();

    private AttendanceAdminHrRecipients(List<SysUser> candidates,
                                        AttendanceScopeResolver attendanceScopeResolver,
                                        LocalDate asOf) {
        this.candidates = candidates == null ? List.of() : candidates;
        this.attendanceScopeResolver = attendanceScopeResolver;
        this.asOf = asOf;
    }

    public static AttendanceAdminHrRecipients load(SysUserMapper sysUserMapper,
                                                   AttendanceScopeResolver attendanceScopeResolver,
                                                   String tenantId,
                                                   YearMonth targetMonth) {
        if (tenantId == null || tenantId.isBlank() || targetMonth == null) {
            return new AttendanceAdminHrRecipients(List.of(), attendanceScopeResolver, null);
        }
        List<SysUser> candidates = sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .in(SysUser::getRole, "管理者", "HR")
                .eq(SysUser::getTenantId, tenantId)
                .eq(SysUser::getStatus, 1));
        return new AttendanceAdminHrRecipients(candidates, attendanceScopeResolver, targetMonth.atEndOfMonth());
    }

    /** 対象月の勤怠行（法人ID）を画面で開ける管理者・HR だけを返す。 */
    public List<SysUser> forLegalEntity(Long legalEntityId) {
        List<SysUser> result = new ArrayList<>();
        for (SysUser user : candidates) {
            if (user == null || user.getId() == null) {
                continue;
            }
            if ("管理者".equals(user.getRole())) {
                result.add(user);
            } else if ("HR".equals(user.getRole())
                    && legalEntityId != null
                    && allowedLegalEntities(user.getId()).contains(legalEntityId)) {
                result.add(user);
            }
        }
        return result;
    }

    private Set<Long> allowedLegalEntities(Long hrUserId) {
        if (attendanceScopeResolver == null || asOf == null) {
            return Set.of();
        }
        return hrLegalEntityCache.computeIfAbsent(hrUserId, id -> {
            Set<Long> ids = attendanceScopeResolver.allowedHrLegalEntityIds(id, asOf);
            return ids == null ? Set.of() : ids;
        });
    }
}
