package com.ses.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.InvoiceItem;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface InvoiceItemMapper extends BaseMapper<InvoiceItem> {

    /**
     * 実績を請求中の有効な請求書番号（#824）。返還済の原請求書は除く。
     * 返還後は実績が未請求へ戻り、訂正（時間・単価の修正）と再請求ができるため、
     * ここに残すと返還した実績を永久に編集・再openできなくなる。
     */
    @Select("""
        <script>
        SELECT DISTINCT i.invoice_no
        FROM t_invoice_item it
        JOIN t_invoice i ON it.invoice_id = i.id AND i.deleted_flag = 0
        WHERE i.status != '返還済'
          AND it.work_record_id IN
        <foreach item='id' collection='ids' open='(' separator=',' close=')'>
            #{id}
        </foreach>
        </script>
    """)
    List<String> selectActiveInvoiceNosByWorkRecordIds(@Param("ids") List<Long> ids);
}
