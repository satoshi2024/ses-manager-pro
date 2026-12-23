package com.ses.mapper;

import com.ses.common.mybatis.AppendOnlyMapper;
import com.ses.entity.ComplianceComplaintHistory;
import org.apache.ibatis.annotations.Mapper;

/**
 * 追記専用mapper（#1022）。更新・削除は{@link AppendOnlyMapper}がSQL発行前に拒否し、
 * DB側でもV84のtriggerが拒否する。訂正・取消は新しい行のINSERTで行う。
 */
@Mapper
public interface ComplianceComplaintHistoryMapper extends AppendOnlyMapper<ComplianceComplaintHistory> {

    @Override
    default String appendOnlyTable() {
        return "t_compliance_complaint_history";
    }
}
