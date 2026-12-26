package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.StressCheckGroupViewer;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 健康管理（#1260〜#1263）。 */
@Mapper
public interface StressCheckGroupViewerMapper extends BaseMapper<StressCheckGroupViewer> {

    /**
     * 指名の取消し（#1428）。論理削除だと一意制約（tenant_id, analysis_id, user_id）が
     * 残り、同じ人を指名し直せなくなるため物理削除する。取消しの記録は監査に残る。
     */
    @Delete("DELETE FROM t_stress_check_group_viewer WHERE id = #{id} AND tenant_id = #{tenantId}")
    int deletePhysically(@Param("id") Long id, @Param("tenantId") String tenantId);
}
