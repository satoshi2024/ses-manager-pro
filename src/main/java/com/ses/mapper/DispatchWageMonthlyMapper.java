package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.dto.dispatch.DispatchMarginDtos;
import com.ses.entity.DispatchWageMonthly;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface DispatchWageMonthlyMapper extends BaseMapper<DispatchWageMonthly> {

    /** 賃金月次の一覧（要員名付き）。対象月・要員で絞れる。 */
    @Select("<script>"
            + "SELECT w.id, w.engineer_id, e.full_name AS engineer_name, w.contract_id, "
            + "w.target_month, w.wage_amount, w.labor_hours, w.source, w.note, w.version "
            + "FROM t_dispatch_wage_monthly w "
            + "LEFT JOIN t_engineer e ON e.id = w.engineer_id AND e.tenant_id = w.tenant_id "
            + "WHERE w.tenant_id = #{tenantId} AND w.deleted_flag = 0 "
            + "<if test='targetMonth != null'>AND w.target_month = #{targetMonth} </if>"
            + "<if test='engineerId != null'>AND w.engineer_id = #{engineerId} </if>"
            + "ORDER BY w.target_month DESC, w.engineer_id, w.id"
            + "</script>")
    List<DispatchMarginDtos.WageDto> selectWages(@Param("tenantId") String tenantId,
                                                 @Param("targetMonth") String targetMonth,
                                                 @Param("engineerId") Long engineerId);
}
