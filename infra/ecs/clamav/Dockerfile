# ============================================================
# ClamAV の sidecar の派生 image（ENT-AWS-P01）。公式 image（clamav/clamav）を、ECS Fargate の読取り専用の root filesystem と
# 非 root で動く形にする。build はこの directory を context にして行う（配布の image と同じ release の手順で build・push する）:
#   docker build infra/ecs/clamav
#
# - base は署名を含まない公式の tag（末尾が _base）を digest で固定する。既定は下の ARG で、2026-12-08 に Docker Hub の registry の
#   manifest と config の metadata だけを読んで（pull はしない）確かめた clamav/clamav:1.4.7_base の index digest（OCI の index。
#   linux/amd64 を含み、その annotation の version は 1.4.7）。tag だけの指定は上流の付け替えで別の build になるため、digest の無い
#   CLAMAV_BASE では build を失敗させる。base は自前の registry へも写す（tag が別の digest へ移ると、古い digest は tag を失う）。
# - image は署名を持たない。入口は起動のたびに freshclam で署名を取り、main と daily の署名が揃って daily が鮮度の上限（既定 120 時間、
#   最長 168 時間）の内にある時だけ clamd を起動する。署名の volume は task ごとに空から始まるため、新しい task は毎回、署名の全てを
#   配布元（または社内の mirror・proxy）から取る。取れるまでは clamd を起動せずにやり直し（60 秒から倍にして最長 600 秒の間隔）、
#   その間 health check は失敗し、upload は quarantine に留まる（app は使える）。
# - 書込み先は4つの volume だけ（task definition の mountPoints と同じ絶対 path）。Fargate の bind volume は既定で root 所有・0755 で、
#   VOLUME の宣言と、その前に付けた owner がある時だけ clamav が書ける。RUN は VOLUME より前に置く。
# - 公式の入口（/init）は root で動き /run/lock・/var/lock を作るため、読取り専用の root では始まらない。また /init・/init-unprivileged
#   とも最後は tail -f /dev/null で、clamd が落ちても container が終わらず、ECS の restartPolicy が働かない。入口を差し替える。
# - 署名の鮮度の上限・社内の mirror・proxy（認証なし）は、task definition の environment で渡す（入口の先頭の一覧）。入口が volume の
#   /run/clamav に実行時の設定を作る。認証の要る proxy は secret を要するため対応しない（freshclam.conf を変えた image を build する）。
# この file と設定は ContainerWritablePathTest が静的に、scripts/release/clamav-entrypoint-test.sh が入口を stub で、workflow
# 「ClamAV image」（scripts/release/verify-clamav-image.sh）が実 container で確かめる。実 Fargate では未実施。
# ============================================================
ARG CLAMAV_BASE=clamav/clamav:1.4.7_base@sha256:03622a4d335acc823d7775bb823267e5a9f2373f6f22a2e5c5d467b01a542a0a
FROM ${CLAMAV_BASE}

# FROM の後では ARG を宣言し直さないと値が見えない
ARG CLAMAV_BASE
RUN printf '%s' "${CLAMAV_BASE}" | grep -Eq '@sha256:[0-9a-f]{64}$' \
 || { echo "CLAMAV_BASE must be pinned by digest (<image>:<tag>@sha256:<64 hex>): ${CLAMAV_BASE}" >&2; exit 1; }

COPY clamd.conf freshclam.conf /etc/clamav/
COPY ses-clamav-entrypoint.sh clamdcheck.sh /usr/local/bin/

RUN chmod 0555 /usr/local/bin/ses-clamav-entrypoint.sh /usr/local/bin/clamdcheck.sh \
 && chmod 0444 /etc/clamav/clamd.conf /etc/clamav/freshclam.conf \
 && install -d -m 0750 /var/lib/clamav /run/clamav /var/log/clamav \
 && chown clamav:clamav /var/lib/clamav /run/clamav /var/log/clamav \
 && chown clamav:clamav /tmp && chmod 1777 /tmp

VOLUME ["/var/lib/clamav", "/run/clamav", "/var/log/clamav", "/tmp"]

USER clamav:clamav

ENTRYPOINT ["/usr/local/bin/ses-clamav-entrypoint.sh"]
