package com.ses.service.security;

/**
 * 同じ login の第二要素が、並んだ別の要求で既に済んでいる（ENT-AUTH-D2 P3-15）。後の要求だけを断り、成立した session は壊さない。
 */
public class SecondFactorAlreadyCompletedException extends StaleLoginCredentialException {

    private static final long serialVersionUID = 1L;
}
