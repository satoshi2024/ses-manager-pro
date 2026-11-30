package com.ses.importcenter.metadata;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * NF-06 の取込元の許可の名単の property（{@code app.import-center.admission.source-codes}。dev・test の property の源だけ。prod は画面で
 * 変える設定から読み、この prefix の値を設定すると起動しない）。
 *
 * <p>既定は未設定であり、その場合は全sourceの取込を拒否する。評価は{@link ImportAdmissionPolicy}が行う。値は起動時に一度だけbindされ、
 * 実行中に変わらない。getter を呼ぶのは {@link ImportAdmissionSettingSource.Property} だけ（{@code ApprovalValueReadGuardTest}）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "app.import-center.admission")
public class ImportAdmissionProperties {
    /** 取り込みを許すsource code。比較は小文字化した値で行う。 */
    private List<String> sourceCodes = new ArrayList<>();
}
