package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.Asset;
import com.ses.entity.AssetAssignment;
import com.ses.entity.ExternalAccountReference;
import com.ses.entity.LicenseAssignment;
import com.ses.mapper.SysUserMapper;
import com.ses.service.*;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/my/assets")
@RequiredArgsConstructor
@PreAuthorize("hasRole('要員')")
public class MyAssetApiController {

    private final AssetAssignmentService assetAssignmentService;
    private final AssetService assetService;
    private final ExternalAccountService externalAccountService;
    private final LicenseService licenseService;
    private final EngineerAccountLinkService engineerAccountLinkService;

    private final SysUserMapper sysUserMapper;
    private final com.ses.mapper.ExternalAccountSystemMapper externalAccountSystemMapper;
    private final com.ses.mapper.LicensePlanMapper licensePlanMapper;

    private Long resolveCurrentEngineerId() {
        Long userId = resolveCurrentUserId();
        if (userId == null) {
            throw BusinessException.of(401, "error.unauthorized");
        }
        Long engineerId = engineerAccountLinkService.findEngineerIdByUserId(userId);
        if (engineerId == null) {
            throw BusinessException.of(403, "error.my.notLinked");
        }
        return engineerId;
    }

    private Long resolveCurrentUserId() {
        Long userId = SecurityUtils.currentUserId();
        if (userId != null) {
            return userId;
        }
        org.springframework.security.core.Authentication auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getName())) {
            com.ses.entity.SysUser user = sysUserMapper.selectByUsername(auth.getName());
            if (user != null) {
                return user.getId();
            }
        }
        return null;
    }

    @GetMapping
    public ApiResult<Map<String, Object>> getMyAssetsSummary() {
        Long engineerId = resolveCurrentEngineerId();

        // 1. 有効貸与資産
        List<AssetAssignment> assignments = assetAssignmentService.getActiveAssignmentsByAssignee("ENGINEER", engineerId);
        List<Map<String, Object>> assetList = new ArrayList<>();
        for (AssetAssignment as : assignments) {
            Asset asset = assetService.getById(as.getAssetId());
            if (asset != null) {
                Map<String, Object> map = new HashMap<>();
                map.put("assignmentId", as.getId());
                map.put("assetId", asset.getId());
                map.put("assetTag", asset.getAssetTag());
                map.put("assetName", asset.getAssetName());
                map.put("category", asset.getCategory());
                map.put("serialNo", asset.getSerialNo());
                map.put("startDate", as.getStartDate());
                map.put("expectedReturnDate", as.getExpectedReturnDate());
                map.put("status", asset.getStatus());
                map.put("note", as.getNote());
                assetList.add(map);
            }
        }

        // 2. 有効外部アカウント参照（システム名を詰め、内部IDだけの表示を避ける。#297）
        List<ExternalAccountReference> accounts = externalAccountService.getActiveAccountsForSelfEngineer(engineerId);
        java.util.Set<Long> systemIds = new java.util.HashSet<>();
        accounts.forEach(account -> {
            if (account.getSystemId() != null) systemIds.add(account.getSystemId());
        });
        if (!systemIds.isEmpty()) {
            java.util.Map<Long, String> systemNames = new java.util.HashMap<>();
            externalAccountSystemMapper.selectBatchIds(systemIds)
                    .forEach(system -> systemNames.put(system.getId(), system.getSystemName()));
            accounts.forEach(account -> account.setSystemName(systemNames.get(account.getSystemId())));
        }

        // 3. 有効ライセンス割当（プラン名を詰める。#297）
        List<LicenseAssignment> licenses = licenseService.getActiveAssignmentsByAssignee("ENGINEER", engineerId);
        java.util.Set<Long> planIds = new java.util.HashSet<>();
        licenses.forEach(license -> {
            if (license.getPlanId() != null) planIds.add(license.getPlanId());
        });
        if (!planIds.isEmpty()) {
            java.util.Map<Long, String> planNames = new java.util.HashMap<>();
            licensePlanMapper.selectBatchIds(planIds)
                    .forEach(plan -> planNames.put(plan.getId(), plan.getPlanName()));
            licenses.forEach(license -> license.setPlanName(planNames.get(license.getPlanId())));
        }

        Map<String, Object> data = new HashMap<>();
        data.put("assets", assetList);
        data.put("accounts", accounts);
        data.put("licenses", licenses);

        return ApiResult.success(data);
    }

    @PostMapping("/report-lost")
    public ApiResult<Asset> reportLostSelf(@RequestBody LostReportRequest req) {
        Long engineerId = resolveCurrentEngineerId();
        Long userId = SecurityUtils.currentUserId();

        if (req == null || req.getAssetId() == null) {
            throw BusinessException.of(400, "error.my.assets.assetRequired");
        }
        // #505: 空白のみの状況詳細は確認・送信の前にサーバーでも弾く（画面検証の迂回防止）。
        String incidentDetails = req.getIncidentDetails() == null ? "" : req.getIncidentDetails().trim();
        if (incidentDetails.isEmpty()) {
            throw BusinessException.of(400, "error.my.assets.lostDetailsRequired");
        }
        if (incidentDetails.length() > 2000) {
            throw BusinessException.of(400, "error.my.assets.lostDetailsTooLong");
        }

        // 本人に貸与されている資産か検証
        List<AssetAssignment> activeList = assetAssignmentService.getActiveAssignmentsByAssignee("ENGINEER", engineerId);
        boolean isMine = activeList.stream().anyMatch(a -> a.getAssetId().equals(req.getAssetId()));
        if (!isMine) {
            throw BusinessException.of(403, "error.my.assets.lostNotMine");
        }

        Asset lostAsset = assetService.reportLost(req.getAssetId(), incidentDetails, userId, null);

        return ApiResult.success(lostAsset);
    }

    @Data
    public static class LostReportRequest {
        private Long assetId;
        private String incidentDetails;
    }
}
