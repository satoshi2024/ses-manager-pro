package com.ses.dto.mail;

/**
 * メール添付ファイル（#1125 請求書PDF）。配信履歴（t_mail_delivery）には保存せず、
 * 非同期送信への引渡し複製にだけ載せる。空の添付は「添付したつもり」で中身のない
 * メールを送らないよう、生成側・送信側の双方で拒否する。
 */
public record MailAttachment(String fileName, String contentType, byte[] content) {

    public boolean isEmpty() {
        return content == null || content.length == 0;
    }
}
