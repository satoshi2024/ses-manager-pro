package com.ses.service.cloudsign;

import org.springframework.stereotype.Component;

/**
 * provider raw numeric status → 業務状態のmapping（HFP-02-AC-05-01）。
 * 0=下書き, 1=先方確認中, 2=締結済, 3=取消・却下, 4=テンプレート(送信対象として拒否),
 * 未知値は安全側の「要確認」。
 */
@Component
public class CloudSignStatusMapper {

    public String businessStatus(Integer providerStatus) {
        if (providerStatus == null) {
            return "要確認";
        }
        return switch (providerStatus) {
            case 0 -> "下書き";
            case 1 -> "先方確認中";
            case 2 -> "締結済";
            case 3 -> "取消・却下";
            case 4 -> "要確認"; // テンプレート: 送信対象の外部IDとして拒否（要確認扱い）
            default -> "要確認";
        };
    }

    /** 却下理由あり（相手が却下したことが分かる）。 */
    public static final String CANCEL_KIND_DECLINED = "DECLINED";
    /** 理由の登録なし（送信者取消か、理由なし却下かはprovider情報だけでは区別できない）。 */
    public static final String CANCEL_KIND_NO_COMMENT = "CANCELED_OR_DECLINED_NO_COMMENT";

    /** status=3の区分。decline_commentがあれば却下、無ければ理由登録なしとして正直に区別する（#1182）。 */
    public String cancelKindOf(com.ses.dto.cloudsign.CloudSignDocument remote) {
        return declineCommentOf(remote) != null ? CANCEL_KIND_DECLINED : CANCEL_KIND_NO_COMMENT;
    }

    /** 保存用に整えた却下理由（空白のみはnull、DB列上限1000文字で切る）。 */
    public String declineCommentOf(com.ses.dto.cloudsign.CloudSignDocument remote) {
        if (remote == null || remote.declineComment() == null || remote.declineComment().isBlank()) {
            return null;
        }
        String comment = remote.declineComment().trim();
        return comment.length() > 1000 ? comment.substring(0, 1000) : comment;
    }

    /** 送信対象として許容されるstatusか（status=4テンプレートは拒否）。 */
    public boolean isSendableTarget(Integer providerStatus) {
        return providerStatus != null && providerStatus == 0;
    }
}
