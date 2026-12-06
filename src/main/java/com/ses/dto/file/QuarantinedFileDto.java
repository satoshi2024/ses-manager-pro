package com.ses.dto.file;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 隔離中の file の一覧の1行。業務の中身（元の名前・内容・結び付く記録）と保存名は返さない。元の名前は metadata に記録していない
 * （個人の氏名を含み得る）ため、誰がいつ何の種別を上げたかで本人に確かめられるようにする。
 */
@Data
public class QuarantinedFileDto {
    private Long id;
    /** FileKind の名前。 */
    private String fileKind;
    /** 拡張子（保存名から。種別の手掛かり）。 */
    private String extension;
    private LocalDateTime uploadedAt;
    private String uploaderName;
    /** WAITING（検査待ち）・CHECKING（検査中）・UNAVAILABLE（検査できなかった）・INFECTED（ウイルスの疑い）・REJECTED（拒否）。 */
    private String status;
    private LocalDateTime scannedAt;
    /** 再検査できるか（検査中のものは対象にしない）。 */
    private boolean rescannable;
}
