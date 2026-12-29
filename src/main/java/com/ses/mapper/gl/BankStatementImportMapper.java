package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.BankStatementImport;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 銀行明細取込記録の mapper（#1573）。 */
@Mapper
public interface BankStatementImportMapper extends BaseMapper<BankStatementImport> {

    /** 文書保管の孤児清掃から元fileを保護するための保存名一覧。 */
    @Select("SELECT stored_name FROM t_bank_statement_import WHERE stored_name IS NOT NULL AND stored_name <> ''")
    List<String> selectAllStoredNames();
}
