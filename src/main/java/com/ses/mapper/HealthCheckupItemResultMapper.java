package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.HealthCheckupItemResult;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 健康管理（#1260〜#1263）。 */
@Mapper
public interface HealthCheckupItemResultMapper extends BaseMapper<HealthCheckupItemResult> {

    /**
     * 未入力に戻して論理削除した行を引く（#1362）。
     * 一意キー {@code uk_health_checkup_item_result} は {@code deleted_flag} を
     * 含まないため、削除済み行が残ったまま同じ項目を入れ直すと重複キーで
     * 500 になる。入れ直しは新規挿入ではなくこの行の復活更新で行う。
     */
    @Select("SELECT * FROM t_health_checkup_item WHERE tenant_id = #{tenantId} "
            + "AND checkup_id = #{checkupId} AND item_code = #{itemCode} "
            + "AND deleted_flag = 1 LIMIT 1")
    HealthCheckupItemResult selectDeletedByCheckupAndItem(@Param("tenantId") String tenantId,
                                                          @Param("checkupId") Long checkupId,
                                                          @Param("itemCode") String itemCode);

    /** 論理削除済みの項目行を、新しい入力内容で復活させる（#1362）。 */
    @Update("UPDATE t_health_checkup_item SET deleted_flag = 0, "
            + "result_status = #{item.resultStatus}, omit_reason = #{item.omitReason}, "
            + "finding_flag = #{item.findingFlag}, version = version + 1, "
            + "updated_at = CURRENT_TIMESTAMP "
            + "WHERE id = #{item.id} AND tenant_id = #{item.tenantId} "
            + "AND checkup_id = #{item.checkupId} AND item_code = #{item.itemCode} "
            + "AND deleted_flag = 1")
    int reviveDeleted(@Param("item") HealthCheckupItemResult item);
}
