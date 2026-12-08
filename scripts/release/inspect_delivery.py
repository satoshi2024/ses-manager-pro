#!/usr/bin/env python3
"""企業へ渡す納品物（zip）を開き、入れてはいけない物・欠けた物・食い違いが無いことを確かめる（ENT-AWS-P8）。

    python3 scripts/release/inspect_delivery.py <zip> --version <版> --commit <12桁> [--trial] [--without-cloudformation] \
        [--before-signing] [--forbid <文字列>]... [--allowlist <file>]

組立て（assemble_delivery.py）の誤りを見逃さないように、組立ての code を使わずに zip だけを読む。
1. 名前: 1 つの directory の下だけ。絶対 path・..・symbolic link・重複・許可した文字のほかを使う名前が無い。
2. 入れてはいけない path（開発の文書・source・build の定義・開発用の data）が、zip にも image の層にも無い。
3. file の一覧が、許可した一覧（REQUIRED・REQUIRED_CLOUDFORMATION・正式の版の署名）と完全に一致する（足りなくても余分でも失敗する）。
4. 文の中の内部の文字列（.kiro/・個人の directory・drive の名前の付いた絶対 path・mail address・開発の既定値・--forbid の文字列）が、
   許可表（delivery-allowlist.txt の「種類 件数 path」）と一致する。増えても減っても失敗する。開発の用語（DEV_TERMS）は、正式の版では
   1 つでも失敗、試しでは警告と件数の報告にする。
5. 版・commit・image の digest が、一覧・README の表紙・image の label・image の一覧・SBOM で一致する。image の user と起動の命令が
   その名前の image の物で（app と移行用の取違えが無い）、app と移行用の image に JAR と RDS の証明書の truststore がある。
6. SHA256SUMS が全ての file を含み、一致する。署名の file は、正式の納品物にだけある（--before-signing は署名の前の正式の一式で、
   署名の file が無いことを確かめる）。試しの image の tag は末尾が -trial。

Python の標準 library だけを使い、docker・network は使わない。署名が正しいことは verify-delivery.sh が確かめる。
"""
import argparse
import hashlib
import json
import os
import re
import shutil
import sys
import tempfile
import zipfile

import oci_layout

HERE = os.path.dirname(os.path.abspath(__file__))
NAME = re.compile(r"\A[A-Za-z0-9][A-Za-z0-9._-]*(?:/[A-Za-z0-9][A-Za-z0-9._-]*)*\Z")
IMAGES = ("app", "migrator", "clamav")
REQUIRED = (
    "README.md", "CHANGELOG.md", "release-manifest.json", "SHA256SUMS", "verify-delivery.sh", "verify-delivery.ps1", "push-image.sh",
    "THIRD-PARTY-NOTICES.txt", "images/images.txt", "images/app.oci.tar", "images/migrator.oci.tar", "images/clamav.oci.tar",
    "migrator/README.md", "manual/admin-guide.md", "task-definitions/task-definition.prod.json",
    "task-definitions/task-definition.prod.local-login.json",
    "task-definitions/task-definition.migrator.json", "task-definitions/task-definition.migrator-admin.json",
    "task-definitions/task-definition.migrator-ops.json",
    "task-definitions/offline/validate-task-definition.ps1", "task-definitions/offline/validate-migrator-task-definition.ps1",
    "task-definitions/offline/declared-env.txt", "sbom/application.cdx.json", "sbom/image-app.cdx.json", "sbom/image-migrator.cdx.json",
    "sbom/image-clamav.cdx.json",
)
REQUIRED_CLOUDFORMATION = (
    "cloudformation/README.md", "cloudformation/restore.md", "cloudformation/upgrade.md", "cloudformation/00-network.yaml",
    "cloudformation/10-data.yaml", "cloudformation/15-hold-journal.yaml",
    "cloudformation/20-registry.yaml", "cloudformation/30-app.yaml", "cloudformation/stack-policy-10-data.json",
    "cloudformation/stack-policy-15-hold-journal.json", "cloudformation/stack-policy-20-registry.json",
)
# image ごとの起動の形（Dockerfile の target）。app と移行用の image を取り違えた一式を通さない
TRUSTSTORE = "app/rds-ca/rds-ca.p12"
ROLES = {
    "app": ("ses:ses", lambda entry: "-jar" in entry and "/app/app.jar" in entry and not any(item.startswith("-Dloader.main=") for item in entry)),
    "migrator": ("ses:ses", lambda entry: "-Dloader.main=com.ses.migrator.MigratorMain" in entry and "/app/app.jar" in entry),
    "clamav": ("clamav:clamav", lambda entry: entry == ["/usr/local/bin/ses-clamav-entrypoint.sh"]),
}
# 納品物のどこにも、image の層の中にも、あってはならない path
DENIED = re.compile(
    r"(?:^|/)(?:\.kiro|\.git|\.github|\.claude|\.idea|\.vscode|src|tools|node_modules|target|__pycache__)(?:/|$)"
    r"|(?:^|/)(?:pom\.xml|CLAUDE\.md|AGENTS\.md|\.gitignore|\.gitattributes|\.env[^/]*|application[^/]*\.yml|id_rsa[^/]*|id_ed25519[^/]*)$"
    r"|(?:^|/)db/migration-dev(?:/|$)"
    r"|\.(?:java|class|py|pyc|key|p8|jks|sql)$", re.IGNORECASE)
# 層の中は base の image の物も含むので、この製品の開発の物だけを拒む。後の層で消した（whiteout）file も下の層の blob として一式に
# 入るので、消した印を反映する前の、全ての層の名前で見る（APP_FILES も同じ）
DENIED_IN_LAYER = re.compile(
    r"(?:^|/)(?:\.kiro|\.git|\.github|\.claude)(?:/|$)|(?:^|/)(?:CLAUDE\.md|AGENTS\.md|\.env)$|(?:^|/)db/migration-dev(?:/|$)"
    r"|^app/(?:.*/)?(?:pom\.xml|[^/]*\.(?:java|sql|yml|py|sh|key|pem))$")
# app と移行用の image の /app に置くのは、JAR と RDS の証明書の truststore だけ
APP_FILES = re.compile(r"^app/(?!app\.jar$|rds-ca/rds-ca\.p12$)")
MAIL = re.compile(rb"[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}")
# 説明の例に使う、誰の物でもない domain（RFC 2606）
EXAMPLE_MAIL = re.compile(rb"@(?:[A-Za-z0-9-]+\.)*example(?:\.(?:com|net|org|jp|co\.jp))?$", re.IGNORECASE)
TEXT_RULES = (
    ("kiro", re.compile(rb"\.kiro/")),
    ("home", re.compile(rb"/home/[A-Za-z0-9._-]+/|/Users/[A-Za-z0-9._-]+/", re.IGNORECASE)),
    # drive の名前の付いた絶対 path（C:\…・C:/…・JSON の中の C:\\…。開発の機械の path を渡さない）
    ("drive", re.compile(rb"(?<![A-Za-z0-9])[A-Za-z]:(?:\\{1,2}|/)[A-Za-z0-9._$-]")),
    ("dev-only", re.compile(rb"dev-only-change-this")),
    ("private-key", re.compile(rb"-----BEGIN [A-Z ]*PRIVATE KEY-----")),
    ("aws-key", re.compile(rb"(?<![A-Z0-9])(?:AKIA|ASIA)[A-Z0-9]{16}(?![A-Z0-9])")),
)
# 第三者の license の表示には、作者の mail address や例の path が入る（消してはいけない）。内部の文字列だけを見る
THIRD_PARTY = ("THIRD-PARTY-NOTICES.txt", "sbom/")
# 企業へ渡さない開発の用語。assemble_delivery.py の DEV_TERMS と同じ式・同じ re.ASCII（組立ての code は読まない。delivery_selftest.py が
# 一致を確かめる）。bytes の式の \b は元から ASCII の境目で、組立ての str の式も re.ASCII で同じ境目にしている
DEV_TERMS = re.compile(rb"deploy-runbook|\bENT-[A-Z]+-[A-Z0-9]|\bNF[0-9]{2}\b|\bDG-[0-9]|\bSRE-[0-9]|\bDBA-[0-9]|\.kiro\b|\brecheck\b", re.ASCII)
SIGNATURE = "SHA256SUMS.sig"


class Inspection:
    def __init__(self):
        self.failures = 0

    def fail(self, message):
        self.failures += 1
        print("FAIL " + message)

    def expect(self, title, actual, expected):
        if actual == expected:
            print("OK   %s" % title)
        else:
            self.fail("%s: %r（期待 %r）" % (title, actual, expected))


def digest_of(stream):
    digest = hashlib.sha256()
    for chunk in iter(lambda: stream.read(1024 * 1024), b""):
        digest.update(chunk)
    return digest.hexdigest()


def inspect(arguments):
    check = Inspection()
    stem = "ses-manager-pro-%s-%s%s" % (arguments.version, arguments.commit, "-TRIAL-UNSIGNED" if arguments.trial else "")
    check.expect("zip の名前", os.path.basename(arguments.zip), stem + ".zip")
    with zipfile.ZipFile(arguments.zip) as archive:
        # 1. 名前
        infos, names = archive.infolist(), []
        for info in infos:
            mode = info.external_attr >> 16
            if info.is_dir() or not NAME.match(info.filename) or (mode & 0o170000) not in (0, 0o100000) or info.flag_bits & 0x1:
                check.fail("使えない名前か、通常の file でない物: " + repr(info.filename))
                continue
            top, _, name = info.filename.partition("/")
            if top != stem or not name:
                check.fail("1 つの directory（%s）の外にある: %s" % (stem, info.filename))
                continue
            names.append(name)
        check.expect("名前の重複が無い", len({name.lower() for name in names}), len(infos))
        if check.failures:
            return check
        name_set = set(names)

        # 2. 入れてはいけない path
        denied = sorted(name for name in names if DENIED.search(name))
        if denied:
            check.fail("納品物に入れてはいけない file: " + "、".join(denied[:5]))
        else:
            print("OK   入れてはいけない path が無い（%d 件を見た）" % len(names))

        # 3. file の一覧（許可した一覧と完全に一致する）
        signed = not arguments.trial and not arguments.before_signing
        allowed_names = set(REQUIRED) | (set() if arguments.without_cloudformation else set(REQUIRED_CLOUDFORMATION)) | ({SIGNATURE} if signed else set())
        missing, extra = sorted(allowed_names - name_set), sorted(name_set - allowed_names - {SIGNATURE})
        if missing:
            check.fail("必要な file が無い: " + "、".join(missing))
        if extra:
            check.fail("許可した一覧に無い file がある: " + "、".join(extra[:10]))
        if missing or extra:
            return check
        print("OK   file の一覧が許可した一覧と一致する（%d 件）" % len(names))
        check.expect("署名の file", SIGNATURE in name_set, signed)
        for name in ("verify-delivery.sh", "push-image.sh"):
            check.expect("%s を実行できる" % name, bool(archive.getinfo("%s/%s" % (stem, name)).external_attr >> 16 & 0o100), True)
            check.expect("%s は LF" % name, b"\r" in archive.read("%s/%s" % (stem, name)), False)

        # 4. 文の中の内部の文字列（image の tar のほかの全ての file）
        found = {}
        terms = {}
        texts = sorted(name for name in names if not name.endswith(".oci.tar"))
        for name in texts:
            body = archive.read("%s/%s" % (stem, name))
            third_party = name.startswith(THIRD_PARTY)
            for kind, pattern in TEXT_RULES:
                # 第三者の file の中の例の path（/home/…・C:\… 等）は、個人の物ではない
                count = 0 if third_party and kind in ("home", "drive") else len(pattern.findall(body))
                if count:
                    found["%s %d %s" % (kind, count, name)] = True
            if not third_party:
                matches = DEV_TERMS.findall(body)
                if matches:
                    terms[name] = (len(matches), sorted({match.decode("ascii") for match in matches})[:3])
            if not third_party:
                mails = [mail for mail in MAIL.findall(body) if not EXAMPLE_MAIL.search(mail)]
                if mails:
                    found["mail %d %s" % (len(mails), name)] = True
            for word in arguments.forbid:
                if not third_party and word and word.lower().encode("utf-8") in body.lower():
                    check.fail("入れてはいけない文字列（--forbid）がある: " + name)
        with open(arguments.allowlist, encoding="utf-8") as stream:
            allowed = {line.strip() for line in (raw.split("#")[0] for raw in stream) if line.strip()}
        added, removed = sorted(set(found) - allowed), sorted(allowed - set(found))
        if added:
            check.fail("内部の文字列が許可表に無い（種類 件数 path）: " + "; ".join(added))
        if removed:
            check.fail("許可表の行が実際と違う。減ったなら表を直す（種類 件数 path）: " + "; ".join(removed))
        if not added and not removed:
            print("OK   内部の文字列は許可表と一致（%d 件の file を見た）" % len(texts))
        if terms:
            detail = "; ".join("%s %d 件（例: %s）" % (name, count, "・".join(samples)) for name, (count, samples) in sorted(terms.items()))
            total = sum(count for count, _ in terms.values())
            if arguments.trial:
                print("WARN 開発の用語が %d 件（%d file）残っている（試しのため続ける。正式の版では失敗する）: %s" % (total, len(terms), detail))
            else:
                check.fail("開発の用語が %d 件残っている（正式の版では企業向けの言葉に直すまで渡さない）: %s" % (total, detail))
        else:
            print("OK   開発の用語が無い")
        if not texts or b"SES Manager Pro" not in archive.read(stem + "/README.md"):
            check.fail("文を読めていない（数え方が壊れている）")

        # 5. 版・commit・digest
        manifest = json.loads(archive.read(stem + "/release-manifest.json"))
        check.expect("一覧の版", manifest.get("version"), arguments.version)
        check.expect("一覧の commit", manifest.get("commit"), arguments.commit)
        check.expect("一覧の名前", manifest.get("package"), stem)
        check.expect("一覧の試しの印", manifest.get("trial"), arguments.trial)
        database = manifest.get("database", {})
        for key in ("schemaVersion", "journalSchemaVersion", "engineVersion"):
            if not re.match(r"\A[0-9]+(?:\.[0-9]+)*\Z", str(database.get(key))):
                check.fail("一覧の DB の版が無い: " + key)
        readme = archive.read(stem + "/README.md").decode("utf-8")
        cover = readme.split("\n## ")[0]
        for title, text in (("版", "| 版 | `%s` |" % arguments.version), ("commit", "| 識別（commit） | `%s` |" % arguments.commit)):
            if text not in cover:
                check.fail("README の表紙の%sが違う" % title)
        check.expect("README の表紙の試しの注意", "署名がありません" in cover, arguments.trial)
        changelog = archive.read(stem + "/CHANGELOG.md").decode("utf-8")
        if not arguments.trial and not re.search(r"^## %s(?:（[^）]*）)?$" % re.escape(arguments.version), changelog, re.MULTILINE):
            check.fail("CHANGELOG に版の節が無い")
        check.expect("一覧の image", [item.get("name") for item in manifest.get("images", [])], list(IMAGES))
        rows = []
        tag = "%s-%s%s" % (arguments.version, arguments.commit, "-trial" if arguments.trial else "")
        for item in manifest.get("images", []):
            rows.append("\t".join((item["name"], item["file"], item["digest"], item["mediaType"], str(item["size"]), item["tag"])) + "\n")
            check.expect("image %s の tag" % item["name"], item["tag"], tag)
            check.expect("image %s の大きさ" % item["name"], archive.getinfo("%s/%s" % (stem, item["file"])).file_size, item["size"])
            check.expect("image %s の digest が README にある" % item["name"], item["digest"] in readme, True)
            if item.get("placeholder") and not arguments.trial:
                check.fail("image %s が本物でない" % item["name"])
            inspect_image(check, archive, stem, item, manifest, arguments)
        check.expect("images.txt は一覧と同じ", archive.read(stem + "/images/images.txt").decode("utf-8"), "".join(rows))

        # 6. SHA256SUMS
        sums = {}
        for line in archive.read(stem + "/SHA256SUMS").decode("ascii").splitlines():
            match = re.match(r"\A([0-9a-f]{64})  (\S+)\Z", line)
            if not match or match.group(2) in sums:
                check.fail("SHA256SUMS の行が違う: " + line)
                continue
            sums[match.group(2)] = match.group(1)
        check.expect("SHA256SUMS の file の一覧", sorted(sums), sorted(name_set - {"SHA256SUMS", "SHA256SUMS.sig"}))
        for name, expected in sums.items():
            if name in name_set:
                with archive.open("%s/%s" % (stem, name)) as stream:
                    if digest_of(stream) != expected:
                        check.fail("SHA256SUMS と違う: " + name)
        print("OK   SHA256SUMS を %d 件照合した" % len(sums))
        if signed:
            check.expect("署名の大きさ（Ed25519）", len(archive.read(stem + "/" + SIGNATURE)), 64)
    return check


def role_problems(name, settings):
    """image の設定（user・起動の命令）が、その名前の image の物でない時の理由（build-oci-images.sh も使う）。"""
    user, entry_matches = ROLES[name]
    entry = settings.get("Entrypoint") or []
    problems = []
    if settings.get("User") != user:
        problems.append("image %s の user が違う: %r（期待 %r）" % (name, settings.get("User"), user))
    if not isinstance(entry, list) or not entry_matches([str(item) for item in entry]):
        problems.append("image %s の起動の命令が、%s の image の物でない: %r" % (name, name, entry))
    return problems


def inspect_image(check, archive, stem, item, manifest, arguments):
    # zip の中の tar は seek できないので、一度 file に出す（memory に載せない）
    with tempfile.TemporaryFile() as copy:
        with archive.open("%s/%s" % (stem, item["file"])) as stream:
            shutil.copyfileobj(stream, copy, 1024 * 1024)
        copy.seek(0)
        try:
            layout = oci_layout.read_tar_stream(copy)
            layout.verify_layers()
            _, hashes, paths, _ = layout.read_files(lambda path: False, lambda path: path == "app/app.jar")
        except oci_layout.LayoutError as error:
            check.fail("image %s を読めない: %s" % (item["name"], error))
            return
    name = item["name"]
    check.expect("image %s の digest" % name, layout.digest, item["digest"])
    check.expect("image %s の種類" % name, layout.media_type, item["mediaType"])
    check.expect("image %s の label の版" % name, layout.labels.get("org.opencontainers.image.version"), arguments.version)
    check.expect("image %s の label の commit" % name, layout.labels.get("org.opencontainers.image.revision"), arguments.commit)
    check.expect("image %s の本物でない印" % name, layout.labels.get("ses.placeholder") == "true", bool(item.get("placeholder")))
    denied = sorted(path for path in layout.layer_paths if DENIED_IN_LAYER.search(path) or (name != "clamav" and APP_FILES.search(path)))
    if denied:
        check.fail("image %s に入れてはいけない file: %s" % (name, "、".join(denied[:5])))
    if name != "clamav":
        check.expect("image %s の JAR" % name, hashes.get("app/app.jar"), manifest["jar"]["sha256"])
        check.expect("image %s の RDS の証明書の truststore" % name, TRUSTSTORE in paths, True)
    for problem in role_problems(name, layout.config.get("config") or {}):
        check.fail(problem)
    # 設定（環境変数・label・命令）と build の履歴に、秘密・内部の path・指定した文字列が無い。履歴は base の image の物も含むので、
    # 個人の directory と秘密らしい名前は、この製品が決める設定だけを見る
    settings = json.dumps(layout.config.get("config") or {}, ensure_ascii=False).encode("utf-8")
    whole = json.dumps(layout.config, ensure_ascii=False).encode("utf-8")
    for kind, pattern in TEXT_RULES:
        if pattern.search(settings if kind in ("home", "drive") else whole):
            check.fail("image %s の設定に、入れてはいけない文字列がある: %s" % (name, kind))
    for word in arguments.forbid:
        if word and word.lower().encode("utf-8") in whole.lower():
            check.fail("image %s の設定に、入れてはいけない文字列（--forbid）がある" % name)
    if re.search(rb"(?i)(?:password|secret|token)=", settings):
        check.fail("image %s の設定に、秘密らしい値がある" % name)
    subject = json.loads(archive.read("%s/sbom/image-%s.cdx.json" % (stem, name)))["metadata"]["component"]
    check.expect("image %s の SBOM の digest" % name, [h["content"] for h in subject.get("hashes", [])], [item["digest"][len("sha256:"):]])


def main(argv):
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description="納品物（zip）を検査する", allow_abbrev=False)
    parser.add_argument("zip")
    parser.add_argument("--version", required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--trial", action="store_true")
    parser.add_argument("--without-cloudformation", action="store_true")
    parser.add_argument("--before-signing", action="store_true", help="署名の前の正式の一式（署名の file が無いことを確かめる）")
    parser.add_argument("--forbid", action="append", default=[])
    parser.add_argument("--allowlist", default=os.path.join(HERE, "delivery-allowlist.txt"))
    arguments = parser.parse_args(argv)
    if arguments.without_cloudformation and not arguments.trial:
        print("FAIL --without-cloudformation は試しだけで使える", file=sys.stderr)
        return 2
    if arguments.before_signing and arguments.trial:
        print("FAIL --before-signing は正式の一式だけに使う（試しには署名しない）", file=sys.stderr)
        return 2
    try:
        failures = inspect(arguments).failures
    except (OSError, zipfile.BadZipFile, KeyError, ValueError, TypeError) as error:
        print("FAIL 納品物を読めない: %s" % error)
        failures = 1
    if failures:
        print("delivery inspection FAIL（%d 件）" % failures)
        return 1
    print("delivery inspection PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
