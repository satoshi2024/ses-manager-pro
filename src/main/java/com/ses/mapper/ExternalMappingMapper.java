package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.ExternalMapping;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ExternalMappingMapper extends BaseMapper<ExternalMapping> {

    /** mappingIdとconnection.tenant_idを同一SQLで確認する (R4-R3 / design §5.2)。 */
    @Select("""
            SELECT m.*
            FROM m_external_mapping m
            INNER JOIN m_integration_connection c
                ON c.id = m.connection_id
               AND c.deleted_flag = 0
               AND c.tenant_id = #{tenantId}
            WHERE m.id = #{mappingId}
              AND m.deleted_flag = 0
            """)
    ExternalMapping selectByIdScopedToTenant(@Param("mappingId") Long mappingId,
                                              @Param("tenantId") String tenantId);

    /**
     * 同じ連携先・種別・内部コードの、以前に論理削除した行を片付ける（#1853）。
     * 一意キーが (connection_id, object_type, internal_code, deleted_flag) のため、
     * 削除済みの行が残っていると、作り直した行の 2 回目の削除が一意キー違反になる。
     */
    @Delete("""
            DELETE FROM m_external_mapping
            WHERE connection_id = #{connectionId} AND object_type = #{objectType}
              AND internal_code = #{internalCode} AND deleted_flag = 1
            """)
    int purgeDeletedTwins(@Param("connectionId") Long connectionId,
                          @Param("objectType") String objectType,
                          @Param("internalCode") String internalCode);
}
