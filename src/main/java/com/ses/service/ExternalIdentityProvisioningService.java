package com.ses.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.ses.dto.security.ExternalIdentityCandidateDto;
import com.ses.dto.security.ExternalIdentityLinkDto;
import com.ses.dto.security.ExternalIdentityProvisionRequest;
import com.ses.entity.UserExternalIdentity;

import java.util.List;

/** 管理者承認済みの外部identity linkを管理するサービス。 */
public interface ExternalIdentityProvisioningService {

    UserExternalIdentity provision(Long providerId, ExternalIdentityProvisionRequest request);

    /** {@link #provision} と同じ登記をし、変化があったかも返す（既に承認済みの同じ登記は、何も変えない）。 */
    Provisioned provisionReporting(Long providerId, ExternalIdentityProvisionRequest request);

    /**
     * 指定 provider の外部 ID の登録の一覧（設定の tenant の登録だけ。解除済みも含む）。
     *
     * @param userId 登録先の利用者で絞る（任意）
     */
    IPage<ExternalIdentityLinkDto> page(Long providerId, Long userId, long current, long size);

    /** 登録先に選べる利用者（provider と同じ設定の tenant の有効な利用者を、利用者名・氏名の部分一致で最大20件）。 */
    List<ExternalIdentityCandidateDto> candidates(Long providerId, String keyword);

    /**
     * 解除する登録の利用者（管理者かを、解除の前に判定するため）。
     *
     * @throws com.ses.common.exception.BusinessException 404 登録が無い・別の provider／tenant の登録。400 操作者本人の登録
     */
    Long revocationTarget(Long providerId, Long linkId);

    /**
     * 外部 ID の登録を解除する（以後、その ID ではログインできない）。同じ transaction で必須監査を残し、承認済みの登録を解除した時は
     * 利用者の session を全て失効させる（保留中・確認待ちの登録は、その ID でのログインを許していなかったため、session を切らない）。
     * 監査・失効のどちらかに失敗したら、解除ごと戻す。既に解除済みなら何も変えない。
     *
     * @param expectedUserId {@link #revocationTarget} で読んだ利用者（解除までに変わっていたら 409）
     */
    Revoked revoke(Long providerId, Long linkId, Long expectedUserId);

    /** 登記の結果。 */
    record Provisioned(UserExternalIdentity link, boolean changed) {
    }

    /** 解除の結果。 */
    record Revoked(UserExternalIdentity link, boolean changed) {
    }
}
