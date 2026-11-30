package com.ses.service;

import com.ses.dto.security.ExternalIdentityProvisionRequest;
import com.ses.entity.UserExternalIdentity;

/** 管理者承認済みの外部identity linkを管理するサービス。 */
public interface ExternalIdentityProvisioningService {

    UserExternalIdentity provision(Long providerId, ExternalIdentityProvisionRequest request);

    /** {@link #provision} と同じ登記をし、変化があったかも返す（既に承認済みの同じ登記は、何も変えない）。 */
    Provisioned provisionReporting(Long providerId, ExternalIdentityProvisionRequest request);

    /** 登記の結果。 */
    record Provisioned(UserExternalIdentity link, boolean changed) {
    }
}
