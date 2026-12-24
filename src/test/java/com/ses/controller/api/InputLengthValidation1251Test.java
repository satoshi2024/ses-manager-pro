package com.ses.controller.api;

import com.ses.dto.compliance.ComplianceMappingCreateRequest;
import com.ses.dto.compliance.ComplianceMappingSourceInput;
import com.ses.dto.compliance.ComplianceReviewerTypeRequest;
import com.ses.dto.compliance.ComplianceSubjectRequest;
import com.ses.dto.compliance.ComplianceVerificationMethodRequest;
import com.ses.dto.compliance.ComplianceVerificationRecordRequest;
import com.ses.dto.compliance.ComplianceVerificationSourceRequest;
import com.ses.dto.project.ProjectSaveDto;
import com.ses.entity.ExternalAccountSystem;
import com.ses.entity.LicensePlan;
import com.ses.entity.ProjectPosition;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1251: 長すぎる文字・範囲外の数がDBエラー500にならず、項目が分かる検証エラーになること。
 */
class InputLengthValidation1251Test {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private Set<String> messages(Object bean) {
        return validator.validate(bean).stream()
                .map(v -> v.getMessage()).collect(Collectors.toSet());
    }

    private static String repeat(int n) {
        return "あ".repeat(n);
    }

    @Test
    void positionRejectsTooLongAndOutOfRangePrices() {
        ProjectPosition p = new ProjectPosition();
        p.setPositionNo(repeat(51));
        p.setRoleName(repeat(201));
        p.setRequiredCount(1);
        p.setLocation(repeat(256));
        p.setAllocationPercent(new BigDecimal("100"));
        p.setUnitPriceMin(new BigDecimal("-1"));
        p.setUnitPriceMax(new BigDecimal("10000000000"));
        Set<String> m = messages(p);
        assertTrue(m.contains("error.staffing.validation.positionNoTooLong"), m.toString());
        assertTrue(m.contains("error.staffing.validation.roleNameTooLong"), m.toString());
        assertTrue(m.contains("error.staffing.validation.locationTooLong"), m.toString());
        assertTrue(m.contains("error.project.validation.unitPriceMinNegative"), m.toString());
        assertTrue(m.contains("error.project.validation.unitPriceMaxDigits"), m.toString());
    }

    @Test
    void projectRejectsTooLongAndInvalidEnumValues() {
        ProjectSaveDto dto = new ProjectSaveDto();
        dto.setProjectName("案件");
        dto.setCustomerId(1L);
        dto.setWorkLocation(repeat(201));
        dto.setCommercialFlow(repeat(51));
        dto.setDescription(repeat(16384));
        dto.setRemarks(repeat(16384));
        dto.setStatus(repeat(100));
        dto.setPriority("最優先");
        dto.setRemoteType("在宅");
        Set<String> m = messages(dto);
        assertTrue(m.contains("error.project.validation.workLocationTooLong"), m.toString());
        assertTrue(m.contains("error.project.validation.commercialFlowTooLong"), m.toString());
        assertTrue(m.contains("error.project.validation.descriptionTooLong"), m.toString());
        assertTrue(m.contains("error.project.validation.remarksTooLong"), m.toString());
        assertTrue(m.contains("error.project.validation.statusInvalid"), m.toString());
        assertTrue(m.contains("error.project.validation.priorityInvalid"), m.toString());
        assertTrue(m.contains("error.project.validation.remoteTypeInvalid"), m.toString());
    }

    @Test
    void complianceRejectsTooLongNamesAndCodes() {
        ComplianceVerificationMethodRequest method = new ComplianceVerificationMethodRequest();
        method.setMethodCode(repeat(51));
        method.setMethodName(repeat(201));
        assertTrue(messages(method).contains("error.compliance.validation.methodCodeTooLong"));
        assertTrue(messages(method).contains("error.compliance.validation.methodNameTooLong"));

        ComplianceVerificationSourceRequest source = new ComplianceVerificationSourceRequest();
        source.setSourceCode(repeat(51));
        source.setSourceName(repeat(201));
        assertTrue(messages(source).contains("error.compliance.validation.sourceCodeTooLong"));
        assertTrue(messages(source).contains("error.compliance.validation.sourceNameTooLong"));

        ComplianceSubjectRequest subject = new ComplianceSubjectRequest();
        subject.setSubjectCode(repeat(101));
        subject.setDisplayName(repeat(201));
        subject.setOrganizationName(repeat(201));
        assertTrue(messages(subject).contains("error.compliance.validation.subjectCodeTooLong"));
        assertTrue(messages(subject).contains("error.compliance.validation.displayNameTooLong"));
        assertTrue(messages(subject).contains("error.compliance.validation.organizationNameTooLong"));

        ComplianceReviewerTypeRequest type = new ComplianceReviewerTypeRequest();
        type.setTypeCode(repeat(101));
        type.setDisplayName(repeat(201));
        assertTrue(messages(type).contains("error.compliance.validation.typeCodeTooLong"));

        ComplianceMappingCreateRequest mapping = new ComplianceMappingCreateRequest();
        mapping.setMappingCode(repeat(101));
        mapping.setMappingVersion(repeat(51));
        ComplianceMappingSourceInput nested = new ComplianceMappingSourceInput();
        nested.setSourceCode(repeat(101));
        nested.setSourceUrl(repeat(1001));
        nested.setSourceVersion(repeat(101));
        mapping.setSources(List.of(nested));
        Set<String> m = messages(mapping);
        assertTrue(m.contains("error.compliance.validation.mappingCodeTooLong"), m.toString());
        assertTrue(m.contains("error.compliance.validation.mappingVersionTooLong"), m.toString());
        assertTrue(m.contains("error.compliance.validation.mappingSourceCodeTooLong"), m.toString());
        assertTrue(m.contains("error.compliance.validation.sourceUrlTooLong"), m.toString());

        ComplianceVerificationRecordRequest record = new ComplianceVerificationRecordRequest();
        record.setMethodCode(repeat(51));
        record.setAuthoritySourceCode(repeat(51));
        record.setAuthoritySourceName(repeat(201));
        assertTrue(messages(record).contains("error.compliance.validation.methodCodeTooLong"));
        assertTrue(messages(record).contains("error.compliance.validation.authoritySourceCodeTooLong"));
        assertTrue(messages(record).contains("error.compliance.validation.authoritySourceNameTooLong"));
    }

    @Test
    void assetInventoryRejectsTooLong() {
        AssetInventoryApiController.StartRunRequest run = new AssetInventoryApiController.StartRunRequest();
        run.setInventoryCode(repeat(65));
        run.setTitle(repeat(129));
        assertTrue(messages(run).contains("error.asset.inventory.validation.codeTooLong"));
        assertTrue(messages(run).contains("error.asset.inventory.validation.titleTooLong"));

        AssetInventoryApiController.ItemCheckRequest check = new AssetInventoryApiController.ItemCheckRequest();
        check.setObservedLocation(repeat(129));
        check.setDiscrepancyReason(repeat(501));
        check.setResolutionAction(repeat(501));
        assertTrue(messages(check).contains("error.asset.inventory.validation.observedLocationTooLong"));
        assertTrue(messages(check).contains("error.asset.inventory.validation.discrepancyReasonTooLong"));
        assertTrue(messages(check).contains("error.asset.inventory.validation.resolutionActionTooLong"));
    }

    @Test
    void externalSystemAndLicensePlanRejectTooLong() {
        ExternalAccountSystem system = new ExternalAccountSystem();
        system.setSystemCode(repeat(65));
        system.setSystemName(repeat(129));
        system.setSystemType(repeat(33));
        assertTrue(messages(system).contains("error.externalAccount.validation.systemCodeTooLong"));
        assertTrue(messages(system).contains("error.externalAccount.validation.systemNameTooLong"));
        assertTrue(messages(system).contains("error.externalAccount.validation.systemTypeTooLong"));

        LicensePlan plan = new LicensePlan();
        plan.setPlanCode(repeat(65));
        plan.setPlanName(repeat(129));
        plan.setSeatLimit(-1);
        plan.setCostPerSeat(new BigDecimal("-1"));
        assertTrue(messages(plan).contains("error.license.validation.planCodeTooLong"));
        assertTrue(messages(plan).contains("error.license.validation.planNameTooLong"));
        assertTrue(messages(plan).contains("error.license.validation.seatLimitPositive"));
        assertTrue(messages(plan).contains("error.license.validation.costPerSeatNegative"));
    }

    @Test
    void bpNegotiationRejectsNegativeAmounts() {
        BpCompanyApiController.PriceNegotiationRespondReq respond =
                new BpCompanyApiController.PriceNegotiationRespondReq();
        respond.setAgreedAmount(new BigDecimal("-100"));
        assertTrue(messages(respond).contains("error.bpPriceNegotiation.amountInvalid"));

        BpCompanyApiController.PriceNegotiationReq create =
                new BpCompanyApiController.PriceNegotiationReq();
        create.setRequestedAmount(new BigDecimal("-100"));
        create.setCurrentAmount(new BigDecimal("0"));
        create.setSummary("協議");
        create.setCounterpartName("担当者");
        assertTrue(messages(create).contains("error.bpPriceNegotiation.amountInvalid"));
    }
}
