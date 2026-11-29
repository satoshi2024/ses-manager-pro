package com.ses.service.security;

/**
 * login で照合したパスワードが、session を登録する前に変わっていた（ENT-AUTH-A2。review P2-4(a)）。
 *
 * <p>パスワードの変更は登録済みの session だけを失効させるため、変更の前に照合を終えて変更の後に登録する login をそのまま通すと、
 * 古いパスワードの session が残る。{@link PersistentSessionService#register} が利用者行の lock の下で検出し、{@code LoginSuccessHandler} が
 * 認証の失敗と同じ応答にする（照合自体は一致しているため失敗回数には数えない）。
 */
public class StaleLoginCredentialException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public StaleLoginCredentialException() {
        super("照合したパスワードが変更されたため、sessionを発行できません");
    }
}
