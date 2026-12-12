-- ============================================================
-- V213: システム設定の説明文を利用者向けの日本語へ書き換える（#231）
-- 説明欄に社内の仕様書番号・設計書の節番号・クラス名・英単語の混在が
-- そのまま表示されていたため、管理者が読んで意味の分かる業務の言葉にする。
-- 旧い説明文のままの行だけを更新し、管理者が変えた説明は上書きしない。
-- 値そのもの（freee / manual / mock 等の選択肢）は変えない。
-- ============================================================

UPDATE m_system_config
SET description = '経費の会計連携の方法（freee=承認後にfreeeへ自動送信、manual=自動送信しない、mock=開発用で送信しない）'
WHERE config_key = 'expense.accounting.provider'
  AND description = '経費の会計連携provider（mock/freee。外部連携はS15 accounting-payment-integration）';

UPDATE m_system_config
SET description = 'サーベイ集計の最低回答数（この人数未満の組織・区分は、匿名性を守るため集計を表示しません）'
WHERE config_key = 'survey.min-answers'
  AND description = 'サーベイ集計の最低回答数（未満の組織/segmentは匿名性保護のため非表示。design §5）';

UPDATE m_system_config
SET description = '月合計上限（分。100時間未満に抑えるための上限で、6000分以上で上限到達とみなします）'
WHERE config_key = 'overtime.limit.month-total'
  AND description = '月合計上限（分、100時間未満のため境界はcalculatorで>=）';

UPDATE m_system_config
SET description = '休暇残数の管理方法（internal=本システムの台帳で管理、external=外部の人事システムを参照のみ）'
WHERE config_key = 'leave.balance.source'
  AND description = '休暇残数の正（internal=本システム台帳/G6既定、external=外部人事システム参照のみ）';

UPDATE m_system_config
SET description = 'ポータル利用規約の現在の版（改定時に管理者が更新すると、未同意の利用者に再同意を求めます）'
WHERE config_key = 'portal.terms.current-version'
  AND description IN ('ポータル利用規約の現行version（改定時に管理者が更新し、未同意userへ再同意を要求する）',
                      'ポータル利用規約version');

UPDATE m_system_config
SET description = '資金不足の警告で先読みする月数。この期間内に残高が警告の基準額を下回る月を通知します。'
WHERE config_key = 'cashflow.alert-months'
  AND description = '資金ショート警告バッチが先読みする月数。この範囲で残高が cashflow.alert-threshold を下回る月を通知する。';

UPDATE m_system_config
SET description = 'ポータルの公開ドメイン（本番ではDNS・証明書と合わせて変更します）'
WHERE config_key = 'portal.base-domain'
  AND description = 'ポータル公開host（portal.<base-domain>）。本番ではDNS/証明書と合わせて変更する';
