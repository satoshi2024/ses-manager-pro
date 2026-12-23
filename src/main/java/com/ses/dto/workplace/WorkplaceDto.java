package com.ses.dto.workplace;

import lombok.Data;

import java.time.LocalDate;
import java.util.List;

/** 就業事業所の一覧行。組織単位と抵触日通知を子として含む。 */
@Data
public class WorkplaceDto {
    private Long id;
    private Long customerId;
    private String name;
    private String address;
    /** 旧・組織単位名（m_workplace.organization_unit）。組織単位の正は units。 */
    private String organizationUnit;
    private String phone;
    private LocalDate validFrom;
    private LocalDate validTo;
    private String status;
    private Integer version;
    private List<WorkplaceUnitDto> units;
    private List<WorkplaceLimitationNoticeDto> limitationNotices;
}
