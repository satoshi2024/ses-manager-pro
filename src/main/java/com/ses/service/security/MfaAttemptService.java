package com.ses.service.security;

import jakarta.servlet.http.HttpServletRequest;

import java.time.LocalDateTime;

/**
 * 第二要素の確認の試行の制限。照合の前に {@link #reserve} で1回分を払い、成功したら {@link #recordSuccess} で戻す（ENT-AUTH-D2 B4）。
 * 照合の後に数える形では、並行する要求が全て「まだ止まっていない」ことを確かめ終えてから照合でき、上限の回数を超えて推測できる。
 */
public interface MfaAttemptService {

    /**
     * 1回の試行を払う。止まっているかの判定と計数を、本人の行の lock の下の1つの transaction で行い、commit してから返る（呼出元の
     * transaction の取消しで払った分が戻らない）。
     *
     * @return この試行で上限に達した時は、本人の確認を（どの session・送信元からも）止める期限。達していなければ null。
     *         照合が誤りだった時に、呼出元が本人へ知らせる
     * @throws com.ses.common.exception.BusinessException 429 止まっている場合（払わない）
     */
    LocalDateTime reserve(Long userId, HttpServletRequest request);

    /** 払った試行の照合が誤りだった。session・送信元ごとの失敗も数える（本人全体の分は {@link #reserve} が払い済み）。 */
    void recordFailure(Long userId, HttpServletRequest request);

    /** 払った試行の照合が成功した。払った分と、それまでの失敗・止めた期限を消す。 */
    void recordSuccess(Long userId, HttpServletRequest request);
}
