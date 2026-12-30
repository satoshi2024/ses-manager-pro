package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlDeferralScheduleLine;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 前払費用月次振替明細マッパー。 */
@Mapper
public interface GlDeferralScheduleLineMapper extends BaseMapper<GlDeferralScheduleLine> {

    /** 予定の月の行を FOR UPDATE で取る（振替の下書きを 1 件だけにする。GL-R08）。 */
    @Select("SELECT * FROM t_deferral_schedule_line WHERE tenant_id = #{tenantId} "
            + "AND schedule_id = #{scheduleId} AND work_month = #{workMonth} FOR UPDATE")
    GlDeferralScheduleLine selectByMonthForUpdate(@Param("tenantId") String tenantId,
                                                  @Param("scheduleId") Long scheduleId,
                                                  @Param("workMonth") String workMonth);
}
