package com.ses.controller.api;

import com.ses.dto.approval.ApprovalRoutePreviewRequest;
import com.ses.dto.approval.ApprovalRoutePreviewView;
import com.ses.service.approval.ApprovalAdministrationService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #1064: 承認者プレビューは選んだ申請者を基準に計算する（ログイン中の管理者へ差し替えない）。 */
class ApprovalAdministrationPreviewTest {

    @Test
    void previewは選択した申請者をそのままサービスへ渡す() {
        ApprovalAdministrationService service = mock(ApprovalAdministrationService.class);
        when(service.preview(any())).thenReturn(new ApprovalRoutePreviewView(1L, 1, null, List.of()));
        ApprovalAdministrationApiController controller = new ApprovalAdministrationApiController(service);

        controller.preview(new ApprovalRoutePreviewRequest("LEAVE", null, null, 9L, null));

        ArgumentCaptor<ApprovalRoutePreviewRequest> captor =
                ArgumentCaptor.forClass(ApprovalRoutePreviewRequest.class);
        verify(service).preview(captor.capture());
        assertEquals(9L, captor.getValue().applicantId());
    }
}
