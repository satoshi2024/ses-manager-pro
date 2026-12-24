package com.ses.mapper;

import com.ses.entity.PortalTermsVersion;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * ポータル利用規約の版・本文マッパー（t_portal_terms_version、#1204）。
 *
 * <p>append-only（追記専用）のため {@code BaseMapper} は継承しない。更新・削除の
 * 入口を持たせず、発行済みの版・本文を書き換えられないようにする。読取と
 * 新規版の追記（{@link #insert}）だけを公開する。</p>
 */
@Mapper
public interface PortalTermsVersionMapper {

    @Select("SELECT * FROM t_portal_terms_version WHERE version = #{version}")
    PortalTermsVersion selectByVersion(String version);

    /** 発行履歴（新しい順）。 */
    @Select("SELECT * FROM t_portal_terms_version ORDER BY id DESC")
    List<PortalTermsVersion> selectHistory();

    /** 新しい版を追記する（既存行は更新しない）。 */
    @Insert("INSERT INTO t_portal_terms_version (version, body, body_hash, published_by, published_at) "
            + "VALUES (#{version}, #{body}, #{bodyHash}, #{publishedBy}, #{publishedAt})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(PortalTermsVersion row);
}
