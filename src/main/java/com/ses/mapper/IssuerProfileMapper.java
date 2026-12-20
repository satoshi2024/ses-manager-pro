package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.IssuerProfile;
import org.apache.ibatis.annotations.Mapper;

/** 発行法人プロフィール（t_issuer_profile、#823）。 */
@Mapper
public interface IssuerProfileMapper extends BaseMapper<IssuerProfile> {
}
