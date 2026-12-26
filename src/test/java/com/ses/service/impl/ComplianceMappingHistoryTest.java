package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.compliance.ComplianceMappingHistoryEventDto;
import com.ses.entity.ComplianceExternalReviewAdoptionEvent;
import com.ses.entity.ComplianceExternalReviewEvent;
import com.ses.entity.ComplianceExternalReviewerSubject;
import com.ses.entity.ComplianceExternalReviewerVerificationEvent;
import com.ses.entity.ComplianceMappingApprovalEvent;
import com.ses.entity.ComplianceMappingStatusEvent;
import com.ses.entity.ComplianceResponsibleAssignment;
import com.ses.entity.SysUser;
import com.ses.entity.Workplace;
import com.ses.mapper.ComplianceExternalReviewAdoptionEventMapper;
import com.ses.mapper.ComplianceExternalReviewEventMapper;
import com.ses.mapper.ComplianceExternalReviewerSubjectMapper;
import com.ses.mapper.ComplianceExternalReviewerVerificationEventMapper;
import com.ses.mapper.ComplianceMappingApprovalEventMapper;
import com.ses.mapper.ComplianceMappingStatusEventMapper;
import com.ses.mapper.ComplianceMappingVersionMapper;
import com.ses.mapper.ComplianceResponsibleAssignmentMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.WorkplaceMapper;
import com.ses.service.compliance.ComplianceTenantResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #1085: イベント履歴が凍結から有効化まで時系列・表示名で揃うこと。 */
class ComplianceMappingHistoryTest {

    private final ComplianceResponsibleAssignmentMapper assignmentMapper =
            mock(ComplianceResponsibleAssignmentMapper.class);
    private final ComplianceMappingVersionMapper versionMapper =
            mock(ComplianceMappingVersionMapper.class);
    private final WorkplaceMapper workplaceMapper = mock(WorkplaceMapper.class);
    private final SysUserMapper sysUserMapper = mock(SysUserMapper.class);
    private final ComplianceExternalReviewEventMapper externalReviewMapper =
            mock(ComplianceExternalReviewEventMapper.class);
    private final ComplianceExternalReviewerSubjectMapper subjectMapper =
            mock(ComplianceExternalReviewerSubjectMapper.class);
    private final ComplianceExternalReviewerVerificationEventMapper verificationMapper =
            mock(ComplianceExternalReviewerVerificationEventMapper.class);
    private final ComplianceMappingApprovalEventMapper approvalMapper =
            mock(ComplianceMappingApprovalEventMapper.class);
    private final ComplianceExternalReviewAdoptionEventMapper adoptionMapper =
            mock(ComplianceExternalReviewAdoptionEventMapper.class);
    private final ComplianceMappingStatusEventMapper statusMapper =
            mock(ComplianceMappingStatusEventMapper.class);
    private final ComplianceTenantResolver tenantResolver = mock(ComplianceTenantResolver.class);

    private ComplianceGateAdminServiceImpl service;

    @BeforeEach
    void setUp() {
        when(tenantResolver.currentTenantId()).thenReturn("default");
        service = new ComplianceGateAdminServiceImpl(
                null, assignmentMapper, null, null, versionMapper, workplaceMapper, sysUserMapper,
                null, null, externalReviewMapper, subjectMapper, verificationMapper, null, null,
                null, null, null, null, approvalMapper, adoptionMapper, null, null, null, null,
                tenantResolver);
        ReflectionTestUtils.setField(service, "statusEventMapper", statusMapper);
        when(versionMapper.selectCount(any())).thenReturn(1L);
    }

    private SysUser user(long id, String realName) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setTenantId("default");
        user.setRealName(realName);
        user.setUsername("user" + id);
        return user;
    }

    @Test
    void 凍結から有効化まで表示名で時系列に出る() {
        ComplianceMappingStatusEvent frozen = new ComplianceMappingStatusEvent();
        frozen.setBeforeStatus("DRAFT");
        frozen.setAfterStatus("PROVISIONAL_REVIEWED");
        frozen.setActorDisplayNameSnapshot("管理 太郎");
        frozen.setOccurredAt(LocalDateTime.of(2026, 12, 24, 9, 0));
        ComplianceMappingStatusEvent activated = new ComplianceMappingStatusEvent();
        activated.setBeforeStatus("PROVISIONAL_REVIEWED");
        activated.setAfterStatus("ACTIVE");
        activated.setActorDisplayNameSnapshot("管理 太郎");
        activated.setOccurredAt(LocalDateTime.of(2026, 12, 24, 15, 0));
        when(statusMapper.selectByMapping("default", 9L)).thenReturn(List.of(frozen, activated));

        ComplianceResponsibleAssignment assignment = new ComplianceResponsibleAssignment();
        assignment.setId(31L);
        assignment.setTenantId("default");
        assignment.setWorkplaceId(41L);
        assignment.setUserId(2L);
        assignment.setAssignedBy(1L);
        assignment.setEffectiveFrom(LocalDateTime.of(2026, 12, 24, 9, 30));
        when(assignmentMapper.selectBatchIds(anyCollection())).thenReturn(List.of(assignment));
        Workplace workplace = new Workplace();
        workplace.setId(41L);
        workplace.setTenantId("default");
        workplace.setName("本社事業所");
        when(workplaceMapper.selectBatchIds(anyCollection())).thenReturn(List.of(workplace));

        ComplianceExternalReviewEvent review = new ComplianceExternalReviewEvent();
        review.setId(51L);
        review.setAction("SUBMITTED");
        review.setReviewerNameSnapshot("社労士 花子");
        review.setReviewerTypeNameSnapshot("社会保険労務士");
        review.setOrganizationSnapshot("花子事務所");
        review.setReviewedAt(LocalDateTime.of(2026, 12, 24, 10, 0));
        when(externalReviewMapper.selectByMapping("default", 9L)).thenReturn(List.of(review));

        ComplianceExternalReviewerVerificationEvent verification =
                new ComplianceExternalReviewerVerificationEvent();
        verification.setId(61L);
        verification.setVerificationKind("IDENTITY");
        verification.setResult("VERIFIED");
        verification.setReviewerSubjectId(71L);
        verification.setCheckedBy(2L);
        verification.setAuthoritySourceName("○○県社会保険労務士会");
        verification.setCheckedAt(LocalDateTime.of(2026, 12, 24, 11, 0));
        when(verificationMapper.selectBySubmittedReview("default", 51L))
                .thenReturn(List.of(verification));
        ComplianceExternalReviewerSubject subject = new ComplianceExternalReviewerSubject();
        subject.setId(71L);
        subject.setTenantId("default");
        subject.setDisplayName("社労士 花子");
        when(subjectMapper.selectBatchIds(anyCollection())).thenReturn(List.of(subject));

        ComplianceExternalReviewAdoptionEvent adoption = new ComplianceExternalReviewAdoptionEvent();
        adoption.setAction("APPROVED");
        adoption.setAdoptedBy(1L);
        adoption.setAdoptedAt(LocalDateTime.of(2026, 12, 24, 12, 0));
        when(adoptionMapper.selectByMapping("default", 9L)).thenReturn(List.of(adoption));

        ComplianceMappingApprovalEvent approval = new ComplianceMappingApprovalEvent();
        approval.setAction("APPROVE");
        approval.setAssignmentId(31L);
        approval.setActorDisplayNameSnapshot("担当 次郎");
        approval.setOccurredAt(LocalDateTime.of(2026, 12, 24, 13, 0));
        when(approvalMapper.selectByMapping("default", 9L, "APPROVE")).thenReturn(List.of(approval));
        when(approvalMapper.selectByMapping("default", 9L, "REJECT")).thenReturn(List.of());
        when(approvalMapper.selectByMapping("default", 9L, "REVOKE")).thenReturn(List.of());

        when(sysUserMapper.selectBatchIds(anyCollection()))
                .thenReturn(List.of(user(1L, "管理 太郎"), user(2L, "担当 次郎")));

        List<ComplianceMappingHistoryEventDto> history = service.listMappingHistory(9L);

        assertThat(history).extracting(ComplianceMappingHistoryEventDto::category)
                .containsExactly("status", "assignment", "externalReview", "verification",
                        "adoption", "approval", "status");
        assertThat(history).extracting(ComplianceMappingHistoryEventDto::action)
                .containsExactly("PROVISIONAL_REVIEWED", "ASSIGNED", "SUBMITTED", "VERIFIED",
                        "APPROVED", "APPROVE", "ACTIVE");
        // 人と対象者は番号ではなく表示名
        assertThat(history.get(1).actorDisplayName()).isEqualTo("管理 太郎");
        assertThat(history.get(1).detail()).contains("本社事業所", "担当 次郎");
        assertThat(history.get(3).actorDisplayName()).isEqualTo("担当 次郎");
        assertThat(history.get(3).detail()).contains("IDENTITY", "社労士 花子");
        assertThat(history.get(4).actorDisplayName()).isEqualTo("管理 太郎");
        assertThat(history.get(5).actorDisplayName()).isEqualTo("担当 次郎");
    }

    @Test
    void 他tenantまたは存在しないmappingは404() {
        when(versionMapper.selectCount(any())).thenReturn(0L);
        assertThatThrownBy(() -> service.listMappingHistory(404L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(404);
    }
}
