package com.ses.mapper.gl;

import org.apache.ibatis.builder.annotation.ProviderMethodResolver;

import java.util.Map;
import java.util.stream.Collectors;

/** {@link GlAuditExportDataset} の定数だけからSELECTを組み立てる（利用者の入力はSQLの文字列に入れない）。 */
public class GlAuditExportSql implements ProviderMethodResolver {

    public static String page(Map<String, Object> params) {
        GlAuditExportDataset dataset = (GlAuditExportDataset) params.get("dataset");
        String columns = dataset.columns().stream()
                .map(c -> c.expression() + " AS " + c.alias()).collect(Collectors.joining(", "));
        return "SELECT x.id AS row_id, " + columns + " FROM " + dataset.from()
                + " WHERE " + dataset.where()
                + " AND x.id > #{afterId} ORDER BY x.id ASC LIMIT #{limit}";
    }
}
