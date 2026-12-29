package com.ses.service.gl;

import com.ses.entity.gl.GlPeriod;

/** 期確定の再開時に繰越（CARRY_FORWARD）仕訳を反対仕訳で取り消すためのフック（#1576）。 */
public interface GlCarryForwardReopenHook {

    void onPeriodReopened(String tenantId, GlPeriod period, String reason);
}
