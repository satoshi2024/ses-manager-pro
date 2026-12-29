package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.IssuerBankAccount;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 発行法人の振込先口座（t_issuer_bank_account、#823）。 */
@Mapper
public interface IssuerBankAccountMapper extends BaseMapper<IssuerBankAccount> {

    /** 銀行明細の取込を口座ごとに直列化するための行ロック取得（#1573）。 */
    @Select("SELECT * FROM t_issuer_bank_account WHERE id = #{id} AND deleted_flag = 0 FOR UPDATE")
    IssuerBankAccount selectByIdForUpdate(@Param("id") Long id);
}
