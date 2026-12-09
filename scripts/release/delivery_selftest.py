#!/usr/bin/env python3
"""generate_sbom.py・assemble_delivery.py・inspect_delivery.py・oci_layout.py と、駅名の data を作る scripts/data/build_station_names.py の
自己試験（ENT-AWS-P8。delivery-test.sh が呼ぶ）。

release_fixture.py の小さい JAR と OCI layout だけを使い、docker・network・署名の鍵は使わない。正しい物が通ることと、1 つずつ壊した物が、その
理由で止まることを確かめる。
"""
import contextlib
import gzip
import io
import json
import lzma
import os
import re
import shutil
import sys
import tarfile
import tempfile
import zipfile

import assemble_delivery
import generate_sbom
import inspect_delivery
import oci_layout
import release_fixture

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(1, os.path.join(ROOT, "scripts", "data"))
import build_station_names  # noqa: E402（scripts/data の script。納品物には入れない）
VERSION, COMMIT, STAMP = "v2026.12.1", "0123456789ab", "2026-12-01T00:00:00Z"
# 一覧の 4 節の source code の提供の申し出に書く提供元の会社名と宛先（利用者の決定 D8）の自己試験の値。本物の値は repo に書かず、release の
# workflow が repository の Actions variables から渡す
OFFER = ("株式会社サンプル提供元", "〒100-0000 東京都千代田区 サンプル部（自己試験の宛先）\nsource-offer@example.co.jp")
LATEST_SOURCE = "package com.ses.migration;\n\nfinal class LatestMigrationVersion {\n\n    static final String LATEST = \"%s\";\n}\n"
# 一覧の 4 節の前書きの ClamAV の行（ウイルスの定義（署名）は一式に含まれない）
CLAMAV_SCOPE = "ClamAV（ウイルスの定義（署名）は、この一式に含まれていないため、この節の対象ではありません）"
# ClamAV 1.4.7 の license（上流の tag の COPYING.txt と COPYING/ の文で確かめた値。本体の COPYING.txt を先に、他は表の順。UnRAR は library の
# ある時だけ）。表（image-licenses.json）を直した時は、ここも文を確かめて直す
CLAMAV_LICENSES = ["GPL-2.0-only", "LicenseRef-clamav-bzip2", "curl", "LicenseRef-clamav-file", "MIT", "LicenseRef-clamav-lgpl-2.1", "NCSA",
                   "LicenseRef-clamav-lzma", "BSD-3-Clause", "LicenseRef-clamav-unrar", "Apache-2.0", "Zlib"]
cases, mismatched = 0, 0


def call(function, arguments):
    """(終了 code, 出力) を返す。"""
    out = io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
        try:
            code = function([str(argument) for argument in arguments])
        except SystemExit as stopped:
            code = stopped.code
    return code, out.getvalue()


def report(title, good, output=""):
    global cases, mismatched
    cases += 1
    if good:
        print("OK " + title)
        return
    mismatched += 1
    print("NG " + title)
    for line in str(output).splitlines()[-25:]:
        print("    " + line)


def offer_options(offer):
    """generate_sbom.py と verify-stage に渡す申し出の値（「-」で始まる値も値として読むよう、= で繋ぐ）。None なら渡さない。"""
    return [] if offer is None else ["--source-offer-provider=" + offer[0], "--source-offer-address=" + offer[1]]


def expect(title, function, arguments, code, text=""):
    actual, output = call(function, arguments)
    report(title, actual == code and text in output, "rc=%s（期待 %s: %s）\n%s" % (actual, code, text, output))


class World:
    """一式を作るための材料（JAR・layout・SBOM・repo の写し）。"""

    def __init__(self, base):
        self.base = base
        self.jar = os.path.join(base, "ses-manager-pro-%s-release.jar" % VERSION)
        self.groups = os.path.join(base, "groups.txt")
        self.maven_licenses = os.path.join(base, "maven-licenses.json")
        self.images = os.path.join(base, "images")
        self.sbom = os.path.join(base, "sbom")
        self.root = os.path.join(base, "repo")
        call(release_fixture.main, ["jar", "--version", VERSION, "--commit", COMMIT, "--out", self.jar, "--groups", self.groups,
                                    "--maven-licenses", self.maven_licenses])
        # 人が決めた事柄の表（license-allowances.json）は、既定では、repo の表と同じ同梱の dompurify の選択（Apache-2.0）だけを持つ物を使う
        # （repo の表の他の elections は本物の JAR の library の行で、小さい JAR では使われない行として失敗する。選ばない dompurify は MPL-2.0 を
        # 並べるので source の入手先が要り、欄の無い同梱の物は正式の版を止める。許可と選択の場合は license_cases・election_cases が別に確かめる）
        self.default_allowances = os.path.join(base, "allowances-default.json")
        with open(self.default_allowances, "w", encoding="utf-8") as stream:
            json.dump({"allowances": [], "elections": [DOMPURIFY_ELECTION]}, stream, ensure_ascii=False)
        for name, padding in (("app", 0), ("migrator", 64), ("clamav", 0)):
            self.layout(self.images, name, padding=padding)
        # 納品物に入る repo の file は本物を写す（手順書の path の直し・内部の文字列の検査を、本物の文で確かめる）
        for pattern, _, _ in assemble_delivery.CONTENTS:
            for source in assemble_delivery.sources(pattern):
                self.copy(source)
        self.copy(assemble_delivery.TEMPLATE)
        # 正式の版の場合を確かめるため、写しからは開発の用語を除く（本物の file で正式が通ることは assemble_cases が別に確かめる）
        self.scrubbed = []
        for base, _, files in os.walk(self.root):
            for name in files:
                target = os.path.join(base, name)
                body = open(target, encoding="utf-8", newline="").read()
                clean = assemble_delivery.DEV_TERMS.sub("x", body)
                if clean != body:
                    self.scrubbed.append(os.path.relpath(target, self.root).replace(os.sep, "/"))
                    with open(target, "w", encoding="utf-8", newline="") as stream:
                        stream.write(clean)
        # DB の表の版の定義は、小さい JAR の最後の版（V206）に合わせる
        self.write(assemble_delivery.LATEST_MIGRATION, LATEST_SOURCE % "206")

    def layout(self, directory, name, version=VERSION, commit=COMMIT, padding=0, placeholder=False, jar=None, without_truststore=False):
        target = os.path.join(directory, name)
        code, output = call(release_fixture.main, ["layout", "--name", name, "--version", version, "--commit", commit, "--out", target,
                                                   "--jar", jar or self.jar, "--padding", padding] + (["--placeholder"] if placeholder else [])
                            + (["--without-truststore"] if without_truststore else []))
        if code != 0:
            raise RuntimeError(output)
        return target

    def copy(self, source):
        target = os.path.join(self.root, *source.split("/"))
        os.makedirs(os.path.dirname(target), exist_ok=True)
        shutil.copyfile(os.path.join(ROOT, *source.split("/")), target)

    def write(self, path, text):
        target = os.path.join(self.root, *path.split("/"))
        os.makedirs(os.path.dirname(target), exist_ok=True)
        with open(target, "w", encoding="utf-8", newline="\n") as stream:
            stream.write(text)

    def sbom_arguments(self, out=None, jar=None, images=None, names=("app", "migrator", "clamav"), **options):
        arguments = ["--jar", jar or self.jar, "--version", VERSION, "--commit", COMMIT, "--timestamp", options.get("timestamp", STAMP),
                     "--groups", options.get("groups", self.groups), "--maven-licenses", options.get("maven_licenses", self.maven_licenses),
                     "--out", out or os.path.join(self.base, "unused")]
        for name in names:
            arguments += ["--image", "%s=%s" % (name, os.path.join(images or self.images, name))]
        if "bundled" in options:
            arguments += ["--bundled", options["bundled"]]
        if "image_licenses" in options:
            arguments += ["--image-licenses", options["image_licenses"]]
        arguments += ["--allowances", options.get("allowances", self.default_allowances)]
        # 申し出の値は、既定では自己試験の値を渡す（渡さない時と空の時は offer_cases が見る）
        arguments += offer_options(options.get("offer", OFFER))
        # license の不足は、既定では試しとして報告だけにする（正式の場合は sbom_cases が別に確かめる）
        if not options.get("formal"):
            arguments.append("--trial")
        return arguments

    def assemble_arguments(self, out, **options):
        arguments = ["assemble", "--version", options.get("version", VERSION), "--commit", options.get("commit", COMMIT),
                     "--jar", options.get("jar", self.jar), "--images", options.get("images", self.images), "--sbom", options.get("sbom", self.sbom),
                     "--timestamp", options.get("timestamp", STAMP), "--out", out, "--root", options.get("root", self.root)]
        return arguments + options.get("extra", [])


def rewritten_zip(source, target, change):
    """zip を写し、change(名前, 中身) の結果に変える。None なら除く。"""
    with zipfile.ZipFile(source) as before, zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as after:
        for info in before.infolist():
            body = change(info.filename, before.read(info))
            if body is not None:
                after.writestr(info, body)


# ---- SBOM

def sbom_cases(world):
    expect("SBOM を作る", generate_sbom.main, world.sbom_arguments(world.sbom), 0, "library 5 件")
    read = lambda name: json.load(open(os.path.join(world.sbom, "sbom", name), encoding="utf-8"))
    application, image = read("application.cdx.json"), read("image-app.cdx.json")
    report("CycloneDX 1.5 の JSON", all(
        item["bomFormat"] == "CycloneDX" and item["specVersion"] == "1.5" and item["version"] == 1
        and re.match(r"urn:uuid:[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$", item["serialNumber"])
        and item["metadata"]["timestamp"] == STAMP and item["metadata"]["component"]["version"] == VERSION
        for item in (application, image)), application["serialNumber"])
    libraries = {item["name"]: item for item in application["components"] if item.get("group")}
    ids = lambda item: [entry["expression"] if "expression" in entry else entry["license"].get("id") or entry["license"]["name"]
                        for entry in item["licenses"]]
    report("pom.xml の license と Maven の purl", ids(libraries["sample-library"]) == ["Apache-2.0"]
           and libraries["sample-library"]["purl"] == "pkg:maven/org.example.sample/sample-library@1.2.3?type=jar"
           and re.match(r"[0-9a-f]{64}$", libraries["sample-library"]["hashes"][0]["content"]) is not None, libraries)
    # license を書かない含まれる pom は、maven-licenses の nested の行（含める JAR と根拠）がある物だけがその license になる。groupId も版も
    # JAR と同じでも行の無い物（sample-unlisted）、別の groupId・別の版の物は NOASSERTION のまま。自分の license を書く pom はそれを使う
    source_of = lambda item: {entry["name"]: entry["value"] for entry in item["properties"]}.get("ses:license-source")
    nested = {item["name"]: item for item in libraries["sample-library"]["components"]}
    report("含まれる別の library（nested の行がある物だけがその license。groupId と版が同じでも行が無ければ NOASSERTION）",
           [(item["group"], item["name"], item["version"], ids(item)) for item in libraries["sample-library"]["components"]]
           == [("org.example.inner", "inner-library", "7.7", ["NOASSERTION"]), ("org.example.licensed", "licensed-part", "3.0", ["MIT"]),
               ("org.example.sample", "sample-old", "0.9", ["NOASSERTION"]), ("org.example.sample", "sample-shaded", "1.2.3", ["Apache-2.0"]),
               ("org.example.sample", "sample-unlisted", "1.2.3", ["NOASSERTION"])]
           and source_of(nested["sample-shaded"]) == "org.example.sample:sample-parent:1.2.3 の pom（含まれる pom.xml には license が無い）"
           and source_of(nested["licensed-part"]) == "pom.xml", libraries["sample-library"])
    report("JAR の pom.xml に license が無い時は、maven-licenses の表（Maven の repository の親の pom の license）を MANIFEST より先に読む",
           ids(libraries["parented-library"]) == ["MIT"]
           and source_of(libraries["parented-library"]) == "Maven の repository の pom（org.example.parented:parent:5.0）", libraries["parented-library"])
    # LGPL-2.1 の頁の URL だけでは、「only」か「or later」かが分からない（推測で埋めない）。書かれていた物は property に残す
    declared = {item["name"]: item["value"] for item in libraries["bundle-library"]["properties"]}.get("ses:license-declared", "")
    report("MANIFEST の Bundle-License（折返しと複数。版の分からない LGPL は NOASSERTION）",
           ids(libraries["bundle-library"]) == ["BSD-3-Clause", "NOASSERTION"] and "lgpl-2.1" in declared, libraries["bundle-library"])
    report("LICENSE の file の文と、表の groupId", ids(libraries["text-library"]) == ["MIT"] and libraries["text-library"]["group"] == "org.example.text"
           and libraries["text-library"]["version"] == "3.1-RC1", libraries["text-library"])
    report("分からない license は NOASSERTION", ids(libraries["silent-library"]) == ["NOASSERTION"], libraries["silent-library"])
    assets = {item["name"]: item for item in application["components"] if not item.get("group")}
    table = json.load(open(os.path.join(HERE, "bundled-components.json"), encoding="utf-8"))
    report("同梱の frontend・font・data が全てある", sorted(assets) == sorted(item["name"] for item in table["components"]) and "jquery" in assets
           and "IPAexGothic" in assets, sorted(assets))
    files_of = lambda item: [entry for entry in item.get("properties", []) if entry["name"] == "ses:file"]
    report("複数の file から成る物は hashes を持たず、file ごとの SHA-256 を property に持つ",
           all(("hashes" in item) == (len(files_of(item)) == 1) and files_of(item) for item in assets.values())
           and len(files_of(assets["bootstrap"])) == 2 and "hashes" in assets["jquery"], {name: item.get("hashes") for name, item in assets.items()})
    report("既定の表では、同梱の dompurify は repo の表と同じく Apache-2.0 を選んである（選ばない時の OR の expression は source_cases が見る）",
           assets["dompurify"]["licenses"] == [{"license": {"id": "Apache-2.0"}}]
           and {item["name"]: item["value"] for item in assets["dompurify"]["properties"]}.get("ses:license-declared") == "Apache-2.0; MPL-2.0",
           assets["dompurify"])
    packages = {item["name"]: item for item in image["components"]}
    report("image の OS の package（削除済みを除く）", sorted(packages) == ["amazon-rds-ca-global-bundle", "gcc-12-base", "libc6", "libgcc-s1", "openjdk-jre",
                                                                     "ses-manager-pro", "ubuntu"], sorted(packages))
    bundle = open(os.path.join(ROOT, "infra", "rds-ca", "global-bundle.pem"), "rb").read()
    authority = packages["amazon-rds-ca-global-bundle"]
    properties = {item["name"]: item["value"] for item in authority["properties"]}
    report("RDS の証明書の束（同梱の公開の CA）", authority["type"] == "data" and ids(authority) == ["NOASSERTION"]
           and authority["hashes"] == [{"alg": "SHA-256", "content": generate_sbom.sha256(bundle)}]
           and re.match(r"\d{4}-\d{2}-\d{2}\Z", authority["version"]) is not None
           and properties["ses:certificates"] == str(bundle.count(b"-----BEGIN CERTIFICATE-----"))
           and properties["ses:truststore-sha256"] == generate_sbom.sha256(b"fixture truststore\n")
           and authority["externalReferences"][0]["url"].startswith("https://"), authority)
    report("移行用の image にも RDS の証明書の束", "amazon-rds-ca-global-bundle" in {item["name"] for item in read("image-migrator.cdx.json")["components"]})
    # 利用者の決定（license-allowances.json の delegations）が無い時は、copyright がある dpkg の package も NOASSERTION。copyright の中の
    # License: 欄は参考の property にだけ残す（決定がある時は delegation_cases が確かめる）
    image_properties = lambda item: {entry["name"]: entry["value"] for entry in item.get("properties", [])}
    report("dpkg の package の purl と license（決定が無ければ NOASSERTION。copyright の License: 欄は参考に残し、同じ source の symbolic link の先も読む）",
           packages["libc6"]["purl"] == "pkg:deb/ubuntu/libc6@2.35-0ubuntu3?arch=amd64&distro=ubuntu-22.04"
           and ids(packages["libc6"]) == ["NOASSERTION"] and ids(packages["libgcc-s1"]) == ["NOASSERTION"]
           and image_properties(packages["libc6"]) == {"ses:license-referenced": "LGPL-2.1+; BSD-3-clause",
                                                       "ses:license-source": "/usr/share/doc/libc6/copyright", "ses:source-package": "glibc 2.35-0ubuntu3"}
           and image_properties(packages["libgcc-s1"]) == {
               "ses:license-referenced": "GPL-3+", "ses:source-package": "gcc-12 12-20220319-1ubuntu1",
               "ses:license-source": "/usr/share/doc/gcc-12-base/copyright（/usr/share/doc/libgcc-s1 の symbolic link を辿った）"}, packages)
    # source の入手先（D7）: dpkg の package は license に依らず全て、Source: 欄の source package の Ubuntu の頁（binary の名前ではない）
    refs = lambda item: [entry["url"] for entry in item.get("externalReferences", []) if entry.get("comment") == "source の入手先"]
    report("dpkg の package の source の入手先は、Source: 欄の source package の名前と版の Ubuntu の頁（決定が無く NOASSERTION の物も）",
           refs(packages["libc6"]) == ["https://launchpad.net/ubuntu/+source/glibc/2.35-0ubuntu3"]
           and refs(packages["libgcc-s1"]) == refs(packages["gcc-12-base"]) == ["https://launchpad.net/ubuntu/+source/gcc-12/12-20220319-1ubuntu1"],
           {name: refs(item) for name, item in packages.items()})
    report("JRE と、その source の入手先（Eclipse Adoptium の公式の tag。release の file の版から作る）",
           ids(packages["openjdk-jre"]) == ["GPL-2.0-only WITH Classpath-exception-2.0"] and packages["openjdk-jre"]["version"] == "21.0.5"
           and refs(packages["openjdk-jre"]) == ["https://github.com/adoptium/temurin21-binaries/releases/tag/jdk-21.0.5%2B11",
                                                 "https://github.com/adoptium/jdk21u/tree/jdk-21.0.5+11_adopt"], packages["openjdk-jre"])
    alpine = {item["name"]: item for item in read("image-clamav.cdx.json")["components"]}
    report("Alpine の package と ClamAV の版", ids(alpine["busybox"]) == ["GPL-2.0-only"] and alpine["musl"]["purl"].startswith("pkg:apk/alpine/musl@1.2.5-r9")
           and alpine["clamav"]["version"] == "1.4.7", alpine)
    report("apk の package は license が GPL 等の系統の物だけ aports の commit の入手先を持ち、ClamAV 本体は上流の tag を持つ",
           refs(alpine["busybox"]) == ["https://gitlab.alpinelinux.org/alpine/aports/-/tree/" + "2" * 40] and refs(alpine["musl"]) == []
           and refs(alpine["clamav"]) == ["https://github.com/Cisco-Talos/clamav/tree/clamav-1.4.7",
                                          "https://github.com/Cisco-Talos/clamav/releases/download/clamav-1.4.7/clamav-1.4.7.tar.gz"]
           and "clamav-signatures" not in alpine,
           {name: refs(item) for name, item in alpine.items()})
    with open(os.path.join(world.sbom, "THIRD-PARTY-NOTICES.txt"), encoding="utf-8") as stream:
        text = stream.read()
    lacking_section = text.split("3. license の全文をこの一式に含めていない物")[1]
    report("license の一覧に全文・不足・NOTICE がある", "Permission is hereby granted, free of charge" in text and "Sample notice" in text
           and "- station_names 2026-12-08 : LicenseRef-ekidata-agreement" in lacking_section, text[-2000:])
    # 駅名の data は駅データ.jp の物。規約は出典の明記を求めないが、一覧の出所に任意の表示として書く
    report("駅名の data の出所（駅データ.jp）を一覧に書く",
           "- station_names 2026-12-08 : LicenseRef-ekidata-agreement（出典: 駅データ.jp（https://ekidata.jp/ 、" in text, text[:3000])
    # 同梱の物の licenseText は、JAR の licenses/ の下の公式の文を写し、その path を出所に書く（全文を含めていない物には出ない）
    report("同梱の物の license の全文（JAR の licenses/ の下の公式の文）を写す",
           "IPAexGothic 004.01（licenses/IPA_Font_License_Agreement_v1.0.txt）" in text and "IPA Font License Agreement v1.0" in text
           and "bootstrap 5.3.3（licenses/bootstrap-5.3.3-LICENSE.txt）" in text and "@popperjs/core 2.11.8（licenses/popperjs-core-2.11.8-LICENSE.txt）" in text
           and "IPAexGothic" not in lacking_section and "bootstrap" not in lacking_section and "jquery" not in lacking_section, lacking_section)
    # date-fns 2.19.0 の公式の LICENSE.md は名前と link だけなので、後の版の公式の全文を足した（両方を写し、全文に数えるのは後の物）
    report("licenseText の配列は全てを写す（date-fns の 2.19.0 の表示と、2.23.0 の MIT の全文）",
           "date-fns 2.19.0（licenses/date-fns-2.19.0-LICENSE.txt）" in text and "date-fns 2.19.0（licenses/date-fns-2.23.0-LICENSE.txt）" in text
           and "Copyright (C) 2020 Sasha Koss and Lesha Koss" in text and "date-fns" not in lacking_section, lacking_section)
    report("決定の無い時は、dpkg の package を NOASSERTION と書くと一覧に書く（委ねたとは書かない）",
           "あります（この一覧では NOASSERTION と書きました）。" in text and "LicenseRef-debian-copyright" not in text, text[:3000])
    source_section = text.split("4. source の入手先")[1] if "4. source の入手先" in text else ""
    # 申し出の文は、相手（どなたからでも）・期間（最後に提供した日から少なくとも 3 年と、それより長い保守の期間）・中身（機械で読める完全な
    # 写し）・費用（媒体と送付の実費まで）・連絡先（渡した会社名と宛先だけ）を書く（利用者の決定 D8。行の折返しは除いて比べる）
    report("一覧の 4 節に、提供元の書面の申し出（どなたからの求めにも・最後に提供した日から少なくとも 3 年と保守の期間・完全な写し・実費）を書く",
           "提供元は、この版を最後に提供した日から少なくとも 3 年の間（この製品の保守を提供する期間がそれより長い時は、その期間が終わるまで）、"
           "どなたからの求めにも応じて、この節の物の対応する source code の完全な写しを、機械で読める形で提供します。費用は、媒体と送付の実費を"
           "超えません。" in source_section.replace("\n", "")
           and "契約の窓口" not in text and "受け取った方" not in text and "納品の日" not in text, source_section[:1500])
    report("申し出の連絡先には、渡した提供元の会社名と宛先（複数の行）だけが出て、確かめた人の名前（checkedBy の値）と置き換えの文は出ない",
           "\n提供元: 株式会社サンプル提供元\n求めの宛先: 〒100-0000 東京都千代田区 サンプル部（自己試験の宛先）\n  source-offer@example.co.jp\n"
           in source_section and re.findall(r"[^\s（）]+@[^\s（）]+", source_section) == ["source-offer@example.co.jp"]
           and DOMPURIFY_ELECTION["checkedBy"] not in text and "正式の版では" not in text, source_section[:1500])
    # 前書きは、この版にある物の種類だけを、開発の用語（dpkg・SBOM の property の名前）でなく業務の言葉で挙げる
    report("4 節の前書きに、この版にある物の種類（系統の license の物・実行環境の OS（Ubuntu）の package・JRE・ClamAV）を業務の言葉で挙げる",
           "この節の物は、次の物です。対応する source code は、各物の下の所から入手できます。\n- license が %s の系統の物（"
           % generate_sbom.COPYLEFT_FAMILIES in source_section
           and "）\n- 実行環境の OS（Ubuntu）の package（license に依らず全て）\n- JRE（Java の実行環境）\n- " + CLAMAV_SCOPE + "\n\n" in source_section
           and "dpkg" not in text and "ses:license" not in text, source_section[:1500])
    report("一覧の 4 節に、image の物の入手先を書く（aports の commit・ClamAV の tag。系統でない musl と、選んだ dompurify は書かない）",
           "- libc6 2.35-0ubuntu3（NOASSERTION）\n  https://launchpad.net/ubuntu/+source/glibc/2.35-0ubuntu3\n" in source_section
           and "- clamav 1.4.7（%s）\n  https://github.com/Cisco-Talos/clamav/tree/clamav-1.4.7\n" % "、".join(CLAMAV_LICENSES) in source_section
           and "- busybox 1.37.0-r13（GPL-2.0-only）" in source_section and "musl" not in source_section and "dompurify" not in source_section
           and "self-test" not in text, source_section)
    # Bundle-License の版の分からない LGPL の URL は license を NOASSERTION にするが、元の名前が系統なので入手先が要る（新 P3-2）
    report("版の分からない LGPL を宣言した library（license は NOASSERTION）も、元の名前が系統なので入手先を書く",
           "- org.example.bundle:bundle-library 2.0（BSD-3-Clause、NOASSERTION）\n"
           "  https://repo1.maven.org/maven2/org/example/bundle/bundle-library/2.0/bundle-library-2.0-sources.jar\n" in source_section, source_section)
    report("JAR に含めた別の物の license の file（<名前>-LICENSE）も全文として写す",
           "org.example.parented:parented-library 5.0（META-INF/vendored-LICENSE）" in text and "Vendored Thing License" in text, text[-3000:])
    gaps = json.load(open(os.path.join(world.sbom, "license-gaps.json"), encoding="utf-8"))
    report("不足の一覧", {"silent-library", "inner-library", "sample-unlisted", "amazon-rds-ca-global-bundle"}
           <= {item["name"].split(":")[-1] for item in gaps["unknownLicense"]}
           and "station_names" not in [item["name"] for item in gaps["unknownLicense"]]
           and {"name": "station_names", "lacking": ["LicenseRef-ekidata-agreement"]}
           in [{"name": item["name"], "lacking": item["lacking"]} for item in gaps["missingText"]]
           and not {"org.example.text:text-library", "IPAexGothic", "bootstrap", "jquery", "frappe-gantt", "date-fns"}
           & {item["name"] for item in gaps["missingText"] + gaps["unknownLicense"]}, gaps)
    lacking = {item["name"]: item["lacking"] for item in gaps["missingText"]}
    # 別の物の license の file（vendored-LICENSE）は、その library 自身の全文にも、固定の文（MPL-2.0 の印を含む）の有無にも数えない
    # （MPL-2.0 の全文に数えないことは、dompurify を選ばない source_cases の材料で見る）
    report("別の物の license の file は、library 自身の全文にも固定の文にも数えない（表で MIT に決まっても全文の不足に残る）",
           lacking.get("org.example.parented:parented-library") == ["MIT"], lacking)
    report("既定の材料（Source: のある dpkg・Temurin の JRE・c: のある apk・版の分かる ClamAV・選んだ dompurify）には、入手先の無い物が無い",
           gaps["missingSource"] == [], gaps["missingSource"])
    blocking = {(item["gap"], item["name"]) for item in gaps["formalBlocking"]}
    report("正式の版を止める不足（NOASSERTION と、全文が要る license で全文の無い物）",
           {("unknownLicense", "org.example.silent:silent-library"), ("missingText", "station_names"), ("missingText", "dompurify")} <= blocking
           and gaps["staleAllowances"] == [], sorted(blocking))
    license_cases(world, gaps)
    maven_license_cases(world)
    election_cases(world)
    source_cases(world)
    image_source_cases(world)
    clamav_cases(world)
    crate_tool_cases(world)
    offer_cases(world)
    deb_copyright_cases()
    delegation_cases(world)
    text_cases()
    again = os.path.join(world.base, "sbom-again")
    call(generate_sbom.main, world.sbom_arguments(again))
    report("同じ入力から同じ byte 列", all(
        open(os.path.join(world.sbom, name), "rb").read() == open(os.path.join(again, name), "rb").read()
        for name in ("THIRD-PARTY-NOTICES.txt", "sbom/application.cdx.json", "sbom/image-app.cdx.json", "sbom/image-clamav.cdx.json")))

    def broken_jar(title, change, text, add=None, **options):
        target = os.path.join(world.base, "broken.jar")
        rewritten_zip(world.jar, target, change)
        if add:
            with zipfile.ZipFile(target, "a") as jar:
                jar.writestr(*add)
        expect(title, generate_sbom.main, world.sbom_arguments(jar=target, **options), 1, text)

    same = lambda name, body: body
    broken_jar("static/lib に file が増えた", same, "表に無い: static/lib/new/new.min.js", ("BOOT-INF/classes/static/lib/new/new.min.js", "x"))
    broken_jar("font が増えた", same, "表に無い: fonts/other.ttf", ("BOOT-INF/classes/fonts/other.ttf", "x"))
    broken_jar("static/lib の file が減った", lambda name, body: None if name.endswith("/jquery.min.js") else body, "JAR に無い: static/lib/jquery/jquery.min.js")
    broken_jar("static/lib の中身が変わった", lambda name, body: body + b"//" if name.endswith("/jquery.min.js") else body, "中身が違う: static/lib/jquery/jquery.min.js")
    broken_jar("groupId の分からない library", same, "maven-groups.txt に足す）: other", ("BOOT-INF/lib/other-1.0.jar", release_fixture.archive([("a", "b")])))
    broken_jar("版の読めない library", same, "library の名前から版を読めない", ("BOOT-INF/lib/other.jar", release_fixture.archive([("a", "b")])))
    broken_jar("開けない library", same, "library を開けない", ("BOOT-INF/lib/other-1.0.jar", "x"))
    broken_jar("表に残った、JAR に無い library", lambda name, body: None if "silent-library" in name else body, "JAR に無い library の行がある: silent-library")
    broken_jar("library の無い JAR（repackage の前）", lambda name, body: None if name.startswith("BOOT-INF/lib/") else body, "JAR に library が無い")
    other = os.path.join(world.base, "other.jar")
    rewritten_zip(world.jar, other, lambda name, body: body + b"\n" if name.endswith("application.yml") else body)
    expect("image の中の JAR が、検査した JAR と違う", generate_sbom.main, world.sbom_arguments(jar=other), 1, "image app の JAR が、検査した release の JAR と違う")
    expect("image が足りない", generate_sbom.main, world.sbom_arguments(names=("app", "migrator")), 1, "--image が足りない: clamav")
    expect("時刻の形", generate_sbom.main, world.sbom_arguments(timestamp="2026-12-01"), 1, "--timestamp")
    strange = os.path.join(world.base, "strange")
    shutil.copytree(os.path.join(world.images, "app"), os.path.join(strange, "app"))
    for name in ("migrator", "clamav"):
        shutil.copytree(os.path.join(world.images, name), os.path.join(strange, name))
    layout = oci_layout.OciLayout(os.path.join(strange, "clamav"))
    path = os.path.join(strange, "clamav", "blobs", "sha256", layout.layers[0]["digest"][7:])
    body = open(path, "rb").read()
    open(path, "wb").write(body[:-1] + bytes([body[-1] ^ 1]))
    expect("層の byte 列が digest と違う", generate_sbom.main, world.sbom_arguments(images=strange), 1, "層の digest が違う")
    lacking = os.path.join(world.base, "lacking")
    for name in ("app", "clamav"):
        shutil.copytree(os.path.join(world.images, name), os.path.join(lacking, name))
    world.layout(lacking, "migrator", without_truststore=True)
    expect("RDS の証明書の truststore の無い image", generate_sbom.main, world.sbom_arguments(images=lacking), 1,
           "image migrator に RDS の証明書の truststore（/app/rds-ca/rds-ca.p12）が無い")
    for title, path, text in (
            ("license の全文の file が JAR に無い", "licenses/none.txt", "license の全文の file が無い（JAR の BOOT-INF/classes/licenses/none.txt）: bootstrap"),
            ("license の全文の path が licenses/ の下でない（repo の path）", "scripts/release/none.txt", "license の全文の path は licenses/ の直下の file"),
            ("license の全文の path が licenses/ の下の dir", "licenses/sub/none.txt", "license の全文の path は licenses/ の直下の file"),
            ("license の全文の path が上を指す", "licenses/../fonts/ipaexg.ttf", "license の全文の path は licenses/ の直下の file")):
        missing_text = json.load(open(os.path.join(HERE, "bundled-components.json"), encoding="utf-8"))
        missing_text["components"][0]["licenseText"] = path
        target = os.path.join(world.base, "bundled.json")
        with open(target, "w", encoding="utf-8") as stream:
            json.dump(missing_text, stream)
        expect(title, generate_sbom.main, world.sbom_arguments(bundled=target), 1, text)
    # 包む側の中の物（bundled）の licenseText も同じ所から読む
    missing_text = json.load(open(os.path.join(HERE, "bundled-components.json"), encoding="utf-8"))
    missing_text["components"][0]["bundled"][0]["licenseText"] = "licenses/none.txt"
    target = os.path.join(world.base, "bundled.json")
    with open(target, "w", encoding="utf-8") as stream:
        json.dump(missing_text, stream)
    expect("含まれる物の license の全文の file が JAR に無い", generate_sbom.main, world.sbom_arguments(bundled=target), 1,
           "license の全文の file が無い（JAR の BOOT-INF/classes/licenses/none.txt）: @popperjs/core")
    for title, value in (("空の配列", []), ("重なる path", ["licenses/bootstrap-5.3.3-LICENSE.txt"] * 2), ("path でも配列でもない", 5)):
        broken = json.load(open(os.path.join(HERE, "bundled-components.json"), encoding="utf-8"))
        broken["components"][0]["licenseText"] = value
        with open(target, "w", encoding="utf-8") as stream:
            json.dump(broken, stream)
        expect("licenseText の形: " + title, generate_sbom.main, world.sbom_arguments(bundled=target), 1, "licenseText は、file の path 1 つか")
    # 名前と link だけの文（date-fns 2.19.0 の公式の LICENSE.md）は、その license の全文に数えない（全文は別の物に付け替えて、全ての file を指す）
    swapped = json.load(open(os.path.join(HERE, "bundled-components.json"), encoding="utf-8"))
    adapter = [item for item in swapped["components"] if item["name"] == "chartjs-adapter-date-fns"][0]
    adapter["bundled"][0]["licenseText"] = ["licenses/date-fns-2.19.0-LICENSE.txt"]
    adapter["licenseText"] = [adapter["licenseText"], "licenses/date-fns-2.23.0-LICENSE.txt"]
    with open(target, "w", encoding="utf-8") as stream:
        json.dump(swapped, stream)
    out = os.path.join(world.base, "sbom-link-only")
    expect("名前と link だけの licenseText（試し）", generate_sbom.main, world.sbom_arguments(out, bundled=target), 0)
    link_only = json.load(open(os.path.join(out, "license-gaps.json"), encoding="utf-8"))
    report("名前と link だけの licenseText は全文に数えず、全文の不足に出す（文は表示として写す）",
           {item["name"]: item["lacking"] for item in link_only["missingText"]}.get("date-fns") == ["MIT"]
           and "chartjs-adapter-date-fns" not in [item["name"] for item in link_only["missingText"]]
           and "date-fns is licensed under the [MIT license]" in open(os.path.join(out, "THIRD-PARTY-NOTICES.txt"), encoding="utf-8").read(),
           link_only["missingText"])


def license_cases(world, gaps):
    """GPL・LGPL の版と「or later」、WITH・OR の expression、正式の版の license の不足と許可の表。"""
    for name, expected in (
            ("GNU Lesser General Public License, Version 2.1", "NOASSERTION"),
            ("GNU Lesser General Public License v3 (or later)", "LGPL-3.0-or-later"),
            ("GNU General Public License v2.0 or later", "GPL-2.0-or-later"),
            ("GPL v3 only", "GPL-3.0-only"),
            ("LGPL-2.1-only", "LGPL-2.1-only"),
            ("GPL2 w/ CPE", "GPL-2.0-only WITH Classpath-exception-2.0"),
            ("GNU General Public License, version 2 only, with the Classpath Exception", "GPL-2.0-only WITH Classpath-exception-2.0"),
            ("GNU GPL with Classpath exception", "NOASSERTION"),
            ("GNU Affero General Public License v3 or later", "NOASSERTION"),
            ("The Apache Software License, Version 2.0", "Apache-2.0")):
        report("license の名前「%s」" % name, generate_sbom.normalized(name) == expected, generate_sbom.normalized(name))
    report("license の全文は、どちらを選んだかを示さない", generate_sbom.from_text(
        "GNU LESSER GENERAL PUBLIC LICENSE\nVersion 2.1, February 1999\nTERMS AND CONDITIONS FOR COPYING\n... or (at your option) any later version.") == ["NOASSERTION"])
    report("短い表示の版と or later", generate_sbom.from_text(
        "This library is licensed under the GNU Lesser General Public License version 2.1 or any later version.") == ["LGPL-2.1-or-later"])
    # GNU の全文を含む LICENSE（MySQL Connector/J の形）で版と例外を決めるのは、全文の前に「製品そのものを版 2 で出す」文と「版 2 だけを選ぶ」
    # 明示があり、最初の全文の見出しが GPL の版 2（Lesser・Library でない）で、GPL-2.0 の全文の印がある時だけ。WITH の形は例外の全文も要る
    full = "\nGNU GENERAL PUBLIC LICENSE\nVersion 2, June 1991\nTERMS AND CONDITIONS FOR COPYING\n... or (at your option) any later version.\n"
    lesser = ("\nGNU LESSER GENERAL PUBLIC LICENSE\nVersion 2.1, February 1999\nthe ordinary GNU General Public License\n"
              "TERMS AND CONDITIONS FOR COPYING\n... or (at your option) any later version.\n")
    released = "This software is released under version 2 of the GNU General Public License (GPLv2), as set forth below.\n"
    universal = "This Connector is also subject to the Universal FOSS Exception, version 1.0, at http://oss.oracle.com/licenses/universal-foss-exception.\n"
    foss = ("\nThe Universal FOSS Exception, Version 1.0\nIn addition to the rights set forth in the other license(s), the copyright holders wish to "
            "facilitate interoperability with other software (collectively \"Other FOSS\").\n")
    election = "Election of GPLv2\nOracle elects to use only the General Public License version 2 (GPLv2) at this time.\n"
    commercial = "This software is licensed to you under the Oracle commercial license agreement. Third-party software:\n"
    # 版 3 の見出しは「Version 3, 29 June 2007」の形（日が入る）。exception の語を含まない前書きだけにして、見出しの検査だけで止まることを見る
    lesser3 = ("\nGNU LESSER GENERAL PUBLIC LICENSE\nVersion 3, 29 June 2007\nThis version of the GNU Lesser General Public License incorporates "
               "the terms and conditions of version 3 of the GNU General Public License.\n")
    gpl3 = "\nGNU GENERAL PUBLIC LICENSE\nVersion 3, 29 June 2007\nThe GNU General Public License is a free, copyleft license for software.\n"
    agpl3 = ("\nGNU AFFERO GENERAL PUBLIC LICENSE\nVersion 3, 19 November 2007\n"
             "The GNU Affero General Public License is a free, copyleft license for software.\n")
    for title, text, expected in (
            ("版 2 で出す文・版 2 だけを選ぶ明示・Universal FOSS Exception の名前と全文", released + universal + election + full + foss,
             ["GPL-2.0-only WITH Universal-FOSS-exception-1.0"]),
            ("版 2 で出す文と版 2 だけを選ぶ明示（例外なし）", released + election + full, ["GPL-2.0-only"]),
            ("例外の名前だけで全文が無い（WITH の形にしない）", released + universal + election + full, ["NOASSERTION"]),
            ("選ぶ明示が無い全文（例外の名前だけでは決めない）", released + universal + full + foss, ["NOASSERTION"]),
            ("書き表せない別の例外がある", released + "with the Classpath Exception.\n" + election + full, ["NOASSERTION"]),
            ("選ぶ明示が全文の後にある（前書きでない）", released + full + election, ["NOASSERTION"]),
            ("版 2 で出す文に or later がある", released.replace(", as set", ", or (at your option) any later version, as set") + election + full,
             ["NOASSERTION"]),
            ("選ぶ明示と LGPL-2.1 の全文（版 2 で出す文なし）", election + lesser, ["NOASSERTION"]),
            ("版 2 で出す文と選ぶ明示があっても、全文が LGPL-2.1", released + election + lesser, ["NOASSERTION"]),
            ("商用の license の文・選ぶ明示・第三者の GPL の全文（製品を版 2 で出す文なし）",
             commercial + election + "\nGNU General Public License Version 2.0, June 1991\n" + full, ["NOASSERTION"]),
            ("最初の全文が LGPL-2.1 で、GPL の全文が後にある", released + election + lesser + full, ["NOASSERTION"]),
            ("最初の全文が LGPL-3（版 3 の見出しの形）で、GPL-2 の全文が後にある", released + election + lesser3 + full, ["NOASSERTION"]),
            ("最初の全文が GPL-3（版 3 の見出しの形）で、GPL-2 の全文が後にある", released + election + gpl3 + full, ["NOASSERTION"]),
            ("最初の全文が AGPL-3（版 3 の見出しの形）で、GPL-2 の全文が後にある", released + election + agpl3 + full, ["NOASSERTION"])):
        report("GNU の全文の前書き: " + title, generate_sbom.from_text(text) == expected, generate_sbom.from_text(text))
    entries = generate_sbom.license_entries
    report("license の書き方（id・WITH の expression・OR の expression・名前）",
           entries(["Apache-2.0"]) == [{"license": {"id": "Apache-2.0"}}]
           and entries(["GPL-2.0-only WITH Classpath-exception-2.0"]) == [{"expression": "GPL-2.0-only WITH Classpath-exception-2.0"}]
           and entries([generate_sbom.normalized("EPL 2.0"), generate_sbom.normalized("GPL2 w/ CPE")])
           == [{"expression": "EPL-2.0 OR GPL-2.0-only WITH Classpath-exception-2.0"}]
           and entries(["MIT", "Custom License"]) == [{"license": {"id": "MIT"}}, {"license": {"name": "Custom License"}}])

    formal = os.path.join(world.base, "sbom-formal")
    expect("正式の版は license の不足が残れば失敗する", generate_sbom.main, world.sbom_arguments(formal, formal=True), 1, "正式の納品物に license の不足が残る")
    written = json.load(open(os.path.join(formal, "license-gaps.json"), encoding="utf-8"))
    report("失敗しても、不足の一覧は書いてから止まる", written["formalBlocking"] == gaps["formalBlocking"], written.get("formalBlocking"))
    allowances = [{"gap": item["gap"], "kind": item["kind"], "name": item["name"], "version": item["version"], "reason": "自己試験の材料",
                   "checkedBy": "self-test", "checkedOn": "2026-12-07"} for item in gaps["formalBlocking"]]
    world.allowances = os.path.join(world.base, "allowances.json")
    with open(world.allowances, "w", encoding="utf-8") as stream:
        json.dump({"allowances": allowances, "elections": [DOMPURIFY_ELECTION]}, stream, ensure_ascii=False)
    expect("人が許した不足だけが残る時は、正式の版も通る", generate_sbom.main,
           world.sbom_arguments(os.path.join(world.base, "sbom-allowed"), formal=True, allowances=world.allowances), 0, "止める不足 0 件")
    for title, change, text in (
            ("どの不足にも当たらない許可の行", lambda rows: rows + [dict(rows[0], name="org.example:gone")], "使われない許可"),
            ("許可の行の項目が足りない", lambda rows: [{key: value for key, value in rows[0].items() if key != "checkedBy"}] + rows[1:], "行の項目が違う"),
            ("許可の行の日付の形", lambda rows: [dict(rows[0], checkedOn="2026/12/07")] + rows[1:], "checkedOn は YYYY-MM-DD"),
            ("許可の行が 2 つ", lambda rows: rows + rows[:1], "同じ行が 2 つ")):
        target = os.path.join(world.base, "allowances-bad.json")
        with open(target, "w", encoding="utf-8") as stream:
            json.dump({"allowances": change(list(allowances)), "elections": [DOMPURIFY_ELECTION]}, stream, ensure_ascii=False)
        expect("許可の表: " + title, generate_sbom.main, world.sbom_arguments(os.path.join(world.base, "sbom-bad"), formal=True, allowances=target), 1, text)
    # repo の表の行は、人が確かめて決めた物だけ（本物の JAR と image で使われることは、release の SBOM の生成が確かめる）
    repository = os.path.join(HERE, "license-allowances.json")
    rows, elections = generate_sbom.read_allowances(repository), generate_sbom.read_elections(repository)
    report("repo の人が決めた事柄の表（許可と選択）は形が正しく、選んだ license は宣言の中の物",
           all(row["checkedBy"].strip() for row in rows) and elections and all(row["chosen"] in row["declared"] for row in elections.values()),
           (rows, elections))


def maven_license_cases(world):
    """maven-licenses の表（Maven の repository の pom と親の pom の license）。表に無ければ NOASSERTION のまま（推測で埋めない）、
    表の誤り・使われない行・要らない行は失敗する。"""
    table = json.load(open(world.maven_licenses, encoding="utf-8"))
    row = table["libraries"][0]
    nested_row = table["nested"][0]

    def written(name, rows, nested=None):
        # 材料の JAR の bundle-library は source の入手先が要るので、sources の行は材料の表の物を残す
        path = os.path.join(world.base, name)
        value = {"libraries": rows, "sources": table["sources"]}
        if nested is not None:
            value["nested"] = nested
        with open(path, "w", encoding="utf-8") as stream:
            json.dump(value, stream, ensure_ascii=False)
        return path

    empty = os.path.join(world.base, "sbom-without-maven-licenses")
    expect("表が空でも SBOM は作れる（試し）", generate_sbom.main, world.sbom_arguments(empty, maven_licenses=written("maven-empty.json", [])), 0)
    application = json.load(open(os.path.join(empty, "sbom", "application.cdx.json"), encoding="utf-8"))
    parented = [item for item in application["components"] if item.get("name") == "parented-library"][0]
    sample = [item for item in application["components"] if item.get("name") == "sample-library"][0]
    shaded = [item for item in sample["components"] if item["name"] == "sample-shaded"][0]
    gaps = json.load(open(os.path.join(empty, "license-gaps.json"), encoding="utf-8"))
    license_ids = lambda item: [entry["license"].get("id") or entry["license"].get("name") for entry in item["licenses"]]
    # 別の物の license の file（vendored-LICENSE。Apache の文を含む）では、その library の license を決めない
    report("表に無い library は、親の pom の license が分からず NOASSERTION のまま（別の物の license の file でも決めない）",
           license_ids(parented) == ["NOASSERTION"]
           and "org.example.parented:parented-library" in [item["name"] for item in gaps["unknownLicense"]], parented)
    # 含まれる pom は、groupId も版も JAR と同じでも、nested の行が無ければ JAR の license を継がない
    report("nested の行が無い含まれる pom は、groupId と版が JAR と同じでも NOASSERTION のまま",
           license_ids(shaded) == ["NOASSERTION"] and "org.example.sample:sample-shaded" in [item["name"] for item in gaps["unknownLicense"]], shaded)
    for title, nested, text in (
            ("JAR に含まれない pom の行（含める JAR が違う）", [dict(nested_row, **{"in": "org.example.sample:sample-library:9.9"})],
             "nested に、JAR に含まれない pom の行がある"),
            ("含まれる pom.xml に license がある物の行", [nested_row, dict(nested_row, coordinate="org.example.licensed:licensed-part:3.0")],
             "nested の行は要らない（含まれる pom.xml に license がある）: org.example.licensed:licensed-part:3.0"),
            ("根拠の名前が違う", [dict(nested_row, evidence="guess")], "nested の evidence は"),
            ("Bundle-License の根拠で declaredIn が含める JAR でない", [dict(nested_row, evidence="Bundle-License")],
             "declaredIn を in（MANIFEST を持つ JAR）と同じにする"),
            # inner-library（groupId が違う）と sample-old（版が違う）は JAR に含まれ license も無いので、この規則が無ければ通ってしまう
            ("Bundle-License の根拠で、含まれる部品の groupId が含める JAR と違う",
             [dict(nested_row, coordinate="org.example.inner:inner-library:7.7", evidence="Bundle-License", declaredIn=nested_row["in"])],
             "Bundle-License の行は、含まれる部品の groupId と版が in と同じ物だけ"),
            ("Bundle-License の根拠で、含まれる部品の版が含める JAR と違う",
             [dict(nested_row, coordinate="org.example.sample:sample-old:0.9", evidence="Bundle-License", declaredIn=nested_row["in"])],
             "Bundle-License の行は、含まれる部品の groupId と版が in と同じ物だけ"),
            ("項目が足りない", [{key: value for key, value in nested_row.items() if key != "evidence"}], "nested の行の項目が違う"),
            ("同じ行が 2 つ", [nested_row, nested_row], "nested に同じ行が 2 つある"),
            ("nested が配列でない", {"rows": []}, "nested は配列")):
        expect("maven-licenses の表の nested: " + title, generate_sbom.main,
               world.sbom_arguments(os.path.join(world.base, "sbom-maven-bad"), maven_licenses=written("maven-bad.json", [row], nested)), 1, text)
    bundle_row = dict(nested_row, evidence="Bundle-License", declaredIn=nested_row["in"])
    bundled = os.path.join(world.base, "sbom-maven-bundle-license")
    expect("maven-licenses の表の nested: Bundle-License の根拠で、groupId と版が含める JAR と同じ部品の行は使える", generate_sbom.main,
           world.sbom_arguments(bundled, maven_licenses=written("maven-bundle.json", [row], [bundle_row])), 0)
    sample = [item for item in json.load(open(os.path.join(bundled, "sbom", "application.cdx.json"), encoding="utf-8"))["components"]
              if item.get("name") == "sample-library"][0]
    shaded = [item for item in sample["components"] if item["name"] == "sample-shaded"][0]
    report("Bundle-License の根拠の nested の行は、その行の license になり、出所に MANIFEST の Bundle-License と書く",
           license_ids(shaded) == ["Apache-2.0"]
           and any("の MANIFEST の Bundle-License" in prop["value"] for prop in shaded.get("properties", [])), shaded)
    for title, rows, text in (
            ("JAR に無い library の行", [row, dict(row, coordinate="org.example.gone:gone:1.0")], "JAR に無い library の行がある（版を上げた時は"),
            ("版の違う行（版を上げた後に残った行）", [dict(row, coordinate="org.example.parented:parented-library:4.0")], "JAR に無い library の行がある"),
            ("JAR の pom.xml に license がある library の行", [row, dict(row, coordinate="org.example.sample:sample-library:1.2.3")],
             "行は要らない（JAR の中の pom.xml に license がある）: org.example.sample:sample-library:1.2.3"),
            ("項目が足りない", [{key: value for key, value in row.items() if key != "declaredIn"}], "行の項目が違う"),
            ("coordinate の形", [dict(row, coordinate="org.example.parented:parented-library")], "「groupId:artifactId:版」"),
            ("同じ coordinate が 2 つ", [row, row], "同じ coordinate が 2 つある"),
            ("license が空", [dict(row, licenses=[])], "licenses は"),
            ("name も url も空", [dict(row, licenses=[{"name": " ", "url": ""}])], "licenses は"),
            ("pom の変数が残る", [dict(row, licenses=[{"name": "${license.name}", "url": ""}])], "licenses は")):
        expect("maven-licenses の表: " + title, generate_sbom.main,
               world.sbom_arguments(os.path.join(world.base, "sbom-maven-bad"), maven_licenses=written("maven-bad.json", rows)), 1, text)
    broken = os.path.join(world.base, "maven-broken.json")
    with open(broken, "w", encoding="utf-8") as stream:
        json.dump({"rows": []}, stream)
    expect("maven-licenses の表: libraries の配列が無い", generate_sbom.main,
           world.sbom_arguments(os.path.join(world.base, "sbom-maven-bad"), maven_licenses=broken), 1, "libraries の配列が無い")



# 選べる 2 つの license を宣言する library（自分の license の file は「どちらかを選べる」と書くだけで、どちらの全文でもない）
DUAL_POM = """<project><groupId>org.example.dual</groupId><artifactId>dual-library</artifactId><version>1.0</version>
<licenses><license><name>Apache License, Version 2.0</name><url>https://www.apache.org/licenses/LICENSE-2.0.txt</url></license>
<license><name>MIT License</name><url>https://opensource.org/licenses/MIT</url></license></licenses></project>"""
DUAL_NOTICE = "Dual License Notice\nThis library may be used under the Apache License, Version 2.0 or the MIT License.\n"
# 自己試験の材料（Apache-2.0 の全文の印だけを持つ短い文。本物の全文ではない）
APACHE_TEXT = ("Apache License\nVersion 2.0, January 2004\n\nTERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION\n\n"
               "1. Definitions.\n(self-test material)\n")
# 含める JAR（outer-library）に、選べる 2 つの license を宣言する別の pom（dual-inner）が含まれる形（本物の mybatis の中の javassist の形）
OUTER_POM = """<project><groupId>org.example.outer</groupId><artifactId>outer-library</artifactId><version>1.0</version>
<licenses><license><name>Apache License, Version 2.0</name><url>https://www.apache.org/licenses/LICENSE-2.0.txt</url></license></licenses></project>"""
INNER_DUAL_POM = DUAL_POM.replace("<artifactId>dual-library</artifactId><version>1.0</version>", "<artifactId>dual-inner</artifactId><version>3.0</version>")
# license が MPL-2.0 だけの library と、Apache-2.0 と MPL-2.0 から選べる library
MPL_POM = """<project><groupId>org.example.mpl</groupId><artifactId>mpl-library</artifactId><version>1.0</version>
<licenses><license><name>Mozilla Public License, Version 2.0</name><url>https://www.mozilla.org/MPL/2.0/</url></license></licenses></project>"""
MPL_DUAL_POM = """<project><groupId>org.example.mpl</groupId><artifactId>mpl-dual</artifactId><version>1.0</version>
<licenses><license><name>Apache License, Version 2.0</name><url>https://www.apache.org/licenses/LICENSE-2.0.txt</url></license>
<license><name>Mozilla Public License, Version 2.0</name><url>https://www.mozilla.org/MPL/2.0/</url></license></licenses></project>"""
# license が LGPL・EPL・GPL の library（D7 の系統。GPL の物は入手先の行を書かず、正式の版が止まることを見る）
LGPL_POM = """<project><groupId>org.example.copyleft</groupId><artifactId>lgpl-library</artifactId><version>2.1</version>
<licenses><license><name>LGPL-2.1-only</name><url>https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html</url></license></licenses></project>"""
EPL_POM = """<project><groupId>org.example.copyleft</groupId><artifactId>epl-library</artifactId><version>2.0</version>
<licenses><license><name>EPL 2.0</name><url>https://www.eclipse.org/legal/epl-2.0/</url></license></licenses></project>"""
GPL_POM = """<project><groupId>org.example.copyleft</groupId><artifactId>gpl-library</artifactId><version>3.0</version>
<licenses><license><name>GPL-2.0-only</name><url>https://www.gnu.org/licenses/old-licenses/gpl-2.0.html</url></license></licenses></project>"""
# 版の分からない GNU の物（新 P3-2）: 名前だけの AGPL（license は NOASSERTION）と、pom に license が無く、「or later」の分からない LGPL の
# 全文だけを持つ library（license は NOASSERTION）。どちらも元の名前・文が系統なので、入手先が要る
AGPL_POM = """<project><groupId>org.example.copyleft</groupId><artifactId>agpl-library</artifactId><version>1.0</version>
<licenses><license><name>GNU Affero General Public License v3 or later</name></license></licenses></project>"""
GNU_TEXT_POM = """<project><groupId>org.example.copyleft</groupId><artifactId>gnu-text-library</artifactId><version>1.0</version></project>"""
GNU_TEXT = ("GNU LESSER GENERAL PUBLIC LICENSE\nVersion 2.1, February 1999\nTERMS AND CONDITIONS FOR COPYING\n"
            "... or (at your option) any later version.\n(self-test material)\n")
# repo の表と同じ、同梱の dompurify の選択（既定の人の決定の表に入れる）
DOMPURIFY_ELECTION = {"kind": "同梱の file", "name": "dompurify", "version": "3.4.12", "declared": ["Apache-2.0", "MPL-2.0"], "chosen": "Apache-2.0",
                      "reason": "自己試験の材料（repo の表と同じ選択）", "checkedBy": "self-test", "checkedOn": "2026-12-08"}


def election_cases(world):
    """人が選んだ license（license-allowances.json の elections）と、repo に置いた license の全文（maven-licenses.json の texts と、JAR の
    licenses/ の下の file）。正しく決まる例と、形の誤り・使われない行・宣言の変化で（試しでも）止まる例。"""
    def jar_with(name, extra):
        target = os.path.join(world.base, name)
        shutil.copyfile(world.jar, target)
        with zipfile.ZipFile(target, "a") as jar:
            jar.writestr("BOOT-INF/lib/dual-library-1.0.jar", release_fixture.archive([
                ("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\n\r\n"),
                ("META-INF/maven/org.example.dual/dual-library/pom.xml", DUAL_POM),
                ("META-INF/LICENSE.txt", DUAL_NOTICE)]))
            jar.writestr("BOOT-INF/lib/outer-library-1.0.jar", release_fixture.archive([
                ("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\n\r\n"),
                ("META-INF/maven/org.example.outer/outer-library/pom.xml", OUTER_POM),
                ("META-INF/maven/org.example.dual/dual-inner/pom.xml", INNER_DUAL_POM)]))
            for entry, text in extra:
                jar.writestr(entry, text)
        images = os.path.join(world.base, name + "-images")
        for image in ("app", "migrator", "clamav"):
            world.layout(images, image, jar=target)
        return target, images

    plain, plain_images = jar_with("dual.jar", [])
    texted, texted_images = jar_with("dual-text.jar", [("BOOT-INF/classes/licenses/fixture-apache-2.0.txt", APACHE_TEXT)])
    headed, headed_images = jar_with("dual-heading.jar", [("BOOT-INF/classes/licenses/fixture-apache-heading.txt", "Apache License, Version 2.0\n")])

    def written(name, value):
        target = os.path.join(world.base, name)
        with open(target, "w", encoding="utf-8") as stream:
            json.dump(value, stream, ensure_ascii=False)
        return target

    def maven(texts, sources=None):
        table = json.load(open(world.maven_licenses, encoding="utf-8"))
        table["texts"] = texts
        if sources is not None:
            table["sources"] = sources
        return written("maven-texts.json", table)

    def produced(out):
        application = json.load(open(os.path.join(out, "sbom", "application.cdx.json"), encoding="utf-8"))
        components = {item["name"]: item for item in application["components"]}
        gaps = json.load(open(os.path.join(out, "license-gaps.json"), encoding="utf-8"))
        text = open(os.path.join(out, "THIRD-PARTY-NOTICES.txt"), encoding="utf-8").read()
        return components, gaps, text

    properties = lambda item: {entry["name"]: entry["value"] for entry in item.get("properties", [])}
    lacking = lambda gaps: {item["name"]: item["lacking"] for item in gaps["missingText"]}
    dual_row = {"kind": "library", "name": "org.example.dual:dual-library", "version": "1.0", "declared": ["Apache-2.0", "MIT"],
                "chosen": "Apache-2.0", "reason": "自己試験の材料", "checkedBy": "self-test", "checkedOn": "2026-12-08"}
    bundle_row = dict(dual_row, name="org.example.bundle:bundle-library", version="2.0", declared=["BSD-3-Clause", "NOASSERTION"], chosen="BSD-3-Clause")
    dompurify_row = dict(dual_row, kind="同梱の file", name="dompurify", version="3.4.12", declared=["Apache-2.0", "MPL-2.0"])
    inner_row = dict(dual_row, name="org.example.dual:dual-inner", version="3.0")
    good = [dual_row, bundle_row, dompurify_row, inner_row]
    text_row = {"coordinate": "org.example.dual:dual-library:1.0", "license": "Apache-2.0", "licenseText": "licenses/fixture-apache-2.0.txt",
                "source": "https://example.org/self-test/LICENSE"}

    # 選ぶ前: OR の expression。自分の license の file も、宣言のどれかの license の文と読める時だけ全文に数える（新 P3-4）。「どちらかを
    # 選べる」と書くだけの file は、表示として写すだけで、全文の不足に出る（前は、自分の file があれば全文があるとしていた）
    before = os.path.join(world.base, "sbom-dual")
    expect("選べる 2 つの license の library を足した JAR（選ぶ前）", generate_sbom.main, world.sbom_arguments(before, jar=plain, images=plain_images), 0)
    components, gaps, text = produced(before)
    report("選ぶ前は OR の expression で、どちらの license の文とも読めない自分の file は全文に数えず、全文の不足に出る（文は表示として写す）",
           components["dual-library"]["licenses"] == [{"expression": "Apache-2.0 OR MIT"}]
           and lacking(gaps).get("org.example.dual:dual-library") == ["Apache-2.0", "MIT"] and "Dual License Notice" in text,
           (components["dual-library"], lacking(gaps)))

    # bundle-library で BSD-3-Clause を選ぶと、選ばなかった版の分からない LGPL では入手先を求めないので、材料の表の sources の行は使われない
    # 行になって止まる（試しでも）。選んだ時は、その行を除いた表を使う
    expect("選んで入手先の要らなくなった library の sources の行が残る（試しでも止まる）", generate_sbom.main,
           world.sbom_arguments(os.path.join(world.base, "sbom-elected-stale"), jar=plain, images=plain_images,
                                allowances=written("elections.json", {"allowances": [], "elections": good})), 1,
           "sources に、license が %s の系統の library に当たらない行がある（版を上げた時は、その版の入手先に直す）: "
           "org.example.bundle:bundle-library:2.0" % generate_sbom.COPYLEFT_FAMILIES)
    unsourced = written("maven-unsourced.json", dict(json.load(open(world.maven_licenses, encoding="utf-8")), sources=[]))

    # 選んだ後: component の license は選んだ 1 つ。宣言は ses:license-declared、選んだことは ses:license-elected に残す
    elected = os.path.join(world.base, "sbom-elected")
    expect("人が選んだ license の行がある時（試し）", generate_sbom.main,
           world.sbom_arguments(elected, jar=plain, images=plain_images, maven_licenses=unsourced,
                                allowances=written("elections.json", {"allowances": [], "elections": good})), 0)
    components, gaps, text = produced(elected)
    dual, bundle, dompurify = components["dual-library"], components["bundle-library"], components["dompurify"]
    report("pom の宣言の library は、選んだ license になり、宣言と選んだことを property に残す",
           dual["licenses"] == [{"license": {"id": "Apache-2.0"}}]
           and properties(dual)["ses:license-declared"] == "Apache License, Version 2.0; MIT License"
           and properties(dual)["ses:license-elected"] == "Apache-2.0。提供元が確認（2026-12-08）"
           and properties(dual)["ses:license-source"] == "pom.xml", dual)
    report("MANIFEST の宣言（NOASSERTION を含む）の library も、選べば license が決まり、license の分からない物から外れる",
           bundle["licenses"] == [{"license": {"id": "BSD-3-Clause"}}] and "lgpl-2.1" in properties(bundle)["ses:license-declared"]
           and "org.example.bundle:bundle-library" not in [item["name"] for item in gaps["unknownLicense"]], bundle)
    report("bundled-components.json の宣言の物も、選んだ license になり、宣言を property に残す",
           dompurify["licenses"] == [{"license": {"id": "Apache-2.0"}}] and properties(dompurify)["ses:license-declared"] == "Apache-2.0; MPL-2.0"
           and properties(dompurify)["ses:license-elected"] == "Apache-2.0。提供元が確認（2026-12-08）", dompurify)
    inner = [item for item in components["outer-library"]["components"] if item["name"] == "dual-inner"][0]
    report("含まれる pom（nested）の宣言の物も、選んだ license になり、宣言と選んだことを property に残す（mybatis の中の javassist の形）",
           inner["licenses"] == [{"license": {"id": "Apache-2.0"}}]
           and properties(inner)["ses:license-declared"] == "Apache License, Version 2.0; MIT License"
           and properties(inner)["ses:license-elected"] == "Apache-2.0。提供元が確認（2026-12-08）"
           and "- org.example.dual:dual-inner 3.0 : Apache-2.0（outer-library-1.0.jar に含まれる。宣言は Apache License, Version 2.0・MIT License で、"
               "Apache-2.0 を選んだ。提供元が確認（2026-12-08））" in text, inner)
    raw = open(os.path.join(elected, "sbom", "application.cdx.json"), encoding="utf-8").read()
    names = ("self-test", "license-allowances.json", "maven-licenses.json", "bundled-components.json")
    report("納品物（SBOM と一覧）に、確かめた人の名前と repo の表の名前を出さない（「提供元が確認（日付）」とだけ書く）",
           all(name not in body for body in (raw, text) for name in names), [name for body in (raw, text) for name in names if name in body])
    # 選んだ license が全文の決まった物（Apache-2.0）なら、「どちらかを選べる」と書くだけの自分の file では足りず、その全文が要る
    report("選んだ license が全文の決まった物なら、その全文が一覧に要る（選ばなかった MPL-2.0 の全文は求めない）",
           lacking(gaps).get("org.example.dual:dual-library") == ["Apache-2.0"] and lacking(gaps).get("dompurify") == ["Apache-2.0"]
           and lacking(gaps).get("org.example.dual:dual-inner") == ["Apache-2.0"], lacking(gaps))
    report("一覧の出所に、宣言と選んだ license と、決定の印を書く",
           "- org.example.dual:dual-library 1.0 : Apache-2.0（pom.xml。宣言は Apache License, Version 2.0・MIT License で、Apache-2.0 を選んだ。"
           "提供元が確認（2026-12-08））" in text
           and "- dompurify 3.4.12 : Apache-2.0（file の先頭の comment。宣言は Apache-2.0・MPL-2.0 で、Apache-2.0 を選んだ。提供元が確認（2026-12-08））" in text,
           text[:3000])

    # 正式の版では、選んだ license の全文が無い物は formalBlocking に残り、止まる
    formal = os.path.join(world.base, "sbom-elected-formal")
    expect("選んだ license の全文が無い時、正式の版は止まる", generate_sbom.main,
           world.sbom_arguments(formal, jar=plain, images=plain_images, formal=True, maven_licenses=unsourced,
                                allowances=written("elections.json", {"allowances": [], "elections": good})),
           1, "正式の納品物に license の不足が残る")
    blocking = {(item["gap"], item["name"]): item["lacking"] for item in json.load(open(os.path.join(formal, "license-gaps.json"), encoding="utf-8"))["formalBlocking"]
                if item["gap"] == "missingText"}
    report("選んだ license の全文が無い物は、正式の版の formalBlocking に残る（library・含まれる pom・同梱の file）",
           blocking.get(("missingText", "org.example.dual:dual-library")) == ["Apache-2.0"]
           and blocking.get(("missingText", "org.example.dual:dual-inner")) == ["Apache-2.0"]
           and blocking.get(("missingText", "dompurify")) == ["Apache-2.0"], blocking)

    # 選んだ license が全文の決まっていない物（MIT）でも、自分の文が選んだ license と読めなければ（「どちらかを選べる」と書くだけ）全文の不足に出る
    mit = os.path.join(world.base, "sbom-elected-mit")
    expect("選んだ license が MIT の時（試し）", generate_sbom.main,
           world.sbom_arguments(mit, jar=plain, images=plain_images,
                                allowances=written("elections.json", {"allowances": [], "elections": [dict(dual_row, chosen="MIT"), DOMPURIFY_ELECTION]})), 0)
    _, gaps, _ = produced(mit)
    report("選んだ MIT の文が自分の file に無ければ、全文の不足に出る（選ばなかった方の文や「どちらか」の文では足りない）",
           lacking(gaps).get("org.example.dual:dual-library") == ["MIT"], lacking(gaps))

    # 包む側の中の物（bundled）の宣言も選べる。自分の文が選んだ MIT と読めれば全文の不足に出ず、全文の決まった Apache-2.0 を選べばその全文が要る
    bundled_table = json.load(open(os.path.join(HERE, "bundled-components.json"), encoding="utf-8"))
    bundled_table["components"][0]["bundled"][0]["license"] = ["MIT", "Apache-2.0"]
    bundled_path = written("bundled-dual.json", bundled_table)
    popper_row = dict(dual_row, kind="同梱の file", name="@popperjs/core", version="2.11.8", declared=["MIT", "Apache-2.0"], chosen="MIT")
    for chosen, expected in (("MIT", None), ("Apache-2.0", ["Apache-2.0"])):
        out = os.path.join(world.base, "sbom-bundled-elected")
        expect("包む側の中の物の宣言から %s を選んだ時（試し）" % chosen, generate_sbom.main,
               world.sbom_arguments(out, jar=plain, images=plain_images, bundled=bundled_path,
                                    allowances=written("elections.json", {"allowances": [], "elections": [dict(popper_row, chosen=chosen), DOMPURIFY_ELECTION]})), 0)
        components, gaps, text = produced(out)
        popper = components["bootstrap"]["components"][0]
        report("包む側の中の物の宣言から %s を選ぶと、その license と決定の印になり、全文の扱いが選んだ license に従う" % chosen,
               popper["licenses"] == [{"license": {"id": chosen}}] and properties(popper)["ses:license-declared"] == "MIT; Apache-2.0"
               and properties(popper)["ses:license-elected"] == "%s。提供元が確認（2026-12-08）" % chosen
               and "- @popperjs/core 2.11.8 : %s（bootstrap に含まれる。宣言は MIT・Apache-2.0 で、%s を選んだ。提供元が確認（2026-12-08））" % (chosen, chosen) in text
               and lacking(gaps).get("@popperjs/core") == expected, (popper, lacking(gaps)))

    # repo に置いた全文（maven-licenses.json の texts）で、選んだ license の全文を補う
    supplied = os.path.join(world.base, "sbom-supplied")
    expect("repo に置いた全文の行がある時（試し）", generate_sbom.main,
           world.sbom_arguments(supplied, jar=texted, images=texted_images, maven_licenses=maven([text_row], sources=[]),
                                allowances=written("elections.json", {"allowances": [], "elections": good})), 0)
    components, gaps, text = produced(supplied)
    report("repo に置いた全文を一覧に写し、出所（JAR の中の path と公式の URL）を書く。全文の不足から外れる",
           "org.example.dual:dual-library 1.0（licenses/fixture-apache-2.0.txt（https://example.org/self-test/LICENSE））" in text
           and "(self-test material)" in text and "org.example.dual:dual-library" not in lacking(gaps), lacking(gaps))

    for title, elections, text in (
            ("どの物にも当たらない行", good + [dict(dual_row, name="org.example.gone:gone")], "elections に、どの物にも当たらない行がある"),
            ("版の違う行（版を上げた後に残った行）", [dict(dual_row, version="0.9")], "どの物にも当たらない行がある（版を上げた時は、人が宣言を見て選び直す）: org.example.dual:dual-library 0.9"),
            ("分類の違う行", [dict(dompurify_row, kind="library")], "elections に、どの物にも当たらない行がある"),
            ("宣言が今と違う（順が違う）", [dict(dual_row, declared=["MIT", "Apache-2.0"])], "declared が、今の宣言と違う"),
            ("宣言が今と違う（同梱の file）", [dict(dompurify_row, declared=["Apache-2.0", "MIT"])], "declared が、今の宣言と違う"),
            ("chosen が宣言に無い", [dict(dual_row, chosen="BSD-3-Clause")], "chosen は、declared の中の SPDX の id"),
            ("chosen が NOASSERTION", [dict(bundle_row, chosen="NOASSERTION")], "chosen は、declared の中の SPDX の id"),
            ("chosen が SPDX の id でない", [dict(dual_row, declared=["Apache-2.0", "Custom"], chosen="Custom")], "chosen は、declared の中の SPDX の id"),
            ("項目が足りない", [{key: value for key, value in dual_row.items() if key != "reason"}], "elections の行の項目が違う"),
            ("余分な項目", [dict(dual_row, note="x")], "elections の行の項目が違う"),
            ("空の項目", [dict(dual_row, checkedBy=" ")], "elections の行に空の項目がある"),
            ("declared が 1 つ", [dict(dual_row, declared=["Apache-2.0"])], "declared は、2 つ以上の重ならない license の配列"),
            ("declared が重なる", [dict(dual_row, declared=["Apache-2.0", "Apache-2.0"])], "declared は、2 つ以上の重ならない license の配列"),
            ("declared が配列でない", [dict(dual_row, declared="Apache-2.0 OR MIT")], "declared は、2 つ以上の重ならない license の配列"),
            ("kind の名前", [dict(dual_row, kind="image の OS の package（app）")], "elections の kind は"),
            ("日付の形", [dict(dual_row, checkedOn="2026/12/08")], "elections の checkedOn は YYYY-MM-DD"),
            ("同じ物の行が 2 つ", [dual_row, dict(dual_row, reason="別の理由")], "elections に同じ物の行が 2 つある"),
            ("elections が配列でない", {"dual": dual_row}, "elections は配列")):
        expect("人が選んだ license の行（試しでも止まる）: " + title, generate_sbom.main,
               world.sbom_arguments(os.path.join(world.base, "sbom-elections-bad"), jar=plain, images=plain_images,
                                    allowances=written("elections-bad.json", {"allowances": [], "elections": elections})), 1, text)

    for title, texts, text in (
            ("JAR に無い library の行", [text_row, dict(text_row, coordinate="org.example.gone:gone:1.0")], "texts に、JAR に無い library の行がある"),
            ("版の違う行", [dict(text_row, coordinate="org.example.dual:dual-library:0.9")], "texts に、JAR に無い library の行がある"),
            ("library の license に無い license", [dict(text_row, license="BSD-3-Clause")], "texts の license が、library の license に無い"),
            ("全文がその license の文と読めない", [dict(text_row, license="MIT")], "texts の全文が、その license の文と読めない"),
            ("全文の決まった license で、全文の印が足りない（見出しだけ）", [dict(text_row, licenseText="licenses/fixture-apache-heading.txt")],
             "texts の全文が、その license の文と読めない"),
            ("全文の file が JAR に無い", [dict(text_row, licenseText="licenses/none.txt")],
             "license の全文の file が無い（JAR の BOOT-INF/classes/licenses/none.txt）: org.example.dual:dual-library:1.0"),
            ("licenses/ の下でない path", [dict(text_row, licenseText="static/lib/jquery/jquery.min.js")], "license の全文の path は licenses/ の直下の file"),
            ("項目が足りない", [{key: value for key, value in text_row.items() if key != "source"}], "texts の行の項目が違う"),
            ("空の項目", [dict(text_row, license="")], "texts の行に空の項目がある"),
            ("coordinate の形", [dict(text_row, coordinate="org.example.dual:dual-library")], "texts の coordinate は"),
            ("license が SPDX の id でない", [dict(text_row, license="Custom License")], "texts の license は SPDX の id"),
            ("license が WITH の形", [dict(text_row, license="GPL-2.0-only WITH Classpath-exception-2.0")], "texts の license は SPDX の id"),
            ("source が https でない", [dict(text_row, source="http://example.org/LICENSE")], "texts の source は"),
            ("同じ行が 2 つ", [text_row, text_row], "texts に同じ行が 2 つある"),
            ("texts が配列でない", {"rows": []}, "texts は配列"),
            ("どの表も指さない licenses/ の file", [], "どの表も指さない license の file がある: licenses/fixture-apache-2.0.txt")):
        on_heading = isinstance(texts, list) and texts and texts[0].get("licenseText") == "licenses/fixture-apache-heading.txt"
        expect("repo に置いた全文の行（試しでも止まる）: " + title, generate_sbom.main,
               world.sbom_arguments(os.path.join(world.base, "sbom-texts-bad"), jar=headed if on_heading else texted,
                                    images=headed_images if on_heading else texted_images, maven_licenses=maven(texts)), 1, text)


def source_cases(world):
    """source の入手の知らせ（利用者の決定 D7）。license が generate_sbom.COPYLEFT_FAMILIES の系統の library（選んだ物は選んだ license
    だけで数え、選んでいない物は NOASSERTION にした元の名前・文も数える）の入手先（maven-licenses.json の sources）を、SBOM の
    externalReferences と一覧の 4 節に書く。library と同梱の物の入手先が無ければ、試しでも止まる（許可の表では許せない）。選ばなかった方の
    license では求めない。表の形の誤りと使われない行も試しでも止まる。"""
    target = os.path.join(world.base, "copyleft.jar")
    shutil.copyfile(world.jar, target)
    with zipfile.ZipFile(target, "a") as jar:
        for group, artifact, version, pom in (("mpl", "mpl-library", "1.0", MPL_POM), ("mpl", "mpl-dual", "1.0", MPL_DUAL_POM),
                                              ("copyleft", "lgpl-library", "2.1", LGPL_POM), ("copyleft", "epl-library", "2.0", EPL_POM),
                                              ("copyleft", "gpl-library", "3.0", GPL_POM), ("copyleft", "agpl-library", "1.0", AGPL_POM)):
            jar.writestr("BOOT-INF/lib/%s-%s.jar" % (artifact, version), release_fixture.archive([
                ("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\n\r\n"), ("META-INF/maven/org.example.%s/%s/pom.xml" % (group, artifact), pom)]))
        jar.writestr("BOOT-INF/lib/gnu-text-library-1.0.jar", release_fixture.archive([
            ("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\n\r\n"),
            ("META-INF/maven/org.example.copyleft/gnu-text-library/pom.xml", GNU_TEXT_POM), ("META-INF/LICENSE.txt", GNU_TEXT)]))
    images = os.path.join(world.base, "copyleft-images")
    for image in ("app", "migrator", "clamav"):
        world.layout(images, image, jar=target)

    def written(name, value):
        path = os.path.join(world.base, name)
        with open(path, "w", encoding="utf-8") as stream:
            json.dump(value, stream, ensure_ascii=False)
        return path

    def run(out, sources=None, elections=(), code=0, text="", formal=False, allowances=()):
        # 渡した行は、材料の表の行（bundle-library）に足す（配列でない物は、そのまま置き換えて形の誤りを見る）
        table = json.load(open(world.maven_licenses, encoding="utf-8"))
        if isinstance(sources, list):
            table["sources"] = table["sources"] + sources
        elif sources is not None:
            table["sources"] = sources
        expect("source の入手先: " + out, generate_sbom.main,
               world.sbom_arguments(os.path.join(world.base, out), jar=target, images=images, maven_licenses=written("maven-sources.json", table),
                                    allowances=written("elections-copyleft.json", {"allowances": list(allowances), "elections": list(elections)}),
                                    formal=formal),
               code, text)

    def produced(out):
        out = os.path.join(world.base, out)
        components = {item["name"]: item for item in json.load(open(os.path.join(out, "sbom", "application.cdx.json"), encoding="utf-8"))["components"]}
        gaps = json.load(open(os.path.join(out, "license-gaps.json"), encoding="utf-8"))
        return components, gaps, open(os.path.join(out, "THIRD-PARTY-NOTICES.txt"), encoding="utf-8").read()

    refs = lambda item: [entry["url"] for entry in item.get("externalReferences", [])]
    row = lambda coordinate, *urls: {"coordinate": coordinate, "urls": list(urls)}
    mpl = row("org.example.mpl:mpl-library:1.0", "https://example.org/self-test/mpl-library-1.0-sources.jar", "https://example.org/self-test/tree/1.0")
    dual = row("org.example.mpl:mpl-dual:1.0", "https://example.org/self-test/mpl-dual-1.0-sources.jar")
    lgpl = row("org.example.copyleft:lgpl-library:2.1", "https://repo1.maven.org/maven2/org/example/copyleft/lgpl-library/2.1/lgpl-library-2.1-sources.jar")
    epl = row("org.example.copyleft:epl-library:2.0", "https://example.org/self-test/epl-library/tree/v2.0")
    gpl = row("org.example.copyleft:gpl-library:3.0", "https://example.org/self-test/gpl-library-3.0-sources.jar")
    agpl = row("org.example.copyleft:agpl-library:1.0", "https://example.org/self-test/agpl-library-1.0-sources.jar")
    gnu_text = row("org.example.copyleft:gnu-text-library:1.0", "https://example.org/self-test/gnu-text-library/tree/1.0")
    stopped = "source の入手先の無い library・同梱の物がある（試しでも止める。maven-licenses.json の sources に行を足すか、選べる license を選ぶ）: "
    election = {"kind": "library", "name": "org.example.mpl:mpl-dual", "version": "1.0", "declared": ["Apache-2.0", "MPL-2.0"], "chosen": "MPL-2.0",
                "reason": "自己試験の材料", "checkedBy": "self-test", "checkedOn": "2026-12-08"}
    apache = dict(election, chosen="Apache-2.0")

    # 表に行が無い時: library と同梱の物の入手先は JAR と表だけで決まるので、試しでも止まる（出力と不足の一覧は書いてから止まる）。選ばない
    # 複数の license は 1 つでも系統の物なら対象（同梱の dompurify も）。版の分からない GNU の物（NOASSERTION）も、元の名前・文で対象にする
    run("sbom-d7-none", elections=[], code=1, text=stopped)
    _, gaps, text = produced("sbom-d7-none")
    missing = {(item["kind"], item["name"]): item["license"] for item in gaps["missingSource"]}
    report("入手先の無い物を missingSource に出す（MPL・LGPL・EPL・GPL の library、選ばない Apache-2.0 OR MPL-2.0 の library と同梱の物、"
           "名前だけの AGPL と「or later」の分からない LGPL の全文で NOASSERTION にした library）",
           missing == {("library", "org.example.mpl:mpl-library"): ["MPL-2.0"], ("library", "org.example.mpl:mpl-dual"): ["Apache-2.0", "MPL-2.0"],
                       ("library", "org.example.copyleft:lgpl-library"): ["LGPL-2.1-only"], ("library", "org.example.copyleft:epl-library"): ["EPL-2.0"],
                       ("library", "org.example.copyleft:gpl-library"): ["GPL-2.0-only"], ("同梱の file", "dompurify"): ["Apache-2.0", "MPL-2.0"],
                       ("library", "org.example.copyleft:agpl-library"): ["NOASSERTION"],
                       ("library", "org.example.copyleft:gnu-text-library"): ["NOASSERTION"]}
           and "gpl-library" not in text.split("4. source の入手先")[1], missing)
    # 別の物の license の file（vendored-LICENSE。MPL-2.0 の印を含む）は、MPL-2.0 の全文に数えない（選ばない dompurify は MPL-2.0 の全文が要る）
    report("別の物の license の file の MPL-2.0 の印を、MPL-2.0 の全文に数えない",
           "MPL-2.0" in {item["name"]: item["lacking"] for item in gaps["missingText"]}.get("dompurify", []), gaps["missingText"])
    # 正式の版も止まる。入手先の無い物は許可の表の gap に書けないので、許せない
    run("sbom-d7-none-formal", elections=[], formal=True, code=1, text=stopped)
    _, gaps, _ = produced("sbom-d7-none-formal")
    report("入手先の無い GPL の library は、正式の版の formalBlocking に残る",
           ("missingSource", "org.example.copyleft:gpl-library") in {(item["gap"], item["name"]) for item in gaps["formalBlocking"]}, gaps["formalBlocking"])
    rows =[{"gap": "missingSource", "kind": "library", "name": "org.example.copyleft:gpl-library", "version": "3.0", "reason": "自己試験の材料",
             "checkedBy": "self-test", "checkedOn": "2026-12-08"}]
    table = json.load(open(world.maven_licenses, encoding="utf-8"))
    expect("入手先の無い物を許可の表で許す行は、形の誤りで止まる", generate_sbom.main,
           world.sbom_arguments(os.path.join(world.base, "sbom-d7-allow"), jar=target, images=images, maven_licenses=written("maven-sources.json", table),
                                allowances=written("allow-source.json", {"allowances": rows, "elections": []}), formal=True),
           1, "license-allowances.json の gap は unknownLicense か missingText")

    # license の分からない物（NOASSERTION の AGPL）の許可の行は、source の入手先の求めを消さない（新 P3-2）
    unknown = {"gap": "unknownLicense", "kind": "library", "name": "org.example.copyleft:agpl-library", "version": "1.0", "reason": "自己試験の材料",
               "checkedBy": "self-test", "checkedOn": "2026-12-08"}
    run("sbom-d7-unknown-allowed", sources=[mpl, dual, lgpl, epl, gpl, gnu_text], elections=[election, DOMPURIFY_ELECTION], allowances=[unknown],
        formal=True, code=1, text=stopped + "org.example.copyleft:agpl-library 1.0")
    _, gaps, _ = produced("sbom-d7-unknown-allowed")
    found = {(item["gap"], item["name"]) for item in gaps["formalBlocking"] if item["name"] == unknown["name"]}
    report("license の分からない物を許しても、名前が AGPL の library の入手先の不足は formalBlocking に残る",
           ("missingSource", unknown["name"]) in found and ("unknownLicense", unknown["name"]) not in found, gaps["formalBlocking"])
    remaining, stale = generate_sbom.blocking({"unknownLicense": [dict(unknown, license=["NOASSERTION"])], "missingText": [],
                                               "missingSource": [dict(unknown, license=["NOASSERTION"])]}, [unknown])
    report("正式の版を止める不足の計算でも、unknownLicense の許可は missingSource を消さない",
           [(item["gap"], item["name"]) for item in remaining] == [("missingSource", unknown["name"])] and stale == [], remaining)

    # 全ての行がある時: SBOM の externalReferences と一覧の 4 節。MPL-2.0 を選んだ物にも要る
    run("sbom-d7-all", sources=[mpl, dual, lgpl, epl, gpl, agpl, gnu_text], elections=[election, DOMPURIFY_ELECTION])
    components, gaps, text = produced("sbom-d7-all")
    section = text.split("4. source の入手先")[1]
    report("系統の license の library の入手先を、SBOM の externalReferences（distribution と注記）と一覧の 4 節に書く",
           components["mpl-library"]["externalReferences"] == [{"type": "distribution", "url": url, "comment": "source の入手先"} for url in mpl["urls"]]
           and refs(components["lgpl-library"]) == lgpl["urls"] and refs(components["epl-library"]) == epl["urls"]
           and refs(components["gpl-library"]) == gpl["urls"] and refs(components["mpl-dual"]) == dual["urls"]
           and "- org.example.mpl:mpl-library 1.0（MPL-2.0）\n  https://example.org/self-test/mpl-library-1.0-sources.jar\n"
               "  https://example.org/self-test/tree/1.0\n" in section
           and "- org.example.copyleft:lgpl-library 2.1（LGPL-2.1-only）\n  " + lgpl["urls"][0] + "\n" in section
           and "- org.example.copyleft:epl-library 2.0（EPL-2.0）\n" in section and "- org.example.mpl:mpl-dual 1.0（MPL-2.0）\n" in section
           and "dompurify" not in section and gaps["missingSource"] == [], (gaps["missingSource"], section[:1500]))
    report("版の分からない GNU の物（NOASSERTION）の入手先も、SBOM と一覧の 4 節に書く",
           refs(components["agpl-library"]) == agpl["urls"] and refs(components["gnu-text-library"]) == gnu_text["urls"]
           and "- org.example.copyleft:agpl-library 1.0（NOASSERTION）\n  " + agpl["urls"][0] + "\n" in section
           and "- org.example.copyleft:gnu-text-library 1.0（NOASSERTION）\n  " + gnu_text["urls"][0] + "\n" in section, section[:2000])
    # 選べる宣言から Apache-2.0 を選んだ物は、選ばなかった MPL-2.0 では求めない（入手先の行も要らず、あれば使われない行で止まる）
    run("sbom-d7-apache", sources=[mpl, lgpl, epl, gpl, agpl, gnu_text], elections=[apache, DOMPURIFY_ELECTION])
    components, gaps, text = produced("sbom-d7-apache")
    report("選ばなかった方の license（MPL-2.0）では入手先を求めない（library と同梱の物）",
           "externalReferences" not in components["mpl-dual"] and "externalReferences" not in components["dompurify"]
           and gaps["missingSource"] == [] and "mpl-dual" not in text.split("4. source の入手先")[1], gaps["missingSource"])
    run("sbom-d7-unused", sources=[mpl, dual, lgpl, epl, gpl], elections=[apache, DOMPURIFY_ELECTION], code=1,
        text="sources に、license が %s の系統の library に当たらない行がある" % generate_sbom.COPYLEFT_FAMILIES)
    run("sbom-d7-other", sources=[mpl, lgpl, epl, gpl, row("org.example.sample:sample-library:1.2.3", "https://example.org/self-test/1.2.3")],
        elections=[apache, DOMPURIFY_ELECTION], code=1, text="系統の library に当たらない行がある（版を上げた時は、その版の入手先に直す）: org.example.sample:sample-library:1.2.3")
    for title, sources, text in (
            ("項目が足りない", [{"coordinate": mpl["coordinate"]}], "sources の行の項目が違う"),
            ("前の形の license の項目", [dict(mpl, license="MPL-2.0")], "sources の行の項目が違う"),
            ("coordinate の形", [dict(mpl, coordinate="org.example.mpl:mpl-library")], "sources の coordinate は"),
            ("URL が無い", [dict(mpl, urls=[])], "sources の urls は"),
            ("https でない URL", [dict(mpl, urls=["http://example.org/1.0/x.jar"])], "sources の urls は"),
            ("重なる URL", [dict(mpl, urls=[mpl["urls"][0]] * 2)], "sources の urls は"),
            ("版を含まない URL", [dict(mpl, urls=["https://example.org/self-test/tree/main"])], "sources の urls は、coordinate の版（1.0）を含む"),
            ("Maven Central の別の版の置き場所", [dict(lgpl, urls=[lgpl["urls"][0].replace("/2.1/", "/2.1.1/").replace("-2.1-", "-2.1.1-")])],
             "sources の Maven Central の URL は、coordinate の sources の JAR の置き場所"),
            ("同じ coordinate が 2 つ", [mpl, mpl], "sources に同じ coordinate が 2 つある"),
            ("sources が配列でない", {"rows": []}, "sources は配列")):
        run("sbom-d7-bad（%s）" % title, sources=sources, elections=[election, DOMPURIFY_ELECTION], code=1, text=text)

    # 系統の判定（SPDX の id・WITH・apk の L: の expression・書かれたままの名前と英国式の Licence の綴り。Apache・MIT・LicenseRef・NOASSERTION
    # 等は当たらない）。NOASSERTION にした物は、宣言の元の名前（declared）で判定する
    needs = generate_sbom.needs_source
    report("D7 の系統の判定（EUPL・CPL・OSL・Sleepycat と Licence の綴りを含む）",
           all(needs([name]) for name in ("GPL-2.0-only", "LGPL-2.1-or-later", "AGPL-3.0-only", "EPL-2.0", "MPL-2.0", "CDDL-1.1",
                                          "GPL-2.0-only WITH Classpath-exception-2.0", "MIT AND GPL-2.0-or-later", "GPLv2",
                                          "GNU Lesser General Public License", "Eclipse Public License - v 1.0", "CDDL + GPLv2 with classpath exception",
                                          "EUPL-1.2", "CPL-1.0", "OSL-3.0", "Sleepycat", "European Union Public Licence v. 1.2",
                                          "Common Public License Version 1.0", "Open Software License 3.0", "GNU General Public Licence",
                                          "GNU Lesser General Public Licence, version 2.1", "Mozilla Public Licence 2.0"))
           and not any(needs([name]) for name in ("Apache-2.0", "MIT", "BSD-3-Clause", "LicenseRef-debian-copyright", "NOASSERTION", "IPA",
                                                  "Sample License", "CC0-1.0", "BSL-1.0", "PostgreSQL", "OpenSSL", "MIT-0", "Zlib", "ISC",
                                                  "Boost Software License 1.0", "Python Software Foundation License"))
           and needs(["Apache-2.0", "MPL-2.0"]) and not needs(["Apache-2.0"])
           and needs(["NOASSERTION"], ["GNU Affero General Public License v3 or later"]) and not needs(["NOASSERTION"], ["NOASSERTION"])
           and not needs(["NOASSERTION"], ["The Apache Software License, Version 2.0"]))
    report("系統の名前の list は、一覧と失敗の文に書く名前と揃う",
           generate_sbom.COPYLEFT_FAMILIES == "GPL・LGPL・AGPL・EPL・MPL・CDDL・EUPL・CPL・OSL・Sleepycat"
           and all(needs([name]) for name in generate_sbom.COPYLEFT_FAMILIES.split("・")))


def image_source_cases(world):
    """image の物の source の入手先を作れない時（新 P3-3・P3-8）: Source: 欄を読めない dpkg の package・Ubuntu でない配布の dpkg の package・
    Eclipse Adoptium でない JRE・c: 欄の無い apk の package・版の分からない ClamAV。試しは報告だけで続け（image の物は本物の image でしか
    決まらない）、正式の版は、他の不足を全て許しても止まる。"""
    def changed(entries, path, change):
        return [(name, change(body) if name == path else body) for name, body in entries]

    saved = release_fixture.DEBIAN, release_fixture.ALPINE, release_fixture.CLAMAV_BASE
    images, partial = os.path.join(world.base, "unsourced-images"), os.path.join(world.base, "unsourced-partial-images")
    try:
        # app: libc6 の Source: 欄の版の括弧の中に空白がある（読めない）・JRE の配布元が Eclipse Adoptium でない
        release_fixture.DEBIAN = changed(changed(saved[0], "var/lib/dpkg/status", lambda body: body.replace(b"Source: glibc\n", b"Source: glibc (2.35 0ubuntu3)\n")),
                                         "opt/java/openjdk/release", lambda body: body.replace(b'IMPLEMENTOR="Eclipse Adoptium"', b'IMPLEMENTOR="Sample"'))
        world.layout(images, "app")
        world.layout(partial, "app")
        # migrator: Ubuntu でない配布の dpkg の package
        release_fixture.DEBIAN = changed(saved[0], "etc/os-release", lambda body: b'ID=debian\nVERSION_ID="12"\n')
        world.layout(images, "migrator", padding=64)
        world.layout(partial, "migrator", padding=64)
        # clamav: busybox（GPL-2.0-only）の c: 欄が無い・base の image に版の tag が無い
        release_fixture.ALPINE = changed(saved[1], "lib/apk/db/installed", lambda body: body.replace(b"c:" + b"2" * 40 + b"\n", b""))
        release_fixture.CLAMAV_BASE = "docker.io/clamav/clamav@sha256:" + "0" * 64
        world.layout(images, "clamav")
    finally:
        release_fixture.DEBIAN, release_fixture.ALPINE, release_fixture.CLAMAV_BASE = saved
    shutil.copytree(os.path.join(world.images, "clamav"), os.path.join(partial, "clamav"))
    expected = {("image の OS の package（app）", "libc6"), ("image の JRE（app）", "openjdk-jre"), ("image の OS の package（migrator）", "libc6"),
                ("image の OS の package（migrator）", "libgcc-s1"), ("image の OS の package（migrator）", "gcc-12-base"),
                ("image の OS の package（clamav）", "busybox"), ("image の application（clamav）", "clamav")}
    trial = os.path.join(world.base, "sbom-unsourced")
    expect("image の物の入手先を作れない時（試しは報告だけで続ける）", generate_sbom.main, world.sbom_arguments(trial, images=images), 0,
           "source の入手先が無い: libc6 2.35-0ubuntu3（image の OS の package（app）・NOASSERTION）")
    gaps = json.load(open(os.path.join(trial, "license-gaps.json"), encoding="utf-8"))
    report("入手先を作れない image の物を、全て missingSource に出す", {(item["kind"], item["name"]) for item in gaps["missingSource"]} == expected,
           gaps["missingSource"])
    app = {item["name"]: item for item in json.load(open(os.path.join(trial, "sbom", "image-app.cdx.json"), encoding="utf-8"))["components"]}
    properties = lambda item: {entry["name"]: entry["value"] for entry in item.get("properties", [])}
    report("Source: 欄を読めない package は、binary の名前で入手先を作らず、source package も書かない（同じ image の他の package は今まで通り）",
           "externalReferences" not in app["libc6"] and "ses:source-package" not in properties(app["libc6"])
           and [entry["url"] for entry in app["libgcc-s1"]["externalReferences"]] == ["https://launchpad.net/ubuntu/+source/gcc-12/12-20220319-1ubuntu1"],
           (app["libc6"], app["libgcc-s1"]))
    formal = os.path.join(world.base, "sbom-unsourced-formal")
    expect("image の物の入手先を作れない時、正式の版は止まる", generate_sbom.main,
           world.sbom_arguments(formal, images=images, formal=True, allowances=world.allowances), 1, "正式の納品物に license の不足が残る")
    blocking = json.load(open(os.path.join(formal, "license-gaps.json"), encoding="utf-8"))["formalBlocking"]
    report("入手先を作れない image の物は、全て正式の版の formalBlocking に残る",
           {(item["kind"], item["name"]) for item in blocking if item["gap"] == "missingSource"} == expected, blocking)
    # clamav は本物の材料のまま（他の不足は world.allowances が全て許す）にして、入手先の不足だけで止まることを見る
    formal = os.path.join(world.base, "sbom-unsourced-partial-formal")
    expect("他の不足を全て許しても、image の物の入手先の不足だけで正式の版は止まる", generate_sbom.main,
           world.sbom_arguments(formal, images=partial, formal=True, allowances=world.allowances), 1, "正式の納品物に license の不足が残る")
    gaps = json.load(open(os.path.join(formal, "license-gaps.json"), encoding="utf-8"))
    report("その時の formalBlocking は、入手先の不足だけ（使われない許可の行も無い）",
           {(item["gap"], item["kind"], item["name"]) for item in gaps["formalBlocking"]}
           == {("missingSource", kind, name) for kind, name in expected if "clamav" not in kind} and gaps["staleAllowances"] == [], gaps)


def clamav_cases(world):
    """ClamAV の license（上流の tag の COPYING.txt と COPYING/ の文で確かめた値。全てに従う）、UnRAR の library の有無で UnRAR の license を
    入れるか、ウイルスの定義（署名）を一式に含めないこと（image にあれば試しでも正式でも止まる）、表の版と base の版、表の形。"""
    properties = lambda item: {entry["name"]: entry["value"] for entry in item.get("properties", [])}
    image = json.load(open(os.path.join(world.sbom, "sbom", "image-clamav.cdx.json"), encoding="utf-8"))
    clamav = {item["name"]: item for item in image["components"]}["clamav"]
    text = open(os.path.join(world.sbom, "THIRD-PARTY-NOTICES.txt"), encoding="utf-8").read()
    gaps = json.load(open(os.path.join(world.sbom, "license-gaps.json"), encoding="utf-8"))
    with open(os.path.join(HERE, "image-licenses.json"), encoding="utf-8") as stream:
        table = json.load(stream)
    crates = table["clamav"]["crates"]
    unrar = "image にある（/usr/lib/libclamunrar.so.12、/usr/lib/libclamunrar_iface.so.12）"
    report("ClamAV の license は確かめた値（GPL-2.0-only と COPYING/ の license の全てを AND の expression。UnRAR の library があれば UnRAR も）",
           clamav["licenses"] == [{"expression": " AND ".join(CLAMAV_LICENSES)}]
           and properties(clamav) == {"ses:license-source": "ClamAV 1.4.7 の公式の source の COPYING.txt と COPYING/", "ses:unrar": unrar,
                                      "ses:signatures": "含めていない（ClamAV が起動の時に、配布元か社内の mirror・proxy から取る）",
                                      "ses:rust-crates": "%d 件（この component の components）" % len(crates["rows"]),
                                      "ses:rust-standard-library": "この component の components（版の番号は記録されていない）"}
           and [item["name"] for item in image["components"] if item["type"] == "data"] == [], clamav)
    report("一覧の 1 節の ClamAV の行に、license・base の image・COPYING の文・UnRAR の有無を書き、署名の行は無い",
           "- clamav 1.4.7 : %s（base の image（%s）。license は ClamAV 1.4.7 の公式の source の COPYING.txt と COPYING/ の文（2 節）。"
           "UnRAR の部品（libclamunrar）は %s。組み込まれた Rust の部品（crate）は [%s] の行、組み込まれた Rust の標準 library は [%s] の行）\n"
           % ("、".join(CLAMAV_LICENSES), release_fixture.CLAMAV_BASE, unrar, generate_sbom.CRATE_KIND, generate_sbom.RUST_STD_KIND) in text
           and "clamav-signatures" not in text and "/var/lib/clamav" not in text, text[:6000])
    labels = ["[%s] clamav 1.4.7（%s（%s））" % ("%d", row["file"], row["source"]) for row in table["clamav"]["texts"]]
    report("一覧の 2 節に、COPYING.txt と COPYING/ の全ての文（OpenSSL の例外の文と UnRAR の文を含む）を、取った URL と共に写す",
           len(labels) == 13 and all(re.search(re.escape(label).replace("%d", "[0-9]+"), text) for label in labels)
           and "REGARDING OPENSSL" in text and "UnRAR - free utility for RAR archives" in text and "LZMA SDK is written and placed in the public domain" in text,
           [label for label in labels if not re.search(re.escape(label).replace("%d", "[0-9]+"), text)])
    report("一覧の 1 節の注に、全てに従うこと・UnRAR の license がオープンソースの license でないことと制限・署名を含めず起動の時に取ることを"
           "業務の言葉で書く",
           "ClamAV（受け取った file の検査に使う software）は、1 節に並べた license の全てに従います（どれかを選ぶ物ではありません）。" in text
           and "ClamAV の RAR 形式の展開の部品（UnRAR）の license は、オープンソースの license（自由な software の license）では\nありません。" in text
           and "作ることには使えません（2 節の COPYING/COPYING.unrar）。" in text
           and "ClamAV のウイルスの定義（署名）は、この一式に含まれていません（この一覧にも載せていません）。ClamAV が起動のたびに、ClamAV の\n"
           "配布元（または、社内の mirror・proxy）から取ります。" in text
           and not any(term in text for term in ("image-licenses", "satoshi2024", "freshclam", "generate_sbom", "clamav_crates")), text[:6000])
    report("ClamAV は license の分からない物にも入手先の無い物にも出ない",
           not [item for item in gaps["unknownLicense"] + gaps["missingSource"] if item["name"].startswith("clamav")], gaps)

    # libclamav に組み込まれた Rust の部品（crate）: clamav の component の下の component・一覧の 1 節の行・2 節の全文・4 節の入手先（D7）
    kind = generate_sbom.CRATE_KIND
    refs = lambda item: [entry["url"] for entry in item.get("externalReferences", []) if entry.get("comment") == "source の入手先"]
    rows = {(row["name"], row["version"]): row for row in crates["rows"]}
    nested = {(item["name"], item["version"]): item for item in clamav.get("components", []) if item["bom-ref"].startswith("clamav-crate:")}
    registry = lambda row: row["source"] == generate_sbom.CRATE_REGISTRY_SOURCE % (row["name"], row["name"], row["version"])
    report("組み込まれた crate は全て clamav の component の下にあり、bom-ref・purl（crates.io の物だけ）・license（1 つは id、式は expression）は表の通り",
           sorted(nested) == sorted(rows) and len(rows) == len(crates["rows"]) > 100
           and all(item["bom-ref"] == "clamav-crate:%s@%s" % key and item["type"] == "library"
                   and (item.get("purl") == "pkg:cargo/%s@%s" % key) == registry(rows[key]) and ("purl" in item) == registry(rows[key])
                   and item["licenses"] == ([{"license": {"id": rows[key]["license"]}}] if " " not in rows[key]["license"]
                                            else [{"expression": rows[key]["license"]}])
                   for key, item in nested.items()),
           sorted(set(nested) ^ set(rows))[:10])
    copyleft = [key for key, row in rows.items() if generate_sbom.needs_source([row["license"]])]
    tarball = generate_sbom.CLAMAV_TARBALL % ("1.4.7", "1.4.7")
    report("license が D7 の系統の crate（onenote_parser の MPL-2.0）だけ、crate の source（GitHub の commit）と release の tarball を入手先に持ち、"
           "4 節に出る",
           [key[0] for key in copyleft] == ["onenote_parser"]
           and all(refs(nested[key]) == [rows[key]["source"], tarball] and "\n- %s %s（%s）\n  %s\n  %s\n" % (key + (rows[key]["license"], rows[key]["source"], tarball)) in text
                   for key in copyleft)
           and all("externalReferences" not in item for key, item in nested.items() if key not in copyleft)
           and rows[copyleft[0]]["source"].startswith("https://github.com/Cisco-Talos/onenote.rs/tree/"),
           [(key, refs(nested[key])) for key in copyleft])
    lines = ["- %s %s : %s（ClamAV 1.4.7 の公式の source の .cargo/vendor/%s/Cargo.toml%s）" % (
        row["name"], row["version"], row["license"], row["vendor"],
        "（Cargo.toml の宣言は「%s」。「/」は OR と読んだ）" % row["declared"] if row.get("declared") else "") for row in crates["rows"]]
    report("一覧の 1 節に、crate ごとに license の式と、元の宣言（「/」で書いた物）を書く",
           "\n[%s]\n" % kind in text and all(line + "\n" in text for line in lines) and any("「/」は OR と読んだ" in line for line in lines),
           [line for line in lines if line + "\n" not in text][:5])
    labels = []
    for row in crates["rows"]:
        for item in row["texts"]:
            if item["file"] is None:
                label = ("SPDX の標準の文（%s。crate に、この license の文が無いため補った）。著作者（crate の Cargo.toml の authors）: %s"
                         % (item["licenses"][0], item["holders"] or "書かれていない"))
            else:
                label = "ClamAV 1.4.7 の公式の source の .cargo/vendor/%s/%s" % (row["vendor"], item["file"])
            labels.append("%s %s（%s）" % (row["name"], row["version"], label))
    report("一覧の 2 節に、crate の全ての license の文（crate に文の無い物は SPDX の標準の文と著作者）を写す",
           all(label in text for label in labels) and any("SPDX の標準の文" in label for label in labels)
           and "University of Illinois/NCSA Open Source License" in text and "Mozilla Public License Version 2.0" in text,
           [label for label in labels if label not in text][:5])
    report("一覧の 1 節の注に、組み込まれた crate の数と、OR と AND の読み方と、全文の場所を業務の言葉で書く",
           "ClamAV には、Rust の言語で書かれた部品（crate）%d 件と、Rust の標準 library（std・core・alloc 等）が組み込まれています\n"
           "（1 節の「%s」と「%s」）。" % (len(rows), kind, generate_sbom.RUST_STD_KIND) in text
           and "OR で並ぶ物は、どれかを選べる物、AND で並ぶ物は、全てに従う物です" in text, text[:6000])
    report("crate は license の分からない物にも全文の無い物にも入手先の無い物にも出ない",
           not [item for item in gaps["unknownLicense"] + gaps["missingText"] + gaps["missingSource"] if item["kind"] == kind], gaps)

    # libclamav に組み込まれた Rust の標準 library（Cargo.lock に載らない）: 別の行と、clamav の component の下の component。版は番号を書かず
    # （NOASSERTION にも推測にもしない）、全文は crate の行と同じ文（新しい全文を作らない）
    std_kind, std_name = generate_sbom.RUST_STD_KIND, generate_sbom.RUST_STD_NAME
    library = table["clamav"]["rustStandardLibrary"]
    standards = [item for item in clamav.get("components", []) if item["bom-ref"] == "clamav-rust-standard-library"]
    reason = ("std・core・alloc は MIT OR Apache-2.0 だが、一緒に組み込まれる compiler_builtins は MIT AND Apache-2.0 WITH LLVM-exception 等を"
              "含むため、全体を両方の条件で示した")
    report("Rust の標準 library は clamav の component の下の component 1 つで、version を書かず、license は MIT AND Apache-2.0 WITH LLVM-exception の expression",
           len(standards) == 1 and standards[0]["type"] == "library" and standards[0]["name"] == std_name and "version" not in standards[0]
           and "purl" not in standards[0] and library["license"] == "MIT AND Apache-2.0 WITH LLVM-exception" == generate_sbom.RUST_STD_LICENSE
           and standards[0]["licenses"] == [{"expression": "MIT AND Apache-2.0 WITH LLVM-exception"}]
           and standards[0]["description"] == "ClamAV 1.4.7 の build に使われた Rust の標準 library。版の番号は記録されていないため書いていない"
           and standards[0]["copyright"] == library["copyright"] and "LLVM" in library["copyright"]
           and properties(standards[0]) == {"ses:license-source": reason + "（全文は一覧の 2 節）",
                                            "ses:version": "記録されていない（ClamAV 1.4.7 の build に使われた版）"}
           and generate_sbom.NOASSERTION not in json.dumps(standards[0], ensure_ascii=False)
           and len(clamav["components"]) == len(crates["rows"]) + 1, standards)
    std_line = ("\n[%s]\n\n- %s ClamAV 1.4.7 の build に使われた版 : MIT AND Apache-2.0 WITH LLVM-exception（%s。"
                "ClamAV の build に使われた Rust の toolchain から組み込まれ、ClamAV の source の部品の一覧（Cargo.lock）には載らない。"
                "版の番号は記録されていないため書いていない。著作権者: %s）\n" % (std_kind, std_name, reason, library["copyright"]))
    report("一覧の 1 節に、Rust の標準 library の行を、版の番号の代わりに「ClamAV 1.4.7 の build に使われた版」と書き、式の理由を書く（NOASSERTION にしない）",
           std_line in text and "%s NOASSERTION" % std_name not in text, text[text.find("[%s]" % std_kind) - 200:][:1200])
    std_labels = ["%s ClamAV 1.4.7 の build に使われた版（「MIT AND Apache-2.0 WITH LLVM-exception」のうち %s の文。著作権者: %s）"
                  % (std_name, name, library["copyright"]) for name in ("MIT", "Apache-2.0・Apache-2.0 WITH LLVM-exception")]
    referenced = {entry["licenseText"] for row in crates["rows"] for entry in row["texts"]} | {row["licenseText"] for row in table["clamav"]["texts"]}
    report("一覧の 2 節の MIT の文と LLVM の例外付きの Apache-2.0 の文（crate の行と同じ文）に、Rust の標準 library の名前を足し、新しい全文の file を指さない",
           all(label in text for label in std_labels)
           and sorted(item["licenses"] for item in library["texts"]) == [["Apache-2.0", "Apache-2.0 WITH LLVM-exception"], ["MIT"]]
           and sorted(item["licenseText"] for item in library["texts"]) == ["licenses/clamav-1.4.7-crate-adler2-2.0.1-LICENSE-MIT.txt",
                                                                           "licenses/clamav-1.4.7-crate-linux-raw-sys-0.4.13-LICENSE-Apache-2.0_WITH_LLVM-exception.txt"]
           and all(item["licenseText"] in referenced for item in library["texts"]), [label for label in std_labels if label not in text])
    report("一覧の 1 節の注に、Rust の標準 library を別の行にした理由と、版を書かない理由と、std・core・alloc と compiler_builtins の条件を合わせた license を業務の言葉で書く",
           "Rust の標準 library は、ClamAV の build に使われた Rust の toolchain から組み込まれる物で、ClamAV の source の部品の一覧\n"
           "（Cargo.lock）に載らないため、別の行にしました。版の番号は記録されていないため書いていません。license は、std・core・alloc\n"
           "は MIT OR Apache-2.0 ですが、一緒に組み込まれる compiler_builtins が MIT AND Apache-2.0 WITH LLVM-exception 等を含むため、\n"
           "全体を両方の条件（MIT AND Apache-2.0 WITH LLVM-exception）で示しました。全文は 2 節にあります。" in text
           and "license は Rust の project が" not in text, text[:8000])
    report("Rust の標準 library は license の分からない物にも全文の無い物にも入手先の無い物にも出ない",
           not [item for item in gaps["unknownLicense"] + gaps["missingText"] + gaps["missingSource"] if item["kind"] == std_kind], gaps)

    saved = release_fixture.CLAMAV_FILES, release_fixture.CLAMAV_BASE

    def clamav_images(directory, files=None, base=None, placeholder=False, upper=()):
        shutil.rmtree(directory, ignore_errors=True)
        for name in ("app", "migrator"):
            shutil.copytree(os.path.join(world.images, name), os.path.join(directory, name))
        try:
            release_fixture.CLAMAV_FILES = saved[0] if files is None else files
            release_fixture.CLAMAV_BASE = base or saved[1]
            release_fixture.CLAMAV_UPPER = list(upper)
            world.layout(directory, "clamav", placeholder=placeholder)
        finally:
            release_fixture.CLAMAV_FILES, release_fixture.CLAMAV_BASE = saved
            release_fixture.CLAMAV_UPPER = []
        return directory

    # UnRAR の library の無い image: UnRAR の license を入れず、無いことを書く（正式の版も通る）
    images = clamav_images(os.path.join(world.base, "clamav-without-unrar"), [item for item in saved[0] if "libclamunrar" not in item[0]])
    out = os.path.join(world.base, "sbom-without-unrar")
    expect("UnRAR の library の無い ClamAV の image（試し）", generate_sbom.main, world.sbom_arguments(out, images=images), 0)
    without = {item["name"]: item for item in json.load(open(os.path.join(out, "sbom", "image-clamav.cdx.json"), encoding="utf-8"))["components"]}
    text = open(os.path.join(out, "THIRD-PARTY-NOTICES.txt"), encoding="utf-8").read()
    report("UnRAR の library が無ければ、UnRAR の license を SBOM と一覧に入れず、無いことを書く",
           without["clamav"]["licenses"] == [{"expression": " AND ".join(item for item in CLAMAV_LICENSES if item != "LicenseRef-clamav-unrar")}]
           and properties(without["clamav"])["ses:unrar"] == "image に無い（UnRAR の license は含めない）"
           and "UnRAR の部品（libclamunrar）は image に無い（UnRAR の license は含めない）。組み込まれた Rust の部品（crate）は [" in text
           and "ClamAV の RAR 形式の展開の部品（UnRAR）は、この版の image に含まれていないため、その license は載せていません。" in text
           and "UnRAR - free utility" not in text and "COPYING.unrar" not in text and "LicenseRef-clamav-unrar" not in text
           and "REGARDING OPENSSL" in text, (without["clamav"], text[:5000]))
    expect("UnRAR の library の無い ClamAV の image も、正式の版は通る", generate_sbom.main,
           world.sbom_arguments(os.path.join(world.base, "sbom-without-unrar-formal"), images=images, formal=True, allowances=world.allowances),
           0, "止める不足 0 件")

    # ウイルスの定義（署名）の file のある image は、試しでも正式でも止まる（本物でない印の image でも）。後の層で消した（whiteout）署名も、
    # 下の層の blob として一式に入るので止める。拡張子に依らず先頭が CVD・CLD・CUD の header の file と、圧縮・tar の中の物も数える
    header = b"ClamAV-VDB:08 Dec 2026 03-24 -0500:27000:1:90:x:x:builder:1765000000" + b" " * 440 + b"fixture body"
    tar_of = lambda name: release_fixture.layer([(name, header)])[0]
    for title, extra, upper, placeholder, shown in (
            ("署名の dir の CVD", [("var/lib/clamav/main.cvd", header)], (), False, "/var/lib/clamav/main.cvd"),
            ("別の dir の CLD", [("usr/local/share/clamav/daily.cld", header)], (), False, "/usr/local/share/clamav/daily.cld"),
            ("差分の cdiff", [("tmp/daily-27800.cdiff", b"fixture")], (), False, "/tmp/daily-27800.cdiff"),
            ("署名の dir の定義（ndb）", [("var/lib/clamav/local.ndb", b"fixture")], (), False, "/var/lib/clamav/local.ndb"),
            ("署名の dir の PE の import の定義（imp）", [("var/lib/clamav/local.imp", b"fixture")], (), False, "/var/lib/clamav/local.imp"),
            ("大文字の拡張子", [("var/lib/clamav/MAIN.CVD", header)], (), False, "/var/lib/clamav/MAIN.CVD"),
            ("gzip で圧縮した CVD", [("var/lib/clamav/main.cvd.gz", gzip.compress(header, mtime=0))], (), False, "/var/lib/clamav/main.cvd.gz"),
            ("xz で圧縮した CLD（別の dir）", [("opt/sigs/daily.cld.xz", lzma.compress(header))], (), False, "/opt/sigs/daily.cld.xz"),
            ("名前を替えた CVD（header で見る）", [("opt/data/blob.bin", header)], (), False, "/opt/data/blob.bin"),
            ("名前を替えて gzip で圧縮した CVD（header で見る）", [("opt/data/blob.dat", gzip.compress(header, mtime=0))], (), False, "/opt/data/blob.dat"),
            ("名前を替えて tar に入れた CVD（header で見る）", [("opt/data/sigs.bin", tar_of("main.bin"))], (), False, "/opt/data/sigs.bin"),
            ("本物でない印の image の CVD", [("var/lib/clamav/main.cvd", header)], (), True, "/var/lib/clamav/main.cvd"),
            ("後の層で消した CVD（下の層に残る）", [("var/lib/clamav/main.cvd", header), ("var/lib/clamav/daily.cvd", header)],
             [("var/lib/clamav/.wh.main.cvd", b""), ("var/lib/clamav/.wh.daily.cvd", b"")], False, "/var/lib/clamav/daily.cvd"),
            ("後の層で dir ごと消した CVD（不透明の印）", [("var/lib/clamav/main.cvd", header)], [("var/lib/clamav/.wh..wh..opq", b"")], False,
             "/var/lib/clamav/main.cvd"),
            ("本物でない印の image の、後の層で消した CVD", [("var/lib/clamav/main.cvd", header)], [("var/lib/clamav/.wh.main.cvd", b"")], True,
             "/var/lib/clamav/main.cvd")):
        images = clamav_images(os.path.join(world.base, "clamav-signature"), saved[0] + extra, placeholder=placeholder, upper=upper)
        for formal in (False, True):
            out = os.path.join(world.base, "sbom-signature")
            shutil.rmtree(out, ignore_errors=True)
            code, output = call(generate_sbom.main, world.sbom_arguments(out, images=images, formal=formal,
                                                                         allowances=world.allowances if formal else world.default_allowances))
            report("ClamAV の image に署名の file があれば止まる（%s）: %s" % ("正式" if formal else "試し", title),
                   code == 1 and "ClamAV の image にウイルスの定義（署名）の file がある" in output and shown in output
                   and not os.path.exists(os.path.join(out, "THIRD-PARTY-NOTICES.txt")), output)
    # 署名でない file（設定・文書・圧縮した文書・ClamAV の header で始まらない tar）と空の署名の dir は止めない（既定の材料は空の
    # /var/lib/clamav を持つ）
    images = clamav_images(os.path.join(world.base, "clamav-config"), saved[0] + [
        ("etc/clamav/freshclam.conf", b"x"), ("usr/share/doc/x/readme.info", b"x"), ("usr/share/doc/x/changelog.gz", gzip.compress(b"ClamAV 1.4.7\n", mtime=0)),
        ("usr/share/x/data.tar", release_fixture.layer([("x.txt", b"not a database")])[0])])
    expect("署名でない file と空の署名の dir は止めない", generate_sbom.main, world.sbom_arguments(os.path.join(world.base, "sbom-config"), images=images), 0)

    # UnRAR の library を後の層で消しても、下の層の blob として一式に入るので、UnRAR の license を入れ、下の層にあることを書く
    images = clamav_images(os.path.join(world.base, "clamav-unrar-whiteout"),
                           upper=[("usr/lib/.wh.libclamunrar.so.12", b""), ("usr/lib/.wh.libclamunrar_iface.so.12", b"")])
    out = os.path.join(world.base, "sbom-unrar-whiteout")
    expect("UnRAR の library を後の層で消した ClamAV の image（試し）", generate_sbom.main, world.sbom_arguments(out, images=images), 0)
    hidden = {item["name"]: item for item in json.load(open(os.path.join(out, "sbom", "image-clamav.cdx.json"), encoding="utf-8"))["components"]}
    text = open(os.path.join(out, "THIRD-PARTY-NOTICES.txt"), encoding="utf-8").read()
    report("UnRAR の library を後の層で消しても、UnRAR の license を入れ、下の層にあることを書く",
           hidden["clamav"]["licenses"] == clamav["licenses"]
           and "後の層で消されているが、下の層に含まれる" in properties(hidden["clamav"])["ses:unrar"]
           and "UnRAR - free utility" in text and "この版の image に含まれていないため" not in text, (hidden["clamav"], text[:5000]))

    # base の版が表の版と違えば止まる（版を上げた時は、その版の COPYING の文を取り直して表を直す）
    images = clamav_images(os.path.join(world.base, "clamav-other-version"), base="docker.io/clamav/clamav:1.4.8_base@sha256:" + "0" * 64)
    expect("base の ClamAV の版が license の表の版と違う", generate_sbom.main, world.sbom_arguments(images=images), 1,
           "ClamAV の版（base の image の 1.4.8）が、license の表（image-licenses.json）の版（1.4.7）と違う")

    # 表の形（試しでも止まる。本物でない印の ClamAV の image の試しでも、表と全文は確かめる）
    def edited(change):
        changed = json.loads(json.dumps(table))
        change(changed)
        target = os.path.join(world.base, "image-licenses-bad.json")
        with open(target, "w", encoding="utf-8") as stream:
            json.dump(changed, stream, ensure_ascii=False)
        return target

    def row(changed, file_name):
        return [item for item in changed["clamav"]["texts"] if item["file"] == file_name][0]

    texts = lambda changed: changed["clamav"]["texts"]
    section = lambda changed: changed["clamav"]["crates"]
    crate = lambda changed, name: [item for item in section(changed)["rows"] if item["name"] == name][0]
    standard = lambda changed: [item for entry in section(changed)["rows"] for item in entry["texts"] if item["file"] is None][0]
    rust_std = lambda changed: changed["clamav"]["rustStandardLibrary"]
    rust_text = lambda changed, name: [item for item in rust_std(changed)["texts"] if item["licenses"] == [name]][0]
    placeholder = clamav_images(os.path.join(world.base, "clamav-placeholder"), placeholder=True)

    # crate の表（clamav.crates）が無ければ（全文も無い一式）、試しは license の分からない物と入手先の無い物を報告して続け、正式の版は止まる
    jar = os.path.join(world.base, "release-without-crates.jar")
    rewritten_zip(world.jar, jar, lambda name, body: None if re.search(r"/licenses/(?:clamav-[^/]*-crate-|spdx-)", name) else body)
    images = os.path.join(world.base, "images-without-crates")
    for name, padding in (("app", 0), ("migrator", 64)):
        world.layout(images, name, padding=padding, jar=jar)
    shutil.copytree(os.path.join(world.images, "clamav"), os.path.join(images, "clamav"))
    target = edited(lambda c: (c["clamav"].pop("crates"), c["clamav"].pop("rustStandardLibrary")))
    out = os.path.join(world.base, "sbom-without-crates")
    expect("crate の表の無い ClamAV（試しは報告だけで続ける）", generate_sbom.main,
           world.sbom_arguments(out, jar=jar, images=images, image_licenses=target), 0, "source の入手先の無い物 ")
    gaps = json.load(open(os.path.join(out, "license-gaps.json"), encoding="utf-8"))
    text = open(os.path.join(out, "THIRD-PARTY-NOTICES.txt"), encoding="utf-8").read()
    report("crate の表が無ければ、crate を license の分からない物と入手先の無い物にし、一覧に分からないと書く",
           [item["name"] for item in gaps["unknownLicense"] if item["kind"] == kind] == ["clamav-rust-crates"]
           and [item["name"] for item in gaps["missingSource"] if item["kind"] == kind] == ["clamav-rust-crates"]
           and "Rust の言語で書かれた部品（crate）の license は、この版の一覧では分かっていません（NOASSERTION）。" in text
           and generate_sbom.RUST_STD_KIND not in text, (gaps, text[:4000]))
    out = os.path.join(world.base, "sbom-without-crates-formal")
    expect("crate の表の無い ClamAV は、他の不足を全て許しても正式の版で止まる", generate_sbom.main,
           world.sbom_arguments(out, jar=jar, images=images, formal=True, allowances=world.allowances, image_licenses=target), 1,
           "正式の納品物に license の不足が残る")
    blocking = json.load(open(os.path.join(out, "license-gaps.json"), encoding="utf-8"))
    report("その時の formalBlocking は crate の 2 件だけ（使われない許可の行も無い）",
           sorted((item["gap"], item["kind"], item["name"]) for item in blocking["formalBlocking"])
           == [("missingSource", kind, "clamav-rust-crates"), ("unknownLicense", kind, "clamav-rust-crates")] and blocking["staleAllowances"] == [],
           blocking)
    expect("crate の表の無い表と、crate の全文の残る JAR は、試しでも止まる（使われない全文）", generate_sbom.main,
           world.sbom_arguments(image_licenses=target), 1, "どの表も指さない license の file がある: licenses/clamav-1.4.7-crate-")

    for title, change, message in (
            ("全文の SHA-256 が表の値と違う（COPYING）", lambda c: row(c, "COPYING/COPYING.zlib").update(sha256="0" * 64),
             "license の全文の SHA-256 が表の値と違う"),
            ("COPYING の行に sha256 が無い", lambda c: row(c, "COPYING/COPYING.zlib").pop("sha256"), "texts の行の項目が違う"),
            ("sha256 の形", lambda c: row(c, "COPYING.txt").update(sha256="ABC"), "texts の sha256 は"),
            ("crate の表の形", lambda c: c["clamav"].update(crates=[]), "clamav.crates の項目が違う"),
            ("crate の全文の SHA-256 が表の値と違う", lambda c: crate(c, "adler2")["texts"][0].update(sha256="0" * 64),
             "license の全文の SHA-256 が表の値と違う"),
            ("組み込む crate の行が欠ける", lambda c: section(c)["rows"].remove(crate(c, "onenote_parser")), "Cargo.lock の crate の数（196）と合わない"),
            ("組み込まない crate の行が欠ける", lambda c: section(c)["excluded"].pop(), "Cargo.lock の crate の数（196）と合わない"),
            ("crate の行が重なる", lambda c: section(c)["rows"].append(dict(crate(c, "adler2"))), "形が違うか、重なる"),
            ("crate の license に書けない id", lambda c: crate(c, "adler2").update(license="GPL-3.0-only"), "license は SPDX の式"),
            ("crate の license の式の形", lambda c: crate(c, "adler2").update(license="(MIT OR Apache-2.0"), "license は SPDX の式"),
            ("crate の license の式を全文が満たさない", lambda c: crate(c, "adler2").update(license="MIT AND Zlib"), "license の式を満たさない"),
            ("crate の全文の licenses が中身と違う", lambda c: crate(c, "adler2")["texts"][0].update(licenses=["Zlib"]), "全文の中身から分かる license"),
            ("SPDX の標準の文の licenses が file の id でない", lambda c: standard(c).update(licenses=["Apache-2.0"]), "SPDX の標準の文は"),
            ("SPDX の標準の文に著作者の項目が無い", lambda c: standard(c).pop("holders"), "texts の行の項目が違う"),
            ("crate の source が crates.io でも GitHub の commit でもない", lambda c: crate(c, "adler2").update(source="https://example.com/a.crate"),
             "source は crates.io の物"),
            ("crate の余分な項目", lambda c: crate(c, "adler2").update(note="x"), "rows の行の項目が違う"),
            ("crate の表だけで Rust の標準 library の行が無い", lambda c: c["clamav"].pop("rustStandardLibrary"),
             "crates と rustStandardLibrary は、両方書くか、両方書かない"),
            ("Rust の標準 library の行だけで crate の表が無い", lambda c: c["clamav"].pop("crates"),
             "crates と rustStandardLibrary は、両方書くか、両方書かない"),
            ("Rust の標準 library の行に版を書く（推測しない）", lambda c: rust_std(c).update(version="1.80.0"), "rustStandardLibrary の項目が違う"),
            ("Rust の標準 library の行に版を NOASSERTION で書く", lambda c: rust_std(c).update(version=generate_sbom.NOASSERTION),
             "rustStandardLibrary の項目が違う"),
            ("Rust の標準 library の著作権者が空", lambda c: rust_std(c).update(copyright=" "), "rustStandardLibrary の copyright"),
            ("Rust の標準 library の license が NOASSERTION", lambda c: rust_std(c).update(license=generate_sbom.NOASSERTION),
             "rustStandardLibrary の license は SPDX の式"),
            ("Rust の標準 library の license の式を全文が満たさない", lambda c: rust_std(c).update(license="MIT AND Zlib"),
             "rustStandardLibrary の全文が、license の式を満たさない"),
            ("Rust の標準 library の license を std・core・alloc だけの式（MIT OR Apache-2.0）にする",
             lambda c: rust_std(c).update(license="MIT OR Apache-2.0"), "rustStandardLibrary の license は MIT AND Apache-2.0 WITH LLVM-exception"),
            ("Rust の標準 library の LLVM の例外付きの全文が無い（MIT だけ）",
             lambda c: rust_std(c).update(texts=[rust_text(c, "MIT")]), "rustStandardLibrary の全文が、license の式を満たさない"),
            ("Rust の標準 library の全文が無い", lambda c: rust_std(c).update(texts=[]), "rustStandardLibrary の texts は配列"),
            ("Rust の標準 library の全文の SHA-256 が表の値と違う", lambda c: rust_text(c, "MIT").update(sha256="0" * 64),
             "license の全文の SHA-256 が表の値と違う"),
            ("Rust の標準 library の全文の licenses が中身と違う", lambda c: rust_text(c, "MIT").update(licenses=["Apache-2.0"]),
             "rustStandardLibrary の texts の licenses が、全文の中身から分かる license"),
            ("Rust の標準 library の全文が、一式に既にある全文でない", lambda c: rust_text(c, "MIT").update(licenseText="licenses/none.txt"),
             "既に一式にある全文"),
            ("Rust の標準 library の全文が重なる", lambda c: rust_std(c)["texts"].append(dict(rust_text(c, "MIT"))), "既に一式にある全文"),
            ("Rust の標準 library の全文の行の余分な項目", lambda c: rust_text(c, "MIT").update(file="LICENSE-MIT"),
             "rustStandardLibrary の texts の行の項目が違う"),
            ("tarball の URL が版の物でない", lambda c: section(c)["tarball"].update(url=section(c)["tarball"]["url"].replace("1.4.7", "1.4.6")),
             "clamav.crates.tarball"),
            ("署名を確かめた鍵が無い", lambda c: section(c)["tarball"].pop("signingKey"), "clamav.crates.tarball"),
            ("組み込まない理由が決まった物でない", lambda c: section(c)["excluded"][0].update(reasons=["optional"]), "excluded の行は"),
            ("target が Alpine の x86_64 の musl でない", lambda c: section(c).update(target="x86_64-unknown-linux-gnu"), "clamav.crates.target"),
            ("全文がその license の文と読めない", lambda c: row(c, "COPYING/COPYING.YARA").update(license="MIT"), "全文が、その license の文と読めない"),
            ("本体の COPYING.txt の行が無い", lambda c: texts(c).remove(row(c, "COPYING.txt")), "ClamAV 本体の license（COPYING.txt）の行が無い"),
            ("source が版の tag の file でない", lambda c: row(c, "COPYING/COPYING.zlib").update(source=row(c, "COPYING/COPYING.zlib")["source"].replace("1.4.7", "1.4.6")),
             "source は、その版の上流の tag の file"),
            ("license が SPDX の id でも LicenseRef- でもない", lambda c: row(c, "COPYING.txt").update(license="GPLv2"), "license は SPDX の id か LicenseRef-"),
            ("onlyWith が UnRAR の行でない", lambda c: row(c, "COPYING/COPYING.zlib").update(onlyWith="libclamunrar"), "UnRAR の license（COPYING/COPYING.unrar）の行だけ"),
            ("UnRAR の行に onlyWith が無い", lambda c: row(c, "COPYING/COPYING.unrar").pop("onlyWith"), "UnRAR の license（COPYING/COPYING.unrar）の行だけ"),
            ("onlyWith の値が違う", lambda c: row(c, "COPYING/COPYING.unrar").update(onlyWith="libunrar"), "onlyWith は libclamunrar だけ"),
            ("行が無く全文がどの表にも指されない", lambda c: texts(c).remove(row(c, "COPYING/COPYING.zlib")),
             "どの表も指さない license の file がある: licenses/clamav-1.4.7-COPYING.zlib.txt"),
            ("全文の file が JAR に無い", lambda c: row(c, "COPYING/COPYING.zlib").update(licenseText="licenses/none.txt"), "license の全文の file が無い"),
            ("同じ file の行が 2 つ", lambda c: texts(c).append(dict(row(c, "COPYING/COPYING.zlib"))), "（重ならない）"),
            ("余分な項目", lambda c: row(c, "COPYING/COPYING.zlib").update(note="x"), "texts の行の項目が違う"),
            ("clamav の他の行", lambda c: c.update(other={}), "clamav の行だけを持つ"),
            ("版の形", lambda c: c["clamav"].update(version="v1.4.7"), "clamav の version は版")):
        target = edited(change)
        expect("ClamAV の license の表（試しでも止まる）: " + title, generate_sbom.main, world.sbom_arguments(image_licenses=target), 1, message)
        expect("ClamAV の license の表（本物でない印の image の試しでも止まる）: " + title, generate_sbom.main,
               world.sbom_arguments(images=placeholder, image_licenses=target), 1, message)


CRATE_APACHE = "Apache License\nVersion 2.0, January 2004\n\nTERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION\n(self-test)\n"
CRATE_MIT = "Copyright (c) 2026 Alpha Authors\n\nPermission is hereby granted, free of charge, to any person (self-test)\n"
CRATE_MPL = "Mozilla Public License Version 2.0\n==================================\n\n1. Definitions\n(self-test)\n"
CRATE_ZLIB = ("Copyright (c) 2026 Fuzzy Authors\n\nThis software is provided 'as-is', without any express or implied warranty.\n"
              "2. Altered source versions must be plainly marked as such (self-test)\n")
CRATE_GIT = "1" * 40
CRATE_REGISTRY = "registry+https://github.com/rust-lang/crates.io-index"


def crate_tarball(path, version="9.9.9", alpha="1.0.0", fuzzy_license="Zlib", copying_extra=(), beta_license='license = "MPL-2.0"'):
    """ClamAV の release の tarball の形の小さい偽物（clamav_crates.py の試験用。workspace の member と、通常・改名・build・dev・proc-macro・
    Windows だけ・判断の付かない cfg の依存と、版の付いた vendor の dir と、license の file の無い crate を持つ）。"""
    lock = [("alpha", alpha, CRATE_REGISTRY, ["gamma 2.0.0"]), ("beta", "1.2.0", "git+https://github.com/example/beta.git?rev=x#" + CRATE_GIT, []),
            ("builder", "1.0.0", CRATE_REGISTRY, ["gamma 1.0.0"]),
            ("clamav_rust", "0.0.1", None, ["alpha", "beta", "builder", "fuzzy", "macro", "tester", "winonly"]),
            ("fuzzy", "0.1.0", CRATE_REGISTRY, []), ("gamma", "1.0.0", CRATE_REGISTRY, []), ("gamma", "2.0.0", CRATE_REGISTRY, []),
            ("macro", "1.0.0", CRATE_REGISTRY, ["quote"]), ("quote", "1.0.0", CRATE_REGISTRY, []), ("tester", "1.0.0", CRATE_REGISTRY, []),
            ("winonly", "0.1.0", CRATE_REGISTRY, [])]
    lock_text = "version = 4\n"
    for name, item_version, source, dependencies in lock:
        lock_text += '\n[[package]]\nname = "%s"\nversion = "%s"\n' % (name, item_version)
        if source:
            lock_text += 'source = "%s"\n' % source
        if dependencies:
            lock_text += "dependencies = [\n%s]\n" % "".join(' "%s",\n' % entry for entry in dependencies)
    package = lambda name, item_version, extra="": '[package]\nname = "%s"\nversion = "%s"\n%s\n' % (name, item_version, extra)
    vendor = ".cargo/vendor/"
    files = [
        ("Cargo.toml", '[workspace]\nmembers = ["libclamav_rust"]\n'),
        ("Cargo.lock", lock_text),
        ("COPYING.txt", "GNU GENERAL PUBLIC LICENSE (self-test)\n"),
        ("libclamav_rust/Cargo.toml", package("clamav_rust", "0.0.1") + '[lib]\ncrate-type = ["staticlib"]\n\n[dependencies]\nalpha = "1"\n'
         'renamed_beta = { package = "beta", git = "https://github.com/example/beta" }\nmacro = "1"\n\n'
         "[target.'cfg(windows)'.dependencies]\nwinonly = \"0.1\"\n\n[target.'cfg(fuzzing)'.dependencies]\nfuzzy = \"0.1\"\n\n"
         '[build-dependencies]\nbuilder = "1"\n\n[dev-dependencies]\ntester = "1"\n'),
        (vendor + "alpha/Cargo.toml", package("alpha", alpha, 'license = "MIT/Apache-2.0"') + '[dependencies]\ngamma = "2"\n'),
        (vendor + "alpha/LICENSE-APACHE", CRATE_APACHE),
        # BOM と CRLF の文は、BOM を除き LF にして置く
        (vendor + "alpha/LICENSE-MIT", "﻿" + CRATE_MIT.replace("\n", "\r\n")),
        # 試験の dir の license の file は library に入らないので読まない
        (vendor + "alpha/tests/LICENSE-TEST", CRATE_ZLIB),
        (vendor + "beta/Cargo.toml", package("beta", "1.2.0", beta_license)),
        (vendor + "beta/LICENSE", CRATE_MPL),
        (vendor + "builder/Cargo.toml", package("builder", "1.0.0", 'license = "MIT"') + '[dependencies]\ngamma = "1"\n'),
        (vendor + "fuzzy/Cargo.toml", package("fuzzy", "0.1.0", 'license = "%s"' % fuzzy_license)),
        (vendor + "fuzzy/LICENSE-ZLIB", CRATE_ZLIB),
        (vendor + "gamma/Cargo.toml", package("gamma", "1.0.0", 'license = "MIT"')),
        (vendor + "gamma-2.0.0/Cargo.toml", package("gamma", "2.0.0", 'license = "MIT"\nauthors = ["Gamma Dev <gamma@example.com>"]')),
        (vendor + "macro/Cargo.toml", package("macro", "1.0.0", 'license = "MIT"') + '[lib]\nproc-macro = true\n\n[dependencies]\nquote = "1"\n'),
        (vendor + "quote/Cargo.toml", package("quote", "1.0.0", 'license = "MIT"')),
        (vendor + "tester/Cargo.toml", package("tester", "1.0.0", 'license = "MIT"')),
        (vendor + "winonly/Cargo.toml", package("winonly", "0.1.0", 'license = "MIT"')),
    ] + list(copying_extra)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with tarfile.open(path, "w:gz") as tar:
        for name, body in files:
            data = body.encode("utf-8")
            info = tarfile.TarInfo("clamav-%s/%s" % (version, name))
            info.size, info.mtime = len(data), 0
            tar.addfile(info, io.BytesIO(data))
    return path


def crate_tool_cases(world):
    """clamav_crates.py（ClamAV の release の tarball から、libclamav に組み込む crate の license の表と全文を作る・照らす）。辿る依存と辿らない
    依存、「/」の式、版の付いた vendor の dir、license の file の無い crate の SPDX の標準の文、照合の失敗（版・全文・COPYING の文）。"""
    import clamav_crates
    base = os.path.join(world.base, "crate-tool")
    licenses = os.path.join(base, "licenses")
    os.makedirs(licenses)
    shutil.copy(os.path.join(ROOT, "src", "main", "resources", "licenses", "spdx-3.27.0-MIT.txt"), licenses)
    with open(os.path.join(licenses, "clamav-9.9.9-COPYING.txt"), "w", encoding="utf-8", newline="\n") as stream:
        stream.write("GNU GENERAL PUBLIC LICENSE (self-test)\n")
    # 前の版の crate の全文は --write で消す
    with open(os.path.join(licenses, "clamav-9.9.8-crate-old-0.1.0-LICENSE.txt"), "w", encoding="utf-8") as stream:
        stream.write("old\n")
    table = os.path.join(base, "image-licenses.json")
    # Rust の標準 library の行は人が書く（crate の表を作る前からあってよい）。--write はそのまま残し、照合はその全文が crate の行の全文かを見る
    rust_std = {"license": "MIT OR Apache-2.0", "copyright": "Rust の project の貢献者（self-test）", "texts": [
        {"licenses": ["MIT"], "licenseText": "licenses/clamav-9.9.9-crate-alpha-1.0.0-LICENSE-MIT.txt", "sha256": generate_sbom.sha256(CRATE_MIT.encode("utf-8"))},
        {"licenses": ["Apache-2.0"], "licenseText": "licenses/clamav-9.9.9-crate-alpha-1.0.0-LICENSE-APACHE.txt",
         "sha256": generate_sbom.sha256(CRATE_APACHE.encode("utf-8"))}]}
    with open(table, "w", encoding="utf-8") as stream:
        json.dump({"_comment": "self-test", "clamav": {"version": "9.9.9", "texts": [
            {"file": "COPYING.txt", "license": "GPL-2.0-only", "licenseText": "licenses/clamav-9.9.9-COPYING.txt",
             "source": "https://raw.githubusercontent.com/Cisco-Talos/clamav/clamav-9.9.9/COPYING.txt"}], "rustStandardLibrary": rust_std}},
                  stream, ensure_ascii=False)
    tarball = crate_tarball(os.path.join(base, "clamav-9.9.9.tar.gz"))
    arguments = lambda *extra, tar=tarball: ["--tarball", tar, "--table", table, "--licenses", licenses] + list(extra)
    key = "5BADCA2665EF59DCF8A23D8B707F0DB480836771"
    read = lambda path: open(path, "rb").read()
    expect("crate の表: 表に crate の表が無ければ、照合は失敗する", clamav_crates.main, arguments(), 1, "clamav.crates が無い")
    expect("crate の表: --write は署名を確かめた鍵の fingerprint を求める", clamav_crates.main, arguments("--write"), 1, "--signing-key")
    code, output = call(clamav_crates.main, arguments("--write", "--signing-key", key))
    report("crate の表: tarball から作る（Rust の標準 library の行の全文が書いた全文を指していれば、WARN は出ない）",
           code == 0 and "書いた: crate 4 件（組み込まない物 6 件）・全文 4 file" in output and "WARN" not in output, output)
    written = json.load(open(table, encoding="utf-8"))
    report("crate の表: --write は Rust の標準 library の行（人が書く）を変えずに、crates の後に残す",
           written["clamav"].get("rustStandardLibrary") == rust_std and list(written["clamav"]) == ["version", "texts", "crates", "rustStandardLibrary"],
           written["clamav"].get("rustStandardLibrary"))
    crates = written["clamav"]["crates"]
    rows = {(row["name"], row["version"]): row for row in crates["rows"]}
    report("crate の表: 通常の依存と、改名した依存と、判断の付かない cfg（fuzzing）の依存を辿り、版の付いた vendor の dir の crate も読む",
           sorted(rows) == [("alpha", "1.0.0"), ("beta", "1.2.0"), ("fuzzy", "0.1.0"), ("gamma", "2.0.0")]
           and rows.get(("gamma", "2.0.0"), {}).get("vendor") == "gamma-2.0.0", sorted(rows))
    report("crate の表: build・dev の依存、proc-macro、Windows だけの依存と、それらからだけ使われる crate は辿らず、理由を書く",
           crates["excluded"] == [{"name": "builder", "version": "1.0.0", "reasons": ["build-dependencies"]},
                                  {"name": "gamma", "version": "1.0.0", "reasons": ["only-via-excluded"]},
                                  {"name": "macro", "version": "1.0.0", "reasons": ["proc-macro"]},
                                  {"name": "quote", "version": "1.0.0", "reasons": ["only-via-excluded"]},
                                  {"name": "tester", "version": "1.0.0", "reasons": ["dev-dependencies"]},
                                  {"name": "winonly", "version": "0.1.0", "reasons": ["other-target"]}]
           and crates["cargoLock"]["packages"] == 11 and crates["cargoLock"]["workspace"] == ["clamav_rust 0.0.1"], crates["excluded"])
    alpha = rows.get(("alpha", "1.0.0"), {})
    report("crate の表: 「/」の式は OR に直して元の形を残し、全文は file ごとに中身の license を書く（試験の dir の file は読まない）",
           alpha.get("license") == "MIT OR Apache-2.0" and alpha.get("declared") == "MIT/Apache-2.0"
           and [(item["file"], item["licenses"]) for item in alpha.get("texts", [])] == [("LICENSE-APACHE", ["Apache-2.0"]), ("LICENSE-MIT", ["MIT"])]
           and alpha.get("source") == "https://static.crates.io/crates/alpha/alpha-1.0.0.crate", alpha)
    beta = rows.get(("beta", "1.2.0"), {})
    report("crate の表: git の source の crate は GitHub の commit の頁を source にする",
           beta.get("source") == "https://github.com/example/beta/tree/" + CRATE_GIT and beta.get("license") == "MPL-2.0", beta)
    gamma = rows.get(("gamma", "2.0.0"), {}).get("texts")
    report("crate の表: license の file の無い crate は SPDX の標準の文を指し、著作者（mail address を除く）を書く",
           gamma == [{"file": None, "licenses": ["MIT"], "licenseText": "licenses/spdx-3.27.0-MIT.txt",
                      "sha256": generate_sbom.sha256(read(os.path.join(licenses, "spdx-3.27.0-MIT.txt")).replace(b"\r\n", b"\n")),
                      "holders": "Gamma Dev"}], gamma)
    stored = sorted(os.listdir(licenses))
    report("crate の表: 全文を crate の名前・版・path の名前で置き、BOM を除き LF にし、前の版の crate の全文は消す",
           stored == ["clamav-9.9.9-COPYING.txt", "clamav-9.9.9-crate-alpha-1.0.0-LICENSE-APACHE.txt", "clamav-9.9.9-crate-alpha-1.0.0-LICENSE-MIT.txt",
                      "clamav-9.9.9-crate-beta-1.2.0-LICENSE.txt", "clamav-9.9.9-crate-fuzzy-0.1.0-LICENSE-ZLIB.txt", "spdx-3.27.0-MIT.txt"]
           and read(os.path.join(licenses, "clamav-9.9.9-crate-alpha-1.0.0-LICENSE-MIT.txt")) == CRATE_MIT.encode("utf-8"), stored)
    url = generate_sbom.CLAMAV_TARBALL % ("9.9.9", "9.9.9")
    report("crate の表: tarball の URL・SHA-256・大きさ・署名・鍵と、ClamAV の license の文の SHA-256 を書く",
           crates["tarball"] == {"url": url, "sha256": generate_sbom.sha256(read(tarball)), "size": os.path.getsize(tarball), "signature": url + ".sig",
                                 "signingKey": key}
           and written["clamav"]["texts"][0]["sha256"] == generate_sbom.sha256(b"GNU GENERAL PUBLIC LICENSE (self-test)\n"),
           (crates["tarball"], written["clamav"]["texts"]))
    expect("crate の表: 作った表は tarball と合う", clamav_crates.main, arguments(), 0, "OK   表は tarball と合う: crate 4 件")
    # Rust の標準 library の行: 無いか、全文が crate の行の全文でないか、SHA-256 が違えば、照合は止まり、--write は WARN を出す
    saved_table = read(table)

    def standard_library(change):
        edited_table = json.loads(saved_table.decode("utf-8"))
        change(edited_table["clamav"])
        with open(table, "w", encoding="utf-8", newline="\n") as stream:
            stream.write(clamav_crates.dumped(edited_table))

    for title, change, message in (
            ("行が無い", lambda c: c.pop("rustStandardLibrary"), "表に clamav.rustStandardLibrary（Rust の標準 library の行。人が書く）が無い"),
            ("全文が crate の行の全文でない（版を上げて名前が変わった）",
             lambda c: c["rustStandardLibrary"]["texts"][0].update(licenseText="licenses/clamav-9.9.8-crate-alpha-1.0.0-LICENSE-MIT.txt"),
             "Rust の標準 library の全文が、tarball から求めた表の全文（ClamAV の license の文か crate の行が指す物）を指していないか、SHA-256 が違う: "
             "licenses/clamav-9.9.8-crate-alpha-1.0.0-LICENSE-MIT.txt"),
            ("全文の SHA-256 が違う", lambda c: c["rustStandardLibrary"]["texts"][1].update(sha256="0" * 64),
             "SHA-256 が違う: licenses/clamav-9.9.9-crate-alpha-1.0.0-LICENSE-APACHE.txt")):
        standard_library(change)
        expect("crate の表: Rust の標準 library の%sなら、照合は止まる" % title, clamav_crates.main, arguments(), 1, message)
        code, output = call(clamav_crates.main, arguments("--write", "--signing-key", key))
        report("crate の表: Rust の標準 library の%sなら、--write は書いた後に WARN を出す" % title,
               code == 0 and "書いた: crate 4 件" in output
               and any(line.strip().startswith("WARN ") and message in line for line in output.splitlines()), output)
    with open(table, "wb") as stream:
        stream.write(saved_table)
    expect("crate の表: Rust の標準 library の行を戻せば、照合は通る", clamav_crates.main, arguments(), 0, "OK   表は tarball と合う: crate 4 件")
    # 照合の失敗
    other = os.path.join(base, "other")
    expect("crate の表: Cargo.lock の crate の版が表と違えば止まる", clamav_crates.main,
           arguments(tar=crate_tarball(os.path.join(other, "clamav-9.9.9.tar.gz"), alpha="1.0.1")), 1,
           "Cargo.lock の crate の版と表の版が違う: alpha（Cargo.lock 1.0.1・表 1.0.0）")
    expect("crate の表: tarball の ClamAV の版が表と違えば止まる", clamav_crates.main,
           arguments(tar=crate_tarball(os.path.join(other, "clamav-9.9.8.tar.gz"), version="9.9.8")), 1,
           "tarball の ClamAV の版（9.9.8）が、表（image-licenses.json）の版（9.9.9）と違う")
    expect("crate の表: tarball に表の無い ClamAV の license の文があれば止まる", clamav_crates.main,
           arguments(tar=crate_tarball(os.path.join(other, "extra.tar.gz"), copying_extra=[("COPYING/COPYING.new", "new\n")])), 1,
           "表の texts に無い ClamAV の license の文がある（全文を取って行を足す）: COPYING/COPYING.new")
    expect("crate の表: license の式を crate の全文と SPDX の標準の文で満たせなければ止まる", clamav_crates.main,
           arguments(tar=crate_tarball(os.path.join(other, "bsl.tar.gz"), fuzzy_license="BSL-1.0")), 1,
           "crate の license の式を、crate の全文と SPDX の標準の文で満たせない: fuzzy 0.1.0（BSL-1.0・全文 Zlib）")
    expect("crate の表: license の式の無い crate は止まる（人が確かめる）", clamav_crates.main,
           arguments(tar=crate_tarball(os.path.join(other, "undeclared.tar.gz"), beta_license='license-file = "LICENSE"')), 1,
           "crate の Cargo.toml に license の式が無い")
    path = os.path.join(licenses, "clamav-9.9.9-crate-beta-1.2.0-LICENSE.txt")
    original = read(path)
    with open(path, "ab") as stream:
        stream.write(b"changed\n")
    expect("crate の表: repo の crate の全文が tarball の文と違えば止まる", clamav_crates.main, arguments(), 1,
           "全文の file が tarball の文と違うか、無い: licenses/clamav-9.9.9-crate-beta-1.2.0-LICENSE.txt")
    with open(path, "wb") as stream:
        stream.write(original)
    with open(os.path.join(licenses, "clamav-9.9.9-COPYING.txt"), "a", encoding="utf-8") as stream:
        stream.write("changed\n")
    expect("crate の表: repo の ClamAV の license の全文が tarball の文と違えば止まる", clamav_crates.main, arguments(), 1,
           "repo の ClamAV の license の全文が、tarball の文と違う: licenses/clamav-9.9.9-COPYING.txt")


def offer_cases(world):
    """一覧の 4 節の source code の提供の申し出の提供元の会社名と宛先（利用者の決定 D8）。正式の版は値が無ければ何も作らずに止まり、試しは
    置き換えの文にして警告する。値は前後の空白を除き、会社名は 1 行。"""
    for title, offer, text in (
            ("値を渡さない", None, "正式の版には、一覧の 4 節の source code の提供の申し出に書く提供元の会社名と宛先が要る"
                                 "（--source-offer-provider（提供元の会社名）・--source-offer-address（宛先） が空。"),
            ("会社名が空白だけ", (" \t ", OFFER[1]), "（--source-offer-provider（提供元の会社名） が空。"),
            ("宛先が空白と空の行だけ", (OFFER[0], " \n \n"), "（--source-offer-address（宛先） が空。")):
        out = os.path.join(world.base, "sbom-offer-formal")
        expect("申し出の値（正式の版は止まる）: " + title, generate_sbom.main,
               world.sbom_arguments(out, formal=True, allowances=world.allowances, offer=offer), 1, text)
        report("申し出の値が無い正式の版は、何も書かずに止まる: " + title, not os.path.exists(out))
    out = os.path.join(world.base, "sbom-offer-trial")
    expect("申し出の値が無い試しは、置き換えの文にして警告する", generate_sbom.main, world.sbom_arguments(out, offer=None), 0,
           "WARN 試しのため、一覧の 4 節の --source-offer-provider（提供元の会社名）・--source-offer-address（宛先） を置き換えの文にした")
    text = open(os.path.join(out, "THIRD-PARTY-NOTICES.txt"), encoding="utf-8").read()
    report("試しの 4 節は、提供元の会社名と宛先を置き換えの文にする",
           "\n提供元: （正式の版では、提供元の会社名がここに入ります）\n求めの宛先: （正式の版では、提供元の宛先がここに入ります）\n" in text, text[-3000:])
    out = os.path.join(world.base, "sbom-offer-partial")
    expect("宛先だけが無い試し", generate_sbom.main, world.sbom_arguments(out, offer=(OFFER[0], "")), 0,
           "WARN 試しのため、一覧の 4 節の --source-offer-address（宛先） を置き換えの文にした")
    text = open(os.path.join(out, "THIRD-PARTY-NOTICES.txt"), encoding="utf-8").read()
    report("渡した会社名はそのまま書き、無い宛先だけを置き換えの文にする",
           "\n提供元: 株式会社サンプル提供元\n求めの宛先: （正式の版では、提供元の宛先がここに入ります）\n" in text, text[-3000:])
    out = os.path.join(world.base, "sbom-offer-spaced")
    expect("前後に空白のある値と「-」で始まる値（正式の版）", generate_sbom.main,
           world.sbom_arguments(out, formal=True, allowances=world.allowances, offer=("  -株式会社サンプル提供元 ", "\n 〒100-0000 東京都千代田区 \n\n 総務部 \n")),
           0, "止める不足 0 件")
    text = open(os.path.join(out, "THIRD-PARTY-NOTICES.txt"), encoding="utf-8").read()
    report("値の前後の空白と空の行を除き、宛先の 2 行目からは字下げして書く",
           "\n提供元: -株式会社サンプル提供元\n求めの宛先: 〒100-0000 東京都千代田区\n  総務部\n\n" in text, text[-3000:])
    out = os.path.join(world.base, "sbom-offer-crlf")
    expect("宛先の行を CRLF で分けた値（Windows で作った file。正式の版）", generate_sbom.main,
           world.sbom_arguments(out, formal=True, allowances=world.allowances, offer=("株式会社　サンプル提供元", "〒100-0000 東京都千代田区\r\n総務部\r\n")),
           0, "止める不足 0 件")
    text = open(os.path.join(out, "THIRD-PARTY-NOTICES.txt"), encoding="utf-8", newline="").read()
    report("CRLF の改行は行の区切りとして読み、全角の空白は会社名の中にそのまま書く",
           "\n提供元: 株式会社　サンプル提供元\n求めの宛先: 〒100-0000 東京都千代田区\n  総務部\n\n" in text and "\r" not in text, text[-3000:])
    # 会社名と宛先に入れない文字は、分類（C0・C1 の制御文字、双方向の制御文字等の書式の文字、行と段落の区切り）で拒み、文字の番号を示す
    refused = "--source-offer-provider（提供元の会社名）は 1 行で、会社名と宛先は制御文字を含まない（"
    for title, offer, codes in (
            ("会社名が複数の行", ("株式会社サンプル\n提供元", OFFER[1]), "U+000A"),
            ("宛先に C0 の制御文字（tab）", (OFFER[0], "〒100-0000\t東京都"), "U+0009"),
            ("宛先の行の中の CR だけ（CRLF でない）", (OFFER[0], "〒100-0000\r東京都"), "U+000D"),
            ("会社名に C1 の制御文字（NEL）", ("株式会社サンプル\x85提供元", OFFER[1]), "U+0085"),
            ("宛先に C1 の制御文字（CSI）", (OFFER[0], "〒100-0000\x9b東京都"), "U+009B"),
            ("会社名に双方向の制御文字（RLO・PDF）", ("株式会社\u202eサンプル\u202c", OFFER[1]), "U+202C・U+202E"),
            ("会社名に双方向の制御文字（LRE）", ("\u202a株式会社サンプル", OFFER[1]), "U+202A"),
            ("会社名に双方向の制御文字（LRI・PDI）", ("株式会社\u2066サンプル\u2069", OFFER[1]), "U+2066・U+2069"),
            ("宛先に双方向の制御文字（FSI）", (OFFER[0], "〒100-0000\u2068東京都"), "U+2068"),
            ("宛先に方向の印（RLM）", (OFFER[0], "〒100-0000\u200f東京都"), "U+200F"),
            ("宛先に幅の無い空白（U+200B）", (OFFER[0], "〒100-0000\u200b東京都"), "U+200B"),
            ("宛先の行の中の行の区切り（U+2028）", (OFFER[0], "〒100-0000\u2028東京都"), "U+2028"),
            ("宛先の行の中の段落の区切り（U+2029）", (OFFER[0], "〒100-0000\u2029東京都"), "U+2029")):
        out = os.path.join(world.base, "sbom-offer-bad")
        actual, output = call(generate_sbom.main, world.sbom_arguments(out, offer=offer))
        report("申し出の値（試しでも止まる）: " + title, actual == 1 and refused in output and "）: " + codes + "\n" in output
               and not os.path.exists(out), "rc=%s（期待 1: %s）\n%s" % (actual, codes, output))


def deb_copyright_cases():
    """image の dpkg の package の copyright の file（参照された license の名前は参考に残すだけで、license にしない）と、symbolic link。"""
    path = "usr/share/doc/pkg/copyright"
    free = ("This package was debianized by someone.\n\nLicense:\n\n  On Debian systems, the complete text of the GNU General Public License\n"
            "  version 2 can be found in `/usr/share/common-licenses/GPL-2'.\n  The manual is under /usr/share/common-licenses/GFDL-1.3.\n"
            "  See also /usr/share/common-licenses/GPL-2, /usr/share/common-licenses/Unknown-1.0 and /usr/share/common-licenses/LGPL-2.1.\n").encode()
    referred = ["GPL-2", "GFDL-1.3", "Unknown-1.0", "LGPL-2.1"]
    dep5 = (b"Format: https://www.debian.org/doc/packaging-manuals/copyright-format/1.0/\n\nFiles: *\nCopyright: 2020 Someone\nLicense: GPL-2+\n"
            b" On Debian systems, the full text is in /usr/share/common-licenses/GPL-2.\n")
    other = "/usr/share/doc/other/copyright"
    followed = other + "（/usr/share/doc/pkg/copyright の symbolic link を辿った）"
    by_directory = other + "（/usr/share/doc/pkg の symbolic link を辿った）"
    directory = "usr/share/doc/pkg"
    # dpkg の status の package -> source package（同じ source の物だけ辿る。status に無い package は判定できないので辿らない）
    same, different = {"pkg": "src", "other": "src"}, {"pkg": "src", "other": "elsewhere"}
    none = (None, None, [])
    for title, contents, links, origins, expected in (
            ("自由な書式の参照は、名前を参考に残すだけ（現れた順・重ならず・文の終わりの「.」を除く）", {path: free}, {}, {}, ("/" + path, "/" + path, referred)),
            ("参照が無い物", {path: b"Copyright 2020 Someone\nPermission is hereby granted.\n"}, {}, {}, ("/" + path, "/" + path, [])),
            ("DEP-5 の License: 欄と参照も、参考に残すだけ", {path: dep5}, {}, {}, ("/" + path, "/" + path, ["GPL-2+", "GPL-2"])),
            ("copyright の file が相対の symbolic link（同じ source。出所に辿ったことを書く）", {other[1:]: free}, {path: "../other/copyright"}, same,
             (other, followed, referred)),
            ("copyright の file が絶対の symbolic link（同じ source）", {other[1:]: free}, {path: other}, same, (other, followed, referred)),
            ("copyright の file の symbolic link の先が別の source の package（辿らない）", {other[1:]: free}, {path: "../other/copyright"}, different, none),
            ("copyright の file の symbolic link の先の package が status に無い（判定できないので辿らない）", {other[1:]: free}, {path: other}, {"pkg": "src"}, none),
            ("copyright の file の symbolic link の先が copyright でない（common-licenses）", {"usr/share/common-licenses/GPL-2": free},
             {path: "/usr/share/common-licenses/GPL-2"}, same, none),
            ("copyright の file の symbolic link が root の外を指す", {other[1:]: free}, {path: "../../../../../other/copyright"}, same, none),
            ("doc の dir が相対の symbolic link（同じ source の package）", {other[1:]: free}, {directory: "other"}, same, (other, by_directory, referred)),
            ("doc の dir が絶対の symbolic link（同じ source の package）", {other[1:]: free}, {directory: "/usr/share/doc/other"}, same,
             (other, by_directory, referred)),
            ("doc の dir の symbolic link の先が別の source の package（辿らない）", {other[1:]: free}, {directory: "other"}, different, none),
            ("doc の dir の symbolic link の先が入れ子（/usr/share/doc/<名前> の直下でない）", {"usr/share/doc/other/sub/copyright": free,
                                                                                        other[1:]: free}, {directory: "other/sub"}, same, none),
            ("doc の dir の symbolic link の先が /usr/share/doc の外（最後の部分だけを使わない）", {other[1:]: free, "x/other/copyright": free},
             {directory: "../../../x/other"}, same, none),
            ("doc の dir の symbolic link が root の外を指す", {other[1:]: free}, {directory: "../../../../other"}, same, none),
            ("copyright が空白だけ（無いと数える）", {path: b" \n\t\n"}, {}, {}, none),
            ("symbolic link の先の copyright が空（無いと数える）", {other[1:]: b""}, {path: other}, same, none),
            ("copyright が無い", {}, {}, {}, none)):
        actual = generate_sbom.deb_copyright(contents, links, "pkg", origins)
        report("image の dpkg の package の copyright: " + title, actual == expected, actual)

    # libffi の形: library は copyright に直に書かれた MIT で、参照は Debian の packaging の GPL だけ。参照を license にしない（P1-1 の回帰）
    libffi = (b"This is the Debian GNU/Linux prepackaged version of libffi.\n\nlibffi - Copyright (c) 1996-2021  Anthony Green, Red Hat, Inc and others.\n\n"
              b"Permission is hereby granted, free of charge, to any person obtaining a copy of this software (self-test material).\n\n"
              b"The Debian packaging is (C) 2008 Someone and is licensed under the GPL, see `/usr/share/common-licenses/GPL'.\n")
    status = b"Package: libffi8\nStatus: install ok installed\nArchitecture: amd64\nVersion: 3.4.2-4\n"
    release = {"ID": "ubuntu", "VERSION_ID": "22.04"}
    contents = {"var/lib/dpkg/status": status, "usr/share/doc/libffi8/copyright": libffi}
    delegation = {"manager": "dpkg", "license": "LicenseRef-debian-copyright", "reason": "自己試験の材料", "checkedBy": "self-test", "checkedOn": "2026-12-08"}
    without = list(generate_sbom.deb_packages(contents, {}, release))[0]
    delegated = list(generate_sbom.deb_packages(contents, {}, release, delegation))[0]
    report("copyright の中の packaging の GPL の参照を、package の license にしない（libffi の形。決定が無ければ NOASSERTION、あれば LicenseRef）",
           without["licenses"] == ["NOASSERTION"] and delegated["licenses"] == ["LicenseRef-debian-copyright"]
           and without["referenced"] == delegated["referenced"] == ["GPL"] and without["delegated"] is None
           and delegated["delegated"] == "提供元が確認（2026-12-08）" and delegated["source"] == "/usr/share/doc/libffi8/copyright", (without, delegated))
    missing = list(generate_sbom.deb_packages({"var/lib/dpkg/status": status}, {}, release, delegation))[0]
    report("copyright の file が image に無い package は、決定があっても NOASSERTION（openssl の形）",
           missing["licenses"] == ["NOASSERTION"] and missing["source"] is None and missing["delegated"] is None, missing)
    report("Source: 欄の無い package の source の入手先は、binary と同じ名前と版の Ubuntu の頁（copyright が無い物にも作る）",
           without["sources"] == missing["sources"] == ["https://launchpad.net/ubuntu/+source/libffi8/3.4.2-4"] and without["origin"] == "libffi8 3.4.2-4",
           without)
    # Source: 欄の「<名前> (<版>)」の形（binary と source の版が違う物）と、版の epoch・+・~ の書き方。他の配布の ID は入手先を作らない
    status = (b"Package: librtmp1\nStatus: install ok installed\nArchitecture: amd64\nSource: rtmpdump (2.4+20151223.gitfa8646d.1-2build4)\n"
              b"Version: 2.4+20151223.gitfa8646d.1-2build4+b1\n\nPackage: login\nStatus: install ok installed\nArchitecture: amd64\n"
              b"Source: shadow\nVersion: 1:4.8.1-2ubuntu2.2\n\nPackage: libstdc++6\nStatus: install ok installed\nArchitecture: amd64\n"
              b"Source: gcc-12\nVersion: 12.3.0-1ubuntu1~22.04.3\n")
    built = {item["name"]: item for item in generate_sbom.deb_packages({"var/lib/dpkg/status": status}, {}, release)}
    report("source package の名前と版（括弧の版）で Ubuntu の頁を作り、epoch の「:」と「~」はそのまま、「+」は %2B にする",
           built["librtmp1"]["sources"] == ["https://launchpad.net/ubuntu/+source/rtmpdump/2.4%2B20151223.gitfa8646d.1-2build4"]
           and built["login"]["sources"] == ["https://launchpad.net/ubuntu/+source/shadow/1:4.8.1-2ubuntu2.2"]
           and built["libstdc++6"]["sources"] == ["https://launchpad.net/ubuntu/+source/gcc-12/12.3.0-1ubuntu1~22.04.3"]
           and built["librtmp1"]["origin"] == "rtmpdump 2.4+20151223.gitfa8646d.1-2build4", built)
    other_distribution = list(generate_sbom.deb_packages({"var/lib/dpkg/status": status}, {}, {"ID": "debian", "VERSION_ID": "12"}))
    report("Ubuntu でない配布の dpkg の package は入手先を作らない（入手先の無い物になり、正式の版を止める）",
           all(item["sources"] is None for item in other_distribution), other_distribution)
    # JRE（release の file）と apk の package（installed の c: 欄）の入手先。作れない物は None
    jre = generate_sbom.jre_sources
    report("JRE の入手先は、Eclipse Adoptium の物だけ JAVA_RUNTIME_VERSION の「<版>+<build>」から作る（他の配布元・版の形は作らない）",
           jre({"IMPLEMENTOR": "Eclipse Adoptium", "JAVA_RUNTIME_VERSION": "21.0.9+10-LTS"})
           == ["https://github.com/adoptium/temurin21-binaries/releases/tag/jdk-21.0.9%2B10", "https://github.com/adoptium/jdk21u/tree/jdk-21.0.9+10_adopt"]
           and jre({"IMPLEMENTOR": "Eclipse Adoptium", "JAVA_RUNTIME_VERSION": "25+36"})[0].endswith("/temurin25-binaries/releases/tag/jdk-25%2B36")
           and jre({"IMPLEMENTOR": "Sample", "JAVA_RUNTIME_VERSION": "21.0.9+10-LTS"}) is None
           and jre({"IMPLEMENTOR": "Eclipse Adoptium", "JAVA_RUNTIME_VERSION": "21.0.9"}) is None and jre({}) is None)
    installed = (b"P:busybox\nV:1.37.0-r13\nL:GPL-2.0-only\no:busybox\nc:" + b"a" * 40 + b"\n\nP:old\nV:1\nL:GPL-2.0-only\n\n"
                 b"P:short\nV:1\nL:GPL-2.0-only\nc:abc\n")
    apk = {item["name"]: item for item in generate_sbom.apk_packages({"lib/apk/db/installed": installed}, {"ID": "alpine", "VERSION_ID": "3.21.0"})}
    report("apk の package の入手先は c: 欄（40 桁の aports の commit）から作り、無い物・形の違う物は作らない",
           apk["busybox"]["sources"] == ["https://gitlab.alpinelinux.org/alpine/aports/-/tree/" + "a" * 40] and apk["busybox"]["origin"] == "busybox"
           and apk["old"]["sources"] is None and apk["short"]["sources"] is None, apk)
    # 一覧の注は、image にある物だけに書く（委ねる決定があっても dpkg の package が無ければ dpkg の注を書かない）
    delegations = {"dpkg": delegation}
    empty = generate_sbom.notices(generate_sbom.Collected(), "v", "c", {"missingText": []}, delegations)
    with_dpkg = generate_sbom.Collected()
    with_dpkg.managers.add("dpkg")
    with_dpkg.systems["dpkg"] = {"Ubuntu"}
    present = generate_sbom.notices(with_dpkg, "v", "c", {"missingText": []}, delegations)
    report("OS の package が無い image の一覧には OS の package の注・前書きの行・JRE・Alpine の注を書かず、ある時だけ業務の言葉で書く",
           "OS の package" not in empty and "/opt/java/openjdk/legal" not in empty and "4. source の入手先" not in empty
           and "- 実行環境の OS（Ubuntu）の package は、LicenseRef-debian-copyright と書きました。" in present
           and "/usr/share/doc/<package>/copyright に" in present and "/opt/java/openjdk/legal" not in present
           and "SBOM の各 package の注記に参考として残しました（提供元が確認（2026-12-08））" in present
           and "dpkg" not in present and "ses:license" not in present, (empty[:1200], present[:1500]))
    # 4 節の前書き（新 P3-6）: library だけの版には、OS の package・JRE・ClamAV を挙げない。全てある版には全て挙げる
    library_only = generate_sbom.Collected()
    library_only.source("library", ("org.example:gpl-library", "1.0"), ["GPL-2.0-only"], ["https://example.org/self-test/gpl-library-1.0.tar.gz"])
    section = generate_sbom.notices(library_only, "v", "c", {"missingText": []}, None, ("株式会社サンプル提供元", ["総務部"])).split("4. source の入手先")[1]
    report("4 節の前書きは、この版にある物の種類だけを挙げる（OS の package・JRE・ClamAV の無い版には書かない）",
           "- license が %s の系統の物" % generate_sbom.COPYLEFT_FAMILIES in section and "実行環境の OS" not in section
           and "JRE" not in section and "ClamAV" not in section and "\n提供元: 株式会社サンプル提供元\n求めの宛先: 総務部\n" in section
           and "- org.example:gpl-library 1.0（GPL-2.0-only）\n  https://example.org/self-test/gpl-library-1.0.tar.gz\n" in section, section)
    everything = generate_sbom.Collected()
    everything.managers.update(("dpkg", "apk", "jre", "clamav"))
    everything.systems.update({"dpkg": {"Ubuntu"}, "apk": {"Alpine Linux"}})
    everything.source("library", ("org.example:gpl-library", "1.0"), ["GPL-2.0-only"], ["https://example.org/self-test/gpl-library-1.0.tar.gz"])
    text = generate_sbom.notices(everything, "v", "c", {"missingText": []})
    report("OS の package・JRE・ClamAV のある版は、4 節の前書きに全て挙げ、1 節の注を業務の言葉で書く（値の無い申し出は置き換えの文）",
           "（license に依らず全て）\n- JRE（Java の実行環境）\n- " + CLAMAV_SCOPE + "\n" in text and "- 実行環境の OS（Ubuntu）の package（license に依らず全て）" in text
           and "実行環境の OS（Alpine Linux）の package は、OS の package の一覧に書かれた license の名前だけを書きました。" in text
           and "JRE（Java の実行環境）の license の全文は、image の中の /opt/java/openjdk/legal にあります。" in text
           and "\n提供元: %s\n求めの宛先: %s\n" % generate_sbom.OFFER_PLACEHOLDER in text, text)
    entries = generate_sbom.license_entries
    report("LicenseRef- の license は名前で書く（CycloneDX 1.5 の id は SPDX の一覧の物だけ）",
           entries(["LicenseRef-debian-copyright"]) == [{"license": {"name": "LicenseRef-debian-copyright"}}]
           and entries(["Apache-2.0", "MIT"]) == [{"expression": "Apache-2.0 OR MIT"}])


def delegation_cases(world):
    """image の dpkg の package の license を、image の中の各 package の copyright の file に委ねる利用者の決定（license-allowances.json の
    delegations）。決定がある時だけ LicenseRef-debian-copyright にし、形の誤りは試しでも止まる。"""
    row = {"manager": "dpkg", "license": "LicenseRef-debian-copyright", "reason": "自己試験の材料", "checkedBy": "self-test", "checkedOn": "2026-12-08"}

    def written(name, rows):
        path = os.path.join(world.base, name)
        with open(path, "w", encoding="utf-8") as stream:
            json.dump({"allowances": [], "elections": [DOMPURIFY_ELECTION], "delegations": rows}, stream, ensure_ascii=False)
        return path

    out = os.path.join(world.base, "sbom-delegated")
    expect("dpkg の package の license を copyright に委ねる決定がある時（試し）", generate_sbom.main,
           world.sbom_arguments(out, allowances=written("delegations.json", [row])), 0)
    raw = open(os.path.join(out, "sbom", "image-app.cdx.json"), encoding="utf-8").read()
    packages = {item["name"]: item for item in json.loads(raw)["components"]}
    alpine = {item["name"]: item for item in json.load(open(os.path.join(out, "sbom", "image-clamav.cdx.json"), encoding="utf-8"))["components"]}
    gaps = json.load(open(os.path.join(out, "license-gaps.json"), encoding="utf-8"))
    text = open(os.path.join(out, "THIRD-PARTY-NOTICES.txt"), encoding="utf-8").read()
    properties = lambda item: {entry["name"]: entry["value"] for entry in item.get("properties", [])}
    report("copyright がある dpkg の package は LicenseRef-debian-copyright の 1 つになり、参照した名前と決定の印を property に残す",
           packages["libc6"]["licenses"] == packages["libgcc-s1"]["licenses"] == [{"license": {"name": "LicenseRef-debian-copyright"}}]
           and properties(packages["libc6"]) == {"ses:license-delegated": "提供元が確認（2026-12-08）", "ses:license-referenced": "LGPL-2.1+; BSD-3-clause",
                                                 "ses:license-source": "/usr/share/doc/libc6/copyright", "ses:source-package": "glibc 2.35-0ubuntu3"}
           and "self-test" not in raw and "license-allowances.json" not in raw, packages)
    report("委ねた dpkg の package は license の分からない物に出ない（apk の package は installed の L: 欄のまま）",
           not [item for item in gaps["unknownLicense"] if item["kind"].startswith("image の OS の package")]
           and alpine["busybox"]["licenses"] == [{"license": {"id": "GPL-2.0-only"}}], gaps["unknownLicense"])
    report("一覧に、委ねたこと・copyright の場所・参照した名前を license とみなさないことと決定の印を書く（人と表の名前は出さない）",
           "- libc6 2.35-0ubuntu3 : LicenseRef-debian-copyright（/usr/share/doc/libc6/copyright）" in text
           and "- 実行環境の OS（Ubuntu）の package は、LicenseRef-debian-copyright と書きました。" in text
           and "それぞれの image の中の /usr/share/doc/<package>/copyright に" in text and "参考として残しました（提供元が確認（2026-12-08））" in text
           and "self-test" not in text and "license-allowances.json" not in text, text[:4000])
    for title, rows, message in (
            ("manager が dpkg でない（apk は委ねない）", [dict(row, manager="apk")], "delegations の manager と license は"),
            ("license の名前が違う", [dict(row, license="GPL-2.0-only")], "delegations の manager と license は"),
            ("項目が足りない", [{key: value for key, value in row.items() if key != "reason"}], "delegations の行の項目が違う"),
            ("余分な項目", [dict(row, note="x")], "delegations の行の項目が違う"),
            ("空の項目", [dict(row, checkedBy=" ")], "delegations の行に空の項目がある"),
            ("日付の形", [dict(row, checkedOn="2026/12/08")], "delegations の checkedOn は YYYY-MM-DD"),
            ("同じ manager の行が 2 つ", [row, dict(row, reason="別の理由")], "delegations に同じ manager の行が 2 つある"),
            ("delegations が配列でない", {"dpkg": row}, "delegations は配列")):
        expect("委ねる決定の行（試しでも止まる）: " + title, generate_sbom.main,
               world.sbom_arguments(os.path.join(world.base, "sbom-delegations-bad"), allowances=written("delegations-bad.json", rows)), 1, message)


def text_cases():
    """license の文の読み方（全文の決まった物は印が全て要る。名前と link だけの文は読まない。MPL-2.0 の全文を MPL-1.1 と数えない）。"""
    read = lambda name: open(os.path.join(ROOT, "src", "main", "resources", "licenses", name), encoding="utf-8").read()
    mpl2 = read("MPL-2.0.txt")
    collected = generate_sbom.Collected()
    collected.text(("self-test", "1"), "MPL-2.0", mpl2)
    report("MPL-2.0 の全文（「version 1.1」を含む）を MPL-1.1 の全文に数えない", collected.included_fixed_texts() == {"MPL-2.0"},
           collected.included_fixed_texts())
    mpl11 = "MOZILLA PUBLIC LICENSE\nVersion 1.1\n\n1. Definitions.\n1.0.1. \"Commercial Use\" means distribution (self-test material).\n"
    collected = generate_sbom.Collected()
    collected.text(("self-test", "1"), "MPL-1.1", mpl11)
    report("MPL-1.1 の印（Commercial Use）がある文は MPL-1.1 に数える", collected.included_fixed_texts() == {"MPL-1.1"}, collected.included_fixed_texts())
    reads = generate_sbom.reads_as
    gpl2 = "GNU GENERAL PUBLIC LICENSE\nVersion 2, June 1991\n\nTERMS AND CONDITIONS FOR COPYING, DISTRIBUTION AND MODIFICATION\n"
    report("全文の決まった license は印が全て要る（見出しだけは読まない。GNU は版ごとの全文の印で読み、only と or-later は同じ文）",
           reads(mpl2, "MPL-2.0") and not reads("Mozilla Public License, version 2.0\n", "MPL-2.0")
           and reads(gpl2, "GPL-2.0-only") and reads(gpl2, "GPL-2.0-or-later") and not reads(gpl2, "LGPL-2.1-only"))
    report("名前と link だけの文は MIT と読まず、許諾の文がある物は読む（date-fns の 2.19.0 と 2.23.0 の公式の LICENSE.md）",
           not reads(read("date-fns-2.19.0-LICENSE.txt"), "MIT") and reads(read("date-fns-2.23.0-LICENSE.txt"), "MIT")
           and reads(read("IPA_Font_License_Agreement_v1.0.txt"), "IPA"))
    # 新 P3-4 の (1)・(2): OSI の単数形の URL と、BSD-2-Clause・CC0-1.0 の文の形
    normalized = generate_sbom.normalized
    report("OSI の単数形の URL（opensource.org/license/<id>。slf4j の Bundle-License の形）を読み、名前の後に -0 の付く別の license は当てない",
           normalized("", "https://opensource.org/license/mit") == "MIT" and normalized("", "https://opensource.org/license/bsd-2-clause") == "BSD-2-Clause"
           and normalized("", "https://opensource.org/license/bsd-3-clause") == "BSD-3-Clause"
           and normalized("", "https://opensource.org/license/apache-2-0") == "Apache-2.0"
           and normalized("", "https://opensource.org/license/mit-0") != "MIT" and normalized("", "https://opensource.org/licenses/MIT-0") != "MIT",
           [normalized("", url) for url in ("https://opensource.org/license/mit", "https://opensource.org/license/mit-0")])
    bsd2 = ("Copyright (c) 2026 Sample Authors\n\nRedistribution and use in source and binary forms, with or without modification, are permitted "
            "provided that the following conditions are met:\n1. Redistributions of source code must retain the above copyright notice.\n"
            "2. Redistributions in binary form must reproduce the above copyright notice.\n\nTHIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS "
            "AND CONTRIBUTORS \"AS IS\" (self-test material)\n")
    bsd3 = bsd2.replace("\n\nTHIS SOFTWARE", "\n3. Neither the name of the copyright holder nor the names of its contributors may be used.\n\n"
                                              "THIS SOFTWARE")
    # CC0-1.0 は全文の決まった物で、見出しと「Statement of Purpose」の印が要る
    cc0 = "Creative Commons Legal Code\n\nCC0 1.0 Universal\n\nStatement of Purpose\n\n(self-test material)\n"
    from_text = generate_sbom.from_text
    report("BSD-2-Clause（neither the name の条項が無い形）と CC0-1.0 の文を読み、BSD-3-Clause の文を BSD-2-Clause と読まない",
           from_text(bsd2) == ["BSD-2-Clause"] and reads(bsd2, "BSD-2-Clause") and not reads(bsd2, "BSD-3-Clause")
           and from_text(bsd3) == ["BSD-3-Clause"] and reads(bsd3, "BSD-3-Clause") and not reads(bsd3, "BSD-2-Clause")
           and from_text(cc0) == ["CC0-1.0"] and reads(cc0, "CC0-1.0") and not reads(cc0, "MIT"),
           (from_text(bsd2), from_text(bsd3), from_text(cc0)))
    # 新 P3-1: BSD-2-Clause の全文（2 つの条項と保証の否認。行の折返しのある形）は BSD-2 と読む。条項の多い BSD の文（BSD-4 の広告の条項、
    # 古い形の BSD-3・BSD-4 の「The name of … may not be used to endorse or promote」の条項）は BSD-2 と読まず、文だけからは license を
    # 決めない（NOASSERTION になり、人が確かめるまで止まる）。BSD-4 の全文の「Neither the name」の条項も、広告の条項があれば BSD-3 と読まない
    preamble = ("Copyright (c) 2026 Sample Authors\nAll rights reserved.\n\nRedistribution and use in source and binary forms, with or without\n"
                "modification, are permitted provided that the following conditions are met:\n\n"
                "1. Redistributions of source code must retain the above copyright notice, this\n"
                "   list of conditions and the following disclaimer.\n\n"
                "2. Redistributions in binary form must reproduce the above copyright notice,\n"
                "   this list of conditions and the following disclaimer in the documentation\n"
                "   and/or other materials provided with the distribution.\n\n")
    disclaimer = ("THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS \"AS IS\"\nAND ANY EXPRESS OR IMPLIED WARRANTIES, "
                  "INCLUDING, BUT NOT LIMITED TO, THE\nIMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE\n"
                  "DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE\nFOR ANY DIRECT, INDIRECT, INCIDENTAL, "
                  "SPECIAL, EXEMPLARY, OR CONSEQUENTIAL\nDAMAGES (self-test material).\n")
    advertising = ("3. All advertising materials mentioning features or use of this software\n   must display the following acknowledgement:\n"
                   "   This product includes software developed by the Sample Authors.\n\n")
    full_bsd2 = preamble + disclaimer
    bsd4 = preamble + advertising + ("4. Neither the name of the copyright holder nor the names of its\n   contributors may be used to "
                                     "endorse or promote products derived from\n   this software without specific prior written permission.\n\n") + disclaimer
    bsd4_university = preamble + advertising + ("4. The name of the University may not be used to endorse or promote products\n"
                                                "   derived from this software without specific prior written permission.\n\n") + disclaimer
    old_bsd3 = preamble + ("3. The name of the author may not be used to endorse or promote products\n   derived from this software "
                           "without specific prior written permission.\n\n") + disclaimer
    report("BSD-2-Clause の全文（行の折返しのある形）を BSD-2-Clause と読む",
           from_text(full_bsd2) == ["BSD-2-Clause"] and reads(full_bsd2, "BSD-2-Clause") and not reads(full_bsd2, "BSD-3-Clause"),
           from_text(full_bsd2))
    for title, text in (("BSD-4 の全文（広告の条項と Neither the name の条項）", bsd4),
                        ("BSD-4 の古い形（広告の条項と The name of the University の条項）", bsd4_university),
                        ("古い形の BSD-3（The name of the author の条項）", old_bsd3)):
        report("条項の多い BSD の文を BSD-2-Clause・BSD-3-Clause と読まず、文だけからは license を決めない: " + title,
               from_text(text) == [] and not reads(text, "BSD-2-Clause") and not reads(text, "BSD-3-Clause"), from_text(text))


def station_cases():
    """駅名の data を作る script（scripts/data/build_station_names.py）を、小さい CSV で確かめる。"""
    base = tempfile.mkdtemp(prefix="stations-")
    stations_header = "station_cd,station_g_cd,station_name,station_name_k,station_name_r,line_cd,pref_cd,post,address,lon,lat,open_ymd,close_ymd,e_status,e_sort\n"
    lines_header = "line_cd,company_cd,line_name,line_name_k,line_name_h,line_color_c,line_color_t,line_type,lon,lat,zoom,e_status,e_sort\n"

    def station(code, name, line, pref, status="0"):
        return "%s,%s,%s,,,%s,%s,,,0,0,,,%s,%s\n" % (code, code, name, line, pref, status, code)

    def line(code, name, status="0"):
        return "%s,1,%s,,%s,,,,0,0,0,%s,%s\n" % (code, name, name, status, code)

    def files(stations, lines, stations_text=None, lines_text=None):
        paths = []
        for name, text in (("stations.csv", stations_text or stations_header + "".join(stations or [])),
                           ("lines.csv", lines_text or lines_header + "".join(lines or []))):
            path = os.path.join(base, name)
            with open(path, "w", encoding="utf-8-sig" if name == "stations.csv" else "utf-8", newline="") as stream:
                stream.write(text)
            paths.append(path)
        return ["--stations", paths[0], "--lines", paths[1], "--out", os.path.join(base, "out.json")]

    good_lines = [line("11302", "JR山手線"), line("99999", "廃止線", "2"), line("28001", "東京メトロ銀座線")]
    good_stations = [station("1", "東京", "11302", "13"), station("2", "東京", "11302", "13"), station("3", "上野", "28001", "13"),
                     station("4", "上野", "11302", "13"), station("5", "廃止駅", "11302", "13", "2"), station("6", "古い駅", "99999", "1"),
                     station("7", "札幌 駅前", "28001", "1")]
    out = os.path.join(base, "out.json")
    expect("駅名の data を作る（BOM 付きの CSV も読む）", build_station_names.main, files(good_stations, good_lines), 0,
           "運用中でない路線の運用中の駅 1（使わない）")
    with open(out, "rb") as stream:
        body = stream.read()
    expected = json.dumps([{"name": "上野", "pref": "東京都 JR山手線"}, {"name": "上野", "pref": "東京都 東京メトロ銀座線"},
                           {"name": "札幌 駅前", "pref": "北海道 東京メトロ銀座線"}, {"name": "東京", "pref": "東京都 JR山手線"}],
                          ensure_ascii=False, separators=(",", ":")) + "\n"
    report("運用中の駅と路線だけを使い、重なりを除き、name・pref の順に、空白の無い JSON と改行 1 つで書く（UTF-8・BOM なし・LF）",
           body == expected.encode("utf-8"), body.decode("utf-8"))
    for title, arguments, text in (
            ("駅データの列が無い", lambda: files(None, good_lines, stations_text=stations_header.replace(",e_status", ",status") + "1,1,東京,,,11302,13,,,0,0,,,0,1\n"),
             "stations.csv に列が無い: e_status"),
            ("路線データの列が無い", lambda: files(good_stations, None, lines_text=lines_header.replace("line_name_h", "name_h") + "11302,1,x,,x,,,,0,0,0,0,1\n"),
             "lines.csv に列が無い: line_name_h"),
            ("都道府県の番号が 48", lambda: files([station("1", "東京", "11302", "48")], good_lines), "pref_cd が 1〜47 でない行がある"),
            ("都道府県の番号が 0", lambda: files([station("1", "東京", "11302", "0")], good_lines), "pref_cd が 1〜47 でない行がある"),
            ("駅名が空", lambda: files([station("1", " ", "11302", "13")], good_lines), "station_name が空の行がある"),
            ("路線データの line_cd が重なる", lambda: files(good_stations, good_lines + [line("11302", "別の線", "2")]), "lines.csv の line_cd が重なる: 11302"),
            ("運用中の駅の line_cd が路線データに無い", lambda: files([station("1", "東京", "55555", "13")], good_lines), "運用中の駅の line_cd が、路線データに無い"),
            ("運用中の駅が無い", lambda: files([station("1", "東京", "11302", "13", "1")], good_lines), "運用中の駅が 1 つも無い")):
        if os.path.exists(out):
            os.remove(out)
        # CSV は 1 つの場所に書くので、場合ごとに書いてから走らせる
        expect("駅名の data を作らない: " + title, build_station_names.main, arguments(), 1, text)
        report("駅名の data を作らない時は、何も書かない: " + title, not os.path.exists(out))
    shutil.rmtree(base, ignore_errors=True)


# ---- OCI layout

def layout_cases(world):
    def broken(title, text, change):
        target = os.path.join(world.base, "layout")
        shutil.rmtree(target, ignore_errors=True)
        shutil.copytree(os.path.join(world.images, "app"), target)
        change(target)
        try:
            oci_layout.OciLayout(target)
            report(title, False, "通ってしまった")
        except oci_layout.LayoutError as error:
            report(title, text in str(error), error)

    def edit_index(change):
        def edit(target):
            path = os.path.join(target, "index.json")
            index = json.load(open(path, encoding="utf-8"))
            change(index)
            json.dump(index, open(path, "w", encoding="utf-8"))
        return edit

    good = oci_layout.OciLayout(os.path.join(world.images, "app"))
    tar = os.path.join(world.base, "app.oci.tar")
    oci_layout.write_tar(os.path.join(world.images, "app"), tar)
    report("固めた tar も同じ digest", oci_layout.OciLayout(tar).digest == good.digest)
    again = os.path.join(world.base, "app2.oci.tar")
    oci_layout.write_tar(os.path.join(world.images, "app"), again)
    report("同じ layout から同じ byte 列の tar", open(tar, "rb").read() == open(again, "rb").read())
    contents, hashes, paths, links = good.read_files(lambda p: p == "etc/os-release", lambda p: p == "app/app.jar")
    report("層を重ねて読む（消した file は無い）", "tmp/removed-later" not in paths and "app/app.jar" in hashes
           and b"ubuntu" in contents["etc/os-release"] and links == {"usr/share/doc/libgcc-s1": "gcc-12-base"}, sorted(paths))
    manifest = "blobs/sha256/" + good.digest[7:]
    broken("oci-layout が無い", "file が無い: oci-layout", lambda t: os.remove(os.path.join(t, "oci-layout")))
    broken("layout に余分な file", "無いはずの file: ingest/x", lambda t: (os.makedirs(os.path.join(t, "ingest")), open(os.path.join(t, "ingest", "x"), "w").close()))
    broken("指されていない blob", "指されていない blob", lambda t: open(os.path.join(t, "blobs", "sha256", "0" * 64), "w").close())
    broken("image が 2 つ", "image が 1 つでない", edit_index(lambda index: index["manifests"].append(dict(index["manifests"][0]))))
    broken("image の一覧（index）を指す", "manifest でない", edit_index(lambda index: index["manifests"][0].update(mediaType="application/vnd.oci.image.index.v1+json")))
    broken("manifest の大きさが違う", "大きさが違う", edit_index(lambda index: index["manifests"][0].update(size=1)))
    broken("digest の形", "digest の形が違う", edit_index(lambda index: index["manifests"][0].update(digest="sha256:../../x")))
    broken("manifest が変わった", "manifest の digest が違う", lambda t: open(os.path.join(t, *manifest.split("/")), "ab").write(b" "))
    broken("層が無い", "blob が無い", lambda t: os.remove(os.path.join(t, "blobs", "sha256", good.layers[0]["digest"][7:])))
    broken("層の大きさが違う", "大きさが違う", lambda t: open(os.path.join(t, "blobs", "sha256", good.layers[0]["digest"][7:]), "ab").write(b"x"))
    broken("設定が変わった", "digest が違う", lambda t: rewrite_same_size(os.path.join(t, "blobs", "sha256", good.manifest["config"]["digest"][7:])))
    linked = os.path.join(world.base, "linked.tar")
    with tarfile.open(linked, "w") as out:
        info = tarfile.TarInfo("oci-layout")
        info.type, info.linkname = tarfile.SYMTYPE, "/etc/passwd"
        out.addfile(info)
    try:
        oci_layout.OciLayout(linked)
        report("tar の中の symbolic link", False)
    except oci_layout.LayoutError as error:
        report("tar の中の symbolic link", "通常の file でない" in str(error), error)


def rewrite_same_size(path):
    body = open(path, "rb").read()
    open(path, "wb").write(body.replace(b"fixture", b"fixturE", 1))


# ---- 組立て

def assemble_cases(world):
    out = os.path.join(world.base, "out")
    package = "ses-manager-pro-%s-%s" % (VERSION, COMMIT)
    stage = os.path.join(out, package)
    expect("正式の一式を組み立てる", assemble_delivery.main, world.assemble_arguments(out), 0, package)
    text = open(os.path.join(stage, "cloudformation", "README.md"), encoding="utf-8").read()
    report("手順書の path を納品物の path に直す", "cloudformation/30-app.yaml" in text and "migrator/README.md" in text and "infra/" not in text, text[:600])
    text = open(os.path.join(stage, "migrator", "README.md"), encoding="utf-8").read()
    report("移行の手順書の path", all("task-definitions/task-definition.migrator%s.json" % kind in text for kind in ("", "-admin", "-ops"))
           and "task-definitions/offline/validate-migrator-task-definition.ps1" in text and "infra/" not in text and "ops/" not in text)
    for name in ("task-definition.prod.json", "task-definition.prod.local-login.json"):
        template = json.load(open(os.path.join(stage, "task-definitions", name), encoding="utf-8"))
        source = json.load(open(os.path.join(ROOT, "infra", "ecs", name), encoding="utf-8"))
        notes = source["_offlineAcceptanceNotes"]
        report("app の雛形（%s）は、照合が読む注記の値だけを残す" % name, template["_offlineAcceptanceNotes"] == {
            "albTargetGroupHealthCheck": {"path": notes["albTargetGroupHealthCheck"]["path"], "matcher": notes["albTargetGroupHealthCheck"]["matcher"]},
            "ecsContainerHealthCheck": {"path": notes["ecsContainerHealthCheck"]["path"]}}
               and {key: value for key, value in template.items() if key != "_offlineAcceptanceNotes"}
               == {key: value for key, value in source.items() if key != "_offlineAcceptanceNotes"}, template["_offlineAcceptanceNotes"])
    present = sorted(os.listdir(os.path.join(stage, "task-definitions")))
    report("task definition は企業が使う物だけ（雛形 5 つと照合の script）", present == [
        "offline", "task-definition.migrator-admin.json", "task-definition.migrator-ops.json", "task-definition.migrator.json",
        "task-definition.prod.json", "task-definition.prod.local-login.json"]
           and sorted(os.listdir(os.path.join(stage, "task-definitions", "offline"))) == [
               "declared-env.txt", "validate-migrator-task-definition.ps1", "validate-task-definition.ps1"], present)
    declared = open(os.path.join(stage, "task-definitions", "offline", "declared-env.txt"), encoding="utf-8").read()
    report("設定の名前は JAR から取る", declared == "DB_PASSWORD\nDB_URL\nOIDC_ISSUER_URI\n", declared)
    manifest = json.load(open(os.path.join(stage, "release-manifest.json"), encoding="utf-8"))
    report("DB の版は数で比べた最後の版", manifest["database"] == {"engine": "MySQL", "engineVersion": "8.4.13", "schemaVersion": "206", "journalSchemaVersion": "1"}, manifest)
    report("image の一覧（正式の tag は -trial を付けない）", [(item["name"], item["tag"]) for item in manifest["images"]]
           == [(name, "%s-%s" % (VERSION, COMMIT)) for name in ("app", "migrator", "clamav")])
    readme = open(os.path.join(stage, "README.md"), encoding="utf-8").read()
    report("README の表紙と中身の一覧", "| 版 | `%s` |" % VERSION in readme and "| 識別（commit） | `%s` |" % COMMIT in readme and "正式の納品物（署名あり）" in readme
           and all(item["digest"] in readme for item in manifest["images"]) and "`cloudformation/`" in readme and "{{" not in readme and "試し" not in readme.split("## 1.")[0], readme[:1500])
    again = os.path.join(world.base, "out-again")
    call(assemble_delivery.main, world.assemble_arguments(again))
    report("同じ材料から同じ SHA256SUMS", open(os.path.join(stage, "SHA256SUMS"), "rb").read() == open(os.path.join(again, package, "SHA256SUMS"), "rb").read())

    counter = [0]

    def refused(title, text, **options):
        counter[0] += 1
        expect(title, assemble_delivery.main, world.assemble_arguments(os.path.join(world.base, "refused", str(counter[0])), **options), 1, text)

    refused("版の形", "版が v<年>", version="2026.12.1")
    for version in ("v2026.0.1", "v2026.13.1", "v2026.01.1", "v2026.1.0", "v2026.1", "v2026.1.1-rc1", "v2026.1.1\n"):
        refused("版の形（%r）" % version, "版が v<年>", version=version)
    refused("JAR と違う版", "SES-Product-Version が違う", version="v2026.12.2", extra=["--trial"])
    refused("JAR と違う commit", "SES-Product-Commit が違う", commit="fedcba987654")
    refused("commit の形", "commit が 12 桁", commit="0123")
    refused("時刻の形", "--timestamp", timestamp="today")
    refused("CHANGELOG に節の無い版", "CHANGELOG.md に「## v2026.12.2」の節が無い", version="v2026.12.2")
    plain = os.path.join(world.base, "plain.jar")
    rewritten_zip(world.jar, plain, lambda name, body: body.replace(b"Artifact: true", b"Artifact: false") if name.endswith("MANIFEST.MF") else body)
    refused("release の JAR でない", "SES-Release-Artifact が違う", jar=plain)
    changed = os.path.join(world.base, "changed.jar")
    rewritten_zip(world.jar, changed, lambda name, body: body + b"\n" if name.endswith("application.yml") else body)
    refused("SBOM が別の JAR の物", "SBOM が別の JAR か image の物: application.cdx.json", jar=changed)
    for title, text, build in (
            ("image の label の版が違う", "label org.opencontainers.image.version が違う", dict(version="v2026.12.2")),
            ("image の label の commit が違う", "label org.opencontainers.image.revision が違う", dict(commit="fedcba987654")),
            ("本物でない image", "ses.placeholder）が指定と違う", dict(placeholder=True)),
            ("SBOM が別の image の物", "SBOM が別の JAR か image の物: image-clamav.cdx.json", dict(padding=10))):
        directory = os.path.join(world.base, "images-%d" % len(title) + str(counter[0]))
        for name in ("app", "migrator"):
            shutil.copytree(os.path.join(world.images, name), os.path.join(directory, name))
        world.layout(directory, "clamav", **build)
        refused(title, text, images=directory)
        if build.get("placeholder"):
            refused("本物でない image を、正式の一式に入れる", "--placeholder は試しだけで使える", images=directory, extra=["--placeholder", "clamav"])
    directory = os.path.join(world.base, "images-same")
    for name in ("app", "migrator", "clamav"):
        shutil.copytree(os.path.join(world.images, "app" if name == "migrator" else name), os.path.join(directory, name))
    refused("app と migrator が同じ image", "image の digest が重なる", images=directory)
    refused("本物の image に、本物でない印を指定した試し", "ses.placeholder）が指定と違う", extra=["--trial", "--placeholder", "clamav"])
    refused("正式の一式から template を外す", "--without-cloudformation は試しだけで使える", extra=["--without-cloudformation"])
    refused("template があるのに外す", "infra/aws があるので", extra=["--trial", "--without-cloudformation"])

    def other_root(title, text, change, **options):
        root = os.path.join(world.base, "root")
        shutil.rmtree(root, ignore_errors=True)
        shutil.copytree(world.root, root)
        change(lambda path: os.path.join(root, *path.split("/")))
        refused(title, text, root=root, **options)

    other_root("template が無い（PR が main に入る前）", "納品物に要る file が repo に無い: infra/aws/README.md", lambda at: shutil.rmtree(at("infra/aws")))
    other_root("stack policy が無い", "stack-policy-*.json", lambda at: [os.remove(at("infra/aws/cloudformation/" + name)) for name in os.listdir(at("infra/aws/cloudformation")) if name.endswith(".json")])
    other_root("CHANGELOG が無い", "納品物に要る file が repo に無い: CHANGELOG.md", lambda at: os.remove(at("CHANGELOG.md")))
    for path in ("infra/aws/README.md", "ops/migrator/README.md", "infra/ecs/task-definition.migrator.json"):
        other_root("手順書に納品物に無い path が残る（%s）" % path, "納品物に無い path が残っている",
                   lambda at, path=path: open(at(path), "a", encoding="utf-8").write("scripts/release/x.sh を見る\n"))
    other_root("app の雛形の注記が無い", "app の雛形の注記が無い（task-definition.prod.json）",
               lambda at: open(at("infra/ecs/task-definition.prod.json"), "w", encoding="utf-8").write('{"_offlineAcceptanceNotes": {}}'))
    other_root("LOCAL の方式の雛形の注記の値が無い", "app の雛形の注記が無い（task-definition.prod.local-login.json）: ecsContainerHealthCheck.path",
               lambda at: open(at("infra/ecs/task-definition.prod.local-login.json"), "w", encoding="utf-8").write(
                   '{"_offlineAcceptanceNotes": {"albTargetGroupHealthCheck": {"path": "/a", "matcher": "200"}, "ecsContainerHealthCheck": {}}}'))
    other_root("LOCAL の方式の雛形が無い", "納品物に要る file が repo に無い: infra/ecs/task-definition.prod.local-login.json",
               lambda at: os.remove(at("infra/ecs/task-definition.prod.local-login.json")))
    other_root("DB の表の版の定義と JAR の最後の版が違う", "JAR の DB の変更の最後の版 V206 が、LatestMigrationVersion.LATEST（V212）と違う",
               lambda at: open(at(assemble_delivery.LATEST_MIGRATION), "w", encoding="utf-8").write(LATEST_SOURCE % "212"))
    other_root("DB の表の版の定義を読めない", "DB の表の版の定義（LATEST）を 1 つに読めない",
               lambda at: open(at(assemble_delivery.LATEST_MIGRATION), "w", encoding="utf-8").write("final class LatestMigrationVersion {}\n"))
    other_root("DB の表の版の定義が無い", "DB の表の版の定義が無い", lambda at: os.remove(at(assemble_delivery.LATEST_MIGRATION)))
    other_root("README の雛形に知らない差込み", "納品物を組み立てられない", lambda at: open(at(assemble_delivery.TEMPLATE), "a", encoding="utf-8").write("{{UNKNOWN}}"))
    for path, word in (("ops/migrator/README.md", "deploy-runbook"), ("infra/ecs/offline/validate-task-definition.ps1", "ENT-AWS-P8"),
                       (assemble_delivery.TEMPLATE, "NF07"), ("CHANGELOG.md", "SRE-12"), ("infra/aws/cloudformation/30-app.yaml", "# recheck")):
        other_root("正式の版は、写す file の開発の用語で止まる（%s）" % path, "開発の用語が 1 件残っている",
                   lambda at, path=path, word=word: open(at(path), "a", encoding="utf-8").write("\n%s\n" % word))
    report("試験の写しから除いた開発の用語は、app の雛形の渡さない注記の物だけ（照合の script には無い）",
           "infra/ecs/offline/validate-task-definition.ps1" not in world.scrubbed and set(world.scrubbed) <= {
               "infra/ecs/task-definition.prod.json", "infra/ecs/task-definition.prod.local-login.json"},
           world.scrubbed)
    expect("同じ出力先へ 2 回は作らない", assemble_delivery.main, world.assemble_arguments(out), 1, "出力先が既にある")

    # 検査だけ（時間の掛かる build の前）
    expect("preflight", assemble_delivery.main, ["preflight", "--version", VERSION, "--root", world.root] + offer_options(OFFER), 0)
    # 正式の版の preflight は、一覧の 4 節の申し出の提供元の会社名と宛先も、generate_sbom.py と同じ決まりで確かめる（release の workflow の
    # 最初の確かめで、JAR と image を作る前に止める）。試しは値が無くても通る
    preflight = ["preflight", "--version", VERSION, "--root", world.root]
    expect("preflight: 正式の版で申し出の値を渡さない", assemble_delivery.main, preflight, 1,
           "FAIL 納品物を組み立てられない: 正式の版には、一覧の 4 節の source code の提供の申し出に書く提供元の会社名と宛先が要る"
           "（--source-offer-provider（提供元の会社名）・--source-offer-address（宛先） が空。")
    expect("preflight: 正式の版で宛先が空白と空の行だけ", assemble_delivery.main, preflight + offer_options((OFFER[0], " \n \n")), 1,
           "（--source-offer-address（宛先） が空。")
    expect("preflight: 正式の版で会社名に双方向の制御文字", assemble_delivery.main, preflight + offer_options(("株式会社\u202eサンプル", OFFER[1])), 1,
           "会社名と宛先は制御文字を含まない（C0・C1 の制御文字、双方向の制御文字等の書式の文字、行と段落の区切り。宛先の行は改行で分ける）: U+202E")
    expect("preflight: 試しは申し出の値が無くても通る", assemble_delivery.main, preflight + ["--trial"], 0)
    # 本物の repo の file（照合の script も企業向けの言葉にした）では、正式の版も試しも開発の用語を 1 件も出さずに通る。
    # 開発の用語が戻ると、ここで正式の版の tag の前に止まる
    top = re.search(r"^## (v[0-9.]+)", open(os.path.join(ROOT, "CHANGELOG.md"), encoding="utf-8").read(), re.MULTILINE).group(1)
    for title, extra in (("今の repo の file で、正式の版の preflight が通る", []), ("今の repo の file で、試しの preflight も警告を出さずに通る", ["--trial"])):
        actual, output = call(assemble_delivery.main, ["preflight", "--version", top, "--root", ROOT] + extra + offer_options(OFFER))
        report(title, actual == 0 and "開発の用語" not in output and "WARN" not in output, "rc=%s\n%s" % (actual, output))
    report("組立てと検査の開発の用語の式が同じ", assemble_delivery.DEV_TERMS.pattern == inspect_delivery.DEV_TERMS.pattern.decode("ascii"))
    # 語の境目の意味も同じ（組立ては str、検査は bytes。どちらも re.ASCII で、ASCII の英数字だけを語の文字とする）
    report("組立てと検査の開発の用語の式が、どちらも ASCII の語の境目", bool(assemble_delivery.DEV_TERMS.flags & re.ASCII)
           and bool(inspect_delivery.DEV_TERMS.flags & re.ASCII))
    # 本当の用語には当たり、普通の語（大文字と hyphen の名前・precheck・rechecked 等）には当たらない。日本語の文字に続く・挟まれる語も、
    # 組立て（str）と検査（UTF-8 の bytes）で同じ答えになる
    for word in ("deploy-runbook.md", "ENT-AWS-P8c", "(ENT-AUTH-3)", "NF07", "DG-0", "SRE-9", "DBA-4", ".kiro/specs", "recheck",
                 "the recheck step", "機能NF05を", "（ENT-AUTH-F1）", "手順はrecheckで", "番号DBA-4の"):
        report("開発の用語に当たる: " + word, bool(assemble_delivery.DEV_TERMS.search(word))
               and bool(inspect_delivery.DEV_TERMS.search(word.encode("utf-8"))))
    for word in ("DEPLOYMENT-ROLE-x", "CLIENT-SECRET-1", "precheck", "rechecked", "rechecking", "NF070", "ANF07", "CDG-0", "PSRE-1",
                 "ODBA-4", "ENT-AWS-", "x.kirocode", "ses-ent-release", "機能NF050を", "機能ANF05を"):
        report("開発の用語に当たらない: " + word, not assemble_delivery.DEV_TERMS.search(word)
               and not inspect_delivery.DEV_TERMS.search(word.encode("utf-8")))
    # 書換えの後に残った repo の path の式も ASCII の語の境目。日本語の文字の直後の path も見逃さず、英数字や path の一部の後の語は拾わない
    report("組立ての repo の path の式が ASCII の語の境目", bool(assemble_delivery.LEFTOVER.flags & re.ASCII))
    for word in ("docs/delivery/x.md", "手順はdocs/delivery/x.md", "見るscripts/release/x.sh", "「infra/aws/README.md」"):
        report("repo の path に当たる: " + word, bool(assemble_delivery.LEFTOVER.search(word)))
    for word in ("mydocs/x", "ses-ops/x", "a/docs/x", "x.docs/y", "docs/", "manual/admin-guide.md"):
        report("repo の path に当たらない: " + word, not assemble_delivery.LEFTOVER.search(word))
    expect("preflight: 版の節が無い", assemble_delivery.main,
           ["preflight", "--version", "v2027.1.1", "--root", world.root] + offer_options(OFFER), 1, "節が無い")
    expect("preflight: 試しは節が無くてもよい", assemble_delivery.main, ["preflight", "--version", "v2027.1.1", "--trial", "--root", world.root], 0)
    return stage


def verify_stage_cases(world, stage):
    """署名の前に、一式を信頼できる checkout の道具と元の file で作り直して比べる（P2-5）。"""
    counter = [0]

    def run(stage_path, version=VERSION, timestamp=STAMP, work=None, extra=(), offer=OFFER):
        counter[0] += 1
        work = work or os.path.join(world.base, "verify-work", str(counter[0]))
        return ["verify-stage", "--stage", stage_path, "--version", version, "--commit", COMMIT, "--timestamp", timestamp, "--work", work,
                "--root", world.root, "--groups", world.groups, "--maven-licenses", world.maven_licenses,
                "--allowances", world.allowances] + offer_options(offer) + list(extra)

    expect("署名の前の照合: 作り直した一式と byte で一致する", assemble_delivery.main, run(stage), 0, "byte で一致した")
    # 申し出の値（利用者の決定 D8）は、build の時と同じ値を渡す。違えば一覧が違い、渡さなければ正式の版の SBOM を作り直せない
    expect("署名の前の照合: 申し出の会社名が一式を作った時と違う", assemble_delivery.main, run(stage, offer=("株式会社別の提供元", OFFER[1])), 1,
           "信頼できる checkout で作り直した物と違う: THIRD-PARTY-NOTICES.txt")
    expect("署名の前の照合: 正式の版で申し出の値を渡さない", assemble_delivery.main, run(stage, offer=None), 1, "提供元の会社名と宛先が要る")

    def tampered(title, text, change, resum=True, **options):
        counter[0] += 1
        copy = os.path.join(world.base, "tampered", str(counter[0]), os.path.basename(stage))
        shutil.copytree(stage, copy)
        change(lambda name: os.path.join(copy, *name.split("/")))
        if resum:
            with open(os.path.join(copy, "SHA256SUMS"), "w", encoding="utf-8", newline="\n") as stream:
                stream.write(assemble_delivery.sums_text(copy))
        expect("署名の前の照合: " + title, assemble_delivery.main, run(copy, **options), 1, text)

    append = lambda name, data=b"x": (lambda at: open(at(name), "ab").write(data))
    for name in ("README.md", "CHANGELOG.md", "task-definitions/task-definition.migrator.json", "task-definitions/offline/validate-task-definition.ps1",
                 "push-image.sh", "sbom/application.cdx.json", "THIRD-PARTY-NOTICES.txt", "images/images.txt"):
        tampered("%s を変えて SHA256SUMS も合わせた" % name, "信頼できる checkout で作り直した物と違う: " + name, append(name))
    tampered("file を変えて SHA256SUMS を合わせない", "SHA256SUMS が一式の file と違う", append("README.md"), resum=False)
    tampered("file を足した", "作り直した物と違う: 余分 ['cloudformation/extra.yaml']", lambda at: open(at("cloudformation/extra.yaml"), "w").write("x"))
    tampered("file を除いた", "不足 ['migrator/README.md']", lambda at: os.remove(at("migrator/README.md")))

    def repacked(at):
        # 同じ中身の image を、別の固め方（時刻と mode が違う tar）にした物
        directory = os.path.join(world.base, "repacked-%d" % counter[0])
        oci_layout.extract(at("images/clamav.oci.tar"), directory)
        with tarfile.open(at("images/clamav.oci.tar"), "w") as tar:
            for name in sorted(os.listdir(directory)) + ["blobs/sha256/" + blob for blob in sorted(os.listdir(os.path.join(directory, "blobs", "sha256")))]:
                if os.path.isfile(os.path.join(directory, *name.split("/"))):
                    tar.add(os.path.join(directory, *name.split("/")), arcname=name)
    tampered("image の tar の固め方が違う", "作り直した物と違う: images/clamav.oci.tar", repacked)
    tampered("一覧の版が信頼できる値と違う", "一式の一覧の package が、信頼できる値と違う", lambda at: None, version="v2026.12.2")
    tampered("一覧の時刻が信頼できる値と違う", "一式の一覧の builtAt が、信頼できる値と違う", lambda at: None, timestamp="2026-12-02T00:00:00Z")
    tampered("署名の前の一式に署名がある", "署名の前の一式に、署名", lambda at: open(at("SHA256SUMS.sig"), "wb").write(b"s" * 64), resum=False)
    tampered("試しとして照合する", "一式の一覧の package が、信頼できる値と違う", lambda at: None, extra=["--trial"])
    busy = os.path.join(world.base, "busy")
    os.makedirs(busy)
    open(os.path.join(busy, "x"), "w").write("x")
    expect("署名の前の照合: 作業の directory が空でない", assemble_delivery.main, run(stage, work=busy), 1, "作業の directory が空でない")


def pack_cases(world, stage):
    expect("署名の無い正式の一式は固めない", assemble_delivery.main, ["pack", "--stage", stage, "--out", os.path.join(world.base, "zip")], 1, "署名（SHA256SUMS.sig）が無い")
    before = os.path.join(world.base, "zip-before-signing")
    expect("署名の前の検査のための zip", assemble_delivery.main, ["pack", "--stage", stage, "--out", before, "--before-signing"], 0, ".zip")
    unsigned = os.path.join(before, os.path.basename(stage) + ".zip")
    expect("署名の前の zip を検査する", inspect_delivery.main, [unsigned, "--version", VERSION, "--commit", COMMIT, "--before-signing"], 0, "delivery inspection PASS")
    expect("署名の前の zip を、署名の後として検査しない", inspect_delivery.main, [unsigned, "--version", VERSION, "--commit", COMMIT], 1, "必要な file が無い: SHA256SUMS.sig")
    expect("試しを署名の前として検査しない", inspect_delivery.main, [unsigned, "--version", VERSION, "--commit", COMMIT, "--before-signing", "--trial"], 2,
           "--before-signing は正式の一式だけ")
    with open(os.path.join(stage, "SHA256SUMS.sig"), "wb") as stream:
        stream.write(b"s" * 64)

    def refused(title, text, change):
        copy = os.path.join(world.base, "stage", os.path.basename(stage))
        shutil.rmtree(os.path.dirname(copy), ignore_errors=True)
        shutil.copytree(stage, copy)
        change(copy)
        expect(title, assemble_delivery.main, ["pack", "--stage", copy, "--out", os.path.join(world.base, "refused-zip")], 1, text)

    refused("署名の後に file が変わった", "SHA256SUMS の後に変わった file: README.md", lambda at: open(os.path.join(at, "README.md"), "a").write("x"))
    refused("署名の後に file が増えた", "SHA256SUMS と一式の file が違う", lambda at: open(os.path.join(at, "extra.txt"), "w").write("x"))
    refused("署名の後に file が減った", "SHA256SUMS と一式の file が違う", lambda at: os.remove(os.path.join(at, "CHANGELOG.md")))
    renamed = os.path.join(world.base, "renamed")
    shutil.copytree(stage, renamed)
    expect("directory の名前が一覧と違う", assemble_delivery.main, ["pack", "--stage", renamed, "--out", os.path.join(world.base, "refused-zip")], 1, "名前が一覧と違う")
    expect("正式の一式を固める", assemble_delivery.main, ["pack", "--stage", stage, "--out", os.path.join(world.base, "zip")], 0, ".zip")
    expect("署名の後の一式を、署名の前として固めない", assemble_delivery.main, ["pack", "--stage", stage, "--out", os.path.join(world.base, "zip-again"), "--before-signing"], 1,
           "--before-signing は、署名の前の正式の一式だけ")
    signed = os.path.join(world.base, "zip", os.path.basename(stage) + ".zip")
    expect("署名のある zip を、署名の前として検査しない", inspect_delivery.main, [signed, "--version", VERSION, "--commit", COMMIT, "--before-signing"], 1, "署名の file")
    return signed


# ---- zip の検査

def inspect_cases(world, package):
    empty = os.path.join(world.base, "allow.txt")
    open(empty, "w", encoding="utf-8").close()
    stem = os.path.basename(package)[:-4]
    arguments = lambda path, *extra: [path, "--version", VERSION, "--commit", COMMIT, "--allowlist", empty] + list(extra)
    expect("正式の納品物", inspect_delivery.main, arguments(package), 0, "delivery inspection PASS")
    expect("repo の許可表", inspect_delivery.main, [package, "--version", VERSION, "--commit", COMMIT], 0, "delivery inspection PASS")
    expect("別の版として検査する", inspect_delivery.main, [package, "--version", "v2026.12.2", "--commit", COMMIT, "--allowlist", empty], 1, "zip の名前")
    expect("試しとして検査する", inspect_delivery.main, arguments(package, "--trial"), 1, "zip の名前")
    expect("template の無い正式の納品物は無い", inspect_delivery.main, arguments(package, "--without-cloudformation"), 2, "試しだけで使える")
    directory = os.path.join(world.base, "inspect")
    os.makedirs(directory)
    target = os.path.join(directory, os.path.basename(package))

    def broken(title, text, change=None, add=(), infos=(), resum=True, extra=()):
        """change と add を当てた zip を作る。resum なら SHA256SUMS も合わせる（組立ての誤りを、checksum に頼らずに見つける）。"""
        with zipfile.ZipFile(package) as before:
            entries = []
            for info in before.infolist():
                body = before.read(info)
                name = info.filename[len(stem) + 1:]
                if change:
                    body = change(name, body)
                if body is not None:
                    entries.append((name, body, info.external_attr))
            entries += [(name, body, 0o100644 << 16) for name, body in add]
            if resum:
                sums = "".join("%s  %s\n" % (generate_sbom.sha256(body), name) for name, body, _ in sorted(entries) if name not in ("SHA256SUMS", "SHA256SUMS.sig"))
                entries = [(name, sums.encode() if name == "SHA256SUMS" else body, mode) for name, body, mode in entries]
        with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as after:
            for name, body, mode in entries:
                info = zipfile.ZipInfo("%s/%s" % (stem, name))
                info.external_attr = mode
                info.create_system = 3
                after.writestr(info, body)
            for info, body in infos:
                with contextlib.suppress(UserWarning):
                    after.writestr(info, body)
        expect(title, inspect_delivery.main, arguments(target, *extra), 1, text)

    for name in (".kiro/specs/x.md", "src/main/java/A.txt", "pom.xml", ".git/config", "CLAUDE.md", "AGENTS.md", "tools/x.txt", "db/migration-dev/x.txt",
                 "migrator/V1__x.sql", "x/application-dev.yml", "a/B.class", "a/B.java", "x.py", ".github/workflows/x", "deep/.env", "a/key.p8", "a/server.key"):
        broken("入れてはいけない file（%s）" % name, "使えない名前" if name.startswith(".") or "/." in name else "入れてはいけない file", add=[(name, b"x")])
    for name in ("README.md", "CHANGELOG.md", "push-image.sh", "verify-delivery.sh", "verify-delivery.ps1", "images/clamav.oci.tar", "sbom/application.cdx.json",
                 "THIRD-PARTY-NOTICES.txt", "cloudformation/30-app.yaml", "cloudformation/stack-policy-10-data.json", "migrator/README.md", "SHA256SUMS", "release-manifest.json",
                 "task-definitions/task-definition.prod.json", "task-definitions/task-definition.prod.local-login.json", "cloudformation/15-hold-journal.yaml",
                 "task-definitions/task-definition.migrator-ops.json"):
        broken("必要な file（%s）が無い" % name, "必要な file が無い: " + name, lambda n, b, name=name: None if n == name else b)
    broken("署名が無い", "必要な file が無い: SHA256SUMS.sig", lambda n, b: None if n == "SHA256SUMS.sig" else b)
    for name in ("notes.txt", "images/extra.oci.tar", "cloudformation/40-extra.yaml", "task-definitions/offline/test-x.ps1", "sbom/extra.cdx.json"):
        broken("許可した一覧に無い file（%s）" % name, "許可した一覧に無い file がある: " + name, add=[(name, b"x")])
    broken("署名の大きさが違う", "署名の大きさ", lambda n, b: b"short" if n == "SHA256SUMS.sig" else b)

    # 文の中の内部の文字列
    added = "内部の文字列が許可表に無い（種類 件数 path）: "
    for kind, text in (("kiro", ".kiro/specs"), ("drive", "C:" + "\\Users\\someone"), ("drive", "C:" + "\\\\Users\\\\someone"), ("drive", "D:" + "/work/x"),
                       ("drive", "e:" + "\\build"), ("home", "/home/" + "someone/x"),
                       ("home", "/Users/" + "someone/x"), ("mail", "someone@" + "company.co.jp"), ("dev-only", "dev-only-" + "change-this"),
                       ("private-key", "-----BEGIN " + "PRIVATE KEY-----"), ("aws-key", "AKIA" + "ABCDEFGHIJKLMNOP")):
        broken("文の中の %s（%s）" % (kind, text), "%s%s 1 migrator/README.md" % (added, kind), lambda n, b, text=text: b + text.encode() + b"\n" if n == "migrator/README.md" else b)
    broken("script の中の mail address", added + "mail 1 push-image.sh", lambda n, b: b + b"# someone@" + b"company.com\n" if n == "push-image.sh" else b)
    for word in ("deploy-runbook", "ENT-AWS-P8", "NF07", "DG-1", "SRE-12", "DBA-4", "recheck"):
        broken("正式の納品物の開発の用語（%s）" % word, "開発の用語が 1 件残っている", lambda n, b, word=word: b + word.encode() + b"\n" if n == "migrator/README.md" else b)
    broken("--forbid の文字列（大文字と小文字の違いを問わない）", "入れてはいけない文字列（--forbid）がある: CHANGELOG.md",
           lambda n, b: b + b"made by Some-Owner\n" if n == "CHANGELOG.md" else b, extra=("--forbid", "some-owner"))
    broken("第三者の表示の中の秘密鍵", added + "private-key 1 THIRD-PARTY-NOTICES.txt",
           lambda n, b: b + b"-----BEGIN " + b"RSA PRIVATE KEY-----\n" if n == "THIRD-PARTY-NOTICES.txt" else b)
    with zipfile.ZipFile(package) as before, zipfile.ZipFile(target, "w") as after:
        bodies = {info.filename: before.read(info) for info in before.infolist()}
        name = stem + "/THIRD-PARTY-NOTICES.txt"
        bodies[name] += b"Author <author@" + b"project.org> /home/" + b"builder/x\n"
        sums = "".join("%s  %s\n" % (generate_sbom.sha256(body), path[len(stem) + 1:]) for path, body in sorted(bodies.items()) if not path.endswith(("/SHA256SUMS", "/SHA256SUMS.sig")))
        bodies[stem + "/SHA256SUMS"] = sums.encode()
        for info in before.infolist():
            after.writestr(info, bodies[info.filename])
    expect("第三者の license の表示の mail address は残す", inspect_delivery.main, arguments(target), 0, "PASS")
    stale = os.path.join(world.base, "stale.txt")
    open(stale, "w", encoding="utf-8").write("# 注\nkiro 1 migrator/README.md  # 理由\n")
    expect("許可表の行が古い", inspect_delivery.main, [package, "--version", VERSION, "--commit", COMMIT, "--allowlist", stale], 1, "許可表の行が実際と違う")

    # 版・commit・digest の食い違い
    swap = lambda target_name, before, after: (lambda n, b: b.replace(before, after) if n == target_name else b)
    broken("表紙の版", "README の表紙の版が違う", swap("README.md", b"| `v2026.12.1` |", b"| `v2026.12.2` |"))
    broken("表紙の commit", "README の表紙のcommitが違う", swap("README.md", b"| `0123456789ab` |", b"| `fedcba987654` |"))
    broken("表紙に試しの注意", "README の表紙の試しの注意", lambda n, b: "署名がありません\n".encode() + b if n == "README.md" else b)
    broken("CHANGELOG の節", "CHANGELOG に版の節が無い", swap("CHANGELOG.md", b"## v2026.12.1", b"## v2026.12.3"))
    broken("一覧の版", "一覧の版", swap("release-manifest.json", b'"version": "v2026.12.1"', b'"version": "v2026.12.2"'))
    broken("一覧の commit", "一覧の commit", swap("release-manifest.json", b'"commit": "0123456789ab"', b'"commit": "fedcba987654"'))
    broken("一覧の試しの印", "一覧の試しの印", swap("release-manifest.json", b'"trial": false', b'"trial": true'))
    broken("一覧の DB の版", "一覧の DB の版が無い: schemaVersion", swap("release-manifest.json", b'"schemaVersion": "206"', b'"schemaVersion": ""'))
    broken("一覧の tag", "image app の tag", swap("release-manifest.json", b'"tag": "v2026.12.1-0123456789ab"', b'"tag": "latest"'))
    digest = oci_layout.OciLayout(os.path.join(world.images, "app")).digest.encode()
    broken("一覧の digest", "image app の digest", swap("release-manifest.json", digest, b"sha256:" + b"0" * 64))
    broken("README の digest", "image app の digest が README にある", swap("README.md", digest, b"sha256:" + b"0" * 64))
    broken("image の一覧（images.txt）", "images.txt は一覧と同じ", swap("images/images.txt", digest, b"sha256:" + b"0" * 64))
    broken("SBOM の digest", "image app の SBOM の digest", swap("sbom/image-app.cdx.json", digest[7:], b"0" * 64))
    broken("image の順番の入替え", "images.txt は一覧と同じ", lambda n, b: b"".join(reversed(b.splitlines(True))) if n == "images/images.txt" else b)
    with zipfile.ZipFile(package) as archive:
        migrator = archive.read(stem + "/images/migrator.oci.tar")
    broken("image の file の取違え", "image app の digest", lambda n, b: migrator if n == "images/app.oci.tar" else b)
    broken("壊れた image の file", "image app を読めない", lambda n, b: b[:2000] if n == "images/app.oci.tar" else b)

    def image_with(name, **changes):
        """1 つの image を作り直した tar と、その digest。一覧・README・SBOM・images.txt も合わせる。"""
        layout_dir = os.path.join(world.base, "image-with")
        shutil.rmtree(layout_dir, ignore_errors=True)
        original = release_fixture.DEBIAN
        release_fixture.DEBIAN = original + changes.get("files", [])
        release_fixture.APP_UPPER = list(changes.get("upper", []))
        real_dumps = release_fixture.json.dumps

        def dumps(value, *positional, **named):
            if isinstance(value, dict) and "rootfs" in value:
                value["config"].update(changes.get("config", {}))
                value["history"] += changes.get("history", [])
            return real_dumps(value, *positional, **named)

        release_fixture.json.dumps = dumps
        try:
            world.layout(layout_dir, name, without_truststore=changes.get("without_truststore", False))
        finally:
            release_fixture.DEBIAN = original
            release_fixture.APP_UPPER = []
            release_fixture.json.dumps = real_dumps
        layout = oci_layout.OciLayout(os.path.join(layout_dir, name))
        path = os.path.join(layout_dir, name + ".tar")
        oci_layout.write_tar(os.path.join(layout_dir, name), path)
        body = open(path, "rb").read()
        before = oci_layout.OciLayout(os.path.join(world.images, name)).digest.encode()

        def change(entry, data):
            if entry == "images/%s.oci.tar" % name:
                return body
            data = data.replace(before, layout.digest.encode()).replace(before[7:], layout.digest.encode()[7:]) if not entry.endswith(".oci.tar") else data
            return data

        return change

    sized = lambda change: change
    for path in ("app/pom.xml", "app/x.sql", "app/extra.txt", "app/rds-ca/global-bundle.pem", "app/rds-ca/other.p12", "opt/.kiro/x", "CLAUDE.md",
                 "srv/db/migration-dev/x.sql", "home/.git/config"):
        broken("image の層に入れてはいけない file（%s）" % path, "image app に入れてはいけない file", sized(image_with("app", files=[(path, b"x")])))
    # 後の層で消した（whiteout）file も、下の層の blob として一式に入るので拒む
    for path, upper in (("CLAUDE.md", ".wh.CLAUDE.md"), ("app/extra.txt", "app/.wh.extra.txt"), ("opt/.kiro/x", "opt/.wh..kiro")):
        broken("image の下の層にあり、後の層で消した入れてはいけない file（%s）" % path, "image app に入れてはいけない file: " + path,
               sized(image_with("app", files=[(path, b"x")], upper=[(upper, b"")])))
    broken("RDS の証明書の truststore の無い image", "image migrator の RDS の証明書の truststore", image_with("migrator", without_truststore=True))
    broken("app と移行用の image の取違え", "image app の起動の命令が、app の image の物でない", image_with("app", config=release_fixture.ROLES["migrator"]))
    broken("移行用の image に app の起動の命令", "image migrator の起動の命令が、migrator の image の物でない",
           image_with("migrator", config=release_fixture.ROLES["app"]))
    broken("root で動く image", "image clamav の user が違う", image_with("clamav", config={"User": "root"}))
    for title, changes in (("環境変数の秘密", {"config": {"Env": ["DB_PASSWORD=x"]}}), ("label の秘密", {"config": {"Cmd": ["--token=x"]}})):
        broken("image の設定（%s）" % title, "image app の設定に、秘密らしい値がある", image_with("app", **changes))
    broken("image の設定の個人の directory", "入れてはいけない文字列がある: home", image_with("app", config={"Env": ["X=/home/" + "someone/x"]}))
    broken("image の build の履歴の内部の path", "入れてはいけない文字列がある: kiro", image_with("app", history=[{"created_by": "COPY .kiro/specs /x"}]))
    broken("image の設定の --forbid の文字列", "（--forbid）がある", image_with("app", history=[{"created_by": "by Some-Owner"}]), extra=("--forbid", "some-owner"))
    broken("image の label が違う", "image app の label の版", image_with("app", config={"Labels": {"org.opencontainers.image.version": "v1", "org.opencontainers.image.revision": COMMIT}}))
    broken("image の本物でない印", "image app の本物でない印", image_with("app", config={"Labels": {
        "org.opencontainers.image.version": VERSION, "org.opencontainers.image.revision": COMMIT, "ses.placeholder": "true"}}))
    other = os.path.join(world.base, "other-app.jar")
    rewritten_zip(world.jar, other, lambda name, body: body + b"\n" if name.endswith("application.yml") else body)
    real_jar, world.jar = world.jar, other
    change = image_with("app")
    world.jar = real_jar
    broken("image の JAR が違う", "image app の JAR", change)

    # SHA256SUMS・zip の形
    broken("SHA256SUMS に無い file", "SHA256SUMS の file の一覧",
           lambda n, b: b"".join(line for line in b.splitlines(True) if not line.endswith(b"  CHANGELOG.md\n")) if n == "SHA256SUMS" else b, resum=False)
    broken("SHA256SUMS と違う file", "SHA256SUMS と違う: CHANGELOG.md", lambda n, b: b + b"\n" if n == "CHANGELOG.md" else b, resum=False)
    broken("SHA256SUMS の行の形", "SHA256SUMS の行が違う", lambda n, b: b + b"x  ../y\n" if n == "SHA256SUMS" else b, resum=False)
    broken("CRLF の script", "push-image.sh は LF", lambda n, b: b.replace(b"\n", b"\r\n") if n == "push-image.sh" else b)
    link = zipfile.ZipInfo(stem + "/link")
    link.create_system, link.external_attr = 3, 0o120777 << 16
    broken("symbolic link", "通常の file でない物", infos=[(link, b"/etc/passwd")])
    for name in ("../outside", "/absolute", "other/README.md", stem + "/../x", stem + "/a b", stem + "/日本語", stem + "/directory/", stem):
        broken("zip の中の名前（%s）" % name.replace(stem, "<top>"), "FAIL", infos=[(zipfile.ZipInfo(name), b"x")])
    duplicated = zipfile.ZipInfo(stem + "/readme.MD")
    broken("大文字と小文字だけが違う名前", "名前の重複が無い", infos=[(duplicated, b"x")])
    plain = os.path.join(directory, "not.zip")
    open(plain, "w").write("x")
    expect("zip でない", inspect_delivery.main, arguments(plain), 1, "納品物を読めない")


def trial_cases(world):
    """試し: template が無い repo と、本物でない image。"""
    images = os.path.join(world.base, "trial-images")
    for name in ("app", "migrator"):
        shutil.copytree(os.path.join(world.images, name), os.path.join(images, name))
    world.layout(images, "clamav", placeholder=True)
    sbom = os.path.join(world.base, "trial-sbom")
    expect("試しの SBOM（本物でない image は package が無くてよい）", generate_sbom.main, world.sbom_arguments(sbom, images=images), 0)
    root = os.path.join(world.base, "trial-root")
    shutil.copytree(world.root, root)
    shutil.rmtree(os.path.join(root, "infra", "aws"))
    out = os.path.join(world.base, "trial")
    extra = ["--trial", "--without-cloudformation", "--placeholder", "clamav"]
    expect("試しの一式", assemble_delivery.main, world.assemble_arguments(out, images=images, sbom=sbom, root=root, extra=extra), 0, "-TRIAL-UNSIGNED")
    stage = os.path.join(out, "ses-manager-pro-%s-%s-TRIAL-UNSIGNED" % (VERSION, COMMIT))
    manifest = json.load(open(os.path.join(stage, "release-manifest.json"), encoding="utf-8"))
    tags = {item["tag"] for item in manifest["images"]} | {line.split("\t")[5] for line in open(os.path.join(stage, "images", "images.txt"), encoding="utf-8").read().splitlines()}
    report("試しの image の tag は末尾が -trial（一覧と images.txt）", tags == {"%s-%s-trial" % (VERSION, COMMIT)}, tags)
    expect("試しの署名の前の照合", assemble_delivery.main, ["verify-stage", "--stage", stage, "--version", VERSION, "--commit", COMMIT, "--timestamp", STAMP,
                                                    "--work", os.path.join(world.base, "trial-verify"), "--trial", "--without-cloudformation",
                                                    "--root", root, "--groups", world.groups, "--maven-licenses", world.maven_licenses,
                                                    "--allowances", world.default_allowances] + offer_options(OFFER), 0, "byte で一致した")
    expect("試しを署名の前の照合で正式として扱わない", assemble_delivery.main, ["verify-stage", "--stage", stage, "--version", VERSION, "--commit", COMMIT,
                                                                "--timestamp", STAMP, "--work", os.path.join(world.base, "trial-verify-formal"),
                                                                "--without-cloudformation", "--root", root, "--groups", world.groups, "--maven-licenses", world.maven_licenses,
                                                                "--allowances", world.default_allowances] + offer_options(OFFER), 1, "信頼できる値と違う")
    readme = open(os.path.join(stage, "README.md"), encoding="utf-8").read()
    report("試しの表紙", "**これは試しの一式です。署名がありません。**" in readme and "試し（署名なし）" in readme and "`cloudformation/`" not in readme.split("## 2.")[0], readme[:800])
    expect("試しを固める", assemble_delivery.main, ["pack", "--stage", stage, "--out", out], 0, "-TRIAL-UNSIGNED.zip")
    check = [stage + ".zip", "--version", VERSION, "--commit", COMMIT]
    expect("試しの検査", inspect_delivery.main, check + ["--trial", "--without-cloudformation"], 0, "delivery inspection PASS")
    expect("試しを正式として検査する", inspect_delivery.main, check, 1, "zip の名前")
    # 試しの開発の用語は、警告と件数の報告だけ（正式は inspect_cases で失敗を確かめる）
    worded = os.path.join(world.base, "trial-worded", os.path.basename(stage) + ".zip")
    os.makedirs(os.path.dirname(worded))
    with zipfile.ZipFile(stage + ".zip") as before, zipfile.ZipFile(worded, "w", zipfile.ZIP_DEFLATED) as after:
        prefix = os.path.basename(stage) + "/"
        bodies = {info.filename: before.read(info) for info in before.infolist()}
        bodies[prefix + "migrator/README.md"] += b"deploy-runbook NF07\n"
        bodies[prefix + "SHA256SUMS"] = "".join("%s  %s\n" % (generate_sbom.sha256(body), name[len(prefix):]) for name, body in sorted(bodies.items())
                                              if not name.endswith("/SHA256SUMS")).encode()
        for info in before.infolist():
            after.writestr(info, bodies[info.filename])
    expect("試しの開発の用語は警告と件数", inspect_delivery.main, [worded, "--version", VERSION, "--commit", COMMIT, "--trial", "--without-cloudformation"], 0,
           "WARN 開発の用語が 2 件（1 file）")
    expect("署名の前の固め方は試しに使わない", assemble_delivery.main, ["pack", "--stage", stage, "--out", os.path.join(out, "before"), "--before-signing"], 1,
           "--before-signing は、署名の前の正式の一式だけ")
    with open(os.path.join(stage, "SHA256SUMS.sig"), "wb") as stream:
        stream.write(b"s" * 64)
    expect("試しに署名を付けて固めない", assemble_delivery.main, ["pack", "--stage", stage, "--out", os.path.join(out, "signed")], 1, "試しに署名がある")


def main():
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    with tempfile.TemporaryDirectory() as base:
        world = World(base)
        sbom_cases(world)
        layout_cases(world)
        stage = assemble_cases(world)
        verify_stage_cases(world, stage)
        package = pack_cases(world, stage)
        inspect_cases(world, package)
        trial_cases(world)
    station_cases()
    print("delivery self-test: %d cases, %d mismatched" % (cases, mismatched))
    return 1 if mismatched else 0


if __name__ == "__main__":
    sys.exit(main())
