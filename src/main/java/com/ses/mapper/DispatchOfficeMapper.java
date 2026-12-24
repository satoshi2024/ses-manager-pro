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

    /** 事業所の行をlockする。労使協定の登録を事業所ごとに直列にし、二重登録を防ぐ（#1121）。 */
    @Select("SELECT id FROM m_dispatch_office "
            + "WHERE tenant_id = #{tenantId} AND id = #{officeId} AND deleted_flag = 0 FOR UPDATE")
    Long lockById(@Param("tenantId") String tenantId, @Param("officeId") Long officeId);
}
