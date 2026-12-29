package com.ses.config;

import com.ses.common.util.RequestPaths;
import com.ses.controller.page.ContractPageController;
import com.ses.controller.page.CrmPageController;
import com.ses.controller.page.CustomerPageController;
import com.ses.controller.page.EngineerPageController;
import com.ses.controller.page.ProjectPageController;
import com.ses.service.security.LegalEntityContextService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

import java.util.Set;

/**
 * 法人が決まらないと新規登録できない一覧画面へ、足りない設定の案内を渡す（#1589）。
 * 入力し終えて保存する時に初めて分かる、を避けるため、画面を開いた時点で {@code layout/base} が表示する。
 */
@ControllerAdvice(assignableTypes = {CrmPageController.class, CustomerPageController.class,
        ProjectPageController.class, EngineerPageController.class, ContractPageController.class})
@RequiredArgsConstructor
public class LegalEntityNoticeAdvice {

    /** 新規登録の入口がある画面だけに出す（詳細・集計の画面には出さない）。 */
    static final Set<String> CREATE_PATHS = Set.of("/crm/leads", "/crm/opportunities", "/customer/list",
            "/project/list", "/engineer/list", "/contract/list");

    private final ObjectProvider<LegalEntityContextService> legalEntityContextProvider;

    @ModelAttribute("legalEntityNoticeKey")
    public String legalEntityNoticeKey(HttpServletRequest request) {
        String path = RequestPaths.pathWithinApplication(request);
        if (!CREATE_PATHS.contains(path)) {
            return null;
        }
        LegalEntityContextService context = legalEntityContextProvider.getIfAvailable();
        return context == null ? null : context.missingSetupNoticeKey();
    }
}
