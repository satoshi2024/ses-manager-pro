#!/usr/bin/env python3
"""企業へ渡す納品物の一式（zip 1 つ）を組み立てる（ENT-AWS-P8）。Python の標準 library だけを使い、docker・network は使わない。

    python3 scripts/release/assemble_delivery.py preflight --version <版> [--trial] [--without-cloudformation] \
        [--source-offer-provider=<提供元の会社名> --source-offer-address=<宛先>]
    python3 scripts/release/assemble_delivery.py assemble --version <版> --commit <12桁> --jar <release の JAR> \
        --images <app・migrator・clamav の OCI layout の親> --sbom <generate_sbom.py の出力先> --timestamp <UTC> --out <親 directory> \
        [--trial] [--without-cloudformation] [--placeholder clamav]
    python3 scripts/release/assemble_delivery.py verify-stage --stage <assemble が作った directory> --version <版> --commit <12桁> \
        --timestamp <UTC> --work <空の作業 directory> [--trial] [--without-cloudformation] \
        [--source-offer-provider=<提供元の会社名> --source-offer-address=<宛先>]
    python3 scripts/release/assemble_delivery.py pack --stage <assemble が作った directory> --out <親 directory> [--before-signing]

assemble は、版・commit が JAR の MANIFEST・image の label・SBOM・README の表紙・一覧で一致しなければ失敗する。一覧に書く DB の表の版は
JAR の中の最後の変更の版で、LatestMigrationVersion.LATEST（唯一の定義）と違えば失敗する。pack は、SHA256SUMS と
一式が一致し、正式の納品物なら署名（SHA256SUMS.sig）がある時だけ、zip を作る。zip の中身の検査は inspect_delivery.py が別に行う。

verify-stage は、署名の前に、受け取った一式（別の job が作った物）を、信頼できる checkout の道具と元の file で作り直して比べる。
一式の image の tar を開いて層の digest を確かめ、app の image の中の JAR と image から、SBOM と一式を同じ道具（generate_sbom.py と
assemble）で作り直し、全ての file（image の tar・SHA256SUMS を含む）を byte で比べる。1 つでも違えば失敗する（署名しない）。
一覧の 4 節の申し出の提供元の会社名と宛先（--source-offer-provider・--source-offer-address。利用者の決定 D8）は、generate_sbom.py にそのまま
渡す。一式を作った時と同じ値（release の workflow では、repository の Actions variables）を渡す。違えば一覧が違って失敗し、正式の版で値が
無ければ SBOM を作り直せずに失敗する。preflight も、正式の版なら同じ値を、JAR と image を作る前に generate_sbom.py と同じ決まりで確かめる
（値が無い・使えない文字を含む時は失敗する。試しは確かめない）。

正式の版（--trial なし）は、納品物に入れる repo の file（写す物・手順書・雛形・README の雛形）に開発の用語（deploy-runbook・作業の番号・
.kiro 等。DEV_TERMS）が残れば、preflight で失敗する。試しは警告と件数の報告だけにする。

- `--trial`: 署名の無い「試し」。名前・表紙・一覧に印が付き、image の tag の末尾に -trial が付く（正式の版の tag を試しが先に取らない）。
- `--without-cloudformation`: 企業の AWS の template が repo に無い間だけ、試しで使える（template が入った後は拒む）。
- `--placeholder`: CI の試しで、その image を本物でなく印の付いた物にする（release_fixture.py）。正式の納品物には使えない。
"""
import argparse
import datetime
import fnmatch
import hashlib
import json
import os
import re
import sys
import zipfile

import generate_sbom
import oci_layout

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
PRODUCT = "ses-manager-pro"
VERSION = re.compile(r"\Av20[0-9]{2}\.(?:[1-9]|1[0-2])\.[1-9][0-9]{0,3}\Z")
COMMIT = re.compile(r"\A[0-9a-f]{12}\Z")
TIMESTAMP = re.compile(r"\A[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z\Z")
IMAGES = ("app", "migrator", "clamav")
IMAGE_TITLES = {"app": "業務システム", "migrator": "DB の作成・更新", "clamav": "受け取った file の検査（ClamAV）"}
# 製品が試験した DB の版。infra/aws の template の EngineVersion と、試験が照合する
DATABASE_ENGINE, DATABASE_ENGINE_VERSION = "MySQL", "8.4.13"
CLOUDFORMATION = "infra/aws"
TEMPLATE = "scripts/release/delivery/README.template.md"
CHANGELOG = "CHANGELOG.md"
SUMS, SIGNATURE, MANIFEST = "SHA256SUMS", "SHA256SUMS.sig", "release-manifest.json"
EXECUTABLE = ("verify-delivery.sh", "push-image.sh")

# (repo の中の path（最後の部分だけ * を使える）, 納品物の中の path か directory, 写し方)。1件も無ければ失敗する
CONTENTS = (
    (CHANGELOG, "CHANGELOG.md", "copy"),
    ("infra/aws/README.md", "cloudformation/README.md", "document"),
    ("infra/aws/restore.md", "cloudformation/restore.md", "document"),
    ("infra/aws/upgrade.md", "cloudformation/upgrade.md", "document"),
    ("infra/aws/cloudformation/*.yaml", "cloudformation/", "copy"),
    ("infra/aws/cloudformation/stack-policy-*.json", "cloudformation/", "copy"),
    # app の雛形は 2 つ（single sign-on の方式と、password と認証アプリの方式）。企業は自社のログインの方式の方を使う
    ("infra/ecs/task-definition.prod.json", "task-definitions/task-definition.prod.json", "app-template"),
    ("infra/ecs/task-definition.prod.local-login.json", "task-definitions/task-definition.prod.local-login.json", "app-template"),
    # 移行用の image の task（DB の作成・更新、DB の管理者の作業、点検）の雛形 3 つ
    ("infra/ecs/task-definition.migrator*.json", "task-definitions/", "document"),
    # 企業が登録する前の JSON を確かめる照合の script だけを入れる（開発の自己試験 test-*.ps1・展開した template の照合は入れない）
    ("infra/ecs/offline/validate-task-definition.ps1", "task-definitions/offline/", "copy"),
    ("infra/ecs/offline/validate-migrator-task-definition.ps1", "task-definitions/offline/", "copy"),
    ("ops/migrator/README.md", "migrator/README.md", "document"),
    # 会社の管理者の手順書（最初の login・利用者と権限・single sign-on・口座の手当て・機能の開放）。AWS の手順書の 3.7 が参照する
    ("docs/delivery/admin-guide.md", "manual/admin-guide.md", "document"),
    ("scripts/release/delivery/verify-delivery.sh", "verify-delivery.sh", "copy"),
    ("scripts/release/delivery/verify-delivery.ps1", "verify-delivery.ps1", "copy"),
    ("scripts/release/delivery/push-image.sh", "push-image.sh", "copy"),
)
# 手順書の中の repo の path を、納品物の中の path に直す（上から順に）
REWRITES = (
    ("infra/ecs/offline/", "task-definitions/offline/"),
    ("infra/ecs/task-definition", "task-definitions/task-definition"),
    ("infra/aws/cloudformation/", "cloudformation/"),
    ("infra/aws/README.md", "cloudformation/README.md"),
    ("ops/migrator/README.md", "migrator/README.md"),
    ("docs/delivery/admin-guide.md", "manual/admin-guide.md"),
)
# 書換えの後に残った repo の path。語の境目は DEV_TERMS と同じく ASCII の英数字だけを語の文字とする（re.ASCII。日本語の文字の直後の
# 「手順はdocs/…」も見逃さない）
LEFTOVER = re.compile(r"(?<![\w/.-])(?:infra|ops|scripts|src|docs|tools|sql|\.kiro|\.github)/[\w.-]", re.ASCII)
# 企業へ渡す app の task definition の雛形に残す注記と、その中の項目（照合の script が読む物と、ALB・ECS に写す値だけ。
# 開発の中の記録・作業の番号は渡さない）
KEPT_NOTES = {"albTargetGroupHealthCheck": ("path", "matcher"), "ecsContainerHealthCheck": ("path",)}
# DB の表の版の唯一の定義（試験と配備の手順がこれを使う）。JAR の中の最後の版と違えば、一覧に書かずに止める
LATEST_MIGRATION = "src/test/java/com/ses/migration/LatestMigrationVersion.java"
# 企業へ渡さない開発の用語（開発の手順書の名前・作業や判断の番号・開発の directory・照合の内部の手順）。正式の版では、納品物に入れる
# repo の file に 1 つでもあれば止める。inspect_delivery.py の DEV_TERMS と同じ式（delivery_selftest.py が一致を確かめる）。語の境目（\b）は、
# 検査の bytes の式と同じく ASCII の英数字だけを語の文字とする（re.ASCII。日本語の文字に続く「機能NF05を」も、検査と同じく当たる）
DEV_TERMS = re.compile(r"deploy-runbook|\bENT-[A-Z]+-[A-Z0-9]|\bNF[0-9]{2}\b|\bDG-[0-9]|\bSRE-[0-9]|\bDBA-[0-9]|\.kiro\b|\brecheck\b", re.ASCII)


class AssembleError(Exception):
    """一式を組み立てられない。"""


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def read_text(path):
    with open(path, encoding="utf-8", newline="") as stream:
        return stream.read().replace("\r\n", "\n")


def write_text(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as stream:
        stream.write(text)


def package_name(version, commit, trial):
    return "%s-%s-%s%s" % (PRODUCT, version, commit, "-TRIAL-UNSIGNED" if trial else "")


def sources(pattern):
    directory, _, name = pattern.rpartition("/")
    base = os.path.join(ROOT, *directory.split("/")) if directory else ROOT
    if not os.path.isdir(base):
        return []
    return sorted("%s/%s" % (directory, found) if directory else found for found in os.listdir(base)
                  if fnmatch.fnmatchcase(found, name) and os.path.isfile(os.path.join(base, found)))


def rewritten(text, name):
    for before, after in REWRITES:
        text = text.replace(before, after)
    match = LEFTOVER.search(text)
    if match:
        raise AssembleError("%s に、納品物に無い path が残っている: %s" % (name, text[max(0, match.start() - 20):match.end() + 40].replace("\n", " ")))
    return text


# ---- 前提の検査（時間の掛かる build の前にも使う）

def changelog_section(version):
    path = os.path.join(ROOT, CHANGELOG)
    if not os.path.isfile(path):
        raise AssembleError("CHANGELOG.md が無い")
    lines = read_text(path).split("\n")
    return any(re.match(r"\A## %s(?:（[^）]*）)?\Z" % re.escape(version), line) for line in lines)


def expected_schema():
    """LatestMigrationVersion.LATEST（DB の表の最新の版の唯一の定義）。"""
    path = os.path.join(ROOT, *LATEST_MIGRATION.split("/"))
    if not os.path.isfile(path):
        raise AssembleError("DB の表の版の定義が無い: " + LATEST_MIGRATION)
    found = re.findall(r"^\s*static final String LATEST = \"([0-9]+(?:\.[0-9]+)*)\";\s*$", read_text(path), re.MULTILINE)
    if len(found) != 1:
        raise AssembleError("DB の表の版の定義（LATEST）を 1 つに読めない: " + LATEST_MIGRATION)
    return found[0]


def delivered_body(source, kind):
    """repo の file を、納品物に入れる形（byte 列）にする。"""
    path = os.path.join(ROOT, *source.split("/"))
    if kind == "document":
        return rewritten(read_text(path), source).encode("utf-8")
    if kind == "app-template":
        return app_template(read_text(path), source.rpartition("/")[2]).encode("utf-8")
    with open(path, "rb") as stream:
        body = stream.read()
    # script は LF で渡す（Windows の checkout が CRLF でも、Linux で動くように）
    return body if source.endswith(".ps1") else body.replace(b"\r\n", b"\n")


def dev_terms(trial, without_cloudformation):
    """納品物に入れる repo の file（写す物・手順書・雛形）と README の雛形に、開発の用語が無いこと。正式は失敗、試しは警告と件数。"""
    found = []
    targets = [(TEMPLATE, "copy")]
    for pattern, _, kind in CONTENTS:
        if without_cloudformation and pattern.startswith(CLOUDFORMATION + "/"):
            continue
        targets += [(source, kind) for source in sources(pattern)]
    for source, kind in targets:
        matches = DEV_TERMS.findall(delivered_body(source, kind).decode("utf-8", errors="replace"))
        if matches:
            found.append((source, len(matches), sorted(set(matches))[:3]))
    if not found:
        return
    total = sum(count for _, count, _ in found)
    detail = "、".join("%s %d 件（例: %s）" % (source, count, "・".join(samples)) for source, count, samples in found)
    if not trial:
        raise AssembleError("納品物に入れる file に開発の用語が %d 件残っている。正式の版では、企業向けの言葉に直すまで作らない: %s" % (total, detail))
    print("WARN 納品物に入れる file に開発の用語が %d 件（%d file）残っている（試しのため続ける。正式の版では失敗する）: %s" % (
        total, len(found), detail), file=sys.stderr)


def preflight(version, trial, without_cloudformation):
    if not VERSION.match(version):
        raise AssembleError("版が v<年>.<月>.<連番> の形でない: " + version)
    expected_schema()
    present = os.path.isdir(os.path.join(ROOT, *CLOUDFORMATION.split("/")))
    if without_cloudformation and not trial:
        raise AssembleError("--without-cloudformation は試しだけで使える")
    if without_cloudformation and present:
        raise AssembleError("infra/aws があるので、--without-cloudformation は使えない")
    for pattern, _, _ in CONTENTS:
        if without_cloudformation and pattern.startswith(CLOUDFORMATION + "/"):
            continue
        if not sources(pattern):
            raise AssembleError("納品物に要る file が repo に無い: " + pattern)
    if not trial and not changelog_section(version):
        raise AssembleError("CHANGELOG.md に「## %s」の節が無い" % version)
    dev_terms(trial, without_cloudformation)


def check_offer(provider, address, trial):
    """一覧の 4 節の source code の提供の申し出に書く提供元の会社名と宛先（利用者の決定 D8）を、正式の版だけ、JAR と image を作る前に
    確かめる（release の workflow の最初の確かめの step で止める。SBOM の step の generate_sbom.py も同じ決まりで確かめる）。"""
    if trial:
        return
    try:
        generate_sbom.source_offer(provider, address, False)
    except generate_sbom.SbomError as error:
        raise AssembleError(str(error)) from None


def preflight_command(arguments):
    preflight(arguments.version, arguments.trial, arguments.without_cloudformation)
    check_offer(arguments.source_offer_provider, arguments.source_offer_address, arguments.trial)


# ---- 中身

def jar_facts(path, version, commit):
    with zipfile.ZipFile(path) as jar:
        text = jar.read("META-INF/MANIFEST.MF").decode("utf-8").replace("\r\n", "\n")
        attributes = dict(re.findall(r"^([A-Za-z0-9-]+): (.*)$", text.split("\n\n")[0], re.MULTILINE))
        expected = {"SES-Release-Artifact": "true", "SES-Product-Version": version, "SES-Product-Commit": commit}
        for name, value in expected.items():
            if attributes.get(name) != value:
                raise AssembleError("JAR の MANIFEST の %s が違う: %s（期待 %s）" % (name, attributes.get(name), value))
        names = jar.namelist()
        declared = set()
        for name in ("application.yml", "application-prod.yml"):
            declared.update(re.findall(r"\$\{([A-Z][A-Z0-9_]*)", jar.read("BOOT-INF/classes/" + name).decode("utf-8")))
    return {
        "schema": latest_migration(names, "db/migration"),
        "journal": latest_migration(names, "db/privacy-journal"),
        "declared": sorted(declared),
        "sha256": sha256_file(path),
        "file": os.path.basename(path),
    }


def latest_migration(names, directory):
    """版のある変更の最後の版（Flyway と同じ数の比べ方。SQL と、class の変更の両方）。"""
    found = []
    for name in names:
        match = re.match(r"\ABOOT-INF/classes/%s/V([0-9]+(?:_[0-9]+)*)__[^/$]+\.(?:sql|class)\Z" % re.escape(directory), name)
        if match:
            found.append(tuple(int(part) for part in match.group(1).split("_")))
    if not found:
        raise AssembleError("JAR に DB の変更が無い: " + directory)
    return ".".join(str(part) for part in max(found))


def images(directory, version, commit, placeholders):
    result = []
    for name in IMAGES:
        layout = oci_layout.OciLayout(os.path.join(directory, name))
        for label, expected in (("org.opencontainers.image.version", version), ("org.opencontainers.image.revision", commit)):
            if layout.labels.get(label) != expected:
                raise AssembleError("image %s の label %s が違う: %s（期待 %s）" % (name, label, layout.labels.get(label), expected))
        placeholder = layout.labels.get("ses.placeholder") == "true"
        if placeholder != (name in placeholders):
            raise AssembleError("image %s の、本物でない印（ses.placeholder）が指定と違う" % name)
        result.append((name, layout, placeholder))
    if len({layout.digest for _, layout, _ in result}) != len(IMAGES):
        raise AssembleError("image の digest が重なる（app と migrator は別の image）")
    return result


def check_sbom(directory, version, commit, jar_sha256, layouts):
    expected = {"application.cdx.json": jar_sha256}
    expected.update({"image-%s.cdx.json" % name: layout.digest[len("sha256:"):] for name, layout, _ in layouts})
    for name, digest in expected.items():
        path = os.path.join(directory, "sbom", name)
        if not os.path.isfile(path):
            raise AssembleError("SBOM が無い: " + name)
        subject = json.loads(read_text(path))["metadata"]["component"]
        properties = {item["name"]: item["value"] for item in subject.get("properties", [])}
        if subject.get("version") != version or properties.get("ses:commit") != commit:
            raise AssembleError("SBOM の版か commit が違う: " + name)
        if [item["content"] for item in subject.get("hashes", [])] != [digest]:
            raise AssembleError("SBOM が別の JAR か image の物: " + name)


def app_template(text, name):
    template = json.loads(text)
    notes = template.get("_offlineAcceptanceNotes", {})
    missing = ["%s.%s" % (key, item) for key, items in KEPT_NOTES.items() for item in items
               if not isinstance(notes.get(key), dict) or not isinstance(notes[key].get(item), str)]
    if missing:
        raise AssembleError("app の雛形の注記が無い（%s）: %s" % (name, "、".join(missing)))
    template["_offlineAcceptanceNotes"] = {key: {item: notes[key][item] for item in items} for key, items in KEPT_NOTES.items()}
    return rewritten(json.dumps(template, ensure_ascii=False, indent=2) + "\n", name)


def copy_contents(stage, without_cloudformation):
    for pattern, target, kind in CONTENTS:
        if without_cloudformation and pattern.startswith(CLOUDFORMATION + "/"):
            continue
        for source in sources(pattern):
            destination = os.path.join(stage, *(target + source.rpartition("/")[2] if target.endswith("/") else target).split("/"))
            if os.path.exists(destination):
                raise AssembleError("同じ path へ 2 回写している: " + target)
            os.makedirs(os.path.dirname(destination), exist_ok=True)
            with open(destination, "wb") as stream:
                stream.write(delivered_body(source, kind))


def listed(stage):
    found = []
    for base, _, files in os.walk(stage):
        for name in files:
            found.append(os.path.relpath(os.path.join(base, name), stage).replace(os.sep, "/"))
    return sorted(found)


CONTENT_GUIDE = (
    ("README.md", "この file（表紙・中身の一覧・最初にすること）"),
    ("CHANGELOG.md", "版ごとの変更の内容"),
    ("release-manifest.json", "版・識別・image の digest・DB の版（機械で読む形）"),
    ("SHA256SUMS", "全ての file の checksum"),
    ("SHA256SUMS.sig", "checksum の一覧への署名"),
    ("verify-delivery.sh", "受け取った一式を確かめる道具（CloudShell・Git Bash）"),
    ("verify-delivery.ps1", "同じ道具（Windows の PowerShell）"),
    ("push-image.sh", "image を自社の置き場所（ECR）へ写す道具"),
    ("images/", "image 3 つ（OCI の形式の file）と、その一覧"),
    ("cloudformation/", "AWS に作る物の template と、その手順書"),
    ("migrator/", "DB の作成・更新の手順書"),
    ("manual/", "管理者の手順書（最初の login・利用者と権限・single sign-on・口座の手当て・追加の機能の開放）"),
    ("task-definitions/", "ECS の task definition の雛形（app はログインの方式ごとに 2 つ、移行用の task は 3 つ）と、値の誤りを確かめる道具"),
    ("sbom/", "使っている software の一覧（CycloneDX の形式）"),
    ("THIRD-PARTY-NOTICES.txt", "第三者の software の license の一覧"),
)


def readme(stage, manifest, trial):
    text = read_text(os.path.join(ROOT, *TEMPLATE.split("/")))
    names = listed(stage) + ["README.md", SUMS, MANIFEST] + ([] if trial else [SIGNATURE])
    rows, covered = [], set()
    for path, title in CONTENT_GUIDE:
        matched = [name for name in names if name == path or (path.endswith("/") and name.startswith(path))]
        if matched:
            covered.update(matched)
            rows.append("| `%s` | %s |" % (path, title))
    unknown = sorted(set(names) - covered)
    if unknown:
        raise AssembleError("README の中身の一覧に無い file: " + unknown[0])
    values = {
        "VERSION": manifest["version"],
        "COMMIT": manifest["commit"],
        "PACKAGE": manifest["package"],
        "KIND": "**試し（署名なし）。本番には使わないでください**" if trial else "正式の納品物（署名あり）",
        "TRIAL_NOTICE": ("> **これは試しの一式です。署名がありません。** 中身と手順を確かめるためだけに使い、本番には使わないでください。\n"
                         "> 確かめる時は、道具に `--allow-unsigned-trial`（PowerShell では `-AllowUnsignedTrial`）を付けます。\n\n") if trial else "",
        "CONTENTS": "\n".join(rows),
        "IMAGES": "\n".join("| %s | `%s` | `%s` |" % (IMAGE_TITLES[item["name"]], item["file"], item["digest"]) for item in manifest["images"]),
        "TAG": manifest["images"][0]["tag"],
        "SIZE_MIB": str(sum(item["size"] for item in manifest["images"]) // (1024 * 1024) + 1),
        "SCHEMA_VERSION": manifest["database"]["schemaVersion"],
        "JOURNAL_VERSION": manifest["database"]["journalSchemaVersion"],
        "DATABASE": "%s %s" % (DATABASE_ENGINE, DATABASE_ENGINE_VERSION),
    }
    text = re.sub(r"\{\{([A-Z_]+)\}\}", lambda match: values[match.group(1)], text)
    if "{{" in text:
        raise AssembleError("README の差込みが残っている")
    write_text(os.path.join(stage, "README.md"), text)


def write_sums(stage):
    lines = ["%s  %s\n" % (sha256_file(os.path.join(stage, *name.split("/"))), name)
             for name in listed(stage) if name not in (SUMS, SIGNATURE)]
    write_text(os.path.join(stage, SUMS), "".join(lines))


def assemble(arguments):
    preflight(arguments.version, arguments.trial, arguments.without_cloudformation)
    if not COMMIT.match(arguments.commit):
        raise AssembleError("commit が 12 桁の hash でない: " + arguments.commit)
    if not TIMESTAMP.match(arguments.timestamp):
        raise AssembleError("--timestamp は UTC の 2026-12-01T00:00:00Z の形で書く")
    if arguments.placeholder and not arguments.trial:
        raise AssembleError("--placeholder は試しだけで使える")
    jar = jar_facts(arguments.jar, arguments.version, arguments.commit)
    if jar["schema"] != expected_schema():
        raise AssembleError("JAR の DB の変更の最後の版 V%s が、LatestMigrationVersion.LATEST（V%s）と違う" % (jar["schema"], expected_schema()))
    layouts = images(arguments.images, arguments.version, arguments.commit, set(arguments.placeholder))
    check_sbom(arguments.sbom, arguments.version, arguments.commit, jar["sha256"], layouts)
    package = package_name(arguments.version, arguments.commit, arguments.trial)
    stage = os.path.join(arguments.out, package)
    if os.path.exists(stage):
        raise AssembleError("出力先が既にある: " + stage)
    copy_contents(stage, arguments.without_cloudformation)
    write_text(os.path.join(stage, "task-definitions", "offline", "declared-env.txt"), "".join(name + "\n" for name in jar["declared"]))
    os.makedirs(os.path.join(stage, "images"))
    manifest = {
        "product": PRODUCT,
        "package": package,
        "version": arguments.version,
        "commit": arguments.commit,
        "trial": arguments.trial,
        "builtAt": arguments.timestamp,
        "jar": {"file": jar["file"], "sha256": jar["sha256"]},
        "database": {
            "engine": DATABASE_ENGINE,
            "engineVersion": DATABASE_ENGINE_VERSION,
            "schemaVersion": jar["schema"],
            "journalSchemaVersion": jar["journal"],
        },
        "images": [],
    }
    # 試しの image の tag は末尾に -trial を付ける（同じ版の正式の image の tag を、置き場所で先に取らない）
    tag = "%s-%s%s" % (arguments.version, arguments.commit, "-trial" if arguments.trial else "")
    for name, layout, placeholder in layouts:
        file_name = "images/%s.oci.tar" % name
        destination = os.path.join(stage, "images", name + ".oci.tar")
        oci_layout.write_tar(os.path.join(arguments.images, name), destination)
        if oci_layout.OciLayout(destination).digest != layout.digest:
            raise AssembleError("固めた image の digest が変わった: " + name)
        image = {"name": name, "file": file_name, "digest": layout.digest, "mediaType": layout.media_type,
                 "size": os.path.getsize(destination), "tag": tag, "platform": "linux/amd64"}
        if placeholder:
            image["placeholder"] = True
        manifest["images"].append(image)
    write_text(os.path.join(stage, "images", "images.txt"), "".join(
        "\t".join((item["name"], item["file"], item["digest"], item["mediaType"], str(item["size"]), item["tag"])) + "\n"
        for item in manifest["images"]))
    for name in ["application.cdx.json"] + ["image-%s.cdx.json" % name for name in IMAGES]:
        write_text(os.path.join(stage, "sbom", name), read_text(os.path.join(arguments.sbom, "sbom", name)))
    notices = read_text(os.path.join(arguments.sbom, "THIRD-PARTY-NOTICES.txt"))
    if "製品: SES Manager Pro %s（%s）" % (arguments.version, arguments.commit) not in notices:
        raise AssembleError("THIRD-PARTY-NOTICES の版か commit が違う")
    write_text(os.path.join(stage, "THIRD-PARTY-NOTICES.txt"), notices)
    write_text(os.path.join(stage, MANIFEST), json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")
    readme(stage, manifest, arguments.trial)
    write_sums(stage)
    return stage


# ---- 署名の前の照合（受け取った一式を、信頼できる checkout で作り直して比べる）

def sums_text(stage):
    return "".join("%s  %s\n" % (sha256_file(os.path.join(stage, *name.split("/"))), name)
                   for name in listed(stage) if name not in (SUMS, SIGNATURE))


def verify_stage(arguments):
    stage = os.path.normpath(arguments.stage)
    work = os.path.normpath(arguments.work)
    if os.path.exists(work) and os.listdir(work):
        raise AssembleError("作業の directory が空でない: " + work)
    manifest = json.loads(read_text(os.path.join(stage, MANIFEST)))
    package = package_name(arguments.version, arguments.commit, arguments.trial)
    expected = {"package": package, "version": arguments.version, "commit": arguments.commit, "trial": arguments.trial,
                "builtAt": arguments.timestamp}
    for key, value in expected.items():
        if manifest.get(key) != value:
            raise AssembleError("一式の一覧の %s が、信頼できる値と違う: %r（期待 %r）" % (key, manifest.get(key), value))
    if os.path.basename(stage) != package:
        raise AssembleError("一式の directory の名前が違う: " + os.path.basename(stage))
    if SIGNATURE in listed(stage):
        raise AssembleError("署名の前の一式に、署名（%s）がある" % SIGNATURE)
    # SHA256SUMS を作り直して比べる
    if read_text(os.path.join(stage, SUMS)) != sums_text(stage):
        raise AssembleError("SHA256SUMS が一式の file と違う")
    # image の tar を開き（層の digest を確かめ）、作り直しの入力にする
    placeholders = [item["name"] for item in manifest.get("images", []) if item.get("placeholder")]
    images = os.path.join(work, "images")
    for name in IMAGES:
        oci_layout.extract(os.path.join(stage, "images", name + ".oci.tar"), os.path.join(images, name))
    contents, _, _, _ = oci_layout.OciLayout(os.path.join(images, "app")).read_files(lambda path: path == "app/app.jar")
    if "app/app.jar" not in contents:
        raise AssembleError("app の image に JAR（app/app.jar）が無い")
    jar_file = manifest.get("jar", {}).get("file", "")
    if not re.match(r"\A[A-Za-z0-9][A-Za-z0-9._-]*\.jar\Z", jar_file):
        raise AssembleError("一覧の JAR の名前が違う: %r" % (jar_file,))
    jar = os.path.join(work, "jar", jar_file)
    os.makedirs(os.path.dirname(jar))
    with open(jar, "wb") as stream:
        stream.write(contents.pop("app/app.jar"))
    if sha256_file(jar) != manifest["jar"].get("sha256"):
        raise AssembleError("app の image の JAR が、一覧の JAR と違う")
    # 同じ道具で SBOM と一式を作り直す
    sbom = os.path.join(work, "sbom")
    options = ["--jar", jar, "--version", arguments.version, "--commit", arguments.commit, "--timestamp", arguments.timestamp,
               "--out", sbom] + [item for name in IMAGES for item in ("--image", "%s=%s" % (name, os.path.join(images, name)))]
    for option in ("groups", "bundled", "allowances", "maven-licenses", "image-licenses"):
        value = getattr(arguments, option.replace("-", "_"), None)
        if value:
            options += ["--" + option, value]
    # 申し出の値は、空でも「-」で始まっても値として渡す（= で繋ぐ）。渡されなかった物は渡さない
    for option in ("source-offer-provider", "source-offer-address"):
        value = getattr(arguments, option.replace("-", "_"))
        if value is not None:
            options.append("--%s=%s" % (option, value))
    if arguments.trial:
        options.append("--trial")
    if generate_sbom.main(options) != 0:
        raise AssembleError("SBOM を作り直せない（上の FAIL を見る）")
    rebuilt = assemble(argparse.Namespace(
        version=arguments.version, commit=arguments.commit, jar=jar, images=images, sbom=sbom, timestamp=arguments.timestamp,
        out=os.path.join(work, "rebuilt"), trial=arguments.trial, without_cloudformation=arguments.without_cloudformation,
        placeholder=placeholders))
    names, again = listed(stage), listed(rebuilt)
    if names != again:
        raise AssembleError("一式の file が、作り直した物と違う: 余分 %s・不足 %s" % (sorted(set(names) - set(again))[:3], sorted(set(again) - set(names))[:3]))
    different = [name for name in names
                 if sha256_file(os.path.join(stage, *name.split("/"))) != sha256_file(os.path.join(rebuilt, *name.split("/")))]
    if different:
        # 中身の違う file を先に示す（SHA256SUMS は、それに連れて違う）
        different.sort(key=lambda name: name == SUMS)
        raise AssembleError("一式の file が、信頼できる checkout で作り直した物と違う: " + "、".join(different[:5]))
    print("OK   一式の %d 個の file が、信頼できる checkout で作り直した物と byte で一致した（SHA256SUMS を含む）" % len(names))


# ---- zip

def pack(arguments):
    stage = os.path.normpath(arguments.stage)
    manifest = json.loads(read_text(os.path.join(stage, MANIFEST)))
    package = package_name(manifest["version"], manifest["commit"], manifest["trial"])
    if os.path.basename(stage) != package or manifest["package"] != package:
        raise AssembleError("directory の名前が一覧と違う: " + os.path.basename(stage))
    names = listed(stage)
    signed = SIGNATURE in names
    if arguments.before_signing:
        # 署名の前の検査のための zip（正式の版だけ。署名の後に作り直す）
        if manifest["trial"] or signed:
            raise AssembleError("--before-signing は、署名の前の正式の一式だけに使う")
    elif signed == manifest["trial"]:
        raise AssembleError("試しに署名がある" if signed else "正式の納品物に署名（%s）が無い" % SIGNATURE)
    expected = {}
    for line in read_text(os.path.join(stage, SUMS)).splitlines():
        digest, _, name = line.partition("  ")
        expected[name] = digest
    if set(expected) != set(names) - {SUMS, SIGNATURE}:
        raise AssembleError("SHA256SUMS と一式の file が違う: %s" % sorted(set(expected) ^ (set(names) - {SUMS, SIGNATURE}))[:3])
    for name, digest in expected.items():
        if sha256_file(os.path.join(stage, *name.split("/"))) != digest:
            raise AssembleError("SHA256SUMS の後に変わった file: " + name)
    stamp = datetime.datetime.strptime(manifest["builtAt"], "%Y-%m-%dT%H:%M:%SZ").timetuple()[:6]
    destination = os.path.join(arguments.out, package + ".zip")
    if os.path.exists(destination):
        raise AssembleError("出力先が既にある: " + destination)
    os.makedirs(arguments.out, exist_ok=True)
    with zipfile.ZipFile(destination, "w", zipfile.ZIP_DEFLATED, allowZip64=True) as out:
        for name in names:
            info = zipfile.ZipInfo("%s/%s" % (package, name), stamp)
            info.create_system = 3
            info.external_attr = (0o100755 if name in EXECUTABLE else 0o100644) << 16
            # image の層は圧縮済み。もう一度圧縮しても小さくならず、時間だけが掛かる
            info.compress_type = zipfile.ZIP_STORED if name.endswith(".oci.tar") else zipfile.ZIP_DEFLATED
            path = os.path.join(stage, *name.split("/"))
            info.file_size = os.path.getsize(path)
            with open(path, "rb") as source, out.open(info, "w") as target:
                for chunk in iter(lambda: source.read(1024 * 1024), b""):
                    target.write(chunk)
    print(destination.replace(os.sep, "/"))


def main(argv):
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description="納品物の一式を組み立てる", allow_abbrev=False)
    commands = parser.add_subparsers(dest="command", required=True)
    check = commands.add_parser("preflight", allow_abbrev=False)
    build = commands.add_parser("assemble", allow_abbrev=False)
    for command in (check, build):
        command.add_argument("--version", required=True)
        command.add_argument("--trial", action="store_true")
        command.add_argument("--without-cloudformation", action="store_true")
    # 一覧の 4 節の申し出の提供元の会社名と宛先（正式の版だけ確かめる。release の workflow は repository の Actions variables から渡す）
    check.add_argument("--source-offer-provider")
    check.add_argument("--source-offer-address")
    check.set_defaults(run=preflight_command)
    build.add_argument("--commit", required=True)
    build.add_argument("--jar", required=True)
    build.add_argument("--images", required=True)
    build.add_argument("--sbom", required=True)
    build.add_argument("--timestamp", required=True)
    build.add_argument("--out", required=True)
    build.add_argument("--placeholder", action="append", default=[], choices=IMAGES)
    build.set_defaults(run=lambda a: print(assemble(a).replace(os.sep, "/")))
    again = commands.add_parser("verify-stage", allow_abbrev=False)
    again.add_argument("--stage", required=True)
    again.add_argument("--version", required=True)
    again.add_argument("--commit", required=True)
    again.add_argument("--timestamp", required=True)
    again.add_argument("--work", required=True)
    again.add_argument("--trial", action="store_true")
    again.add_argument("--without-cloudformation", action="store_true")
    # 一覧の 4 節の申し出の提供元の会社名と宛先（generate_sbom.py にそのまま渡す。一式を作った時と同じ値）
    again.add_argument("--source-offer-provider")
    again.add_argument("--source-offer-address")
    # 試験だけが使う（generate_sbom.py の表の場所）
    for option in ("--groups", "--bundled", "--allowances", "--maven-licenses", "--image-licenses"):
        again.add_argument(option)
    again.set_defaults(run=verify_stage)
    zipped = commands.add_parser("pack", allow_abbrev=False)
    zipped.add_argument("--stage", required=True)
    zipped.add_argument("--out", required=True)
    zipped.add_argument("--before-signing", action="store_true")
    zipped.set_defaults(run=pack)
    for command in (check, build, again):
        # 試験だけが使う（repo の写しで、足りない file・入れてはいけない文を確かめる）
        command.add_argument("--root")
    arguments = parser.parse_args(argv)
    if getattr(arguments, "root", None):
        global ROOT
        ROOT = os.path.abspath(arguments.root)
    try:
        arguments.run(arguments)
    except (AssembleError, oci_layout.LayoutError, zipfile.BadZipFile, OSError, KeyError, ValueError) as error:
        print("FAIL 納品物を組み立てられない: %s" % error, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
