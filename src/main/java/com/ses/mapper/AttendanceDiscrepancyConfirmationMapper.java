package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.AttendanceDiscrepancyConfirmation;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 客先工数差異の確認記録（#1689）。tenant×要員×月で一意。 */
@Mapper
public interface AttendanceDiscrepancyConfirmationMapper
        extends BaseMapper<AttendanceDiscrepancyConfirmation> {

    /**
     * 確認を1文で保存する（初回はINSERT、再確認は理由・確認者・確認日時・更新日時を上書き）。
     *
     * <p>UPDATE 0件→INSERT の2文に分けると、行が無い時のUPDATEが一意索引の
     * gap lockを取り、同時の初回保存（別要員でも）が実MySQLでデッドロックする
     * （PR #1702 review 高2）。1文のupsertなら同じ要員・月は一意索引で直列化され、
     * 別要員・別月は互いを待たない。created_atは初回の値を残す。
     * VALUES()関数は使わずパラメータを繰り返す（H2 MySQLモードでも同じ文が通る。
     * FormIssueHistoryMapperの前例と同じ形）。</p>
     */
    @Insert("""
            INSERT INTO t_attendance_discrepancy_confirmation
                (tenant_id, engineer_id, work_month, reason, confirmed_by, confirmed_at,
                 created_at, updated_at)
            VALUES
                (#{c.tenantId}, #{c.engineerId}, #{c.workMonth}, #{c.reason}, #{c.confirmedBy},
                 #{c.confirmedAt}, #{c.createdAt}, #{c.updatedAt})
            ON DUPLICATE KEY UPDATE
                reason = #{c.reason},
                confirmed_by = #{c.confirmedBy},
                confirmed_at = #{c.confirmedAt},
                updated_at = #{c.updatedAt}
            """)
    int upsertConfirmation(@Param("c") AttendanceDiscrepancyConfirmation confirmation);
}
