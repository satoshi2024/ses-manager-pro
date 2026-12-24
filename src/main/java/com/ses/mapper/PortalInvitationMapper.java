package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.PortalInvitation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * ポータル招待マッパー（t_portal_invitation）。
 * 招待tokenの一回性はDB CAS（UPDATE ... WHERE used_at IS NULL）で保証する（design §6.3）。
 * アプリ側の「存在チェック→更新」にしない（同時使用で二重登録されるため）。
 */
@Mapper
public interface PortalInvitationMapper extends BaseMapper<PortalInvitation> {

    @Select("SELECT * FROM t_portal_invitation WHERE token_hash = #{tokenHash} AND deleted_flag = 0")
    PortalInvitation selectByTokenHash(String tokenHash);

    /**
     * 一回性CAS: used_atがNULLの行だけを消費済みにする。更新0件=既に使用済み（同時使用の敗者）。
     */
    @Update("UPDATE t_portal_invitation SET used_at = #{usedAt}, accepted_by = #{acceptedBy}"
            + " WHERE id = #{id} AND used_at IS NULL AND deleted_flag = 0")
    int consumeIfUnused(@Param("id") Long id, @Param("usedAt") LocalDateTime usedAt,
                        @Param("acceptedBy") Long acceptedBy);

    /**
     * 同一組織×emailで未使用・未期限切れの招待が既に存在するか（重複招待の防止）。
     */
    @Select("SELECT COUNT(*) FROM t_portal_invitation WHERE portal_org_id = #{portalOrgId}"
            + " AND email = #{email} AND used_at IS NULL AND cancelled_at IS NULL"
            + " AND expires_at > #{now} AND deleted_flag = 0")
    long countActiveInvitation(@Param("portalOrgId") Long portalOrgId, @Param("email") String email,
                               @Param("now") LocalDateTime now);

    /**
     * 招待の取消CAS（#1200）: 未使用・未取消の行だけを取り消す。
     * 期限切れの行も取り消せる（状態表示を「取消済み」に確定させるため）。
     * 更新0件=使用済み・取消済みのいずれか（呼出側で理由を判定する）。
     */
    @Update("UPDATE t_portal_invitation SET cancelled_at = #{now}"
            + " WHERE id = #{id} AND used_at IS NULL AND cancelled_at IS NULL AND deleted_flag = 0")
    int cancelIfUnused(@Param("id") Long id, @Param("now") LocalDateTime now);

    /**
     * 招待の再送（#1200）: tokenを差し替えて期限を延ばす。旧リンクはこの時点で無効になる。
     * 未使用・未取消の行だけが対象（期限切れの再送で復活させるため期限は条件にしない）。
     * 更新0件=使用済み・取消済みのいずれか（呼出側で理由を判定する）。
     */
    @Update("UPDATE t_portal_invitation SET token_hash = #{tokenHash}, expires_at = #{expiresAt}"
            + " WHERE id = #{id} AND used_at IS NULL AND cancelled_at IS NULL AND deleted_flag = 0")
    int rotateTokenIfUnused(@Param("id") Long id, @Param("tokenHash") String tokenHash,
                            @Param("expiresAt") LocalDateTime expiresAt);

    /**
     * emailの未使用・未期限切れ招待を失効させる（user停止時に呼ぶ。S13-R1-P0-01）。
     * 停止されたuserが停止前発行のinvitationで自己復活する経路を塞ぐ。
     */
    @Update("UPDATE t_portal_invitation SET expires_at = #{now}"
            + " WHERE email = #{email} AND used_at IS NULL AND expires_at > #{now} AND deleted_flag = 0")
    int expireActiveByEmail(@Param("email") String email, @Param("now") LocalDateTime now);
}
