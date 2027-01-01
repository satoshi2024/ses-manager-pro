package com.ses.migration;

/**
 * MySQL migration testが期待する「最新versioned migration」の単一定義。
 *
 * <p>新しい {@code db/migration/Vxxx__*.sql} を追加したら本定数だけを更新する。各testへ同じ数値を
 * 直書きすると、無関係な機能のtestまで新migrationと結合し、並行branchの統合時に衝突する。
 * {@code target("184")} のように特定の歴史versionを固定して検証するassertionは対象外とし、
 * 各testに残す（ここでは「最新版まで適用されたこと」だけを表す）。
 *
 * <p>本番（{@code db/migration} + {@code db/migration-prod}）の最新versionも同じ値である。
 * {@code db/migration-prod} はRepeatableだけを持ち、versioned migrationを置かない
 * （{@code MigrationScriptIntegrityTest} が固定する）。起動時schema guardの期待値との一致も
 * {@code MigrationScriptIntegrityTest} が確認する。
 */
final class LatestMigrationVersion {

    /**
     * 現在の最新versioned migration（V317。V317: 勤怠・休暇・経費の代行申請の代行者列とHRへの経費管理メニュー・権限（#1757）。V316: 勤怠同期の制限待機の開始日時（#1711）。V315: 勤怠同期の裏ジョブ化（#1715）。V314: 外部勤怠同期の実行・人ごと結果・リース（#1714）。V313: freee会計APIの日次呼び出し回数と通知済み印（#1716）。V312: freee接続ごとの送信抑制とジョブの送信待機開始（#1711）。V311: 給与・勤怠freee接続のトークン版と更新リース（#1717）。V310: 入金消込の手数料上限設定・差額取引ID・振込名義の学習（#1709/#1712）。V309: V309: BP空き要員取込の楽観ロック版列（#1694）。V308: 編集画面の楽観ロック版列7表（#1696）。V307: 外部要員在庫の楽観ロック版列（#1690）。V306: 客先工数差異の確認記録の専用表と既存JSONの移行（#1689）。V305: 売上計上（対象外・非課税）の自動仕訳規則 AR_REVENUE_EXEMPT の名称変更と税区分の NULL 化（#1682。行の税区分は明細税区分で決まり規則では持たない）。V304:V304: 売上返還 8%（軽減）の税区分（#1646 GL-R24）。V303: 仕訳の即時確定の依頼番号（#1646 GL-R16）。V302: 元データごとの今の自動仕訳（二重計上の防止・#1646 GL-R02）。V301: 正式帳簿の切り替え確認表と切り替え・戻しの記録（#1574切り替え部分）。V300: 償却資産の種類別明細書の台帳拡張と出した記録（#1580）。V298・V299: 勘定科目内訳明細書の様式と人が入れる値（#1578）。V296・V297。V297: 国税庁の勘定科目コード表（2019年版）の行（#1577）。V296: 国税庁の勘定科目コード表と、電子申告用のファイルを出した記録（#1577）。V295: 電子帳簿保存・調査用出力の記録・期別保存の文書種別（#1579）。V294: 決算・決算書スナップショット・消費税集計・繰越（#1576）。V293: 固定資産台帳・償却率表・前払費用・繰延資産（#1575）。V292: 顧客の登録者 m_customer.created_by（#1599）。V282: 会計年度の開始月の設定の初期行。V281: 胸部エックス線検査 CHEST_XRAY の省略できない年齢を '20,25,30,35' へ修正（#1534）。V280: マージン率等の公開の記録 t_dispatch_margin_publication の新設と既存記録の移行（#1523）。V279: 待遇明示書2種・待遇説明資料の保存の起算を退職日・派遣の終わりへ変更（#1520）。V278: 労使協定の一般賃金の年度ごとの確認 t_labor_agreement_wage_check（#1519）。V277: 健康管理の指名groupから不要な privacy.* の拒否行を削除（#1482）。V276: 外部要員メール取込の重複検知hash列（#1447）。V275: ストレスチェック（#1263）。V274: 面接指導（#1262）。V273: 健康診断（#1261）。V272: 健康情報の土台（#1260）。V271: カレンダー接続・同期job（#1256）。V270: 面談の候補日・案内メール・通知（#1255）。V269: 面談の共通予定（#1254）。V268: 雇用契約の期限・更新判断・無期転換（#1259）。V267: 労働条件通知書と交付（#1258）。V266: 労働条件の台帳（#1257）。V265: AIの単価の設定の初期行（#1280）。V264: お知らせ宛先索引2件（#1248）。V263: 督促雛形の種別「請求督促」と配信履歴 purpose 列（#1217）。V262: 派遣の雇用条件・賃金・記録・説明の8表の NF07 data element catalog 登録（#1210）。V261: ポータル招待取消・パスワード再設定・規約本文（#1200/#1202/#1204）。V260は並行開発の予約で欠番。V259: 検収提出者 submitted_by（#1196）。V258: 勤怠まわりのシステム設定の初期行（#1180）。V257: 電子契約の却下理由・取消区分・結果不明の解消記録（#1181/#1182）。V256: 提案メールの変数・会社電話設定と要員タスクの権限・menu（#1172/#1173）。V255: サーベイキャンペーンの対象要員指定（#1155）。V254: 苦情の処理日 processed_on（#1102）。V253: 本人の明示書画面menu（#1091）。V252: 確認手法・照会元の候補seed（#1086）。V251: 事業報告書のJSON列の LONGTEXT 化と、論理削除した提出記録・賃金月次を入れ直せる一意制約（#1027/#1028）。V250: 労働者派遣事業報告書（様式第11号）の集計と年3報告の期限。業務分類master m_dispatch_business_classification と欄並び m_dispatch_report_field_layout、下書き t_dispatch_annual_report_draft、確定snapshot t_dispatch_annual_report_snapshot、提出記録 t_dispatch_report_submission の新設、profileの業務分類列と顧客の関係派遣先の印（#1028）。V249: マージン率等の情報提供の賃金月次 t_dispatch_wage_monthly と確定snapshot t_dispatch_margin_snapshot の新設、税込換算・期限の設定seed（#1027）。V247: 派遣先通知書・就業条件明示書・個別契約書の法定項目と既定文・休憩・差異・本人希望確認の列追加と様式の版2（#1024）。V248は並行開発の予約。V246: 労使協定台帳・派遣先待遇情報・待遇の説明記録・明示書の文書種別と待遇値の列追加（#1026）。V245: 抵触日クーリング月数等の設定seed（#1025）。V244: 派遣の記録4種の列追加（#1022）。V243: 派遣労働者の雇用条件の履歴表 t_engineer_dispatch_employment（#1021）。V242: 就業事業所の組織単位・抵触日通知・派遣元事業所と派遣管理メニュー（#1020）。V241: 個人情報の権限 privacy.* を role-admin へ開放（#1017）。V240: BP所属の終了日なし区間を要員ごとに1行へ一意化し既存の重なりを閉じる（#1002）。V239: 返還請求書の部分返還・純粋取消印（#858 項目10・11）。V235: スキルシートの職務要約・自己PR・担当工程・環境列の追加（#830）。V234: 契約書テンプレートの audience/paper_size/allowed_fields_json 追加とひな形3件投入（#829）。V233: 見積明細t_quotation_line新設と取引条件列、注文請書の請書日・行期間/精算条件列、顧客の基本契約列（#825/#826）。V232: 契約の精算単位 t_contract.settlement_unit_minutes（#828）。V231: BP注文書 t_bp_order と文書種別 BP_ORDER / BP_ORDER_ACK（#827）。V230: 発行法人プロフィール・振込先口座の新表と、請求書明細の内訳・税区分・snapshot列の追加（#823/#824）。V229: 終了日より前に「終了」にした契約の end_date を実終了日（updated_at の日付）へ回填（#768）。V228: 承認済み資格証憑の確定と保存期限（5年）の回填（#759）。V227: 初期履歴より前の月のNULL凍結勤怠を初期履歴の組織へ回填（#731/#732）。V226: 保存期間の規則の有効化の CHECK から登録者との分離を外す（privacy-admin 1名運用。#696）。V225: 資格番号・証憑の保存期間5年（#698）。V224: 退社日 t_engineer.resigned_at と紐付け解除の履歴表（#697）。V223: 画面「機能の開放」の撤去の後始末。V222: 本人請求（DSAR）の撤去の後始末（menu・role・privacy.dsar.* action の削除）。V221: カスタマーサクセス・サービスデスクと顧客ポータルのお問い合わせの撤去の後始末（menu・role・service-desk 系 action・portal の既定の権限の削除）。V220: 取込センターの撤去の後始末（menu・role・import.metadata.manage の削除）。V219: 電子インボイス（Peppol）と受信インボイスの撤去の後始末（顧客の送付方法 PEPPOL を PDF へ、受信インボイスの menu・権限の削除）。V218: 1on1管理側取消の理由 t_one_on_one_request.cancellation_reason の列追加（#519）。V217: NULLで凍結された勤怠の帰属を対象月の要員会計履歴から回填（#681）。V216: 配信履歴 t_mail_delivery.body に残った1回限りtokenの明文の伏せ字化（#651）。V215 は請求書の送付の事実を保持する t_invoice.sent_at の列追加と既存行の補完（#622）。V214 は報告書の確定前preview、V213 は system 設定の説明の文言。V212: local の口座の発行・再設定と節流の4表、TOTP の試行の2列・端末の版の1列。
     * V211 は機能の開放の署名の基盤（5表と trigger 4件）を撤去し、開いている NF05 の指紋の CHECK を足す。
     * V210 は企業の管理者の画面（休日の設定・隔離中のファイル）の menu・権限と、暦の日の名称・承認した休暇の分の列。V207〜V209 は欠番。
     * V206 は認証アプリ（TOTP）の登録し直し・回復コードの hash の鍵の version・第二要素の前の session の列（列の追加だけ）。V205 は欠番。
     * V204 は機能の開放の開放状態と設定の2表を管理者1名の操作の形に作り直した（trigger は変えない）。
     * V203 は機能の開放を system 内で行う9表と追記専用3表の trigger 6件・menu・data element 2件。
     * V202 は backup の書込み静止の信号表（要求・instance・ack）、V201 は NF07 F1 の状態・区分の列の
     * CHECK、V200 は NF-06 取込 stage 照合の
     * t_document_version.storage_key 索引、V199 は欠番（RB-NF07-REG の予約番号を使わなかった）、V198 は NF01 二者確認（B0）の
     * 7表と自由記述2列の NF07 data element catalog 登録、V197 は履歴・スキルシート取込と取込センターCSVの文書種別、V196 は NF07 F2
     * data element catalog seed、V195 は NF01 B0 二者確認coordinatorの7表と不変6表のtrigger、V194 は NF08 B2c-1 durable claimと永続費用ledger、
     * V193 は NF-06 取込センター画面の menuと import.metadata.manage の seed、V192 は外部API監査の保存期限、
     * V189 は NF01 細粒度認可epoch、V190/V191 は NF07 F1表と権限seed）。
     */
    static final String LATEST = "317";

    private LatestMigrationVersion() {
    }
}
