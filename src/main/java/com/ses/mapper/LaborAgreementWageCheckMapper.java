package com.ses.mapper;

import com.ses.common.mybatis.AppendOnlyMapper;
import com.ses.entity.LaborAgreementWageCheck;
import org.apache.ibatis.annotations.Mapper;

/**
 * 労使協定の一般賃金の年度ごとの確認の記録は追記専用（#1519）。
 * 更新・削除は {@link AppendOnlyMapper} が SQL 発行前に拒否する。
 */
@Mapper
public interface LaborAgreementWageCheckMapper extends AppendOnlyMapper<LaborAgreementWageCheck> {

    @Override
    default String appendOnlyTable() {
        return "t_labor_agreement_wage_check";
    }
}
