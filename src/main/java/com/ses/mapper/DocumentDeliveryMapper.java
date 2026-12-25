package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.DocumentDelivery;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 文書交付Mapper。
 */
@Mapper
public interface DocumentDeliveryMapper extends BaseMapper<DocumentDelivery> {

    /**
     * 交付businessKeyで current read（FOR UPDATE）する。並行交付で先にcommitされた行は
     * 外枠transactionのsnapshotから見えないため、二重押しの読み直しに使う（#1370）。
     */
    @Select("SELECT * FROM t_document_delivery WHERE tenant_id = #{tenantId} "
            + "AND delivery_business_key = #{businessKey} AND deleted_flag = 0 "
            + "ORDER BY id ASC LIMIT 1 FOR UPDATE")
    DocumentDelivery selectByBusinessKeyForUpdate(@Param("tenantId") String tenantId,
                                                  @Param("businessKey") String businessKey);
}
