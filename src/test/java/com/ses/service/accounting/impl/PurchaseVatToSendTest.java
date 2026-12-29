package com.ses.service.accounting.impl;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1565 freee明細のvat指定は全額控除の課税仕入10%（税区分コード136）のときだけ。
 * 経過措置区分へ全額の税額を指定すると控除割合が崩れ、非課税・対象外では
 * freeeが400を返すため、それ以外では指定せずfreeeの計算に任せる。
 */
class PurchaseVatToSendTest {

    @Test
    void 課税仕入10パーセントのときだけ税額を指定する() {
        assertThat(PurchaseExpensePaymentIntegrationServiceImpl.vatToSend("136", new BigDecimal("50000")))
                .isEqualByComparingTo("50000");
        // 端数を切上げた税額もそのまま指定し、freee側の税額と一致させる
        assertThat(PurchaseExpensePaymentIntegrationServiceImpl.vatToSend("136", new BigDecimal("12346")))
                .isEqualByComparingTo("12346");
    }

    @Test
    void 経過措置や非課税や不明な税区分では指定しない() {
        assertThat(PurchaseExpensePaymentIntegrationServiceImpl.vatToSend("234", new BigDecimal("50000"))).isNull();
        assertThat(PurchaseExpensePaymentIntegrationServiceImpl.vatToSend("37", BigDecimal.ZERO)).isNull();
        assertThat(PurchaseExpensePaymentIntegrationServiceImpl.vatToSend("2", BigDecimal.ZERO)).isNull();
        assertThat(PurchaseExpensePaymentIntegrationServiceImpl.vatToSend(null, new BigDecimal("50000"))).isNull();
        assertThat(PurchaseExpensePaymentIntegrationServiceImpl.vatToSend("136", null)).isNull();
        assertThat(PurchaseExpensePaymentIntegrationServiceImpl.vatToSend("136", BigDecimal.ZERO)).isNull();
    }
}
