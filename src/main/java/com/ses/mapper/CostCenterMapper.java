package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.CostCenter;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 原価部門マスタMapper。 */
@Mapper
public interface CostCenterMapper extends BaseMapper<CostCenter> {
    /**
     * 承認の経路に使う原価部門を解決する（組織が有効な物だけ）。
     * m_organization_unit.tenant_id は値の入らない nullable BIGINT の将来列で、文字列 tenant（'default' 等）と
     * 比べるといつも 0 件になる。AttendanceScopeMapper.selectAllLegalEntityIds と同じく tenant で絞らない（#1623）。
     */
    @Select("SELECT cc.* FROM m_cost_center cc "
            + "JOIN m_organization_unit ou ON ou.id = cc.organization_id AND ou.deleted_flag = 0 "
            + "WHERE cc.id = #{id} AND cc.deleted_flag = 0")
    CostCenter selectWithActiveOrganization(@Param("id") Long id);
}
