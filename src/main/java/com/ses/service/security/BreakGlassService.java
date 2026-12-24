package com.ses.service.security;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.security.BreakGlassIncidentView;
import com.ses.entity.BreakGlassIncident;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;

import java.util.Set;

public interface BreakGlassService {
    String INCIDENT_ID_ATTRIBUTE = "SES_BREAK_GLASS_INCIDENT_ID";
    String EXPIRES_AT_ATTRIBUTE = "SES_BREAK_GLASS_EXPIRES_AT";
    /** 画面の帯に出す ticket（correlation ID。#1209）。 */
    String TICKET_ATTRIBUTE = "SES_BREAK_GLASS_TICKET";

    enum BreakGlassDecision {
        ALLOW,
        DENY_SCOPE,
        REVOKE
    }

    boolean hasActiveIncident();
    boolean isLoginAllowed(String username);
    BreakGlassIncident create(Long actorId, String reason, boolean idpOutageConfirmed,
                              int durationMinutes, String correlationId, Set<String> allowedActions);
    BreakGlassIncident approve(Long actorId, Long incidentId);
    void close(Long actorId, Long incidentId);

    /**
     * 緊急の手続の一覧（管理者だけ。新しい順。ENT-BREAKGLASS-UI B1）。配備の設定による緊急の入口と、緊急の口座の登録し直しの申請も含む。
     * 状態は期限を見て表示用に決める（DB の状態は変えない）。
     */
    Page<BreakGlassIncidentView> list(Long actorId, long current, long size);
    boolean bindSession(HttpServletRequest request, String username);
    BreakGlassDecision validateBoundSession(HttpServletRequest request, Authentication authentication);

    /**
     * 緊急の口座の session なら、束ねた incident がその action を許すか（{@link #validateBoundSession} の範囲の判定と同じ。何も失効させない）。
     * 緊急の口座の session でなければ true（判定は他の filter に任せる）。画面の導線を、緊急の口座で許す範囲に揃えるために使う
     * （範囲の外の導線を出さず、範囲の中の導線を隠さない）。
     */
    boolean allowsInBoundSession(HttpServletRequest request, Authentication authentication, String action);
}
