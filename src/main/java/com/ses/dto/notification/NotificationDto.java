package com.ses.dto.notification;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class NotificationDto {
    private Long id;
    private Boolean isRead;
    private String linkUrl;
    private String type;
    private String icon;
    /** 通知タイトル（対象名を含む見出し）。#319で画面表示するようDTOへ追加。 */
    private String title;
    private String message;
    /** 作成日時（t_notification.created_at。JSTの現地時刻で保存される）。 */
    private LocalDateTime createdAt;
    /** 表示用に整形した作成日時（yyyy/MM/dd HH:mm）。 */
    private String date;
    private LocalDateTime sortDate;
}
