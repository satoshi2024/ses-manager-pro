package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.OrganizationUnit;
import com.ses.mapper.LegalEntityUsageMapper;
import com.ses.mapper.OrganizationUnitMapper;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;

/**
 * 組織・原価部門の法人の番号を、誰がどの値にできるか。
 *
 * <ul>
 *   <li>番号を決める・変えるのは、role が管理者の利用者だけ。{@code OrganizationScopeService.hasFullAccess()} は部門責任者以外の全ての
 *       role（営業・HR を含む）と、組織 scope が無効の時のマネージャーにも true を返すため、この判定には使わない（組織の menu と
 *       {@code organization.*} を持つ HR が別の番号の組織を作ると、全ての管理者とポータルの登録が止まる）。</li>
 *   <li>break-glass の session では変えられない（IdP の障害時の限られた操作の口座）。</li>
 *   <li>親のある組織は親の番号を、組織のある原価部門は組織の番号を受け継ぐ。違う番号は、管理者なら従来の検査（親との不一致）、
 *       管理者以外なら 403 にする。</li>
 *   <li>親の無い組織・組織の無い原価部門の登録で、管理者以外が送れるのは、番号なしか、今の組織に付いている唯一の番号だけ。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class OrganizationLegalEntityGuard {

    private static final String ROLE_ADMIN = "管理者";

    private final OrganizationUnitMapper organizationUnitMapper;
    private final LegalEntityUsageMapper legalEntityUsageMapper;

    /** 番号を決められる利用者か（全ての組織への一括の割当てもこの条件）。 */
    public void requireEditor() {
        if (!canEdit()) {
            throw BusinessException.of(403, "error.organization.legalEntity.adminOnly");
        }
    }

    /** 登録する組織の番号。 */
    public Long forNewOrganization(Long requested, Long parentId) {
        return forNew(requested, parentId);
    }

    /** 登録する原価部門の番号。 */
    public Long forNewCostCenter(Long requested, Long organizationId) {
        return forNew(requested, organizationId);
    }

    /** 更新する番号（空は「変更しない」。今と同じ値は誰でも送れる）。 */
    public Long forUpdate(Long requested, Long current) {
        if (requested != null && !requested.equals(current)) {
            requireEditor();
        }
        return requested;
    }

    private Long forNew(Long requested, Long ownerOrganizationId) {
        if (ownerOrganizationId != null) {
            OrganizationUnit owner = organizationUnitMapper.selectById(ownerOrganizationId);
            Long inherited = owner == null ? null : owner.getLegalEntityId();
            if (requested == null || requested.equals(inherited)) {
                return inherited;
            }
            requireEditor();
            // 管理者の入力の誤り。親（組織）との不一致として、登録の側の検査が拒む。
            return requested;
        }
        if (requested != null && !canEdit()) {
            List<Long> used = legalEntityUsageMapper.selectOrganizationLegalEntityIds();
            if (used.size() != 1 || !requested.equals(used.get(0))) {
                throw BusinessException.of(403, "error.organization.legalEntity.adminOnly");
            }
        }
        return requested;
    }

    private static boolean canEdit() {
        return ROLE_ADMIN.equals(SecurityUtils.currentRole()) && !isBreakGlassSession();
    }

    private static boolean isBreakGlassSession() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof ServletRequestAttributes servlet)) {
            return false;
        }
        HttpSession session = servlet.getRequest().getSession(false);
        if (session == null) {
            return false;
        }
        try {
            return session.getAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE) != null;
        } catch (IllegalStateException invalidated) {
            return true;
        }
    }
}
