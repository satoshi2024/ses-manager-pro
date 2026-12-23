package com.ses.mapper;

import com.ses.common.mybatis.AppendOnlyMapper;
import com.ses.entity.EmploymentStabilityHistory;
import org.apache.ibatis.annotations.Mapper;

/**
 * 追記専用mapper（#1022）。更新・削除は{@link AppendOnlyMapper}がSQL発行前に拒否し、
 * DB側でもV84のtriggerが拒否する。訂正・取消は新しい行のINSERTで行う。
 */
@Mapper
public interface EmploymentStabilityHistoryMapper extends AppendOnlyMapper<EmploymentStabilityHistory> {

    @Override
    default String appendOnlyTable() {
        return "t_employment_stability_history";
    }
}
