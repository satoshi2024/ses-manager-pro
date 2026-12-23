package com.ses.dto.dispatch;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.util.List;

/**
 * 「派遣管理」の記録タブで使う選択肢（#1022）。要員・派遣先・派遣契約・訓練講座。
 * 管理者とHRだけが取得できる。
 */
@Data
public class DispatchRecordOptionsDto {

    private List<Option> workers;
    private List<Option> customers;
    private List<Option> contracts;
    private List<Option> courses;

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Option {
        private Long id;
        private String name;
        /** 契約の選択肢だけが持つ要員ID。 */
        private Long workerId;
        /** 契約の選択肢だけが持つ派遣先ID。 */
        private Long customerId;

        public Option(Long id, String name) {
            this.id = id;
            this.name = name;
        }
    }
}
