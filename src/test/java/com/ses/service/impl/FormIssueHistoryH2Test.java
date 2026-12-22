package com.ses.service.impl;

import com.ses.mapper.FormIssueHistoryMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 帳票発行履歴（#858項目4・5）の upsert 実SQL検証。
 * 2回目以降は回数だけが進み、初回発行日時と snapshot は上書きされない。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class FormIssueHistoryH2Test {

    @Autowired
    private FormIssueHistoryService service;

    @Autowired
    private FormIssueHistoryMapper mapper;

    @Test
    void 発行を重ねても初回発行日時とsnapshotは変わらない() {
        long formId = 987_001L;
        FormIssueHistoryService.IssueState first = service.recordIssue(
                "default", FormIssueHistoryService.SALES_ORDER, formId,
                "旧担当", "旧基本契約", LocalDate.of(2025, 4, 1));
        assertThat(first.issueCount()).isEqualTo(1);
        assertThat(first.reissue()).isFalse();

        FormIssueHistoryService.IssueState second = service.recordIssue(
                "default", FormIssueHistoryService.SALES_ORDER, formId,
                "新担当", "新基本契約", LocalDate.of(2026, 4, 1));
        assertThat(second.issueCount()).isEqualTo(2);
        assertThat(second.reissue()).isTrue();
        assertThat(second.firstIssuedAt()).isEqualTo(first.firstIssuedAt());
        assertThat(second.staffName()).isEqualTo("旧担当");
        assertThat(second.basicContractName()).isEqualTo("旧基本契約");
        assertThat(second.basicContractDate()).isEqualTo(LocalDate.of(2025, 4, 1));

        // 補償で回数が戻り、初回分まで戻すと行が消えて次回が初回になる
        service.compensate("default", FormIssueHistoryService.SALES_ORDER, formId);
        assertThat(mapper.selectByForm("default", "SALES_ORDER", formId).getIssueCount())
                .isEqualTo(1);
        service.compensate("default", FormIssueHistoryService.SALES_ORDER, formId);
        assertThat(mapper.selectByForm("default", "SALES_ORDER", formId)).isNull();
    }

    @Test
    void snapshot固定だけでは数えず最初の交付が1回目になる() {
        long formId = 987_003L;
        // 発行操作（PDFを渡さない）では snapshot だけを固定する（PR #961 高2）。
        service.captureSnapshot("default", FormIssueHistoryService.BP_ORDER, formId,
                "発行時担当", null, null);
        FormIssueHistoryService.IssueState captured = service.peek(
                "default", FormIssueHistoryService.BP_ORDER, formId, "現在担当", null, null);
        assertThat(captured.issueCount()).isZero();
        assertThat(captured.firstIssuedAt()).isNull();
        assertThat(captured.reissue()).isFalse();
        assertThat(captured.staffName()).isEqualTo("発行時担当");

        // 最初の交付が1回目（印なし）で初回発行日時が刻まれる。
        FormIssueHistoryService.IssueState first = service.recordIssue(
                "default", FormIssueHistoryService.BP_ORDER, formId, "現在担当", null, null);
        assertThat(first.issueCount()).isEqualTo(1);
        assertThat(first.reissue()).isFalse();
        assertThat(first.firstIssuedAt()).isNotNull();
        assertThat(first.staffName()).isEqualTo("発行時担当");

        // 2回目の交付は再発行。snapshot再固定でも回数・初回日時・担当は変わらない。
        service.captureSnapshot("default", FormIssueHistoryService.BP_ORDER, formId,
                "別担当", null, null);
        FormIssueHistoryService.IssueState second = service.recordIssue(
                "default", FormIssueHistoryService.BP_ORDER, formId, "別担当", null, null);
        assertThat(second.issueCount()).isEqualTo(2);
        assertThat(second.reissue()).isTrue();
        assertThat(second.firstIssuedAt()).isEqualTo(first.firstIssuedAt());
        assertThat(second.staffName()).isEqualTo("発行時担当");
    }

    @Test
    void tenantと帳票種別が違えば別の履歴になる() {
        long formId = 987_002L;
        service.recordIssue("default", FormIssueHistoryService.INVOICE, formId, "担当", null, null);
        FormIssueHistoryService.IssueState other = service.recordIssue(
                "other", FormIssueHistoryService.INVOICE, formId, "担当", null, null);
        assertThat(other.issueCount()).isEqualTo(1);
        FormIssueHistoryService.IssueState quotation = service.recordIssue(
                "default", FormIssueHistoryService.QUOTATION, formId, "担当", null, null);
        assertThat(quotation.issueCount()).isEqualTo(1);
    }
}
