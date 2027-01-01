package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.dto.bpcompany.BpCompanyReferenceCounts;
import com.ses.entity.BpCompany;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface BpCompanyMapper extends BaseMapper<BpCompany> {

    @Select("SELECT * FROM m_bp_company WHERE id = #{id} AND tenant_id = #{tenantId} AND deleted_flag = 0")
    BpCompany selectByIdForTenant(@Param("id") Long id, @Param("tenantId") Long tenantId);

    /** 削除の可否を決める参照の件数（#1753）。0でないものがあれば削除せず、内訳を理由に出す。 */
    @Select("""
            SELECT
                (SELECT COUNT(*) FROM t_engineer_bp_affiliation WHERE bp_company_id = #{id} AND deleted_flag = 0) AS affiliations
              , (SELECT COUNT(*) FROM t_bp_availability WHERE bp_company_id = #{id} AND deleted_flag = 0) AS availabilities
              , (SELECT COUNT(*) FROM t_bp_order WHERE bp_company_id = #{id} AND deleted_flag = 0) AS orders
              , (SELECT COUNT(*) FROM t_bp_payment WHERE bp_company_id = #{id} AND deleted_flag = 0) AS payments
              , (SELECT COUNT(*) FROM t_bp_evaluation WHERE bp_company_id = #{id} AND deleted_flag = 0) AS evaluations
              , (SELECT COUNT(*) FROM t_bp_price_negotiation WHERE bp_company_id = #{id} AND deleted_flag = 0) AS negotiations
              , (SELECT COUNT(*) FROM m_portal_organization WHERE bp_company_id = #{id} AND deleted_flag = 0) AS portalOrganizations
            """)
    BpCompanyReferenceCounts countReferences(@Param("id") Long id);

    /**
     * 論理削除（#1753）。名称の一意制約は削除済みの行にも効くため、正規化名称を空けて同じ会社を登録し直せるようにする。
     */
    @Update("""
            UPDATE m_bp_company SET deleted_flag = 1, normalized_name = NULL, version = version + 1
             WHERE id = #{id} AND version = #{version} AND deleted_flag = 0
            """)
    int deleteReleasingName(@Param("id") Long id, @Param("version") Integer version);
}
