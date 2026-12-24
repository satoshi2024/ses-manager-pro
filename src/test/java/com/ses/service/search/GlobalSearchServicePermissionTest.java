package com.ses.service.search;

import com.ses.dto.search.GlobalSearchResultDTO;
import com.ses.service.MenuCacheService;
import com.ses.service.security.AuthorizationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 横断検索の権限境界（#1170）と遷移先URL（#1169）。
 *
 * <p>#1170: HRは invoice.* のaction権限を持つが invoice menuが無く /invoice・/api/invoices は
 * 403になる。action判定だけの検索は請求書番号・状態を漏らしていた。開けない種別は出さず、
 * 認証・認可bean・menu判定の材料が欠けたら許可へ倒さない（fail-closed）。
 */
class GlobalSearchServicePermissionTest {

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private static GlobalSearchProvider provider(String type, String actionKey) {
        return new GlobalSearchProvider() {
            @Override
            public String getType() {
                return type;
            }

            @Override
            public String getRequiredActionKey() {
                return actionKey;
            }

            @Override
            public List<GlobalSearchResultDTO> search(String query, int maxResults) {
                return List.of(GlobalSearchResultDTO.builder()
                        .type(type).id(1L).title("INV-202611-0005").build());
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T bean) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(bean);
        return provider;
    }

    private static void authenticate(String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("user", "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    private GlobalSearchServiceImpl service(AuthorizationService auth, MenuCacheService menus) {
        return new GlobalSearchServiceImpl(
                List.of(provider("INVOICE", "invoice.view"), provider("ENGINEER", "engineer.view")),
                providerOf(auth), providerOf(menus));
    }

    @Test
    void hrWithoutInvoiceMenuDoesNotSeeInvoicesEvenWithActionGrant() {
        authenticate("HR");
        AuthorizationService auth = mock(AuthorizationService.class);
        when(auth.isAllowed(any(), anyString())).thenReturn(true); // invoice.* を持つ
        MenuCacheService menus = mock(MenuCacheService.class);
        when(menus.getMenuKeysByRole("HR")).thenReturn(List.of("engineer", "work-record")); // invoice menuなし

        Map<String, List<GlobalSearchResultDTO>> results = service(auth, menus).search("INV-2026", null);

        assertEquals(0, results.get("INVOICE").size(), "開けない請求書は番号・状態も出さない");
        assertEquals(1, results.get("ENGINEER").size(), "menuのある種別は従来どおり出る");
    }

    @Test
    void salesWithInvoiceMenuSeesInvoices() {
        authenticate("営業");
        AuthorizationService auth = mock(AuthorizationService.class);
        when(auth.isAllowed(any(), anyString())).thenReturn(true);
        MenuCacheService menus = mock(MenuCacheService.class);
        when(menus.getMenuKeysByRole("営業")).thenReturn(List.of("engineer", "invoice"));

        Map<String, List<GlobalSearchResultDTO>> results = service(auth, menus).search("INV-2026", null);

        assertEquals(1, results.get("INVOICE").size());
    }

    @Test
    void adminBypassesMenuSettingButNotActionCheck() {
        authenticate("管理者");
        AuthorizationService auth = mock(AuthorizationService.class);
        when(auth.isAllowed(any(), anyString())).thenReturn(true);
        MenuCacheService menus = mock(MenuCacheService.class);
        when(menus.getMenuKeysByRole(anyString())).thenReturn(List.of());

        Map<String, List<GlobalSearchResultDTO>> results = service(auth, menus).search("INV-2026", null);

        assertEquals(1, results.get("INVOICE").size(), "管理者はmenu設定で自己lockoutしない");
    }

    @Test
    void failClosedWhenUnauthenticatedOrBeansMissing() {
        AuthorizationService auth = mock(AuthorizationService.class);
        when(auth.isAllowed(any(), anyString())).thenReturn(true);
        MenuCacheService menus = mock(MenuCacheService.class);
        when(menus.getMenuKeysByRole(anyString())).thenReturn(List.of("engineer", "invoice"));

        // 未認証
        SecurityContextHolder.clearContext();
        assertEquals(0, service(auth, menus).search("INV-2026", null).get("INVOICE").size());

        // 匿名
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "key", "anonymousUser", List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));
        assertEquals(0, service(auth, menus).search("INV-2026", null).get("INVOICE").size());

        // 認可bean欠落
        authenticate("営業");
        assertEquals(0, service(null, menus).search("INV-2026", null).get("INVOICE").size());

        // menu判定bean欠落（管理者以外）
        assertEquals(0, service(auth, null).search("INV-2026", null).get("INVOICE").size());

        // menu判定が例外
        MenuCacheService broken = mock(MenuCacheService.class);
        when(broken.getMenuKeysByRole(anyString())).thenThrow(new RuntimeException("db down"));
        assertEquals(0, service(auth, broken).search("INV-2026", null).get("INVOICE").size());
    }

    @Test
    void failClosedWhenActionKeyMissingOrDenied() {
        authenticate("営業");
        AuthorizationService auth = mock(AuthorizationService.class);
        when(auth.isAllowed(any(), anyString())).thenReturn(false);
        MenuCacheService menus = mock(MenuCacheService.class);
        when(menus.getMenuKeysByRole(anyString())).thenReturn(List.of("engineer", "invoice"));
        assertEquals(0, service(auth, menus).search("INV-2026", null).get("INVOICE").size());

        AuthorizationService allowing = mock(AuthorizationService.class);
        when(allowing.isAllowed(any(), anyString())).thenReturn(true);
        GlobalSearchServiceImpl noKey = new GlobalSearchServiceImpl(
                List.of(provider("INVOICE", null)), providerOf(allowing), providerOf(menus));
        assertEquals(0, noKey.search("INV-2026", null).get("INVOICE").size(),
                "action key未宣言の種別は出さない");
    }

    /**
     * #1169: 結果を押して対象に着くURLであること。顧客 /customer/{id}、見積・請求は
     * 一覧の openId（対象モーダル/行強調）、契約 /contract/detail/{id}、
     * 案件 /project/detail?id=、提案 proposalId 付きカンバン。
     */
    @Test
    void providerUrlsReachTheTargetRecord() throws Exception {
        Path dir = Path.of("src/main/java/com/ses/service/search/provider");
        assertTrue(read(dir, "CustomerSearchProvider.java").contains("\"/customer/\" + c.getId()"));
        assertTrue(read(dir, "QuotationSearchProvider.java").contains("\"/quotation?openId=\" + q.getId()"));
        assertTrue(read(dir, "InvoiceSearchProvider.java").contains("\"/invoice?openId=\" + inv.getId()"));
        assertTrue(read(dir, "ContractSearchProvider.java").contains("\"/contract/detail/\" + c.getId()"));
        assertTrue(read(dir, "ProjectSearchProvider.java").contains("\"/project/detail?id=\" + p.getId()"));
        assertTrue(read(dir, "ProposalSearchProvider.java").contains("\"/proposal/kanban?proposalId=\" + p.getId()"));
        for (String name : List.of("CustomerSearchProvider.java", "QuotationSearchProvider.java",
                "InvoiceSearchProvider.java", "ContractSearchProvider.java",
                "ProjectSearchProvider.java", "ProposalSearchProvider.java")) {
            String source = read(dir, name);
            assertFalse(source.contains("/customer/detail?id="), name);
            assertFalse(source.contains("/quotation/list"), name);
            assertFalse(source.contains("/invoice/list"), name);
            assertFalse(source.contains("\"/contract/list?id=\""), name);
            assertFalse(source.contains("\"/project/list?id=\""), name);
        }
    }

    private static String read(Path dir, String name) throws Exception {
        return Files.readString(dir.resolve(name));
    }
}
