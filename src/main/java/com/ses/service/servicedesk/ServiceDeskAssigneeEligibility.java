package com.ses.service.servicedesk;

import com.ses.config.LoginUser;
import com.ses.entity.SysUser;
import com.ses.mapper.RoleMenuMapper;
import com.ses.service.security.CustomerScopeResolver;
import com.ses.service.security.ReportScopeContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * サービスデスク担当者として割り当ててよい利用者かの判定（#333）。
 *
 * <p>SLA通知の受信者判定（旧 {@code ServiceSlaMonitoringServiceImpl
 * .isEligibleNotificationRecipient}）と共通化したもので、担当割当・起票時指定・
 * 担当者候補・通知受信者はすべてこの判定を使う。割当先がその問い合わせを
 * 閲覧できない担当者（顧客scope外、または {@code service-desk} menuが無い役割）
 * にならないことが目的である。</p>
 *
 * <ul>
 *   <li>自tenantの有効な管理者・営業・マネージャーだけが対象。</li>
 *   <li>管理者は静的security boundaryと同様にmenu・顧客scopeをbypassする。</li>
 *   <li>営業・マネージャーは {@code service-desk} menuを持ち、かつ本人視点の
 *       顧客scope（{@link CustomerScopeResolver}）に当該顧客が含まれる場合だけ適格。
 *       scope解決器が無い場合はfail-closedで不適格とする。</li>
 * </ul>
 */
@Component
public class ServiceDeskAssigneeEligibility {

    private final RoleMenuMapper roleMenuMapper;
    private final CustomerScopeResolver customerScopeResolver;
    private final Clock clock;

    @Autowired
    public ServiceDeskAssigneeEligibility(RoleMenuMapper roleMenuMapper,
                                          ObjectProvider<CustomerScopeResolver> customerScopeResolver,
                                          Clock clock) {
        this(roleMenuMapper,
                customerScopeResolver == null ? null : customerScopeResolver.getIfAvailable(),
                clock);
    }

    /** 手組み（単体テスト等）用のconstructor。{@code customerScopeResolver} はnull可（fail-closed）。 */
    public ServiceDeskAssigneeEligibility(RoleMenuMapper roleMenuMapper,
                                          CustomerScopeResolver customerScopeResolver,
                                          Clock clock) {
        this.roleMenuMapper = roleMenuMapper;
        this.customerScopeResolver = customerScopeResolver;
        this.clock = clock;
    }

    /**
     * 当該顧客の問い合わせを担当できるか。顧客が特定できない場合は判定できないため
     * {@code false}（通知受信者の従来判定と同じ）。顧客文脈の無い候補表示には
     * {@link #isMenuEligible(SysUser, String)} を使う。
     */
    public boolean isEligible(SysUser user, Long customerId, String tenantId) {
        if (customerId == null || !isMenuEligible(user, tenantId)) {
            return false;
        }
        if ("管理者".equals(user.getRole())) {
            return true;
        }
        if (customerScopeResolver == null) {
            return false;
        }
        // 実行主体（割当する人・scheduler）の権限を流用せず、候補本人視点で評価する。
        SecurityContext previous = SecurityContextHolder.getContext();
        org.springframework.web.context.request.RequestAttributes previousRequestAttributes =
                org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        try {
            // 既存DataScopeはrequest cacheのkeyを保持しないので、候補評価ではrequest cacheも切り離す。
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
            LoginUser principal = new LoginUser(user,
                    List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole())), tenantId);
            SecurityContext candidateContext = SecurityContextHolder.createEmptyContext();
            candidateContext.setAuthentication(new UsernamePasswordAuthenticationToken(
                    principal, null, principal.getAuthorities()));
            SecurityContextHolder.setContext(candidateContext);
            return ReportScopeContext.with(null, () -> {
                Set<Long> allowedCustomers = customerScopeResolver.resolve(
                        clock == null ? LocalDate.now() : LocalDate.now(clock));
                return allowedCustomers == null || allowedCustomers.contains(customerId);
            });
        } catch (RuntimeException denied) {
            return false;
        } finally {
            SecurityContextHolder.setContext(previous);
            if (previousRequestAttributes == null) {
                org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
            } else {
                org.springframework.web.context.request.RequestContextHolder
                        .setRequestAttributes(previousRequestAttributes);
            }
        }
    }

    /**
     * 顧客文脈が無い場面（起票画面で顧客未選択の候補など）向けの判定。
     * tenant・有効状態・対象ロール・{@code service-desk} menuだけを見る。
     * 顧客が決まった後の最終担保は {@link #isEligible(SysUser, Long, String)} 側で行う。
     */
    public boolean isMenuEligible(SysUser user, String tenantId) {
        if (user == null || user.getId() == null || tenantId == null || !tenantId.equals(user.getTenantId())
                || !Integer.valueOf(1).equals(user.getStatus())
                || !Integer.valueOf(0).equals(user.getDeletedFlag())) {
            return false;
        }
        String role = user.getRole();
        if ("管理者".equals(role)) {
            // 管理者は既存の静的security boundaryと同様にmenuをbypassする。
            return true;
        }
        if (!Set.of("営業", "マネージャー").contains(role) || roleMenuMapper == null) {
            return false;
        }
        try {
            List<String> menuKeys = roleMenuMapper.selectMenuKeysByRole(role);
            return menuKeys != null && menuKeys.contains("service-desk");
        } catch (RuntimeException denied) {
            return false;
        }
    }
}
