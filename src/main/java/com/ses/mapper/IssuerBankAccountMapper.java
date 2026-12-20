package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.IssuerBankAccount;
import org.apache.ibatis.annotations.Mapper;

/** 発行法人の振込先口座（t_issuer_bank_account、#823）。 */
@Mapper
public interface IssuerBankAccountMapper extends BaseMapper<IssuerBankAccount> {
}
