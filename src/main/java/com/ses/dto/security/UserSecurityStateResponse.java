package com.ses.dto.security;

import com.ses.service.security.UserActivationService;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 利用者の口座の安全の状態（管理者の画面）。
 *
 * @param managed                 設定コードで管理する local の利用者か
 * @param enrolled                認証アプリを登録済みか
 * @param loginStoppedUntil       ログインの失敗による停止の期限（停止していなければnull）
 * @param confirmationStoppedUntil 確認コードの誤りによる停止の期限（停止していなければnull）
 * @param activations             有効な設定コード（コードは含まない）
 */
public record UserSecurityStateResponse(boolean managed, boolean enrolled, LocalDateTime loginStoppedUntil,
                                        LocalDateTime confirmationStoppedUntil,
                                        List<UserActivationService.Summary> activations) {
}
