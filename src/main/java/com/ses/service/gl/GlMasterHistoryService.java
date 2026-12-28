package com.ses.service.gl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.entity.gl.GlMasterHistory;
import com.ses.mapper.gl.GlMasterHistoryMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/** 会計マスタ変更履歴（m_gl_master_history）への追記専用記録サービス。 */
@Service
@RequiredArgsConstructor
public class GlMasterHistoryService {

    private final GlMasterHistoryMapper historyMapper;
    private final ObjectMapper objectMapper;

    public void record(String tenantId,
                       Long legalEntityId,
                       String masterType,
                       Long masterId,
                       String operation,
                       Object before,
                       Object after,
                       Long changedBy,
                       String changedByName,
                       String reason) {
        GlMasterHistory history = new GlMasterHistory();
        history.setTenantId(tenantId);
        history.setLegalEntityId(legalEntityId);
        history.setMasterType(masterType);
        history.setMasterId(masterId);
        history.setOperation(operation);
        history.setBeforeJson(before == null ? null : toJson(before));
        history.setAfterJson(toJson(after));
        history.setChangedBy(changedBy);
        history.setChangedByName(changedByName);
        history.setChangedAt(LocalDateTime.now());
        history.setReason(reason);
        historyMapper.insert(history);
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("マスタ履歴JSONのシリアライズに失敗しました", e);
        }
    }
}
