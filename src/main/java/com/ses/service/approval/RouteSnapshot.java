package com.ses.service.approval;

import java.util.List;

/**
 * {@code t_approval_request.route_snapshot_json}へ書き込む申請時点のroute全体スナップショット。
 * {@code organizationId}は選ばれたrouteの組織（全社routeならnull）、
 * {@code targetOrganizationId}は承認対象の組織（#743。ROLE型承認者の組織範囲判定に使う。
 * 修正前のsnapshotには無いためnullになり、その場合は申請行のorganization_id、
 * それも無ければ申請者の所属で判定する。#787）。
 */
public record RouteSnapshot(Long routeId, Integer versionNo, Long organizationId,
                             List<RouteStepGroup> steps, Long targetOrganizationId) {

    /** 旧snapshot・既存test fixture互換。対象組織は不明（null）として扱う。 */
    public RouteSnapshot(Long routeId, Integer versionNo, Long organizationId,
                         List<RouteStepGroup> steps) {
        this(routeId, versionNo, organizationId, steps, null);
    }
}
