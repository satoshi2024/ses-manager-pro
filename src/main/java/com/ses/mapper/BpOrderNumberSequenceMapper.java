package com.ses.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * BP注文書番号を発行法人×年単位の行ロックで採番する（#858 項目6）。
 *
 * <p>採番は発行transactionの中で {@link #ensureRow} → {@link #increment} →
 * {@link #selectLastNumber} の順に行う。増分した行のロックはtransactionの
 * 終了まで保持されるため、同じ法人×年の並行発行は直列化され、発行が
 * 失敗してrollbackすれば連番も戻る（欠番を作らない）。</p>
 */
@Mapper
public interface BpOrderNumberSequenceMapper {

    /**
     * 既存注文書番号（論理削除済みも含む。番号の再利用を避ける）。
     * 旧全体id採番の行が残る法人×年で、連番を既存最大から継続させるために使う。
     *
     * @param legalEntityKey 発行法人ID（法人未設定は0）
     * @param prefix         {@code PO-{年}-}
     */
    @Select("SELECT order_no FROM t_bp_order WHERE tenant_id = #{tenantId} "
            + "AND COALESCE(legal_entity_id, 0) = #{legalEntityKey} "
            + "AND order_no LIKE CONCAT(#{prefix}, '%')")
    List<String> selectExistingOrderNos(@Param("tenantId") String tenantId,
                                        @Param("legalEntityKey") long legalEntityKey,
                                        @Param("prefix") String prefix);

    /** 連番行が無ければ既存最大で作り、あれば既存最大より小さい値へは戻さない。 */
    @Insert("INSERT INTO t_bp_order_number_sequence (tenant_id, legal_entity_id, order_year, last_number) "
            + "VALUES (#{tenantId}, #{legalEntityKey}, #{orderYear}, #{initialNumber}) "
            + "ON DUPLICATE KEY UPDATE last_number = GREATEST(last_number, #{initialNumber})")
    int ensureRow(@Param("tenantId") String tenantId,
                  @Param("legalEntityKey") long legalEntityKey,
                  @Param("orderYear") int orderYear,
                  @Param("initialNumber") long initialNumber);

    /** 連番を1つ進める。行ロックにより同じ法人×年の並行採番は直列化される。 */
    @Update("UPDATE t_bp_order_number_sequence SET last_number = last_number + 1, "
            + "updated_at = CURRENT_TIMESTAMP WHERE tenant_id = #{tenantId} "
            + "AND legal_entity_id = #{legalEntityKey} AND order_year = #{orderYear}")
    int increment(@Param("tenantId") String tenantId,
                  @Param("legalEntityKey") long legalEntityKey,
                  @Param("orderYear") int orderYear);

    @Select("SELECT last_number FROM t_bp_order_number_sequence "
            + "WHERE tenant_id = #{tenantId} AND legal_entity_id = #{legalEntityKey} "
            + "AND order_year = #{orderYear}")
    Long selectLastNumber(@Param("tenantId") String tenantId,
                          @Param("legalEntityKey") long legalEntityKey,
                          @Param("orderYear") int orderYear);
}
