package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.service.health.HealthServiceImpl;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * #1437: 新しい入口（健康管理）に空・null・文字の番号・大きい数・形の違う値を送っても
 * 500でなく項目名つき400になること。Mapで受ける入口の解析を固定する。
 */
class HealthInvalidInputIssue1437ControllerTest {

    private final HealthServiceImpl health = mock(HealthServiceImpl.class);
    private final HealthApiControllers.CheckupController checkups =
            new HealthApiControllers.CheckupController(health);
    private final HealthApiControllers.InterviewController interviews =
            new HealthApiControllers.InterviewController(health);
    private final HealthApiControllers.StressController stress =
            new HealthApiControllers.StressController(health);
    private final HealthApiControllers.ProfileController profile =
            new HealthApiControllers.ProfileController(health);
    private final HealthApiControllers.WorkerController workers =
            new HealthApiControllers.WorkerController(health);

    private static Map<String, Object> body(Object... keyValues) {
        Map<String, Object> body = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            body.put((String) keyValues[i], keyValues[i + 1]);
        }
        return body;
    }

    private static void assertFieldInvalid(Runnable action, String field) {
        BusinessException e = assertThrows(BusinessException.class, action::run, field);
        assertEquals(400, e.getCode(), field);
        assertEquals("error.validation.fieldInvalid", e.getMessageKey(), field);
        assertEquals(field, e.getArgs()[0], field);
    }

    @Test
    void 健診計画は文字や大きい数の事業場と年度を400で断る() {
        assertFieldInvalid(() -> checkups.createPlan(body("workplaceId", "abc")), "workplaceId");
        assertFieldInvalid(() -> checkups.createPlan(body("workplaceId", "99999999999999999999")),
                "workplaceId");
        assertFieldInvalid(() -> checkups.createPlan(body("workplaceId", 1.5)), "workplaceId");
        assertFieldInvalid(() -> checkups.createPlan(body("fiscalYear", "abc")), "fiscalYear");
        assertFieldInvalid(() -> checkups.createPlan(body("fiscalYear", 999999999)), "fiscalYear");
        assertFieldInvalid(() -> checkups.createPlan(body("checkupType", 123)), "checkupType");
        verifyNoInteractions(health);

        // 数字の文字列と数値は今までどおり通る
        checkups.createPlan(body("workplaceId", "3", "fiscalYear", 2026, "checkupType", "PERIODIC"));
        verify(health).createCheckupPlan(3L, 2026, "PERIODIC");
        // 空の本文は既定値で計画を作る（従来動作）
        checkups.createPlan(body());
        verify(health).createCheckupPlan(null, null, null);
    }

    @Test
    void 健診保存はcheckupが無い本文を400で断る() {
        BusinessException e1 = assertThrows(BusinessException.class,
                () -> checkups.save(new HealthApiControllers.CheckupController.SaveRequest(null, null)));
        assertEquals(400, e1.getCode());
        assertEquals("error.health.checkupInvalid", e1.getMessageKey());
        BusinessException e2 = assertThrows(BusinessException.class,
                () -> checkups.update(1L, new HealthApiControllers.CheckupController.SaveRequest(null, null)));
        assertEquals(400, e2.getCode());
        assertEquals("error.health.checkupInvalid", e2.getMessageKey());
        verifyNoInteractions(health);
    }

    @Test
    void 報告提出記録は空とnullと文字と大きい数を400で断る() {
        assertFieldInvalid(() -> checkups.reportSubmitted(body()), "workplaceId");
        assertFieldInvalid(() -> checkups.reportSubmitted(
                body("workplaceId", null, "fiscalYear", null, "submittedDate", null)), "workplaceId");
        assertFieldInvalid(() -> checkups.reportSubmitted(
                body("workplaceId", "abc", "submittedDate", "2026-04-01")), "workplaceId");
        assertFieldInvalid(() -> checkups.reportSubmitted(
                body("workplaceId", "99999999999999999999", "submittedDate", "2026-04-01")), "workplaceId");
        assertFieldInvalid(() -> checkups.reportSubmitted(
                body("workplaceId", 1, "fiscalYear", "abc", "submittedDate", "2026-04-01")), "fiscalYear");
        assertFieldInvalid(() -> checkups.reportSubmitted(
                body("workplaceId", 1, "submittedDate", null)), "submittedDate");
        assertFieldInvalid(() -> checkups.reportSubmitted(
                body("workplaceId", 1, "submittedDate", "2026/04/01")), "submittedDate");
        assertFieldInvalid(() -> checkups.reportSubmitted(
                body("workplaceId", 1, "submittedDate", 20260401)), "submittedDate");
        verifyNoInteractions(health);

        checkups.reportSubmitted(body("workplaceId", 1, "fiscalYear", 2026, "submittedDate", "2026-04-01"));
        verify(health).recordCheckupReportSubmitted(1L, 2026, LocalDate.of(2026, 4, 1));
    }

    @Test
    void 制限共有は空と文字の上長番号を400で断り制限文のnullを文字に化けさせない() {
        assertFieldInvalid(() -> checkups.shareRestriction(1L, body()), "managerUserId");
        assertFieldInvalid(() -> checkups.shareRestriction(1L,
                body("managerUserId", null, "restrictionNote", null)), "managerUserId");
        assertFieldInvalid(() -> checkups.shareRestriction(1L,
                body("managerUserId", "abc", "restrictionNote", "制限")), "managerUserId");
        assertFieldInvalid(() -> checkups.shareRestriction(1L,
                body("managerUserId", 2, "restrictionNote", 123)), "restrictionNote");
        verify(health, never()).shareRestriction(any(), any(), any());

        // 制限文が無いときは "null" という文字でなくnullを渡し、serviceの必須検証で断る
        checkups.shareRestriction(1L, body("managerUserId", 2));
        verify(health).shareRestriction(eq(1L), eq(2L), isNull());
    }

    @Test
    void 面接指導作成は空とnullと文字を400で断る() {
        assertFieldInvalid(() -> interviews.create(body()), "workerId");
        assertFieldInvalid(() -> interviews.create(
                body("workerId", null, "month", null, "notifyWorker", null)), "workerId");
        assertFieldInvalid(() -> interviews.create(body("workerId", "abc")), "workerId");
        assertFieldInvalid(() -> interviews.create(body("workerId", 1, "month", "2026/04")), "month");
        assertFieldInvalid(() -> interviews.create(body("workerId", 1, "month", 202604)), "month");
        assertFieldInvalid(() -> interviews.create(body("workerId", 1, "notifyWorker", "yes")),
                "notifyWorker");
        verifyNoInteractions(health);

        interviews.create(body("workerId", 1, "month", "2026-04", "notifyWorker", true));
        verify(health).createInterview(1L, java.time.YearMonth.of(2026, 4), true);
    }

    @Test
    void 集団分析は本文が無いと400で閲覧者付与は空と文字を400で断る() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> stress.saveGroupAnalysis(1L, null));
        assertEquals(400, e.getCode());
        assertEquals("error.health.groupAnalysisInvalid", e.getMessageKey());

        assertFieldInvalid(() -> stress.grantViewer(1L, body()), "userId");
        assertFieldInvalid(() -> stress.grantViewer(1L,
                body("userId", null, "expiresOn", null)), "userId");
        assertFieldInvalid(() -> stress.grantViewer(1L,
                body("userId", "abc", "expiresOn", "2027-03-31")), "userId");
        assertFieldInvalid(() -> stress.grantViewer(1L,
                body("userId", 2, "expiresOn", "来年")), "expiresOn");
        verify(health, never()).grantGroupViewer(any(), any(), any());

        stress.grantViewer(1L, body("userId", 2, "expiresOn", "2027-03-31"));
        verify(health).grantGroupViewer(1L, 2L, LocalDate.of(2027, 3, 31));
    }

    @Test
    void 本人の面接申出は文字の番号を400で断る() {
        assertFieldInvalid(() -> profile.requestInterview(body("interviewId", "abc")), "interviewId");
        assertFieldInvalid(() -> profile.requestInterview(
                body("stressRoundId", "99999999999999999999")), "stressRoundId");
        assertFieldInvalid(() -> profile.requestInterview(body("triggerType", 123)), "triggerType");
        verifyNoInteractions(health);

        // 空の本文は従来どおり申出として扱う
        profile.requestInterview(null);
        verify(health).requestOwnInterview(null, null, null);
    }

    @Test
    void 同型入口もnull本文と形の違う値を500にしない_自review() {
        // PUTのnull本文はserviceの必須検証（400）へ寄せる。controllerで落ちない。
        workers.updateWorkplace(1L, null);
        verify(health).saveWorkplace(null);
        workers.updateWorker(1L, null);
        verify(health).saveWorker(null);
        interviews.update(1L, null);
        verify(health).saveInterview(null, null);
        stress.update(1L, null);
        verify(health).saveStressRound(null, null);

        // 提出確認・案内・ストレス報告提出もMap解析をそろえる。
        // 文字の "true" を「確認しない」に化けさせない。
        assertFieldInvalid(() -> checkups.confirmSubmission(1L, body("confirm", "true")), "confirm");
        assertFieldInvalid(() -> checkups.confirmSubmission(1L, null), "confirm");
        assertFieldInvalid(() -> stress.invite(1L, body("reminderOnly", "yes")), "reminderOnly");
        assertFieldInvalid(() -> stress.reportSubmitted(1L, body()), "submittedDate");
        assertFieldInvalid(() -> stress.reportSubmitted(1L, body("submittedDate", "2026/04/01")),
                "submittedDate");
        verify(health, never()).confirmSubmittedDocument(any(), org.mockito.ArgumentMatchers.anyBoolean());
        verify(health, never()).inviteStressTargets(any(), org.mockito.ArgumentMatchers.anyBoolean());
        verify(health, never()).recordStressReportSubmitted(any(), any());

        checkups.confirmSubmission(1L, body("confirm", true));
        verify(health).confirmSubmittedDocument(1L, true);
        stress.reportSubmitted(1L, body("submittedDate", "2026-04-01"));
        verify(health).recordStressReportSubmitted(1L, LocalDate.of(2026, 4, 1));
    }
}
