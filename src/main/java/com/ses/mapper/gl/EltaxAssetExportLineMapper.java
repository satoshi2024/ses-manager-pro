package com.ses.mapper.gl;

import com.ses.common.mybatis.AppendOnlyMapper;
import com.ses.entity.gl.EltaxAssetExportLine;
import org.apache.ibatis.annotations.Mapper;

/** 償却資産の種類別明細書CSVの増減行の写し（追記専用）。 */
@Mapper
public interface EltaxAssetExportLineMapper extends AppendOnlyMapper<EltaxAssetExportLine> {

    @Override
    default String appendOnlyTable() {
        return "t_eltax_asset_export_line";
    }
}
