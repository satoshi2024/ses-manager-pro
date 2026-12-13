package com.ses.dto.servicedesk;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.Size;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * サービスリクエスト更新リクエスト。
 *
 * <p>部分更新に対応する（#333）: JSONに出現しなかった項目は既存値を保持し、
 * 明示的に {@code null} を送った項目だけをクリアする。担当者だけを変更する画面が
 * 関連契約などの紐付けを黙って消さないための区別である。必須項目（カテゴリ等）の
 * 検査は、既存値と合成した後の値に対してサービス側で行う。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ServiceRequestUpdateRequest {

    private Long contactId;

    private Long contractId;

    private Long projectId;

    private Long engineerId;

    private String category;

    private String priority;

    @Size(max = 255, message = "件名は255文字以内で入力してください")
    private String subject;

    private String description;

    private Long ownerUserId;

    /** 読み取り時点のversion。 */
    private Integer version;

    /** JSONに出現した項目名。未出現は既存値保持、明示nullはクリア。 */
    @JsonIgnore
    @Setter(AccessLevel.NONE)
    @Builder.Default
    private final Set<String> presentFields = new HashSet<>();

    @JsonIgnore
    public Set<String> getPresentFields() {
        return Collections.unmodifiableSet(presentFields);
    }

    public void setContactId(Long contactId) {
        this.contactId = contactId;
        presentFields.add("contactId");
    }

    public void setContractId(Long contractId) {
        this.contractId = contractId;
        presentFields.add("contractId");
    }

    public void setProjectId(Long projectId) {
        this.projectId = projectId;
        presentFields.add("projectId");
    }

    public void setEngineerId(Long engineerId) {
        this.engineerId = engineerId;
        presentFields.add("engineerId");
    }

    public void setCategory(String category) {
        this.category = category;
        presentFields.add("category");
    }

    public void setPriority(String priority) {
        this.priority = priority;
        presentFields.add("priority");
    }

    public void setSubject(String subject) {
        this.subject = subject;
        presentFields.add("subject");
    }

    public void setDescription(String description) {
        this.description = description;
        presentFields.add("description");
    }

    public void setOwnerUserId(Long ownerUserId) {
        this.ownerUserId = ownerUserId;
        presentFields.add("ownerUserId");
    }
}
