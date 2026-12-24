package com.ses.dto.portal;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/**
 * portal管理向け利用規約DTO（#1204）。
 * 現行版・現行本文（未発行の版はnullで、画面は defaultBody を編集の起点にする）と発行履歴を返す。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PortalTermsAdminDto {

    /** 現行の版 */
    private String version;

    /** 現行版の本文（t_portal_terms_version に行が無い旧版はnull） */
    private String body;

    /** 本文未登録の版で編集の起点にする既定本文（日本語） */
    private String defaultBody;

    /** 現行版の発行日時（未登録の版はnull） */
    private LocalDateTime publishedAt;

    /** 発行履歴（新しい順） */
    private List<History> history;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class History {
        private String version;
        private String body;
        private String bodyHash;
        private LocalDateTime publishedAt;
    }
}
