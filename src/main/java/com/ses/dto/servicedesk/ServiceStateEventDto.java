package com.ses.dto.servicedesk;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * サービスリクエスト状態変更履歴DTO（内部詳細画面のタイムライン表示用、#336）。
 * 変更理由は社内向け情報のため、顧客ポータルDTOには含めない。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ServiceStateEventDto {

    private Long id;

    private Integer roundNo;

    private String fromStatus;

    private String toStatus;

    private String reason;

    private String actorType;

    private String actorName;

    private LocalDateTime createdAt;
}
