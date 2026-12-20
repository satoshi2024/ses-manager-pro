package com.ses.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.ses.entity.Asset;

import java.util.List;

/**
 * 資産台帳管理サービス
 */
public interface AssetService {

    /** 資産IDで取得する（論理削除済みは除外）。 */
    Asset getById(Long assetId);

    /**
     * 資産を新規登録する（イベント記録付き）
     */
    Asset createAsset(Asset asset, Long actorUserId);

    /**
     * 資産情報を更新する（CAS楽観ロック保護）
     */
    Asset updateAsset(Asset asset, Long actorUserId);

    /**
     * 資産ステータスを変更する（CAS楽観ロック保護）
     */
    Asset changeStatus(Long assetId, String toStatus, String reason, Long actorUserId, Long evidenceDocId);

    /**
     * 資産を廃棄済みにする
     */
    Asset disposeAsset(Long assetId, String reason, Long actorUserId, Long evidenceDocId);

    /**
     * 資産の紛失を報告する（LOSTへ遷移、インシデント記録）
     */
    Asset reportLost(Long assetId, String incidentDetails, Long actorUserId, Long evidenceDocId);

    /** 保守完了・予約取消後に資産を保管中へ戻す専用処理。 */
    Asset restoreToStock(Long assetId, String reason, Long actorUserId, Long evidenceDocId);

    /**
     * ページネーション検索
     */
    IPage<Asset> searchAssets(int page, int size, String keyword, String category, String status, Long ownerCompanyId);

    /**
     * 一覧表示用に現在の貸与先（区分・表示名）を詰める（#840）。
     * 表示名は現在ユーザーの閲覧scope内の貸与先だけ解決し、scope外の氏名は出さない。
     */
    void fillCurrentAssignees(List<Asset> assets);

    /** 認可済みID集合をSQL条件として適用した一覧検索。null=全件、空=0件。 */
    IPage<Asset> searchAssetsScoped(int page, int size, String keyword, String category, String status,
                                    Long ownerCompanyId, List<Long> accessibleAssetIds);

    /**
     * 資産タグで1件取得
     */
    Asset getByAssetTag(String assetTag);

    /**
     * 資産を廃棄済みにする（エビデンス文書なし版）
     */
    default Asset disposeAsset(Long assetId, String reason, Long actorUserId) {
        return disposeAsset(assetId, reason, actorUserId, null);
    }

    /**
     * 資産を台帳から論理削除する。
     * AS-R1.5(a): ACTIVE貸与が存在する場合は BusinessException を送出する（Fail-Closed）。
     *
     * @throws com.ses.common.exception.BusinessException ACTIVE貸与中の場合
     */
    void softDeleteAsset(Long assetId);
}
