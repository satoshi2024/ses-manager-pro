package com.ses.dto.mail;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * メールテンプレート登録・更新リクエスト。
 * 文字数上限と種別の値集合は m_email_template のカラム定義（V1）に合わせ、
 * 桁あふれ・ENUM 不正値による500を入力エラー（400）にする（#323）。
 */
@Data
public class EmailTemplateSaveDto {

    @NotBlank(message = "error.emailTemplate.validation.nameRequired")
    @Size(max = 100, message = "error.emailTemplate.validation.nameTooLong")
    private String templateName;

    @NotBlank(message = "error.emailTemplate.validation.subjectRequired")
    @Size(max = 500, message = "error.emailTemplate.validation.subjectTooLong")
    private String subjectTemplate;

    // body_template は TEXT（最大65535byte）。@Size は文字数判定のため、UTF-8で
    // 1文字最大3byte（BMP）として 65535/3=21845 文字を安全側の上限とし、
    // 桁あふれによる500を入力エラー（400）にする。
    @NotBlank(message = "error.emailTemplate.validation.bodyRequired")
    @Size(max = 21845, message = "error.emailTemplate.validation.bodyTooLong")
    private String bodyTemplate;

    /** DB の ENUM('提案','面接依頼','お礼','フォローアップ','請求督促','その他')。NULL（未指定）は従来どおり許容する。 */
    @Pattern(regexp = "提案|面接依頼|お礼|フォローアップ|請求督促|面談案内|面談変更|面談取消|採用面接案内|その他",
            message = "error.emailTemplate.validation.typeInvalid")
    private String templateType;

    /** 更新時の楽観ロック版（#1696）。新規では使わない。 */
    private Integer version;
}
