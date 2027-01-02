package com.ses.controller.page;

import com.ses.common.util.SecurityUtils;
import com.ses.service.selfservice.StaffEmployeeRecordService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.ui.Model;

/** 社内の利用者（営業・HR・マネージャー）が自分の休暇・経費の画面を開く時の準備（#1757）。 */
@Component
@RequiredArgsConstructor
public class StaffSelfPageSupport {

    private final ObjectProvider<StaffEmployeeRecordService> staffEmployeeRecordService;

    public void prepare(Model model) {
        boolean staff = StaffEmployeeRecordService.isStaff(SecurityUtils.currentRole());
        StaffEmployeeRecordService service = staff ? staffEmployeeRecordService.getIfAvailable() : null;
        model.addAttribute("staffSelf", staff);
        model.addAttribute("staffRecordMissing", service != null && !service.ensureForCurrentUser());
    }
}
