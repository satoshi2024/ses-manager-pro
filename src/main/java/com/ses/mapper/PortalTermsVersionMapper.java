package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.PortalTermsVersion;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * ポータル利用規約の版・本文マッパー（t_portal_terms_version、#1204）。append-only。
 */
@Mapper
public interface PortalTermsVersionMapper extends BaseMapper<PortalTermsVersion> {

    @Select("SELECT * FROM t_portal_terms_version WHERE version = #{version}")
    PortalTermsVersion selectByVersion(String version);

    /** 発行履歴（新しい順）。 */
    @Select("SELECT * FROM t_portal_terms_version ORDER BY id DESC")
    List<PortalTermsVersion> selectHistory();
}
