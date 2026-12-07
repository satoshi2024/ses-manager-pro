#!/usr/bin/env python3
"""納品物の SBOM（CycloneDX JSON 1.5）と、第三者の license の一覧を作る（ENT-AWS-P8）。

    python3 scripts/release/generate_sbom.py --jar <release の JAR> --version <版> --commit <12桁> \
        --image app=<OCI layout> --image migrator=<OCI layout> --image clamav=<OCI layout> --timestamp <ISO 8601 の UTC> --out <出力先>

作る物: <出力先>/sbom/application.cdx.json（JAR の library と同梱の frontend・font）、sbom/image-<名前>.cdx.json（image の OS の package・
JRE・RDS の認証局の証明書の束 等）、THIRD-PARTY-NOTICES.txt、license-gaps.json（分からない license と、全文を含めていない物。報告のためで、納品物には入れない）。

Python の標準 library だけを使う。network・docker・package の道具は使わない。読むのは、納品する JAR と OCI layout の byte 列と、repo の中の
2 つの表（bundled-components.json・maven-groups.txt）と、image に入れる RDS の証明書の束（infra/rds-ca）だけである。image の OS の package は、layout の層の中の package の一覧
（dpkg の status か apk の installed）を読む。dpkg-query の出力と同じ物で、納品する image そのものから取れる。
license は、JAR の中の pom.xml、MANIFEST の Bundle-License、LICENSE の file の順に探し、どれも無ければ NOASSERTION と書く（推測で埋めない）。
"""
import argparse
import hashlib
import io
import json
import os
import re
import sys
import uuid
import xml.etree.ElementTree as ElementTree
import zipfile
from urllib.parse import quote

import oci_layout

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
NOASSERTION = "NOASSERTION"
NOT_INCLUDED = "全文を含めていない"
IMAGES = ("app", "migrator", "clamav")
JRE_LICENSE = "opt/java/openjdk/legal/java.base/LICENSE"
# app と移行用の image の truststore の元（AWS が公開している Amazon RDS の認証局の証明書の束。repo に同梱し、SHA-256 を固定している）
RDS_CA, RDS_CA_README, TRUSTSTORE = "infra/rds-ca/global-bundle.pem", "infra/rds-ca/README.md", "app/rds-ca/rds-ca.p12"
LIBRARY = re.compile(r"\A(.+?)-(\d[\w.\-]*)\.jar\Z")
LICENSE_FILE = re.compile(r"\A(?:META-INF/)?(?:licen[sc]es?/[^/]+|(?:licen[sc]es?|notices?|copying)(?:[-._][^/]*)?)\Z", re.IGNORECASE)

# SPDX の id として書く物だけ。これ以外は名前で書く
SPDX = {
    "Apache-2.0", "MIT", "BSD-2-Clause", "BSD-3-Clause", "CC0-1.0", "EPL-1.0", "EPL-2.0", "GPL-2.0-only", "GPL-3.0-only",
    "MPL-1.1", "MPL-2.0", "IPA", "ISC", "Zlib",
}
# license の文が決まっていて、1つ含めれば足りる物。MIT・BSD 等は、著作権の表示が物ごとに違うため含めない
FIXED_TEXT = {
    "Apache-2.0": ("apache license", "terms and conditions for use, reproduction, and distribution"),
    "EPL-1.0": ("eclipse public license - v 1.0", "1. definitions"),
    "EPL-2.0": ("eclipse public license - v 2.0", "1. definitions"),
    "GPL-2.0-only": ("gnu general public license", "version 2, june 1991", "terms and conditions for copying"),
    "GPL-3.0-only": ("gnu general public license", "version 3, 29 june 2007", "terms and conditions"),
    "LGPL-2.1": ("gnu lesser general public license", "version 2.1, february 1999", "terms and conditions for copying"),
    "MPL-1.1": ("mozilla public license", "version 1.1", "1. definitions"),
    "MPL-2.0": ("mozilla public license", "version 2.0", "1. definitions"),
    "CC0-1.0": ("cc0 1.0 universal", "statement of purpose"),
    "IPA": ("ipa font license agreement", "article 1"),
}
NAMES = {
    "apache-2.0": "Apache-2.0",
    "apache 2.0": "Apache-2.0",
    "apache license 2.0": "Apache-2.0",
    "apache license, version 2.0": "Apache-2.0",
    "the apache license, version 2.0": "Apache-2.0",
    "the apache software license, version 2.0": "Apache-2.0",
    "apache software license - version 2.0": "Apache-2.0",
    "mit": "MIT",
    "mit license": "MIT",
    "the mit license": "MIT",
    "bsd-2-clause": "BSD-2-Clause",
    "bsd-3-clause": "BSD-3-Clause",
    "edl 1.0": "BSD-3-Clause",
    "eclipse distribution license - v 1.0": "BSD-3-Clause",
    "epl 1.0": "EPL-1.0",
    "epl 2.0": "EPL-2.0",
    "eclipse public license - v 1.0": "EPL-1.0",
    "eclipse public license - v 2.0": "EPL-2.0",
    "gpl2 w/ cpe": "GPL-2.0-only WITH Classpath-exception-2.0",
    "lgpl 2.1": "LGPL-2.1",
    "gnu library or lesser general public license (lgpl) v2.1": "LGPL-2.1",
    "mpl 1.1": "MPL-1.1",
    "mpl 2.0": "MPL-2.0",
    "public domain, per creative commons cc0": "CC0-1.0",
}
URLS = (
    ("apache.org/licenses/license-2.0", "Apache-2.0"),
    ("repository.jboss.org/licenses/apache-2.0", "Apache-2.0"),
    ("opensource.org/licenses/mit", "MIT"),
    ("opensource.org/licenses/bsd-2-clause", "BSD-2-Clause"),
    ("opensource.org/licenses/bsd-3-clause", "BSD-3-Clause"),
    ("asm.ow2.io/license", "BSD-3-Clause"),
    ("eclipse.org/org/documents/edl-v10", "BSD-3-Clause"),
    ("eclipse.org/legal/epl-v10", "EPL-1.0"),
    ("eclipse.org/legal/epl-2.0", "EPL-2.0"),
    ("eclipse.org/legal/epl-v20", "EPL-2.0"),
    ("gnu.org/software/classpath/license", "GPL-2.0-only WITH Classpath-exception-2.0"),
    ("gnu.org/licenses/lgpl-2.1", "LGPL-2.1"),
    ("gnu.org/licenses/old-licenses/lgpl-2.1", "LGPL-2.1"),
    ("mozilla.org/mpl/mpl-1.1", "MPL-1.1"),
    ("mozilla.org/mpl/2.0", "MPL-2.0"),
    ("mozilla.org/en-us/mpl/2.0", "MPL-2.0"),
    ("creativecommons.org/publicdomain/zero/1.0", "CC0-1.0"),
)
# LICENSE の file の文から分かる物。file に複数の license が並ぶ時は、最初に現れた物（その library 自身の物）を採る
TEXTS = (
    (r"gnu lesser general public license", "LGPL-2.1"),
    (r"(?:gnu general public license version 2|version 2 of\s+the gnu general public license)", "GPL-2.0-only"),
    (r"eclipse public license - v 2\.0", "EPL-2.0"),
    (r"eclipse public license - v 1\.0", "EPL-1.0"),
    (r"mozilla public license(?:,)? version 2\.0", "MPL-2.0"),
    (r"apache license[\s,]*version 2\.0", "Apache-2.0"),
    (r"permission is hereby granted, free of charge", "MIT"),
    (r"redistribution and use in source and binary forms(?:(?!redistribution and use).){0,1200}neither the name", "BSD-3-Clause"),
)


class SbomError(Exception):
    """SBOM を作れない（推測で続けない）。"""


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def decode(data):
    try:
        text = data.decode("utf-8-sig")
    except UnicodeDecodeError:
        text = data.decode("latin-1")
    return text.replace("\r\n", "\n").replace("\r", "\n")


def normalized(name, url=""):
    """pom や MANIFEST に書かれた license の名前と URL を、SPDX の id か、書かれたままの名前にする。"""
    known = NAMES.get(re.sub(r"\s+", " ", (name or "")).strip().lower())
    if known:
        return known
    if name in SPDX:
        return name
    for text in (url or "", name or ""):
        bare = re.sub(r"\Ahttps?://(?:www\.)?", "", text.strip().lower())
        for prefix, spdx in URLS:
            if bare.startswith(prefix):
                return spdx
    return (name or url or "").strip() or None


def from_manifest(manifest):
    """MANIFEST の Bundle-License（「<名前か URL>;link=...,...」。折返しは連結済み）。"""
    match = re.search(r"^Bundle-License: (.+)$", manifest, re.MULTILINE)
    if not match:
        return []
    found = []
    for clause in re.split(r",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)", match.group(1)):
        parts = clause.split(";")
        name = parts[0].strip().strip('"')
        link = ""
        for part in parts[1:]:
            key, _, value = part.partition("=")
            if key.strip() == "link":
                link = value.strip().strip('"')
        value = normalized(name, link)
        if value and value not in found:
            found.append(value)
    return found


def from_text(text):
    lowered = text.lower()
    matches = []
    for pattern, spdx in TEXTS:
        match = re.search(pattern, lowered, re.DOTALL)
        if match:
            matches.append((match.start(), spdx))
    if not matches:
        return []
    found = [min(matches)[1]]
    if found == ["GPL-2.0-only"] and "universal foss exception" in lowered:
        found.append("Universal-FOSS-exception-1.0")
    return found


def license_entries(names):
    """CycloneDX の licenses。SPDX の id でない物は名前で書く。"""
    return [{"license": {"id": name}} if name in SPDX else {"license": {"name": name}} for name in names]


def property_list(**values):
    return [{"name": "ses:" + key.replace("_", "-"), "value": str(value)} for key, value in sorted(values.items()) if value is not None]


class Collected:
    """一覧・license の全文・不足を集める。"""

    def __init__(self):
        self.rows = []          # (分類, 名前, 版, license の list, 出所)
        self.texts = {}         # SHA-256 -> (文, [対象])
        self.own_text = set()   # 自分の license の文を持つ（名前, 版）

    def row(self, kind, name, version, licenses, source):
        self.rows.append((kind, name, version, tuple(licenses), source))

    def text(self, owner, label, text, is_license=True):
        body = text.strip("\n").rstrip() + "\n"
        entry = self.texts.setdefault(sha256(body.encode("utf-8")), (body, []))
        entry[1].append("%s %s（%s）" % (owner[0], owner[1], label))
        if is_license:
            self.own_text.add(owner)

    def included_fixed_texts(self):
        included = set()
        for body, _ in self.texts.values():
            lowered = re.sub(r"\s+", " ", body.lower())
            for spdx, markers in FIXED_TEXT.items():
                if all(marker in lowered for marker in markers):
                    included.add(spdx)
        return included


# ---- JAR の library

def pom_license(inner, path):
    try:
        root = ElementTree.fromstring(inner.read(path))
    except ElementTree.ParseError:
        return [], None
    found = []
    for element in root.findall("{*}licenses/{*}license"):
        value = normalized((element.findtext("{*}name") or "").strip(), (element.findtext("{*}url") or "").strip())
        if value and value not in found:
            found.append(value)
    version = (root.findtext("{*}version") or root.findtext("{*}parent/{*}version") or "").strip()
    return found, version or None


def maven_component(group, artifact, version, licenses, source, file_name, digest=None, reference=None):
    purl = "pkg:maven/%s/%s@%s?type=jar" % (quote(group, safe="."), quote(artifact, safe=""), quote(version, safe=""))
    component = {
        "type": "library",
        "bom-ref": reference or purl,
        "group": group,
        "name": artifact,
        "version": version,
    }
    if digest:
        component["hashes"] = [{"alg": "SHA-256", "content": digest}]
    component["licenses"] = license_entries(licenses)
    component["purl"] = purl
    component["properties"] = property_list(file=file_name, license_source=source)
    return component


def library_component(name, data, groups, used_groups, collected):
    file_name = name.rsplit("/", 1)[1]
    parsed = LIBRARY.match(file_name)
    if not parsed:
        raise SbomError("library の名前から版を読めない: " + name)
    artifact, version = parsed.groups()
    try:
        inner = zipfile.ZipFile(io.BytesIO(data))
    except zipfile.BadZipFile:
        raise SbomError("library を開けない: " + name) from None
    entries = inner.namelist()
    poms = {}
    for entry in entries:
        match = re.match(r"\AMETA-INF/maven/([^/]+)/([^/]+)/pom\.xml\Z", entry)
        if match:
            poms[match.groups()] = entry
    own = [key for key in poms if key[1] == artifact]
    if len(own) > 1:
        raise SbomError("pom.xml が複数あり groupId を決められない: " + name)
    if own:
        group = own[0][0]
        if artifact in groups:
            raise SbomError("maven-groups.txt の行は要らない（JAR の中に pom.xml がある）: " + artifact)
    elif artifact in groups:
        group = groups[artifact]
        used_groups.add(artifact)
    else:
        raise SbomError("groupId が分からない library（maven-groups.txt に足す）: " + artifact)

    texts = []
    for entry in entries:
        if LICENSE_FILE.match(entry) and not entry.endswith((".class", "/")):
            texts.append((entry, decode(inner.read(entry))))
    licenses, source = [], None
    if own:
        licenses = pom_license(inner, poms[own[0]])[0]
        source = "pom.xml" if licenses else None
    if not licenses and "META-INF/MANIFEST.MF" in entries:
        manifest = re.sub(r"\n ", "", decode(inner.read("META-INF/MANIFEST.MF")))
        licenses = from_manifest(manifest)
        source = "MANIFEST の Bundle-License" if licenses else None
    if not licenses:
        for entry, text in texts:
            if "notice" not in entry.lower():
                licenses = from_text(text)
                if licenses:
                    source = entry
                    break
    if not licenses:
        licenses, source = [NOASSERTION], None
    owner = ("%s:%s" % (group, artifact), version)
    for entry, text in texts:
        if text.strip():
            collected.text(owner, entry, text, "notice" not in entry.lower())
    collected.row("library", owner[0], version, licenses, source)
    component = maven_component(group, artifact, version, licenses, source, name, sha256(data))
    nested = []
    for (inner_group, inner_artifact), path in sorted(poms.items()):
        if (inner_group, inner_artifact) in own:
            continue
        found, inner_version = pom_license(inner, path)
        properties = path.replace("pom.xml", "pom.properties")
        if properties in entries:
            match = re.search(r"^version=(.+)$", decode(inner.read(properties)), re.MULTILINE)
            inner_version = match.group(1).strip() if match else inner_version
        found = found or [NOASSERTION]
        inner_version = inner_version or NOASSERTION
        collected.row("library", "%s:%s" % (inner_group, inner_artifact), inner_version, found, "%s に含まれる" % file_name)
        nested.append(maven_component(inner_group, inner_artifact, inner_version, found, "pom.xml", name + "!/" + path,
                                      reference="pkg:maven/%s/%s@%s#in:%s" % (inner_group, inner_artifact, inner_version, file_name)))
    if nested:
        component["components"] = nested
    return component


def bundled_components(jar, table, collected):
    """同梱の frontend・font・data。表と JAR の中身が、過不足なく、中身（SHA-256）まで一致しなければ失敗する。"""
    prefix = "BOOT-INF/classes/"
    actual = {}
    for name in jar.namelist():
        path = name[len(prefix):]
        if name.startswith(prefix) and not name.endswith("/") and path.startswith(tuple(table["watched"])):
            actual[path] = sha256(jar.read(name))
    listed, components = {}, []
    for item in table["components"]:
        if not item["files"]:
            raise SbomError("file の無い項目: " + item["name"])
        for path, digest in item["files"].items():
            if path in listed:
                raise SbomError("表に 2 回書かれた file: " + path)
            listed[path] = digest
        owner = (item["name"], item["version"])
        component = bundled_component(item, "asset:" + item["name"], collected)
        component["hashes"] = [{"alg": "SHA-256", "content": digest} for digest in item["files"].values()]
        component["properties"] += [{"name": "ses:file", "value": "%s sha256:%s" % pair} for pair in item["files"].items()]
        component["components"] = [bundled_component(part, "asset:%s#%s" % (item["name"], part["name"]), collected, owner[0])
                                   for part in item.get("bundled", [])]
        if not component["components"]:
            del component["components"]
        components.append(component)
    problems = (["表に無い: " + path for path in sorted(set(actual) - set(listed))]
                + ["JAR に無い: " + path for path in sorted(set(listed) - set(actual))]
                + ["中身が違う: " + path for path in sorted(set(actual) & set(listed)) if actual[path] != listed[path]])
    if problems:
        raise SbomError("同梱の file が bundled-components.json と違う: " + "、".join(problems))
    return components


def bundled_component(item, reference, collected, container=None):
    component = {"type": item.get("type", "library"), "bom-ref": reference, "name": item["name"], "version": item["version"],
                 "licenses": license_entries(item["license"])}
    if item.get("copyright"):
        component["copyright"] = item["copyright"]
    if item.get("purl"):
        component["purl"] = item["purl"]
    component["properties"] = property_list(license_source=item["licenseSource"], note=item.get("note"))
    owner = (item["name"], item["version"])
    if item.get("licenseText"):
        path = os.path.join(ROOT, item["licenseText"])
        if not os.path.isfile(path):
            raise SbomError("license の全文の file が無い: " + item["licenseText"])
        with open(path, "rb") as stream:
            collected.text(owner, "license の全文", decode(stream.read()))
    source = "%s に含まれる" % container if container else item["licenseSource"]
    collected.row("同梱の file", item["name"], item["version"], item["license"], source)
    return component


# ---- image の OS の package

def deb_license(contents, links, package):
    path = "usr/share/doc/%s/copyright" % package
    link = links.get("usr/share/doc/" + package)
    if path not in contents and link:
        path = "usr/share/doc/%s/copyright" % link.strip("/").split("/")[-1]
    data = contents.get(path)
    if data is None:
        return [NOASSERTION], None
    text = decode(data)
    found = []
    if text.lstrip().startswith("Format:"):
        for match in re.finditer(r"^License:[ \t]*(\S[^\n]*)$", text, re.MULTILINE):
            name = match.group(1).strip()
            if name not in found:
                found.append(name)
    return (found or [NOASSERTION]), "/" + path


def deb_packages(contents, links, release):
    distribution = "%s-%s" % (release.get("ID", "debian"), release.get("VERSION_ID", ""))
    sources = [contents[path] for path in sorted(contents) if path == "var/lib/dpkg/status" or path.startswith("var/lib/dpkg/status.d/")]
    for block in re.split(r"\n\s*\n", "\n\n".join(decode(source) for source in sources)):
        fields = dict(re.findall(r"^([A-Za-z-]+):[ \t]*([^\n]*)$", block, re.MULTILINE))
        if not fields.get("Package") or "installed" not in fields.get("Status", "install ok installed").split():
            continue
        name, version, arch = fields["Package"], fields["Version"], fields.get("Architecture", "all")
        licenses, source = deb_license(contents, links, name)
        yield {
            "name": name, "version": version, "licenses": licenses, "source": source,
            "purl": "pkg:deb/%s/%s@%s?arch=%s&distro=%s" % (release.get("ID", "debian"), quote(name, safe=""), quote(version, safe=""), arch, distribution),
        }


def apk_packages(contents, release):
    distribution = "%s-%s" % (release.get("ID", "alpine"), release.get("VERSION_ID", ""))
    for path in ("lib/apk/db/installed", "usr/lib/apk/db/installed"):
        if path not in contents:
            continue
        for block in re.split(r"\n\s*\n", decode(contents[path])):
            fields = dict(re.findall(r"^([A-Za-z]):([^\n]*)$", block, re.MULTILINE))
            if not fields.get("P"):
                continue
            yield {
                "name": fields["P"], "version": fields["V"], "licenses": [fields.get("L") or NOASSERTION],
                "source": "/" + path if fields.get("L") else None,
                "purl": "pkg:apk/%s/%s@%s?arch=%s&distro=%s" % (release.get("ID", "alpine"), quote(fields["P"], safe=""), quote(fields["V"], safe=""), fields.get("A", "x86_64"), distribution),
            }


def key_values(data):
    return {key: value.strip('"') for key, value in re.findall(r"^([A-Z_]+)=([^\n]*)$", decode(data), re.MULTILINE)}


def wanted_in_image(path):
    return (path in ("var/lib/dpkg/status", "lib/apk/db/installed", "usr/lib/apk/db/installed", "etc/os-release", "usr/lib/os-release",
                     "opt/java/openjdk/release", JRE_LICENSE)
            or path.startswith("var/lib/dpkg/status.d/")
            or (path.startswith("usr/share/doc/") and path.endswith("/copyright")))


def rds_ca_bundle():
    """app と移行用の image の truststore の元の束。README の表の SHA-256 と一致しなければ失敗する（取得日・取得元も表から読む）。"""
    with open(os.path.join(ROOT, *RDS_CA.split("/")), "rb") as stream:
        data = stream.read()
    with open(os.path.join(ROOT, *RDS_CA_README.split("/")), "rb") as stream:
        readme = decode(stream.read())
    recorded = re.search(r"^\| SHA-256 \| `([0-9a-f]{64})` \|$", readme, re.MULTILINE)
    fetched = re.search(r"^\| 取得日 \| ([0-9]{4}-[0-9]{2}-[0-9]{2}) \|$", readme, re.MULTILINE)
    source = re.search(r"^\| 取得元 \| `(https://[^`]+)` \|$", readme, re.MULTILINE)
    if not (recorded and fetched and source):
        raise SbomError("RDS の証明書の束の README に、SHA-256・取得日・取得元の行が無い")
    if recorded.group(1) != sha256(data):
        raise SbomError("RDS の証明書の束の SHA-256 が README と違う")
    return {"sha256": recorded.group(1), "fetched": fetched.group(1), "source": source.group(1),
            "certificates": data.count(b"-----BEGIN CERTIFICATE-----")}


def rds_ca_component(name, bundle, truststore, collected):
    collected.row("image の証明書の束（%s）" % name, "amazon-rds-ca-global-bundle", bundle["fetched"], [NOASSERTION],
                  "AWS が公開している Amazon RDS の認証局の証明書 %d 枚" % bundle["certificates"])
    return {
        "type": "data", "bom-ref": "rds-ca:" + name, "name": "amazon-rds-ca-global-bundle", "version": bundle["fetched"],
        "supplier": {"name": "Amazon Web Services"}, "hashes": [{"alg": "SHA-256", "content": bundle["sha256"]}],
        "licenses": license_entries([NOASSERTION]), "externalReferences": [{"type": "distribution", "url": bundle["source"]}],
        "properties": property_list(certificates=bundle["certificates"], truststore="/" + TRUSTSTORE, truststore_sha256=truststore),
    }


def image_sbom(name, layout, version, commit, timestamp, jar_digest, collected, bundle):
    layout.verify_layers()
    contents, hashes, _, links = layout.read_files(
        wanted_in_image, lambda path: (path.startswith("app/") and path.endswith(".jar")) or path == TRUSTSTORE)
    placeholder = layout.labels.get("ses.placeholder") == "true"
    release = key_values(contents.get("etc/os-release") or contents.get("usr/lib/os-release") or b"")
    packages = list(deb_packages(contents, links, release)) + list(apk_packages(contents, release))
    if not packages and not placeholder:
        raise SbomError("image の OS の package を読めない: " + name)
    components = []
    if release.get("ID"):
        components.append({"type": "operating-system", "bom-ref": "os:" + name, "name": release["ID"], "version": release.get("VERSION_ID", NOASSERTION)})
    kind = "image の OS の package（%s）" % name
    for package in sorted(packages, key=lambda item: (item["name"], item["version"])):
        collected.row(kind, package["name"], package["version"], package["licenses"], package["source"])
        components.append({
            "type": "library", "bom-ref": package["purl"], "name": package["name"], "version": package["version"],
            "licenses": license_entries(package["licenses"]), "purl": package["purl"],
            "properties": property_list(license_source=package["source"]),
        })
    if "opt/java/openjdk/release" in contents:
        java = key_values(contents["opt/java/openjdk/release"])
        text = re.sub(r"\s+", " ", decode(contents.get(JRE_LICENSE, b""))).lower()
        known = "gnu general public license" in text and "version 2, june 1991" in text and '"classpath" exception to the gpl' in text
        licenses = ["GPL-2.0-only WITH Classpath-exception-2.0"] if known else [NOASSERTION]
        source = "/" + JRE_LICENSE if known else None
        collected.row("image の JRE（%s）" % name, "openjdk-jre", java.get("JAVA_VERSION", NOASSERTION), licenses, source)
        components.append({
            "type": "platform", "bom-ref": "jre:" + name, "name": "openjdk-jre", "version": java.get("JAVA_VERSION", NOASSERTION),
            "supplier": {"name": java.get("IMPLEMENTOR", NOASSERTION)}, "licenses": license_entries(licenses),
            "properties": property_list(license_source=source, runtime_version=java.get("JAVA_RUNTIME_VERSION")),
        })
    if name == "clamav" and not placeholder:
        # 公式の image は ClamAV を source から作って置くため、OS の package の一覧には出ない。版は base の tag から取る
        base = layout.labels.get("org.opencontainers.image.base.name", "")
        match = re.search(r"clamav:([0-9][0-9.]*)", base)
        clamav_version = match.group(1) if match else NOASSERTION
        collected.row("image の application（clamav）", "clamav", clamav_version, [NOASSERTION], "base の image（%s）" % (base or NOASSERTION))
        collected.row("image の application（clamav）", "clamav-signatures", NOASSERTION, [NOASSERTION], "/var/lib/clamav")
        components.append({"type": "application", "bom-ref": "clamav", "name": "clamav", "version": clamav_version, "licenses": license_entries([NOASSERTION])})
        components.append({"type": "data", "bom-ref": "clamav-signatures", "name": "clamav-signatures", "version": NOASSERTION, "licenses": license_entries([NOASSERTION])})
    jars = {path: digest for path, digest in hashes.items() if path.endswith(".jar")}
    if name in ("app", "migrator"):
        if jars != {"app/app.jar": jar_digest}:
            raise SbomError("image %s の JAR が、検査した release の JAR と違う: %s" % (name, sorted(jars)))
        if TRUSTSTORE not in hashes:
            raise SbomError("image %s に RDS の証明書の truststore（/%s）が無い" % (name, TRUSTSTORE))
        components.append(rds_ca_component(name, bundle, hashes[TRUSTSTORE], collected))
        components.append({
            "type": "application", "bom-ref": "application", "name": "ses-manager-pro", "version": version,
            "hashes": [{"alg": "SHA-256", "content": jar_digest}], "properties": property_list(file="app/app.jar", sbom="application.cdx.json"),
        })
    return document(version, timestamp, {
        "type": "container", "bom-ref": "image:" + name, "name": "ses-manager-pro/" + name, "version": version,
        "hashes": [{"alg": "SHA-256", "content": layout.digest[len("sha256:"):]}],
        "properties": property_list(commit=commit, digest=layout.digest),
    }, components)


# ---- 出力

def document(version, timestamp, subject, components):
    body = {
        "bomFormat": "CycloneDX",
        "specVersion": "1.5",
        "version": 1,
        "metadata": {
            "timestamp": timestamp,
            "tools": {"components": [{"type": "application", "name": "generate_sbom.py", "version": version}]},
            "component": subject,
        },
        "components": components,
    }
    references = []

    def collect(items):
        for item in items:
            references.append(item["bom-ref"])
            collect(item.get("components", []))

    collect([subject] + components)
    duplicated = sorted({reference for reference in references if references.count(reference) > 1})
    if duplicated:
        raise SbomError("bom-ref が重なる: " + "、".join(duplicated))
    # 同じ入力から同じ SBOM になるように、番号は中身から作る
    body["serialNumber"] = "urn:uuid:" + str(uuid.uuid5(uuid.NAMESPACE_URL, json.dumps(body, sort_keys=True, ensure_ascii=False)))
    return body


def gaps(collected):
    included = collected.included_fixed_texts()
    unknown, missing = [], []
    for kind, name, version, licenses, source in collected.rows:
        if NOASSERTION in licenses:
            unknown.append({"kind": kind, "name": name, "version": version, "source": source})
        if kind not in ("library", "同梱の file") or (name, version) in collected.own_text:
            continue
        # 複数の license が書かれた物は、どれか1つの全文があればよいとは限らないので、無い物を全て挙げる
        lacking = [license_name for license_name in licenses if license_name != NOASSERTION and license_name.split(" WITH ")[0] not in included]
        if lacking or licenses == (NOASSERTION,):
            missing.append({"kind": kind, "name": name, "version": version, "license": list(licenses), "lacking": lacking, "source": source})
    return {"unknownLicense": unknown, "missingText": missing}


def notices(collected, version, commit, gap):
    lines = [
        "第三者の software の license の一覧",
        "",
        "製品: SES Manager Pro %s（%s）" % (version, commit),
        "",
        "この製品は、下の第三者の software を含みます。license は、配布された file に書かれている物をそのまま写しました。",
        "複数の license が並ぶ物は、どれかを選べる物と、全てに従う物があります。それぞれの全文に従ってください。",
        "NOASSERTION は、配布された file から license が分からないという意味です（license が無いという意味ではありません）。",
        "",
        "=" * 100,
        "1. 一覧（名前・版・license・出所）",
        "=" * 100,
    ]
    kinds = []
    for row in collected.rows:
        if row[0] not in kinds:
            kinds.append(row[0])
    for kind in kinds:
        lines += ["", "[%s]" % kind, ""]
        for name, item_version, licenses, source in sorted({row[1:] for row in collected.rows if row[0] == kind}, key=lambda r: (r[0], r[1], r[2], r[3] or "")):
            lines.append("- %s %s : %s%s" % (name, item_version, "、".join(licenses), "（%s）" % source if source else ""))
    lines += ["", "image の OS の package と JRE の license の全文は、それぞれの image の中の /usr/share/doc/<package>/copyright と",
              "/opt/java/openjdk/legal にあります（Alpine の package は、上の license の名前だけです）。", "",
              "=" * 100, "2. license と著作権の表示の全文（配布された file に入っている物）", "=" * 100]
    for number, (body, owners) in enumerate(collected.texts.values(), 1):
        lines += ["", "-" * 100, "[%d] %s" % (number, "、".join(owners)), "-" * 100, "", body]
    lines += ["", "=" * 100, "3. license の全文をこの一式に含めていない物", "=" * 100, "",
              "配布された file の中に license の全文が無い物です。全文は、それぞれの配布元が公開しています。", ""]
    for item in gap["missingText"]:
        lines.append("- %s %s : %s" % (item["name"], item["version"], "、".join(item["license"])))
    return "\n".join(lines) + "\n"


def read_groups(path):
    groups = {}
    with open(path, encoding="utf-8") as stream:
        for line in stream:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            parts = line.split()
            if len(parts) != 2 or parts[0] in groups:
                raise SbomError("maven-groups.txt の行が違う: " + line)
            groups[parts[0]] = parts[1]
    return groups


def write_json(path, value):
    with open(path, "w", encoding="utf-8", newline="\n") as stream:
        stream.write(json.dumps(value, ensure_ascii=False, indent=2, sort_keys=False) + "\n")


def generate(arguments):
    if not re.match(r"\A[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z\Z", arguments.timestamp):
        raise SbomError("--timestamp は UTC の 2026-12-01T00:00:00Z の形で書く")
    layouts = {}
    for value in arguments.image:
        name, _, path = value.partition("=")
        if name not in IMAGES or name in layouts or not path:
            raise SbomError("--image は app・migrator・clamav を1回ずつ書く: " + value)
        layouts[name] = oci_layout.OciLayout(path)
    if set(layouts) != set(IMAGES):
        raise SbomError("--image が足りない: " + "、".join(sorted(set(IMAGES) - set(layouts))))
    with open(arguments.bundled, encoding="utf-8") as stream:
        table = json.load(stream)
    groups = read_groups(arguments.groups)
    collected = Collected()
    used = set()
    with open(arguments.jar, "rb") as stream:
        jar_digest = sha256(stream.read())
    with zipfile.ZipFile(arguments.jar) as jar:
        libraries = [name for name in sorted(jar.namelist()) if name.startswith("BOOT-INF/lib/") and not name.endswith("/")]
        if not libraries:
            raise SbomError("JAR に library が無い（repackage した release の JAR を渡す）")
        components = [library_component(name, jar.read(name), groups, used, collected) for name in libraries]
        unused = sorted(set(groups) - used)
        if unused:
            raise SbomError("maven-groups.txt に、JAR に無い library の行がある: " + "、".join(unused))
        components += bundled_components(jar, table, collected)
    application = document(arguments.version, arguments.timestamp, {
        "type": "application", "bom-ref": "application", "group": "com.ses", "name": "ses-manager-pro", "version": arguments.version,
        "hashes": [{"alg": "SHA-256", "content": jar_digest}], "properties": property_list(commit=arguments.commit),
    }, components)
    bundle = rds_ca_bundle()
    images = {name: image_sbom(name, layouts[name], arguments.version, arguments.commit, arguments.timestamp, jar_digest, collected, bundle)
              for name in IMAGES}
    gap = gaps(collected)
    os.makedirs(os.path.join(arguments.out, "sbom"), exist_ok=True)
    write_json(os.path.join(arguments.out, "sbom", "application.cdx.json"), application)
    for name, value in images.items():
        write_json(os.path.join(arguments.out, "sbom", "image-%s.cdx.json" % name), value)
    with open(os.path.join(arguments.out, "THIRD-PARTY-NOTICES.txt"), "w", encoding="utf-8", newline="\n") as stream:
        stream.write(notices(collected, arguments.version, arguments.commit, gap))
    write_json(os.path.join(arguments.out, "license-gaps.json"), gap)
    print("SBOM: library %d 件・同梱の file %d 項目・image %s" % (
        len(libraries), len(table["components"]), "、".join("%s %d 件" % (name, len(value["components"])) for name, value in images.items())))
    print("license が分からない物 %d 件・全文を含めていない物 %d 件（license-gaps.json）" % (len(gap["unknownLicense"]), len(gap["missingText"])))
    for item in gap["unknownLicense"]:
        if item["kind"] in ("library", "同梱の file"):
            print("  NOASSERTION: %s %s" % (item["name"], item["version"]))
    for item in gap["missingText"]:
        print("  %s: %s %s（%s）" % (NOT_INCLUDED, item["name"], item["version"], "、".join(item["license"])))


def main(argv):
    # Windows の既定の文字集合では日本語を出せないことがある
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description="SBOM と第三者の license の一覧を作る", allow_abbrev=False)
    parser.add_argument("--jar", required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--image", action="append", required=True, help="名前=OCI layout の directory か tar")
    parser.add_argument("--timestamp", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--bundled", default=os.path.join(HERE, "bundled-components.json"))
    parser.add_argument("--groups", default=os.path.join(HERE, "maven-groups.txt"))
    arguments = parser.parse_args(argv)
    try:
        generate(arguments)
    except (SbomError, oci_layout.LayoutError, OSError, ValueError, KeyError) as error:
        print("FAIL SBOM を作れない: %s" % error, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
