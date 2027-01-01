package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.PayerNameAlias;
import org.apache.ibatis.annotations.Mapper;

/** 入金消込の振込名義の学習（#1712）。 */
@Mapper
public interface PayerNameAliasMapper extends BaseMapper<PayerNameAlias> {
}
