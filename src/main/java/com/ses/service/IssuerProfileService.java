package com.ses.service;

import com.ses.dto.form.IssuerSnapshot;
import com.ses.entity.IssuerBankAccount;
import com.ses.entity.IssuerProfile;

import java.util.List;

/**
 * 発行法人プロフィール（#823）。
 * 帳票の発行者情報はここから解決し、発行時点の値をsnapshot JSONとして帳票に固定する。
 * プロフィールが無い法人は旧システム設定（company.* / legal_entity.{id}.*）から組み立てる
 * legacy fallback で従来どおり発行できる（初回保存まで）。
 */
public interface IssuerProfileService {

    /**
     * 現在のプロフィール（無ければlegacy設定）から発行者snapshotを組み立てる。
     *
     * @param legalEntityId 法人ID（NULL可。その場合はcompany.*のlegacy値を使う）
     * @param formType      INVOICE/QUOTATION/SALES_ORDER/TIMESHEET（既定備考の選択に使う）
     */
    IssuerSnapshot resolve(Long legalEntityId, String formType);

    /** 今日の時点で有効なプロフィールが登録されているか（legacy設定は数えない）。 */
    default boolean hasEffectiveProfile(Long legalEntityId) {
        return true;
    }

    /** snapshotをJSON化する（NULLはNULL）。 */
    String toJson(IssuerSnapshot snapshot);

    /** snapshot JSONを戻す（NULL・空・壊れたJSONはNULL）。 */
    IssuerSnapshot fromJson(String json);

    /** 帳票のsnapshotを優先し、無ければ現在のプロフィール／legacy設定で解決する。 */
    IssuerSnapshot resolveForDocument(String snapshotJson, Long legalEntityId, String formType);

    /** 全法人のプロフィール（法人ID順）。 */
    List<IssuerProfile> list();

    /**
     * プロフィールと振込先口座を検証して保存する（法人ごとに1件。口座は全件置換）。
     * 既定口座が複数あれば拒否し、口座があるのに既定が無ければ先頭を既定にする。
     */
    IssuerProfile save(IssuerProfile profile, List<IssuerBankAccount> accounts);

    /** ロゴ・角印の種別。 */
    enum ImageKind { LOGO, SEAL }

    /** プレビュー用の画像実体とContent-Type。 */
    record ImageContent(byte[] bytes, String contentType) {
    }

    /**
     * ロゴ・角印画像をアップロードして差し替える（#858項目3）。
     * PNG/JPEG・2MB以下（帳票描画側 IssuerImageLoader の上限と同値）だけを受け付け、
     * 実体は文書台帳（ISSUER_IMAGE、scan CLEAN必須）へ置いてプロフィールの
     * document IDを切り替える。旧画像は台帳に残り、発行済み帳票のsnapshotから
     * 引き続き参照できる。プロフィール未登録の法人は先に保存が必要。
     */
    default IssuerProfile uploadImage(Long legalEntityId, ImageKind kind,
                                      String originalName, String contentType, byte[] bytes) {
        throw new UnsupportedOperationException();
    }

    /** ロゴ・角印を外す（プロフィールの参照だけを消し、台帳の実体は保存期限まで残す）。 */
    default IssuerProfile deleteImage(Long legalEntityId, ImageKind kind) {
        throw new UnsupportedOperationException();
    }

    /** 現在のロゴ・角印のプレビュー実体（未登録は null）。 */
    default ImageContent imageContent(Long legalEntityId, ImageKind kind) {
        return null;
    }

    /** 法人の振込先口座（表示順）。管理画面用。 */
    default List<IssuerBankAccount> listBankAccounts(Long legalEntityId) {
        return List.of();
    }
}
