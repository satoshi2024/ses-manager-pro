package com.ses.service.training;

import com.ses.common.exception.BusinessException;
import com.ses.entity.SkillTag;
import com.ses.entity.TrainingCourse;
import com.ses.entity.TrainingCourseSkill;
import com.ses.mapper.SkillTagMapper;
import com.ses.mapper.TrainingCourseMapper;
import com.ses.mapper.TrainingCourseSkillMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TrainingCourseMasterServiceImplTest {

    @Mock private TrainingCourseMapper courseMapper;
    @Mock private TrainingCourseSkillMapper courseSkillMapper;
    @Mock private SkillTagMapper skillTagMapper;
    private TrainingCourseMasterService service;

    @BeforeEach
    void setUp() {
        service = new TrainingCourseMasterServiceImpl(courseMapper, courseSkillMapper, skillTagMapper);
        AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void courseとcanonicalSkillを登録更新無効化できる() {
        when(skillTagMapper.selectBatchIds(List.of(5L))).thenReturn(List.of(skill(5L)));
        when(courseMapper.updateForTenant(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);
        when(courseMapper.deactivateForTenant(any(), any(), any(), any())).thenReturn(1);
        TrainingCourseMasterService.TrainingCourseCommand command = command(List.of(5L), 0);

        var created = service.create(command, 7L);
        TrainingCourse current = course(11L, 1);
        when(courseMapper.selectForUpdateByIdForTenant(11L, "default")).thenReturn(current);
        var updated = service.update(11L, command(List.of(5L), 1), 7L);
        var disabled = service.deactivate(11L, 2, 7L);

        assertEquals("AWS研修", created.name());
        assertEquals(11L, updated.id());
        assertEquals(0, disabled.activeFlag());
        verify(courseSkillMapper, org.mockito.Mockito.times(2)).insert(any(TrainingCourseSkill.class));
        verify(courseSkillMapper).deleteByCourseForTenant("default", null);
        verify(courseSkillMapper).deleteByCourseForTenant("default", 11L);
    }

    @Test
    void 同じ提供元と名前のコースは二重に登録できない() {
        when(courseMapper.selectCount(any())).thenReturn(1L);

        BusinessException refused = assertThrows(BusinessException.class,
                () -> service.create(command(List.of(), 0), 7L));

        assertEquals(409, refused.getCode());
        assertEquals("training.course.duplicate", refused.getMessageKey());
        verify(courseMapper, org.mockito.Mockito.never()).insert(any(TrainingCourse.class));
    }

    @Test
    void 前後の空白を除いて保存し重複を比べる() {
        var created = service.create(new TrainingCourseMasterService.TrainingCourseCommand("default", " AWS社　", "AWS研修 ",
                null, new BigDecimal("1000"), null, null, 1, null, List.of()), 7L);

        assertEquals("AWS社", created.provider());
        assertEquals("AWS研修", created.name());
    }

    @Test
    void 名前を変えて他のコースと重なる更新は拒否し変えない更新は通す() {
        TrainingCourse renamed = course(11L, 1);
        renamed.setName("別の名前");
        when(courseMapper.selectForUpdateByIdForTenant(11L, "default")).thenReturn(renamed);
        when(courseMapper.selectCount(any())).thenReturn(1L);
        assertThrows(BusinessException.class, () -> service.update(11L, command(List.of(), 1), 7L));

        TrainingCourse same = course(11L, 1);
        same.setProvider(command(List.of(), 1).provider());
        same.setName(command(List.of(), 1).name());
        when(courseMapper.selectForUpdateByIdForTenant(11L, "default")).thenReturn(same);
        when(courseMapper.updateForTenant(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);
        assertEquals(11L, service.update(11L, command(List.of(), 1), 7L).id());
    }

    @Test
    void 存在しないcanonicalSkillはcourse登録を拒否する() {
        when(skillTagMapper.selectBatchIds(List.of(999L))).thenReturn(List.of());
        assertThrows(BusinessException.class, () -> service.create(command(List.of(999L), 0), 7L));
    }

    @Test
    void 金額負数とversion不一致は拒否する() {
        TrainingCourseMasterService.TrainingCourseCommand invalid = new TrainingCourseMasterService.TrainingCourseCommand(
                "default", "provider", "name", null, new BigDecimal("-1"), null, null, 1, null, List.of());
        assertThrows(BusinessException.class, () -> service.create(invalid, 7L));

        when(courseMapper.selectForUpdateByIdForTenant(11L, "default")).thenReturn(course(11L, 2));
        assertThrows(BusinessException.class, () -> service.update(11L, command(List.of(), 1), 7L));
        assertThrows(BusinessException.class, () -> service.update(11L, command(List.of(), null), 7L));
        assertThrows(BusinessException.class, () -> service.deactivate(11L, null, 7L));
    }

    @Test
    void 列長や費用桁数を超えるコースは400で拒否する() {
        var longName = new TrainingCourseMasterService.TrainingCourseCommand(
                "default", "provider", "あ".repeat(201), null, BigDecimal.ONE, null, null, 1, null, List.of());
        BusinessException e1 = assertThrows(BusinessException.class, () -> service.create(longName, 7L));
        assertEquals(400, e1.getCode());
        assertEquals("training.course.nameTooLong", e1.getMessageKey());

        var longProvider = new TrainingCourseMasterService.TrainingCourseCommand(
                "default", "あ".repeat(201), "name", null, BigDecimal.ONE, null, null, 1, null, List.of());
        assertEquals("training.course.providerTooLong",
                assertThrows(BusinessException.class, () -> service.create(longProvider, 7L)).getMessageKey());

        var hugeCost = new TrainingCourseMasterService.TrainingCourseCommand(
                "default", "provider", "name", null, new BigDecimal("10000000000000"), null, null, 1, null, List.of());
        assertEquals("training.course.costTooLarge",
                assertThrows(BusinessException.class, () -> service.create(hugeCost, 7L)).getMessageKey());
    }

    @Test
    void コース未入力は項目別に拒否する() {
        var empty = new TrainingCourseMasterService.TrainingCourseCommand(
                "default", null, null, null, null, null, null, 1, null, List.of());
        assertEquals("training.course.nameRequired",
                assertThrows(BusinessException.class, () -> service.create(empty, 7L)).getMessageKey());
        var noProvider = new TrainingCourseMasterService.TrainingCourseCommand(
                "default", null, "name", null, null, null, null, 1, null, List.of());
        assertEquals("training.course.providerRequired",
                assertThrows(BusinessException.class, () -> service.create(noProvider, 7L)).getMessageKey());
        var noCost = new TrainingCourseMasterService.TrainingCourseCommand(
                "default", "provider", "name", null, null, null, null, 1, null, List.of());
        assertEquals("training.course.costRequired",
                assertThrows(BusinessException.class, () -> service.create(noCost, 7L)).getMessageKey());
        var negativePeriod = new TrainingCourseMasterService.TrainingCourseCommand(
                "default", "provider", "name", null, BigDecimal.ONE, -1, null, 1, null, List.of());
        assertEquals("training.course.periodDaysInvalid",
                assertThrows(BusinessException.class, () -> service.create(negativePeriod, 7L)).getMessageKey());
    }

    @Test
    void 費用未指定は拒否し明示的な0円は登録できる() {
        var noCost = new TrainingCourseMasterService.TrainingCourseCommand(
                "default", "provider", "name", null, null, null, null, 1, null, List.of());
        assertThrows(BusinessException.class, () -> service.create(noCost, 7L));
        var free = new TrainingCourseMasterService.TrainingCourseCommand(
                "default", "provider", "無料コース", null, BigDecimal.ZERO, null, null, 1, null, List.of());
        assertEquals(0, service.create(free, 7L).costJpy().signum(), "既存の0円コースの編集・再保存を壊さない");
    }

    @Test
    void 無効化したコースを更新で有効に戻せる() {
        TrainingCourse inactive = course(11L, 2);
        inactive.setActiveFlag(0);
        when(courseMapper.selectForUpdateByIdForTenant(11L, "default")).thenReturn(inactive);
        when(courseMapper.updateForTenant(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);
        var command = new TrainingCourseMasterService.TrainingCourseCommand(
                "default", "AWS", "AWS研修", "説明", new BigDecimal("10000"), 3, 10, 1, 2, List.of());
        assertEquals(1, service.update(11L, command, 7L).activeFlag());
    }

    private TrainingCourseMasterService.TrainingCourseCommand command(List<Long> skills, Integer version) {
        return new TrainingCourseMasterService.TrainingCourseCommand("default", "AWS", "AWS研修", "説明",
                new BigDecimal("10000"), 3, 10, 1, version, skills);
    }

    private SkillTag skill(Long id) {
        SkillTag tag = new SkillTag(); tag.setId(id); tag.setSkillName("AWS"); tag.setCategory("Cloud"); return tag;
    }

    private TrainingCourse course(Long id, Integer version) {
        TrainingCourse course = new TrainingCourse(); course.setId(id); course.setTenantId("default");
        course.setName("旧course"); course.setProvider("provider"); course.setCostJpy(BigDecimal.ONE);
        course.setActiveFlag(1); course.setVersion(version); return course;
    }
}
