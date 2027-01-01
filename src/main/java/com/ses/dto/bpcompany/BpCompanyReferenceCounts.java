package com.ses.dto.bpcompany;

import lombok.Data;

/** BP会社を参照している記録の件数（削除の可否の判定用。#1753）。 */
@Data
public class BpCompanyReferenceCounts {
    private long affiliations;
    private long availabilities;
    private long orders;
    private long payments;
    private long evaluations;
    private long negotiations;
    private long portalOrganizations;
}
