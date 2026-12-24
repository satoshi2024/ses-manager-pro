package com.ses.dto.dashboard;

import lombok.Data;

@Data
public class ContractProfitDto {
    private String contractNo;
    private String engineerName;
    private String projectName;
    private Long sellingPrice;
    private Long costPrice;
    private Long grossProfitAmount;
    private String grossProfitRate;
    private java.time.LocalDate startDate;
    /** 対象月（YYYY-MM）。月指定なしの従来経路ではnull。 */
    private String targetMonth;
    /** true=確定実績由来、false=契約単価による見込み。月指定なしではnull。 */
    private Boolean actual;
}
