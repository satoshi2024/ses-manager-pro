package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.OvertimeAgreement;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface OvertimeAgreementMapper extends BaseMapper<OvertimeAgreement> {

    /**
     * 更新対象の行をX lockして読む（現在読取り）。更新経路の最初の読取りをこれにすることで、
     * MySQL REPEATABLE READ の snapshot が lock より前に固定されず、その後の法人lock→
     * 期間重複の確認が、同時に commit された行を見落とさない。
     */
    @Select("SELECT * FROM m_overtime_agreement WHERE id = #{id} AND deleted_flag = 0 FOR UPDATE")
    OvertimeAgreement selectByIdForUpdate(@Param("id") Long id);
}
