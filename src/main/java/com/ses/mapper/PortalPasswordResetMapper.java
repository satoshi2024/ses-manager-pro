package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.PortalPasswordReset;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * ポータルパスワード再設定tokenマッパー（t_portal_password_reset、#1202）。
 * 一回性はDB CAS（UPDATE ... WHERE used_at IS NULL）で保証する（招待tokenと同じ方式）。
 */
@Mapper
public interface PortalPasswordResetMapper extends BaseMapper<PortalPasswordReset> {

    @Select("SELECT * FROM t_portal_password_reset WHERE token_hash = #{tokenHash}")
    PortalPasswordReset selectByTokenHash(String tokenHash);

    /**
     * 一回性CAS: used_atがNULLの行だけを消費済みにする。更新0件=既に使用済み（同時使用の敗者）。
     */
    @Update("UPDATE t_portal_password_reset SET used_at = #{usedAt}"
            + " WHERE id = #{id} AND used_at IS NULL")
    int consumeIfUnused(@Param("id") Long id, @Param("usedAt") LocalDateTime usedAt);

    /**
     * userの未使用・未期限切れtokenをすべて失効させる（新しいtokenの発行時と再設定完了時。
     * 古いリンクが残って後から使われる経路を塞ぐ）。
     */
    @Update("UPDATE t_portal_password_reset SET expires_at = #{now}"
            + " WHERE user_id = #{userId} AND used_at IS NULL AND expires_at > #{now}")
    int expireActiveByUser(@Param("userId") Long userId, @Param("now") LocalDateTime now);
}
