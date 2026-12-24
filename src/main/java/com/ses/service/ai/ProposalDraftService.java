package com.ses.service.ai;

import com.ses.dto.ai.ProposalDraftDto;
import com.ses.service.ai.copilot.CopilotExecutionContext;

import java.math.BigDecimal;

public interface ProposalDraftService {
    /**
     * エンジニアIDと案件IDから提案の下書き文を生成する
     * @param engineerId エンジニアID
     * @param projectId 案件ID
     * @return 提案下書き情報
     */
    ProposalDraftDto generateDraft(Long engineerId, Long projectId);

    /** 同一legacy boundary snapshotをgatewayまで渡す。未実装の互換経路はfail-closed。 */
    default ProposalDraftDto generateDraft(Long engineerId, Long projectId,
                                            CopilotExecutionContext context) {
        throw com.ses.common.exception.BusinessException.of(403, "EXECUTION_CONTEXT_REQUIRED");
    }

    /**
     * 画面で入力した提案単価つき（#1213）。客先向け提案文へ渡す単価はこの値だけで、
     * 希望単価・案件単価レンジ・規則判定・要員の社内状態は渡さない。
     * 未入力（null・0以下）の場合は単価に触れない文にする。未実装の互換経路はfail-closed。
     */
    default ProposalDraftDto generateDraft(Long engineerId, Long projectId,
                                            CopilotExecutionContext context,
                                            BigDecimal proposedUnitPrice) {
        throw com.ses.common.exception.BusinessException.of(403, "EXECUTION_CONTEXT_REQUIRED");
    }
}
