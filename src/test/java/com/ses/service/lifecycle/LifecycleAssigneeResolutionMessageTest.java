package com.ses.service.lifecycle;

import com.ses.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** #1148: 担当者が決まらないとき、課題名と直し方が分かる文言キーを返す。 */
class LifecycleAssigneeResolutionMessageTest {

    @Test
    void 要員本人はアカウント紐付けを案内する() {
        BusinessException ex = LifecycleAssigneeResolver.assigneeResolutionFailed(
                "入社書類の提出", "ENGINEER_SELF", null);
        assertEquals(400, ex.getCode());
        assertEquals("error.lifecycle.assigneeResolutionFailed.engineerSelf", ex.getMessageKey());
        assertArrayEquals(new Object[]{"入社書類の提出"}, ex.getArgs());
    }

    @Test
    void ロールはロール名も含める() {
        BusinessException ex = LifecycleAssigneeResolver.assigneeResolutionFailed(
                "確認", "ROLE", "HR");
        assertEquals("error.lifecycle.assigneeResolutionFailed.role", ex.getMessageKey());
        assertArrayEquals(new Object[]{"確認", "HR"}, ex.getArgs());
    }

    @Test
    void その他のルールも課題名を含む専用文言になる() {
        assertEquals("error.lifecycle.assigneeResolutionFailed.organizationManager",
                LifecycleAssigneeResolver.assigneeResolutionFailed("面談", "ORGANIZATION_MANAGER", null)
                        .getMessageKey());
        assertEquals("error.lifecycle.assigneeResolutionFailed.primarySales",
                LifecycleAssigneeResolver.assigneeResolutionFailed("引継ぎ", "PRIMARY_SALES", null)
                        .getMessageKey());
        assertEquals("error.lifecycle.assigneeResolutionFailed.specificUser",
                LifecycleAssigneeResolver.assigneeResolutionFailed("確認", "SPECIFIC_USER", "42")
                        .getMessageKey());
        assertEquals("error.lifecycle.assigneeResolutionFailed.applicant",
                LifecycleAssigneeResolver.assigneeResolutionFailed("起票", "APPLICANT", null)
                        .getMessageKey());
    }
}
