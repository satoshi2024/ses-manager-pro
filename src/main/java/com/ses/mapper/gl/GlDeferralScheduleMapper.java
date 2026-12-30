package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlDeferralSchedule;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 前払費用スケジュールマッパー。 */
@Mapper
public interface GlDeferralScheduleMapper extends BaseMapper<GlDeferralSchedule> {

    /** 行を FOR UPDATE で取る（同時に押した時に直列にする。#1646）。 */
    @Select("SELECT * FROM t_deferral_schedule WHERE id = #{id} AND tenant_id = #{tenantId} AND deleted_flag = 0 FOR UPDATE")
    GlDeferralSchedule selectByIdForUpdate(@Param("id") Long id, @Param("tenantId") String tenantId);
}
