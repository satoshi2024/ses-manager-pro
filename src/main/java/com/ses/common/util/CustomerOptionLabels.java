package com.ses.common.util;

import com.ses.dto.common.OptionDto;
import com.ses.entity.Customer;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 顧客の選択肢の表示名。同じ会社名が2件以上あるときだけ、番号（と住所）を添えて区別できるようにする（#1790）。
 */
public final class CustomerOptionLabels {

    private static final int ADDRESS_LENGTH = 20;

    private CustomerOptionLabels() {
    }

    public static List<OptionDto> toOptions(Collection<Customer> customers) {
        Map<String, Long> counts = customers.stream()
                .collect(Collectors.groupingBy(CustomerOptionLabels::key, Collectors.counting()));
        return customers.stream()
                .map(c -> new OptionDto(c.getId(), counts.get(key(c)) > 1 ? distinguished(c) : c.getCompanyName()))
                .collect(Collectors.toList());
    }

    /** 会社名に番号と住所を添えた選択肢。 */
    public static OptionDto toDistinguishedOption(Customer customer) {
        return new OptionDto(customer.getId(), distinguished(customer));
    }

    private static String key(Customer customer) {
        String key = CrmNormalize.companyKey(customer.getCompanyName());
        return key == null ? "" : key;
    }

    private static String distinguished(Customer customer) {
        String address = customer.getAddress() == null ? "" : customer.getAddress().trim();
        if (address.length() > ADDRESS_LENGTH) {
            address = address.substring(0, ADDRESS_LENGTH) + "…";
        }
        return customer.getCompanyName() + "（#" + customer.getId() + (address.isEmpty() ? "" : " " + address) + "）";
    }
}
