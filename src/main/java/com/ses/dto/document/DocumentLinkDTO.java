package com.ses.dto.document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 文書リンク情報DTO。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DocumentLinkDTO {
    private Long id;
    private Long documentId;
    private String targetType;
    private Long targetId;
    /** 業務上の名称・番号（契約番号等。#312。解決できない場合は null） */
    private String targetName;
    /** 対象画面へのリンク（#312。解決できない・対象画面が無い場合は null） */
    private String targetUrl;
    private LocalDateTime createdAt;
}
