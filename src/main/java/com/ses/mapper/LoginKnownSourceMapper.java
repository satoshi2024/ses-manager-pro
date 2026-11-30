package com.ses.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/** 本人がログインに成功した送信元（{@code t_login_known_source}。V207）。 */
@Mapper
public interface LoginKnownSourceMapper {

    @Select("SELECT COUNT(*) FROM t_login_known_source WHERE tenant_id = #{tenantId} AND user_id = #{userId} "
            + "AND source_hash = #{sourceHash} AND last_success_at >= #{since}")
    int count(@Param("tenantId") String tenantId, @Param("userId") Long userId, @Param("sourceHash") String sourceHash,
              @Param("since") LocalDateTime since);

    @Update("UPDATE t_login_known_source SET last_success_at = #{now} WHERE tenant_id = #{tenantId} AND user_id = #{userId} "
            + "AND source_hash = #{sourceHash}")
    int touch(@Param("tenantId") String tenantId, @Param("userId") Long userId, @Param("sourceHash") String sourceHash,
              @Param("now") LocalDateTime now);

    @Insert("INSERT INTO t_login_known_source (tenant_id, user_id, source_hash, last_success_at) "
            + "VALUES (#{tenantId}, #{userId}, #{sourceHash}, #{now})")
    int insert(@Param("tenantId") String tenantId, @Param("userId") Long userId, @Param("sourceHash") String sourceHash,
               @Param("now") LocalDateTime now);

    /** 資格情報を設定し直した時に、それまでの送信元を忘れる（盗まれた時の送信元を、知っている送信元として残さない）。 */
    @Update("UPDATE t_login_known_source SET last_success_at = #{expired} WHERE tenant_id = #{tenantId} AND user_id = #{userId}")
    int forget(@Param("tenantId") String tenantId, @Param("userId") Long userId, @Param("expired") LocalDateTime expired);

    /** 保存期間を過ぎた行を消す（{@code limit} 件まで）。 */
    @Delete("DELETE FROM t_login_known_source WHERE id IN (SELECT id FROM (SELECT id FROM t_login_known_source "
            + "WHERE last_success_at < #{before} ORDER BY last_success_at LIMIT #{limit}) old)")
    int purge(@Param("before") LocalDateTime before, @Param("limit") int limit);
}
