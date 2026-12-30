package com.ses.mapper.gl;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 元データごとの「今の自動仕訳」。一意キーで同じ元データの二重計上を防ぐ（GL-R02 #1646）。 */
@Mapper
public interface GlActiveSourceEntryMapper {

    @Insert("INSERT INTO t_gl_active_source_entry (tenant_id, legal_entity_id, source_type, source_key, entry_id) "
            + "VALUES (#{tenantId}, #{legalEntityId}, #{sourceType}, #{sourceKey}, #{entryId})")
    int claim(@Param("tenantId") String tenantId,
              @Param("legalEntityId") Long legalEntityId,
              @Param("sourceType") String sourceType,
              @Param("sourceKey") String sourceKey,
              @Param("entryId") Long entryId);

    /** 仕訳を取り消した時に外す。自動仕訳でない仕訳では 0 件になる。 */
    @Delete("DELETE FROM t_gl_active_source_entry WHERE entry_id = #{entryId}")
    int release(@Param("entryId") Long entryId);
}
