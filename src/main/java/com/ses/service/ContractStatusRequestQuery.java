package com.ses.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.dto.contract.ContractStatusRequestDto;
import com.ses.entity.ApprovalRequest;
import com.ses.mapper.ApprovalActionMapper;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.service.approval.ApprovalActionComments;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 契約の一覧・詳細へ、状態変更の申請の状況を渡す（#1595）。
 * 状態変更は承認の後に反映されるため、申請しただけでは「準備中」のままに見え、理由が分からなかった。
 * 閲覧範囲は呼出側（契約の一覧・詳細）が確かめた契約IDだけを受け取る。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContractStatusRequestQuery {

    private static final List<String> REQUEST_TYPES = List.of("contract.activate", "contract.status");

    private final ApprovalRequestMapper approvalRequestMapper;
    private final ApprovalActionMapper approvalActionMapper;
    private final ObjectMapper objectMapper;

    /** 契約ID → 反映されていない最新の申請。無い契約は含めない。 */
    public Map<Long, ContractStatusRequestDto> latest(Collection<Long> contractIds, String tenantId) {
        List<Long> ids = contractIds == null ? List.of()
                : contractIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, ApprovalRequest> latest = new HashMap<>();
        approvalRequestMapper.selectList(new LambdaQueryWrapper<ApprovalRequest>()
                        .eq(ApprovalRequest::getTenantId, tenantId)
                        .eq(ApprovalRequest::getTargetType, "CONTRACT")
                        .in(ApprovalRequest::getRequestType, REQUEST_TYPES)
                        .in(ApprovalRequest::getTargetId, ids)
                        .orderByAsc(ApprovalRequest::getId))
                .forEach(request -> latest.put(request.getTargetId(), request));
        latest.values().removeIf(request -> "approved".equals(request.getStatus()));
        Map<Long, String> comments = ApprovalActionComments.latestRejectOrReturnComments(approvalActionMapper,
                tenantId, latest.values().stream()
                        .filter(r -> "rejected".equals(r.getStatus()) || "returned".equals(r.getStatus()))
                        .map(ApprovalRequest::getId).toList());
        Map<Long, ContractStatusRequestDto> result = new HashMap<>();
        latest.forEach((contractId, request) -> result.put(contractId, new ContractStatusRequestDto(
                requestedStatus(request), request.getStatus(), comments.get(request.getId()),
                request.getRequestedAt(), request.getId(), request.getRequestNo())));
        return result;
    }

    private String requestedStatus(ApprovalRequest request) {
        if ("contract.activate".equals(request.getRequestType())) {
            return "稼動中";
        }
        try {
            JsonNode payload = request.getPayloadJson() == null ? null : objectMapper.readTree(request.getPayloadJson());
            JsonNode status = payload == null ? null : payload.get("status");
            return status == null || status.asText().isBlank() ? null : status.asText();
        } catch (java.io.IOException | RuntimeException e) {
            log.warn("契約の状態変更の申請内容を読めません: approvalRequestId={}", request.getId());
            return null;
        }
    }
}
