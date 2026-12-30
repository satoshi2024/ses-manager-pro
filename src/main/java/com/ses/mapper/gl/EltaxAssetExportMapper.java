package com.ses.mapper.gl;

import com.ses.common.mybatis.AppendOnlyMapper;
import com.ses.entity.gl.EltaxAssetExport;
import org.apache.ibatis.annotations.Mapper;

/** 償却資産の種類別明細書CSVを出した記録（追記専用）。 */
@Mapper
public interface EltaxAssetExportMapper extends AppendOnlyMapper<EltaxAssetExport> {

    @Override
    default String appendOnlyTable() {
        return "t_eltax_asset_export";
    }
}
