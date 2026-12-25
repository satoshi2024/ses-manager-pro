# 面談・カレンダー連携（#1253 総括 / #1254 MR-01 / #1255 MR-02 / #1256 MR-03）

- MR-01: 提案・候補者・1on1に共通の面談予定（日時・場所・参加者・状態・履歴）。
  派遣見込みでは職場見学のみ（本人の希望と日付必須）。段階は自動で変えない。
  一覧・件数・詳細は種類ごとに範囲を service で確かめる。要員本人は日時・場所・URLだけ。
- MR-02: 候補日（最大10、重なり/休暇は「予定あり」だけ）、候補文コピー（日/英）、
  確定で残りは見送り。案内メールは画面確認後に1通1宛先で .ics 添付
  （REQUEST/CANCEL、UID固定、SEQUENCE増加、UTC、CRLF、75オクテット折返し、escape）。
  社外宛ては要員氏名を出さず initialName が初期値。社内メモは出さない。
  前日17時・開始60分前（設定可）の通知は二重に出さない。1on1は時刻付き確定と通知。
- MR-03: 購読URL（hashのみ保存、作り直しで旧URL即時404、停止可、過去30日〜先180日、
  METHOD:PUBLISH、他参加者のメールなし）→ Google（calendar.app.created +
  calendar.events.freebusy、専用カレンダー「SES 面談」）→ Microsoft
  （Calendars.ReadBasic/ReadWrite、委任のみ）。同期はjob経由で業務を止めない。
  provider設定は既定OFF。token/購読URL平文はDB・log・画面・監査に出さない。
