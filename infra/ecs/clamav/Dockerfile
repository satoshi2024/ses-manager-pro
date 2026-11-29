# ============================================================
# ClamAV の sidecar の派生 image（ENT-AWS-P01）。公式 image（clamav/clamav）を、ECS Fargate の読取り専用の root filesystem と
# 非 root で動く形にする。build はこの directory を context にして行う（配布の image と同じ release の手順で build・push する）:
#   docker build --build-arg CLAMAV_BASE=<registry>/clamav/clamav:<版>@sha256:<64桁> infra/ecs/clamav
#
# - base は digest で渡す。既定を置かないため、渡し忘れると build が失敗する（tag だけの指定は上流の付け替えで別の build になる）。
#   signature を含む tag（末尾が _base でないもの）を使うと、初回の取得が差分だけで済む。
# - 書込み先は4つの volume だけ（task definition の mountPoints と同じ絶対 path）。Fargate の bind volume は既定で root 所有・0755 で、
#   VOLUME の宣言と、その前に付けた owner がある時だけ clamav が書ける。RUN は VOLUME より前に置く。
# - 公式の入口（/init）は root で動き /run/lock・/var/lock を作るため、読取り専用の root では始まらない。また /init・/init-unprivileged
#   とも最後は tail -f /dev/null で、clamd が落ちても container が終わらず、ECS の restartPolicy が働かない。入口を差し替える。
# - signature を社内の mirror や proxy から取る場合は、freshclam.conf（PrivateMirror・HTTPProxyServer 等）を変えて build する
#   （root filesystem が読取り専用のため、起動時に書き換えない）。
# この file と設定は ContainerWritablePathTest が静的に検査する。build と実 container での確認は未実施。
# ============================================================
ARG CLAMAV_BASE
FROM ${CLAMAV_BASE}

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
