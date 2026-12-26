package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.controller.api.AssetInventoryApiController;
import com.ses.controller.api.BpCompanyApiController;
import com.ses.dto.compliance.ComplianceAdoptionRequest;
import com.ses.dto.compliance.ComplianceVerificationRevokeRequest;
import com.ses.entity.EngineerFollowup;
import com.ses.entity.ExternalAccountSystem;
import com.ses.entity.InterviewSchedule;
import com.ses.entity.LicensePlan;
import com.ses.entity.ProjectPosition;
import com.ses.service.interview.InterviewService;
import com.ses.service.interview.InterviewServiceImpl;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * #1445: 異常値入力（長文5,000文字・負数・過大数）が500や不正保存にならず、
 * 項目名の分かる400で拒否されることの回帰テスト。
 */
class InvalidInputIssue1445Test {

    private static final String LONG = "x".repeat(5000);
    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private void assertViolation(Object bean, String messageKey) {
        var violations = validator.validate(bean);
        assertTrue(violations.stream().anyMatch(v -> messageKey.equals(v.getMessage())),
                () -> "expected " + messageKey + " in " + violations);
    }

    private void assertBusiness400(Runnable action, String messageKey) {
        BusinessException e = assertThrows(BusinessException.class, action::run);
        assertEquals(400, e.getCode());
        assertEquals(messageKey, e.getMessageKey());
    }

    @Test
    void assetInventoryRunRejectsItemCheckFieldsAndLongValues() {
        var req = new AssetInventoryApiController.StartRunRequest();
        req.setDiscrepancyType(LONG);
        req.setDiscrepancyReason(LONG);
        req.setObservedLocation(LONG);
        assertViolation(req, "error.asset.inventory.validation.discrepancyTypeTooLong");
        assertViolation(req, "error.asset.inventory.validation.discrepancyReasonTooLong");
        assertViolation(req, "error.asset.inventory.validation.observedLocationTooLong");

        var controller = new AssetInventoryApiController(mock(com.ses.service.AssetInventoryService.class));
        var shortReq = new AssetInventoryApiController.StartRunRequest();
        shortReq.setDiscrepancyType("MATCH");
        assertBusiness400(() -> controller.startRun(shortReq),
                "error.asset.inventory.validation.itemCheckFieldsOnRun");

        // 明細確認側の既存検証も維持されていること
        var check = new AssetInventoryApiController.ItemCheckRequest();
        check.setDiscrepancyType(LONG);
        check.setDiscrepancyReason(LONG);
        check.setObservedLocation(LONG);
        assertViolation(check, "error.asset.inventory.validation.discrepancyTypeTooLong");
        assertViolation(check, "error.asset.inventory.validation.discrepancyReasonTooLong");
        assertViolation(check, "error.asset.inventory.validation.observedLocationTooLong");
    }

    @Test
    void bpComplianceApplicabilityRejectsLongAndUnknownValues() {
        var req = new BpCompanyApiController.ApplicabilityReq();
        req.setApplicability(LONG);
        assertViolation(req, "error.bpCompany.validation.complianceApplicabilityTooLong");

        var service = new BpCompanyServiceImpl(null, null, null, null, null);
        assertBusiness400(() -> service.updateComplianceApplicability(1L, LONG, null, 1L),
                "error.bpCompany.validation.complianceApplicabilityInvalid");
        assertBusiness400(() -> service.updateComplianceApplicability(1L, "UNKNOWN", null, 1L),
                "error.bpCompany.validation.complianceApplicabilityInvalid");
    }

    @Test
    void complianceRevokeRejectsLongIdempotencyKey() {
        var verification = new ComplianceVerificationRevokeRequest();
        verification.setIdempotencyKey(LONG);
        assertViolation(verification, "compliance.gate.idempotencyKeyTooLong");
        var adoption = new ComplianceAdoptionRequest();
        adoption.setIdempotencyKey(LONG);
        assertViolation(adoption, "compliance.gate.idempotencyKeyTooLong");

        var verificationService = new ComplianceExternalReviewVerificationServiceImpl(
                null, null, null, null, null, null, null, null, null);
        assertBusiness400(() -> verificationService.revoke(1L, "reason", 1L, LONG),
                "compliance.gate.idempotencyKeyTooLong");
        var adoptionService = new ComplianceExternalReviewAdoptionServiceImpl(
                null, null, null, null, null, null, null, null);
        assertBusiness400(() -> adoptionService.revoke(1L, "reason", LONG),
                "compliance.gate.idempotencyKeyTooLong");
    }

    @Test
    void engineerFollowupRejectsLongType() {
        var followup = new EngineerFollowup();
        followup.setFollowupType(LONG);
        assertViolation(followup, "error.engineerFollowup.validation.typeTooLong");
    }

    @Test
    void externalAccountSystemRejectsInvalidIsActive() {
        var negative = new ExternalAccountSystem();
        negative.setIsActive(-1);
        assertViolation(negative, "error.externalAccount.validation.isActiveInvalid");
        var huge = new ExternalAccountSystem();
        huge.setIsActive(Integer.MAX_VALUE);
        assertViolation(huge, "error.externalAccount.validation.isActiveInvalid");

        var service = new ExternalAccountServiceImpl(
                null, null, null, null, null, null, null, null, null, null);
        assertBusiness400(() -> service.saveSystem(negative),
                "error.externalAccount.validation.isActiveInvalid");
        assertBusiness400(() -> service.saveSystem(huge),
                "error.externalAccount.validation.isActiveInvalid");
    }

    @Test
    void licensePlanRejectsNegativeAllocatedCount() {
        var plan = new LicensePlan();
        plan.setAllocatedCount(-1);
        assertViolation(plan, "error.license.validation.allocatedCountNegative");

        plan.setPlanCode("LIC-1");
        plan.setPlanName("Plan");
        plan.setSeatLimit(10);
        var service = new LicenseServiceImpl(mock(com.ses.mapper.LicensePlanMapper.class),
                mock(com.ses.mapper.LicenseAssignmentMapper.class),
                mock(AssetAssigneeValidator.class));
        assertBusiness400(() -> service.savePlan(plan, 1L),
                "error.license.validation.allocatedCountNegative");
    }

    @Test
    void projectPositionRejectsLongSkillsJsonAndStatus() {
        var position = new ProjectPosition();
        position.setSkillsJson(LONG);
        position.setStatus(LONG);
        assertViolation(position, "error.staffing.validation.skillsJsonTooLong");
        assertViolation(position, "error.staffing.validation.statusTooLong");

        var service = new PositionServiceImpl(null, null, null, Clock.systemDefaultZone());
        assertBusiness400(() -> service.create(position),
                "error.staffing.validation.skillsJsonTooLong");
        var statusOnly = new ProjectPosition();
        statusOnly.setStatus(LONG);
        assertBusiness400(() -> service.create(statusOnly),
                "error.staffing.validation.statusTooLong");
    }

    @Test
    void priceNegotiationCreateRejectsAgreedAmount() {
        var controller = new BpCompanyApiController(null, null, null, null);
        var req = new BpCompanyApiController.PriceNegotiationReq();
        req.setRequestedAmount(BigDecimal.valueOf(1000));
        req.setSummary("summary");
        req.setCounterpartName("counterpart");
        req.setAgreedAmount(BigDecimal.valueOf(-1));
        assertBusiness400(() -> controller.requestNegotiation(1L, req),
                "error.bpPriceNegotiation.validation.agreedAmountOnCreate");
    }

    @Test
    void interviewNotesAliasAndMemoLengthRejected() throws Exception {
        // notes は社内メモのaliasとして受け、長文はメモ上限で400にする
        String json = "{\"subjectType\":\"CANDIDATE\",\"subjectId\":1,\"kind\":\"RECRUIT_INTERVIEW\","
                + "\"startAt\":\"2026-12-27T10:00:00\",\"notes\":\"" + LONG + "\"}";
        var request = new ObjectMapper()
                .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
                .readValue(json, InterviewService.SaveRequest.class);
        assertEquals(LONG, request.internalMemo());

        InterviewSchedule schedule = new InterviewSchedule();
        schedule.setSubjectType("CANDIDATE");
        schedule.setSubjectId(1L);
        schedule.setKind("RECRUIT_INTERVIEW");
        schedule.setStartAt(LocalDateTime.of(2026, 12, 27, 10, 0));
        schedule.setEndAt(LocalDateTime.of(2026, 12, 27, 11, 0));
        schedule.setLocationType("ONSITE");
        schedule.setInternalMemo(request.internalMemo());

        var constructor = InterviewServiceImpl.class.getDeclaredConstructors()[0];
        Object[] args = new Object[constructor.getParameterCount()];
        Arrays.fill(args, null);
        // Clock引数だけ実物を入れる（validateでは使わないがnull前提の他処理と混同しない）
        for (int i = 0; i < constructor.getParameterTypes().length; i++) {
            if (constructor.getParameterTypes()[i] == Clock.class) {
                args[i] = Clock.systemDefaultZone();
            }
        }
        Object service = constructor.newInstance(args);
        Method validate = InterviewServiceImpl.class.getDeclaredMethod("validate", InterviewSchedule.class);
        validate.setAccessible(true);
        InvocationTargetException e = assertThrows(InvocationTargetException.class,
                () -> validate.invoke(service, schedule));
        assertTrue(e.getCause() instanceof BusinessException);
        BusinessException business = (BusinessException) e.getCause();
        assertEquals(400, business.getCode());
        assertEquals("error.interview.internalMemoTooLong", business.getMessageKey());
    }
}
