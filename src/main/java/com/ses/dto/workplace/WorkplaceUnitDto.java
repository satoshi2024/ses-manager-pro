package com.ses.dto.workplace;

import lombok.Data;

import java.time.LocalDate;

/** 就業事業所の組織単位。 */
@Data
public class WorkplaceUnitDto {
    private Long id;
    private Long workplaceId;
    private String name;
    private String headTitle;
    private String phone;
    private LocalDate validFrom;
    private LocalDate validTo;
    private String status;
    private Integer version;
}
