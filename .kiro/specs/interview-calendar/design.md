# 設計

- 表: V269 `t_interview_schedule/participant/history`、V270 `t_interview_slot/mail/reminder`
  （+ `last_mail_delivery_id`、メールひな型4種、通知設定）、V271
  `t_user_calendar_subscription/user_calendar_connection/calendar_sync_job`。
  各表は同じ migration で `m_pii_data_element` へ登録（DB-174〜182）。
- API: `/api/interviews`（resource `interview`、menu `interview`、role-sales/hr/managerへ
  `interview.*`）、`/api/my/interviews`、`/api/profile/calendar-connections`、
  `/calendar/feed/{token}.ics`（認証なしはこのpathだけ）、
  `/integrations/calendar/{provider}/authorize|callback`（state+PKCE、10分、1回、no-store）。
- service: `InterviewServiceImpl`（範囲・派遣制限・重なり警告・version 409・候補日・
  メール・通知・1on1結び付け）、`CalendarConnectionServiceImpl`（購読・接続・同期job・
  空き時間）、`IcsGenerator`、`Google/MicrosoftCalendarAdapter`
  （`CalendarProviderAdapter` の作成・変更・取消・空き時間）。
- 画面: `/interview/list`（今日/今週/今後/過去、登録・確定・変更・取消・候補日・メール確認）、
  `/profile/calendar`、提案かんばんの次の面談、候補者詳細の次の面談。
- 初期値の判断: 社外候補日ページは作らない、件名初期値は種類のみ、1on1件名は「1on1」のみ、
  外部provider未設定時は接続ボタンを出さない。
