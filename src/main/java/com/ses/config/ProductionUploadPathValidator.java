package com.ses.config;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.file.Path;

/**
 * 本番のファイルの保存先（{@code UPLOAD_BASE_PATH}）の起動時検査（#1278）。
 *
 * <p>未設定だと既定の {@code ./uploads}（コンテナの中）へ保存し、作り直すとファイルを失うおそれがある。
 * prod で未設定・空・既定のままなら、設定の名前を示して起動を止める。</p>
 */
@Component
public class ProductionUploadPathValidator implements InitializingBean {

    static final String PROPERTY = "app.upload.base-path";
    private static final Path DEVELOPMENT_DEFAULT = Path.of("uploads");

    private final Environment environment;

    public ProductionUploadPathValidator(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void afterPropertiesSet() {
        if (!environment.acceptsProfiles(Profiles.of("prod"))) {
            return;
        }
        String value = environment.getProperty(PROPERTY);
        if (!StringUtils.hasText(value) || DEVELOPMENT_DEFAULT.equals(Path.of(value.strip()).normalize())) {
            throw new IllegalStateException("本番ではファイルの保存先 UPLOAD_BASE_PATH（" + PROPERTY
                    + "）を設定してください。未設定のままだとコンテナの中へ保存し、作り直した時にファイルを失います");
        }
    }
}
