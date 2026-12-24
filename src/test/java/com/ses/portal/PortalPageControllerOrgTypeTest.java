package com.ses.portal;

import com.ses.controller.page.portal.PortalPageController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/** #460: 組織種別と異なるポータル画面を開かせず自組織へ戻すこと。 */
class PortalPageControllerOrgTypeTest {

    private final PortalPageController controller =
            new PortalPageController(mock(com.ses.service.SystemConfigService.class),
                    mock(com.ses.service.portal.PortalTermsService.class));

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private void loginAs(String orgType) {
        PortalLoginUser user = PortalLoginUser.builder().orgType(orgType).build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, List.of()));
    }

    @Test
    void customerOpeningBpPortalRedirectsToCustomer() {
        loginAs("CUSTOMER");
        assertEquals("redirect:/portal/customer", controller.bp());
        assertEquals("portal/customer/index", controller.customer());
    }

    @Test
    void bpOpeningCustomerPortalRedirectsToBp() {
        loginAs("BP");
        assertEquals("redirect:/portal/bp", controller.customer());
        assertEquals("portal/bp/index", controller.bp());
    }

    @Test
    void unauthenticatedRedirectsToLogin() {
        SecurityContextHolder.clearContext();
        assertEquals("redirect:/portal/login", controller.customer());
        assertEquals("redirect:/portal/login", controller.bp());
    }
}
