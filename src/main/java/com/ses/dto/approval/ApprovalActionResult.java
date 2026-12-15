package com.ses.dto.approval;

/**
 * 承認操作の結果（#628）。{@code status} は操作後の申請状態で、
 * {@code conflict} は対象が変更されていたため承認が適用されなかったことを表す。
 * 画面は成功表示をこの値で切り替える。
 */
public record ApprovalActionResult(String status) {
}
