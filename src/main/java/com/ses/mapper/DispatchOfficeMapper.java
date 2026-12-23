package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.DispatchOffice;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface DispatchOfficeMapper extends BaseMapper<DispatchOffice> {

    /**
     * この事業所を参照している契約コンプライアンスprofileの件数（#1020）。
     * 使用中の事業所は削除できず、無効化だけを許すための判定に使う。
     * 論理削除済みのprofileは数えない。
     */
    @Select("SELECT COUNT(*) FROM t_contract_compliance_profile "
            + "WHERE tenant_id = #{tenantId} AND dispatch_office_id = #{officeId} AND deleted_flag = 0")
    long countProfileUsage(@Param("tenantId") String tenantId, @Param("officeId") Long officeId);
}
