package com.ses.migrator;

/**
 * 移行用の image（migrator）の終了 code。数字は企業の IT の手順書（{@code ops/migrator/README.md}）の表と同じで、変えない。
 */
public enum MigratorExit {

    SUCCESS(0, "成功"),
    USAGE(2, "引数または環境変数の誤り"),
    TARGET_MISMATCH(3, "対象の DB・DB の利用者・DB の設定が条件に合わない"),
    PASSWORD_REJECTED(4, "初期管理者の password の指定が使えない"),
    LOCKED(5, "別の作業が DB の変更を止めている"),
    MIGRATION_FAILED(6, "DB の変更が完了しなかった"),
    VERIFICATION_FAILED(7, "事後の確認が期待と違う"),
    CONNECTION_FAILED(8, "DB へ接続できない、または通信の暗号化の検証に失敗した");

    private final int code;
    private final String label;

    MigratorExit(int code, String label) {
        this.code = code;
        this.label = label;
    }

    public int code() {
        return code;
    }

    /** 業務の言葉での意味（help と証拠の JSON に出す）。 */
    public String label() {
        return label;
    }
}
