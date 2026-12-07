#!/usr/bin/env bash
# 納品する image を build し、OCI layout（展開した directory）で出力する（ENT-AWS-P8。CI だけで動かす。Docker が無ければ失敗する）。
#
#   bash scripts/release/build-oci-images.sh <target の release の JAR> <版> <commit の 12 桁> <出力先> [app] [migrator] [clamav]
#
# 名前を書かなければ 3 つとも作る。出力は <出力先>/<名前>/（oci-layout・index.json・blobs/）。
# - 来歴と SBOM の添付（provenance・sbom）は付けない。付けると image の一覧（index）になり、digest が 1 つに決まらない。
# - 出力の形式 oci は、既定の docker driver では containerd の image store の時だけ使える。別の builder（docker-container driver）は、新しい
#   第三者の image（moby/buildkit）を取るため使わない。image store が違えば、CI の runner（CI=true で sudo が使える）でだけ切り替える。
# - base は Dockerfile の digest の固定のまま。cache は使わない（--no-cache。OS の package は build の時の物になり、SBOM に記録する）。
# - app と migrator は、Dockerfile の rds-ca の段（同じ JRE の base）で作る RDS の証明書の truststore を持つ。build の context は repo の
#   root で、.dockerignore が release の JAR と証明書の束（infra/rds-ca/global-bundle.pem）だけを入れる。
# - docker の呼出しには全て上限時間を付ける。
set -euo pipefail

usage='使い方: build-oci-images.sh <target の release の JAR> <版> <commit の 12 桁> <出力先> [app] [migrator] [clamav]'
jar_file="${1:?$usage}"
version="${2:?$usage}"
commit="${3:?$usage}"
out="${4:?$usage}"
shift 4
images=("$@")
[ "${#images[@]}" -gt 0 ] || images=(app migrator clamav)

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
jar_name="$(basename "$jar_file")"
fail() {
  echo "FAIL $*" >&2
  exit 1
}
[ -f "$root/target/$jar_name" ] || fail "JAR が無い: $root/target/$jar_name"
[[ "$jar_name" == ses-manager-pro-*-release.jar ]] || fail "release の JAR の名前でない: $jar_name"
[[ "$commit" =~ ^[0-9a-f]{12}$ ]] || fail "commit が 12 桁の hash でない: $commit"
[[ "$version" =~ ^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$ ]] || fail "版の形が違う: $version"
timeout 60 docker info > /dev/null 2>&1 || fail 'Docker が無い。image を作らずに成功にしない'
timeout 60 docker buildx version || fail 'docker buildx が無い'

containerd_store() {
  timeout 60 docker info --format '{{json .DriverStatus}}' | grep -q 'io\.containerd\.snapshotter\.v1'
}
if ! containerd_store; then
  [ "${CI:-}" = true ] || fail 'Docker の image store が containerd でないため、OCI layout を出力できない（手元の設定は変えない。CI で動かす）'
  echo 'Docker の image store を containerd に切り替える（この runner だけ）'
  settings='{}'
  if [ -f /etc/docker/daemon.json ]; then settings="$(sudo -n cat /etc/docker/daemon.json)"; fi
  printf '%s' "$settings" | python3 -c '
import json, sys
settings = json.loads(sys.stdin.read() or "{}")
settings.setdefault("features", {})["containerd-snapshotter"] = True
print(json.dumps(settings))
' | sudo -n tee /etc/docker/daemon.json > /dev/null
  sudo -n timeout 120 systemctl restart docker
  for _ in $(seq 1 30); do
    if timeout 10 docker info > /dev/null 2>&1; then break; fi
    sleep 2
  done
  containerd_store || fail 'image store を containerd に切り替えられない'
fi

clamav_base="$(sed -n 's/^ARG CLAMAV_BASE=//p' "$root/infra/ecs/clamav/Dockerfile" | head -1)"
jre_base="$(sed -n 's/^ARG JRE_BASE=//p' "$root/Dockerfile" | head -1)"
for base in "$clamav_base" "$jre_base"; do
  [[ "$base" =~ @sha256:[0-9a-f]{64}$ ]] || fail "base の image が digest 付きでない: '$base'"
done

# build <名前> <base> <context> [buildx の引数...]
build() {
  local name="$1" base="$2" context="$3"
  shift 3
  [ ! -e "$out/$name" ] || fail "出力先が既にある: $out/$name"
  timeout 1500 docker buildx build --platform linux/amd64 --provenance=false --sbom=false --no-cache --progress=plain \
    --label "org.opencontainers.image.title=ses-manager-pro-$name" \
    --label "org.opencontainers.image.version=$version" \
    --label "org.opencontainers.image.revision=$commit" \
    --label "org.opencontainers.image.base.name=$base" \
    --output "type=oci,dest=$out/$name,tar=false" "$@" "$context"
  # 使わない一時の物（layout の外）が残っていれば、次の検査（oci_layout.py）が拒む
  rm -rf "$out/$name/ingest"
  # 層の digest と、その名前の image の形（user・起動の命令。app と移行用の image は JAR と RDS の証明書の truststore）を確かめる。
  # truststore の枚数と SHA-256 は、Dockerfile の rds-ca の段が build の中で確かめる（違えば build が失敗する）
  PYTHONDONTWRITEBYTECODE=1 python3 - "$root/scripts/release" "$out/$name" "$name" << 'PYTHON'
import sys
sys.path.insert(0, sys.argv[1])
import inspect_delivery
import oci_layout
layout = oci_layout.OciLayout(sys.argv[2])
layout.verify_layers()
name = sys.argv[3]
problems = inspect_delivery.role_problems(name, layout.config.get("config") or {})
if name != "clamav":
    paths = layout.read_files(lambda path: False)[2]
    problems += ["image %s に /%s が無い" % (name, path) for path in ("app/app.jar", inspect_delivery.TRUSTSTORE) if path not in paths]
if problems:
    sys.exit("FAIL " + "; ".join(problems))
print("OK   %s: %s（%d 層・%d byte）" % (sys.argv[2], layout.digest, len(layout.layers), layout.size))
PYTHON
}

mkdir -p "$out"
for image in "${images[@]}"; do
  case "$image" in
    app) build app "$jre_base" "$root" --target app --build-arg "APP_JAR=$jar_name" ;;
    migrator) build migrator "$jre_base" "$root" --target migrator --build-arg "APP_JAR=$jar_name" ;;
    clamav) build clamav "$clamav_base" "$root/infra/ecs/clamav" ;;
    *) fail "知らない image: $image" ;;
  esac
done
echo "OCI images PASS（${images[*]}）"
