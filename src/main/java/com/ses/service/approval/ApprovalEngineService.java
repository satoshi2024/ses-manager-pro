package com.ses.service.approval;

import com.ses.entity.ApprovalRequest;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 承認engine core（design §3）。route解決から状態機械・CASまでを担当する。
 * 5対象adapterの登録（F2）が無い間は、approve()が最終stepまで到達しても
 * 業務adapterは何も呼ばれず、申請は{@code approved}で終端するだけになる。
 */
public interface ApprovalEngineService {

    /** 申請を作成し、route解決・自己承認除外を経て最初のstepまで進める（R1.1〜R1.4、R3.4）。 */
    ApprovalRequest request(ApprovalRequestCommand command);

    /**
     * 承認。並列group全員承認で次stepへ、最終stepなら終端（design §6.4）。
     * 戻り値は操作後の申請状態。対象versionがずれていて適用しなかった場合は
     * {@code conflict} を返し、呼出元が成功として扱わないようにする（#628）。
     */
    String approve(Long requestId, Long actingUserId, String comment);

    /** 却下。1人の却下で即終端。 */
    void reject(Long requestId, Long actingUserId, String comment);

    /** 差戻し。申請者による修正・再申請待ちの状態にする。差戻し理由（comment）は必須（#792）。 */
    void returnForRevision(Long requestId, Long actingUserId, String comment);

    /** 差戻し後の再申請。操作者は申請者本人か代行申請の代行者本人（#1757）。 */
    default ApprovalRequest resubmit(Long requestId, Long actingUserId, Map<String, Object> updatedPayload,
                              Map<String, Object> updatedDiff, BigDecimal updatedAmountSnapshot) {
        return resubmit(requestId, actingUserId, updatedPayload, updatedDiff, updatedAmountSnapshot, null);
    }

    /**
     * 差戻し後の再申請（#793）。再申請コメントは履歴（RESUBMIT行）へ残す。
     * 操作者は申請者本人か代行申請の代行者本人で、履歴には操作者を残す（#1757）。
     * 専用画面（休暇・経費等）からの再申請はコメント入力が無いため従来入口を使う。
     */
    ApprovalRequest resubmit(Long requestId, Long actingUserId, Map<String, Object> updatedPayload,
                              Map<String, Object> updatedDiff, BigDecimal updatedAmountSnapshot,
                              String comment);

    /**
     * 取下げ。申請者本人か代行申請の代行者本人だけが、終端状態でなければ可能。
     * 履歴・コメントは承認/却下と同様に記録し、履歴の操作者は実際に取り下げた人（#326、#1757）。
     */
    void withdraw(Long requestId, Long actingUserId, String comment);

    /**
     * 対象を削除する時に、その対象の終わっていない申請（審査中・差戻し）を取り下げる（#1751）。
     * 残すと、承認しても反映できない申請が承認者の受信箱に残り続ける。承認と同じ「申請→対象」の
     * 順で行を押さえるため、対象をロックする前に呼ぶ。
     */
    void withdrawForDeletedTarget(String targetType, Long targetId, Long actingUserId);
}
