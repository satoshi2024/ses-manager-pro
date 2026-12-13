package com.ses.dto.organization;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 組織マスタの登録・更新リクエスト。監査対象外の内部列を受け付けない。
 *
 * <p>{@code confirmed} は、法人の番号が混ざる（今の唯一の番号と違う）・空のままになる保存を、影響を見たうえで行うか。</p>
 *
 * <p>{@code parentId}・{@code validTo} は明示的に空（null）で送られたら「消す」、
 * 送られなければ「今のまま」と区別する（#306）。そのため record ではなく、
 * setter で出現を記録するクラスにしている（要員 #268 と同じ方式）。</p>
 */
public class OrganizationSaveRequest {

    @Positive
    @Max(999_999_999L)
    private Long legalEntityId;

    @NotBlank(message = "{validation.organization.code}")
    @Size(max = 50, message = "{validation.organization.code.tooLong}")
    private String code;

    @NotBlank(message = "{validation.organization.name}")
    @Size(max = 200, message = "{validation.organization.name.tooLong}")
    private String name;

    @NotBlank(message = "{validation.organization.type}")
    @Size(max = 20, message = "{validation.organization.type.tooLong}")
    private String type;

    private Long parentId;

    @NotNull(message = "{validation.organization.validFrom}")
    private LocalDate validFrom;

    private LocalDate validTo;

    @Size(max = 20, message = "{validation.organization.status.tooLong}")
    private String status;

    private Integer version;

    private Boolean confirmed;

    /** JSON に出現した ALWAYS フィールド名（parentId・validTo）。未出現は「変更しない」。 */
    @JsonIgnore
    private final Set<String> presentAlwaysFields = new HashSet<>();

    public OrganizationSaveRequest() {
    }

    public OrganizationSaveRequest(Long legalEntityId, String code, String name, String type, Long parentId,
                                   LocalDate validFrom, LocalDate validTo, String status, Integer version,
                                   Boolean confirmed) {
        this.legalEntityId = legalEntityId;
        this.code = code;
        this.name = name;
        this.type = type;
        this.parentId = parentId;
        this.validFrom = validFrom;
        this.validTo = validTo;
        this.status = status;
        this.version = version;
        this.confirmed = confirmed;
    }

    @JsonIgnore
    public Set<String> getPresentAlwaysFields() {
        return Collections.unmodifiableSet(presentAlwaysFields);
    }

    public Long legalEntityId() {
        return legalEntityId;
    }

    public void setLegalEntityId(Long legalEntityId) {
        this.legalEntityId = legalEntityId;
    }

    public String code() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String name() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String type() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public Long parentId() {
        return parentId;
    }

    public void setParentId(Long parentId) {
        this.parentId = parentId;
        presentAlwaysFields.add("parentId");
    }

    public LocalDate validFrom() {
        return validFrom;
    }

    public void setValidFrom(LocalDate validFrom) {
        this.validFrom = validFrom;
    }

    public LocalDate validTo() {
        return validTo;
    }

    public void setValidTo(LocalDate validTo) {
        this.validTo = validTo;
        presentAlwaysFields.add("validTo");
    }

    public String status() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Integer version() {
        return version;
    }

    public void setVersion(Integer version) {
        this.version = version;
    }

    public Boolean confirmed() {
        return confirmed;
    }

    public void setConfirmed(Boolean confirmed) {
        this.confirmed = confirmed;
    }
}
