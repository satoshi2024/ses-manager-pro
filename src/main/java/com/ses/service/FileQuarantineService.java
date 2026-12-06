package com.ses.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.ses.dto.file.QuarantineRescanResult;
import com.ses.dto.file.QuarantineSummaryDto;
import com.ses.dto.file.QuarantineTargetsDto;
import com.ses.dto.file.QuarantinedFileDto;

import java.util.List;

/**
 * 隔離中の file の一覧と再検査（管理者だけ）。設定 tenant の行だけを扱い、汎用の経路で扱わない種別（{@code FileKind#genericPathRefusedNames}。
 * server が生成する開示 package と、撤去した機能の開放の署名の文書の古い行）は一覧にも出さず、操作もさせない。
 */
public interface FileQuarantineService {

    /** 1回の再検査の上限。 */
    int MAX_RESCAN = 10;
    /** 「全件の再検査」の1回の操作の上限。 */
    int MAX_TARGETS = 500;
    /** 検査の engine が error を続けて返した時に止める件数（画面は要求をまたいで同じ件数で止める）。 */
    int MAX_CONSECUTIVE_SCAN_ERRORS = 5;

    QuarantineSummaryDto summary();

    IPage<QuarantinedFileDto> page(long current, long size, String status, String fileKind);

    /** 「全件の再検査」の対象（検査待ち・検査できなかったもの。ウイルスの疑いのあるものは含めない）。 */
    QuarantineTargetsDto targets();

    /**
     * 再検査する。1件ごとに必須の監査を書いてから検査し、1件の失敗で残りを止めない。検査の engine が使えないと分かった時・error を
     * {@value #MAX_CONSECUTIVE_SCAN_ERRORS} 件続けて返した時と、1回の要求の時間の上限を過ぎた時は、残りを検査せずに {@code NOT_RUN} で返す。
     */
    List<QuarantineRescanResult> rescan(List<Long> ids);
}
