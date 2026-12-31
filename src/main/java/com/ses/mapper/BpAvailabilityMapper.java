package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.entity.BpAvailability;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 外部要員在庫マッパー
 */
@Mapper
public interface BpAvailabilityMapper extends BaseMapper<BpAvailability> {

    @Select("""
        <script>
        SELECT a.*
          FROM t_bp_availability a
         WHERE a.tenant_id = #{tenantId}
           AND a.deleted_flag = 0
           <if test="status != null and status != ''">AND a.status = #{status}</if>
           <if test="status == null or status == ''">AND a.status NOT IN ('未確認', '却下')</if>
         ORDER BY a.created_at DESC, a.id DESC
        </script>
        """)
    Page<BpAvailability> selectPageForTenant(Page<BpAvailability> page,
                                              @Param("tenantId") String tenantId,
                                              @Param("status") String status);

    @Select("SELECT COUNT(*) FROM t_bp_availability WHERE tenant_id = #{tenantId} "
            + "AND status = '未確認' AND deleted_flag = 0")
    long countPendingForTenant(@Param("tenantId") String tenantId);

    @Select("SELECT * FROM t_bp_availability WHERE id = #{id} "
            + "AND tenant_id = #{tenantId} AND deleted_flag = 0")
    BpAvailability selectByIdForTenant(@Param("id") Long id,
                                       @Param("tenantId") String tenantId);

    /** 要員化用に行をロックして読む（#1690）。要員作成の間、編集・別の要員化を待たせる。 */
    @Select("SELECT * FROM t_bp_availability WHERE id = #{id} "
            + "AND tenant_id = #{tenantId} AND deleted_flag = 0 FOR UPDATE")
    BpAvailability selectByIdForUpdateForTenant(@Param("id") Long id,
                                                @Param("tenantId") String tenantId);

    /**
     * 編集保存（#1690）。画面が開いた時の version を条件に CAS し、古い画面からの
     * 保存は 0 件にして先の人の編集・要員化を消さない。
     * promoted_engineer_id は promote 専用のため SET に含めない。
     */
    @org.apache.ibatis.annotations.Update("""
        UPDATE t_bp_availability
           SET initial_name = #{availability.initialName},
               bp_company = #{availability.bpCompany},
               bp_company_id = #{availability.bpCompanyId},
               skills_json = #{availability.skillsJson},
               unit_price = #{availability.unitPrice},
               available_from = #{availability.availableFrom},
               experience_years = #{availability.experienceYears},
               status = #{availability.status},
               remarks = #{availability.remarks},
               version = version + 1,
               updated_at = CURRENT_TIMESTAMP
         WHERE id = #{id} AND tenant_id = #{tenantId} AND deleted_flag = 0
           AND version = #{expectedVersion}
        """)
    int updateByIdForTenant(@Param("id") Long id,
                            @Param("tenantId") String tenantId,
                            @Param("availability") BpAvailability availability,
                            @Param("expectedVersion") Integer expectedVersion);

    /**
     * 要員化の確定（#1690）。必要な列だけを promoted_engineer_id IS NULL の
     * 条件付きで書き、編集内容を巻き戻さない。二重の要員化は 0 件になる。
     */
    @org.apache.ibatis.annotations.Update("""
        UPDATE t_bp_availability
           SET status = '要員化済',
               promoted_engineer_id = #{engineerId},
               remarks = #{remarks},
               version = version + 1,
               updated_at = CURRENT_TIMESTAMP
         WHERE id = #{id} AND tenant_id = #{tenantId} AND deleted_flag = 0
           AND promoted_engineer_id IS NULL
        """)
    int promoteForTenant(@Param("id") Long id,
                         @Param("tenantId") String tenantId,
                         @Param("engineerId") Long engineerId,
                         @Param("remarks") String remarks);

    @org.apache.ibatis.annotations.Update("""
        UPDATE t_bp_availability SET deleted_flag = 1, version = version + 1,
               updated_at = CURRENT_TIMESTAMP
         WHERE id = #{id} AND tenant_id = #{tenantId} AND deleted_flag = 0
        """)
    int removeByIdForTenant(@Param("id") Long id, @Param("tenantId") String tenantId);

    @Select("SELECT * FROM t_bp_availability WHERE tenant_id = #{tenantId} "
            + "AND status = #{status} AND deleted_flag = 0 ORDER BY id")
    List<BpAvailability> selectAvailableForTenant(@Param("tenantId") String tenantId,
                                                   @Param("status") String status);

    @org.apache.ibatis.annotations.Update("UPDATE t_bp_availability SET tenant_id = #{tenantId}, version = version + 1 "
            + "WHERE id = #{id} AND tenant_id IS NULL AND deleted_flag = 0")
    int assignTenantForRepair(@Param("id") Long id, @Param("tenantId") String tenantId);
}
