package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.common.exception.LegalEntityConfirmationRequiredException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.organization.LegalEntityConfirmation;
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
import java.util.Objects;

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
 *   <li>保存の後の番号が、今の組織に付いている番号のどれとも違う・空のままになる（既に番号がある）時は、確認
 *       （{@code confirmed}）が無ければ何も書かない。番号が2種類以上になると、管理者とポータルの登録が全て止まり、データの取込が
 *       自動で閉じる。番号がまだ1つも無い時と、番号に触れない編集（既に付いている番号のまま）には求めない。</li>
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
    public Long forNewOrganization(Long requested, Long parentId, Boolean confirmed) {
        return confirmed(forNew(requested, parentId), confirmed);
    }

    /** 登録する原価部門の番号。 */
    public Long forNewCostCenter(Long requested, Long organizationId, Boolean confirmed) {
        return confirmed(forNew(requested, organizationId), confirmed);
    }

    /**
     * 更新する番号（空は「変更しない」）。今と同じ番号は誰でも送れるが、書き込む値としては渡さない（null を返す）。今の番号は transaction の
     * 外で読んでいるため、そのまま書くと、その間に一括で付け替えられた番号を前の番号へ戻してしまう。
     */
    public Long forUpdate(Long requested, Long current, Boolean confirmed) {
        if (requested != null && !requested.equals(current)) {
            requireEditor();
        }
        Long saved = requested == null ? current : requested;
        if (saved == null || !Objects.equals(saved, current)) {
            confirmed(saved, confirmed);
        }
        return Objects.equals(requested, current) ? null : requested;
    }

    private Long confirmed(Long saved, Boolean confirmed) {
        if (!Boolean.TRUE.equals(confirmed)) {
            List<Long> used = legalEntityUsageMapper.selectOrganizationLegalEntityIds();
            if (!used.isEmpty() && (saved == null || !used.contains(saved))) {
                throw new LegalEntityConfirmationRequiredException(new LegalEntityConfirmation(true, saved, used));
            }
        }
        return saved;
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
