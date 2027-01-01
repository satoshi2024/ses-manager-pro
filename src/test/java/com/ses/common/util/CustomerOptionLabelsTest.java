package com.ses.common.util;

import com.ses.dto.common.OptionDto;
import com.ses.entity.Customer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #1790: 同じ会社名の顧客を選択肢で区別できること。 */
class CustomerOptionLabelsTest {

    @Test
    void 同名の顧客だけに番号と住所を添える() {
        List<OptionDto> options = CustomerOptionLabels.toOptions(List.of(
                customer(1L, "架空商事 株式会社", "東京都架空区1-2-3"),
                customer(2L, "架空商事株式会社", null),
                customer(3L, "別会社", "大阪府")));

        assertThat(options).extracting(OptionDto::getName).containsExactly(
                "架空商事 株式会社（#1 東京都架空区1-2-3）", "架空商事株式会社（#2）", "別会社");
        assertThat(options).extracting(OptionDto::getId).containsExactly(1L, 2L, 3L);
    }

    private static Customer customer(Long id, String name, String address) {
        Customer customer = new Customer();
        customer.setId(id);
        customer.setCompanyName(name);
        customer.setAddress(address);
        return customer;
    }
}
