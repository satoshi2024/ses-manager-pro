package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.BankStatementLineLink;
import org.apache.ibatis.annotations.Mapper;

/** 銀行明細の対応づけ mapper（#1573）。 */
@Mapper
public interface BankStatementLineLinkMapper extends BaseMapper<BankStatementLineLink> {
}
