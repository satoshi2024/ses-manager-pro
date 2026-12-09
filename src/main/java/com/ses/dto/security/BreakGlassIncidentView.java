package com.ses.dto.security;

import com.ses.service.security.BreakGlassIncidentKind;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 緊急の手続の一覧の1行（管理者の画面。ENT-BREAKGLASS-UI B1）。
 *
 * @param id             行の id
 * @param kind           種類（通常の手続・配備の設定による緊急の入口・緊急の口座の登録し直し）
 * @param status         表示の状態: {@code PENDING}（承認待ち）・{@code ACTIVE}（有効）・{@code EXPIRED}（期限切れ。DB の状態は
 *                       {@code PENDING} か {@code ACTIVE} のまま）・{@code ISSUED}（登録し直しを承認し設定コードを出した）・{@code CLOSED}（終了）
 * @param closable       終了（登録し直しは取消し）を受け付ける状態か（DB の状態が {@code CLOSED} でない）
 * @param requestedByMe  一覧を見ている管理者が起票者か（画面は承認の操作を出さない。判定は server が承認の時に行う）
 * @param allowedActions 許可した操作の key（登録し直しは空）
 * @param targetUserId   登録し直しの対象の利用者（登録し直しの行だけ）
 * @param enabledUntil   期限（通常の手続・緊急の入口は使える期限、登録し直しは承認の期限）
 * @param codeExpiresAt  登録し直しで出した設定コードの期限（状態が {@code ISSUED} の行だけ。承認の時刻 + コードの有効期間。使った・取り消した
 *                       コードも、この時刻を出す。コードの今の状態は {@code codeState}）
 * @param codeState      登録し直しで出した設定コードの今の状態（状態が {@code ISSUED} の行だけ）: {@code UNUSED}（使える）・{@code USED}
 *                       （設定を終えた）・{@code REVOKED}（取り消した）・{@code REPLACED}（新しいコードで置き換えた）・{@code EXPIRED}
 *                       （期限切れ）。発行の行を1つに決められない時は null（画面は「口座の安全」で確かめるよう案内する）
 */
public record BreakGlassIncidentView(Long id, BreakGlassIncidentKind kind, String status, boolean closable, boolean requestedByMe,
                                     String reason, String correlationId, List<String> allowedActions,
                                     Long requestedBy, String requestedByName,
                                     Long approvedBy, String approvedByName,
                                     Long closedBy, String closedByName,
                                     Long targetUserId, String targetName,
                                     LocalDateTime createdAt, LocalDateTime approvedAt, LocalDateTime enabledFrom,
                                     LocalDateTime enabledUntil, LocalDateTime closedAt, LocalDateTime codeExpiresAt,
                                     String codeState) {
}
