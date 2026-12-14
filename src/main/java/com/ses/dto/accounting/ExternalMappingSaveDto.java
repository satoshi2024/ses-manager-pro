package com.ses.dto.accounting;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.ses.entity.ExternalMapping;
import lombok.Data;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 外部マスタマッピング保存リクエストDTO（#604）。
 *
 * <p>任意項目（externalCode / internalId）は setter で出現を記録する。更新時に
 * 「未送信（出現なし）」は既存値を保持し、「明示的に空で送信（出現あり＋空）」
 * だけを NULL クリアとして扱うため、出現記録をサービスへ渡す
 * （BpCompanySaveDto の presentAlwaysFields と同じ方式）。
 * 検証状態（verifiedAt / payloadSnapshot）等の書込み不可項目は持たず、送られても無視する。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class ExternalMappingSaveDto {

    private Long connectionId;
    private String objectType;
    private Long internalId;
    private String internalCode;
    private String externalId;
    private String externalCode;

    /** JSON に出現した任意項目名。 */
    @JsonIgnore
    private final Set<String> presentFields = new HashSet<>();

    @JsonIgnore
    public Set<String> getPresentFields() {
        return Collections.unmodifiableSet(presentFields);
    }

    public void setInternalId(Long internalId) {
        this.internalId = internalId;
        presentFields.add("internalId");
    }

    public void setExternalCode(String externalCode) {
        this.externalCode = externalCode;
        presentFields.add("externalCode");
    }

    /** サービスへ渡す entity へ変換する（出現記録は別途 {@link #getPresentFields()} で渡す）。 */
    public ExternalMapping toEntity() {
        ExternalMapping mapping = new ExternalMapping();
        mapping.setConnectionId(connectionId);
        mapping.setObjectType(objectType);
        mapping.setInternalId(internalId);
        mapping.setInternalCode(internalCode);
        mapping.setExternalId(externalId);
        mapping.setExternalCode(externalCode);
        return mapping;
    }
}
