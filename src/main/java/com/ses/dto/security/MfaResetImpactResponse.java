package com.ses.dto.security;

/**
 * 管理者が利用者の認証アプリの登録を解除した時の影響。
 *
 * @param userId        対象の利用者
 * @param configured    登録済みか（登録が無ければ解除する物が無い）
 * @param administrator 対象が管理者か
 * @param breakGlass    対象が緊急の口座か
 * @param evaluated     本番の起動時検査の「緊急の口座」の条件を確かめられたか（本番以外・bootstrap の間は判定しない）
 * @param before        条件を満たす緊急の口座の今の数（判定しない時は0）
 * @param after         解除した後の数
 * @param required      必要な数
 * @param blocksStartup 解除すると、登録し直すまでの間にアプリが再起動できなくなるか
 * @param unverifiable  条件を確かめられなかったか（照会の失敗）
 */
public record MfaResetImpactResponse(Long userId, boolean configured, boolean administrator, boolean breakGlass,
                                     boolean evaluated, int before, int after, int required, boolean blocksStartup,
                                     boolean unverifiable) {
}
