package com.ses.dto.dispatch;

import lombok.Data;

/** 派遣の記録の一覧で、1ページ分の行を指すキー（#1022）。本文は区分ごとの表から読む。 */
@Data
public class DispatchRecordListKey {

    /** 区分（complaints / trainings / consultings / stability）。 */
    private String kind;
    private String eventId;
    /** 未処理の苦情か（一覧で先に出す）。 */
    private boolean unresolved;
}
