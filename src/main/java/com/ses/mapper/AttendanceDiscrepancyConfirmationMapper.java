package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.AttendanceDiscrepancyConfirmation;
import org.apache.ibatis.annotations.Mapper;

/** 客先工数差異の確認記録（#1689）。tenant×要員×月で一意。 */
@Mapper
public interface AttendanceDiscrepancyConfirmationMapper
        extends BaseMapper<AttendanceDiscrepancyConfirmation> {
}
