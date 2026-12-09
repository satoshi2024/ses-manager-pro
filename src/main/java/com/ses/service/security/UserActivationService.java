package com.ses.service.security;

import jakarta.servlet.http.HttpServletRequest;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 設定コード（一度だけ使う）の発行・取消しと、本人の設定（ENT-AUTH-E A）。初期パスワードを人が運ばないための仕組み。
 *
 * <p>発行・使用・取消し・期限切れは、利用者行の lock の下で行い、必須の監査を同じ transaction に残す。使用（コードの消費・パスワード・
 * 認証アプリの切替え・session の失効）は1つの transaction で、認証アプリの確認まで成功して初めて消費する。</p>
 */
public interface UserActivationService {

    /** コードが存在しない・終わっている時の文言の key。 */
    String INVALID_CODE = "error.activation.invalid";


    /** 発行したコード。{@link #toString()} に出さない。 */
    record Issued(String code, UserActivationPurpose purpose, LocalDateTime expiresAt) {
        @Override
        public String toString() {
            return "Issued[purpose=" + purpose + "]";
        }
    }

    /** 有効なコードの要約（管理者の画面。コードは含まない）。 */
    record Summary(UserActivationPurpose purpose, Long issuedBy, LocalDateTime issuedAt, LocalDateTime expiresAt) {
    }

    /** コードで行うこと（本人の画面）。 */
    record State(UserActivationPurpose purpose, String username, boolean needsCurrentPassword, boolean needsNewPassword, boolean needsEnrollment,
                 boolean needsConfirmationCode, LocalDateTime expiresAt) {
    }

    /**
     * 発行（同じ目的の有効なコードは無効になる）。引数を省いた default の overload は置かない: CGLIB の proxy では default の中からの
     * 呼出しが proxy を通らず、transaction も行の lock も効かない（ENT-AUTH-E4）。
     *
     * @param bootstrap 本番初回の bootstrap の間の発行か（初回の bootstrap の間に使えば、冷却に数えない） */
    Issued issue(Long operatorId, String operatorName, Long userId, UserActivationPurpose purpose, boolean bootstrap);

    /**
     * 緊急の口座の登録し直しのコード（{@link UserActivationPurpose#BREAK_GLASS_RESET}）の発行。起票1名と別の管理者1名の承認を確かめた
     * {@code BreakGlassAccountResetService} だけが、その transaction の中（対象の利用者行の lock の後）で呼ぶ。対象は
     * {@link LocalAccountPolicy#isBreakGlassResettable} の口座だけ（同じ目的の有効なコードは無効になる）。
     */
    Issued issueBreakGlassReset(Long operatorId, String operatorName, Long userId);

    /** 取消し（有効なコードが無ければ false）。 */
    boolean revoke(Long operatorId, String operatorName, Long userId, UserActivationPurpose purpose);

    /** 利用者の全ての有効なコードを、理由つきで無効にする（role の変更・無効化・削除。呼出元が利用者行を lock している）。 */
    void revokeAll(Long operatorId, String operatorName, Long userId, String reason);

    List<Summary> active(Long userId);

    /** 今使えるコードか（存在し、終わっておらず、期限の内。節流は、これに当たらないコードだけを数える）。 */
    boolean exists(String code);

    /** コードで行うことを返す。使えないコードは全て同じ例外。 */
    State inspect(String code);

    /** 認証アプリの登録の途中の secret を作り、コードの行に置く。 */
    MfaSetupMaterial prepareAuthenticator(String code);

    /**
     * 設定を終える。
     *
     * @return 新しい回復コード（認証アプリを登録しない場合は空）
     */
    List<String> complete(String code, String currentPassword, String newPassword, String confirmationCode,
                          HttpServletRequest request);

    /** 期限を過ぎた有効なコードを終える（件数を返す）。 */
    Integer expireDue();
}
