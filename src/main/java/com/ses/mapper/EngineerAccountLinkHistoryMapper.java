package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.EngineerAccountLinkHistory;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface EngineerAccountLinkHistoryMapper extends BaseMapper<EngineerAccountLinkHistory> {

    /** 要員の紐付け解除履歴（新しい順）。管理者・人事が過去の紐付けを確認するために使う。 */
    @Select("SELECT * FROM t_engineer_account_link_history "
            + "WHERE tenant_id = #{tenantId} AND engineer_id = #{engineerId} "
            + "ORDER BY unlinked_at DESC, id DESC")
    List<EngineerAccountLinkHistory> selectByEngineerIdAndTenant(@Param("engineerId") Long engineerId,
                                                                 @Param("tenantId") String tenantId);
}
