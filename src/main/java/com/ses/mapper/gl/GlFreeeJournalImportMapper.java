package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlFreeeJournalImport;
import org.apache.ibatis.annotations.Mapper;

/** freee 仕訳帳CSVの取込（月ごと）。 */
@Mapper
public interface GlFreeeJournalImportMapper extends BaseMapper<GlFreeeJournalImport> {
}
