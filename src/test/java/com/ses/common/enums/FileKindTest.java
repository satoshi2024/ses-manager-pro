package com.ses.common.enums;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-FE-C4: 専用の経路だけが保存・取得する種別は、server が生成する種別（{@link FileKind#isServerGeneratedOnly()}）と同じで、今は DSAR の
 * 開示 package だけ（撤去した機能の開放の署名の文書の種別を戻さない）。汎用の upload・取得・再 scan・保存に失敗した時の後始末が、全ての
 * 種別でこの判定と同じに分かれることは {@code FileApiControllerTest}・{@code FileStorageServiceImplTest} が確かめる。
 */
class FileKindTest {

    @Test
    void 専用の経路だけの種別はserver生成の種別と同じで開示packageだけ() {
        assertThat(Arrays.stream(FileKind.values()).filter(FileKind::isServerGeneratedOnly)).containsExactly(
                FileKind.PRIVACY_EXPORT);
        assertThat(Arrays.stream(FileKind.values()).map(Enum::name)).containsExactlyInAnyOrderElementsOf(List.of(
                "SKILL_SHEET", "PHOTO", "PROJECT_EMAIL", "BP_EMAIL", "CONTRACT_PDF", "IMPORT", "PRIVACY_EXPORT",
                "GL_EVIDENCE"));
        assertThat(Arrays.stream(FileKind.class.getDeclaredMethods()).map(java.lang.reflect.Method::getName))
                .doesNotContain("isDedicatedPathOnly");
    }

    /** 汎用の経路で扱わない名前は、server 生成の種別と撤去した種別だけ（enum に無い現役の種別 {@code CONTRACT_DOCUMENT} を含めない）。 */
    @Test
    void 汎用の経路で扱わない名前はserver生成の種別と撤去した署名の文書だけ() {
        assertThat(FileKind.genericPathRefusedNames()).containsExactlyInAnyOrder("PRIVACY_EXPORT", "FEATURE_SIGN_OFF");
        assertThat(FileKind.RETIRED_DEDICATED_KINDS).containsExactly("FEATURE_SIGN_OFF")
                .doesNotContainAnyElementsOf(Arrays.stream(FileKind.values()).map(Enum::name).toList());
    }
}
