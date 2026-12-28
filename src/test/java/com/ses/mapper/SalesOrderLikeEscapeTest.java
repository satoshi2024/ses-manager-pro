package com.ses.mapper;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.BaseIntegrationTest;
import com.ses.entity.SalesOrder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #795: 受注一覧のキーワード検索が SQL 構文エラーにならず、% と _ がワイルドカードにならないこと。 */
class SalesOrderLikeEscapeTest extends BaseIntegrationTest {

    @Autowired
    private SalesOrderMapper salesOrderMapper;

    private void insert(String orderNo, String customerPoNo) {
        SalesOrder order = new SalesOrder();
        order.setTenantId("default");
        order.setLegalEntityId(1L);
        order.setOrderNo(orderNo);
        order.setCustomerPoNo(customerPoNo);
        order.setCustomerId(1L);
        order.setOrderDate(LocalDate.now());
        order.setStatus("下書き");
        salesOrderMapper.insert(order);
    }

    private long searchTotal(String keyword) {
        return salesOrderMapper.selectPageWithNames(new Page<>(1, 20), null,
                keyword, null, null, List.of(1L)).getTotal();
    }

    @Test
    @DisplayName("#795: キーワード付き受注一覧検索が実行でき % と _ は文字として一致する")
    void keywordSearchExecutesAndEscapesWildcards() {
        String suffix = "-" + System.nanoTime();
        insert("SO-NORMAL" + suffix, "PO-NORMAL" + suffix);
        insert("SO-PERCENT" + suffix, "PO%DISCOUNT" + suffix);
        insert("SO-UNDER" + suffix, "PO_UNDER" + suffix);
        // エスケープが効かないと % / _ のワイルドカードで誤って当たる「似た」行
        insert("SO-XDISCOUNT" + suffix, "POXDISCOUNT" + suffix);
        insert("SO-AUNDER" + suffix, "POAUNDER" + suffix);

        // キーワード付き検索そのものが構文エラーにならない（#813 レビュー高1の回帰）
        assertThat(searchTotal(suffix)).isEqualTo(5);
        assertThat(searchTotal("%DISCOUNT" + suffix)).isEqualTo(1);
        assertThat(searchTotal("_UNDER" + suffix)).isEqualTo(1);
        assertThat(searchTotal("PO-NORMAL" + suffix)).isEqualTo(1);
    }

    @Autowired
    private SalesOrderLineMapper salesOrderLineMapper;

    @Test
    @DisplayName("一覧の金額は確定前なら明細の合計を出す")
    void listAmountFallsBackToLineTotal() {
        String no = "SO-AMOUNT-" + System.nanoTime();
        insert(no, "PO-AMOUNT");
        Long orderId = salesOrderMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<SalesOrder>()
                        .eq(SalesOrder::getOrderNo, no)).getId();
        for (int i = 1; i <= 2; i++) {
            com.ses.entity.SalesOrderLine line = new com.ses.entity.SalesOrderLine();
            line.setOrderId(orderId);
            line.setLineNo(i);
            line.setEngineerId(1L);
            line.setQuantity(1);
            line.setUnitPrice(new java.math.BigDecimal("350000"));
            line.setAmount(new java.math.BigDecimal("350000"));
            salesOrderLineMapper.insert(line);
        }
        assertThat(salesOrderMapper.selectPageWithNames(new Page<>(1, 20), null, no, null, null, List.of(1L))
                .getRecords().get(0).getTotalAmountSnapshot()).isEqualByComparingTo("700000");
    }
}
