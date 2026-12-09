#!/usr/bin/env python3
"""試験と「試し」だけで使う、小さな release の JAR と OCI layout を作る（ENT-AWS-P8）。納品物の job（release.yml）は使わない。

    python3 scripts/release/release_fixture.py jar --version <版> --commit <12桁> --out <JAR> --groups <作る groups の file> \
        --maven-licenses <作る maven-licenses の file>
    python3 scripts/release/release_fixture.py layout --name app --version <版> --commit <12桁> --out <directory> [--jar <JAR>]
        [--placeholder] [--padding <byte>] [--without-truststore]

`--placeholder` は、CI の試し（trial-delivery.sh）で、上流の registry に依る image を取らずに一式の形を確かめるための印を付ける。印の付いた
image は、試しの時に名前を挙げた場合だけ一式に入る（assemble_delivery.py）。
"""
import argparse
import gzip
import hashlib
import io
import json
import os
import sys
import tarfile
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
POM = """<project><modelVersion>4.0.0</modelVersion><groupId>org.example.sample</groupId><artifactId>sample-library</artifactId><version>1.2.3</version>
<licenses><license><name>The Apache Software License, Version 2.0</name><url>https://www.apache.org/licenses/LICENSE-2.0.txt</url></license></licenses></project>"""
INNER_POM = """<project><parent><groupId>org.example.inner</groupId><artifactId>parent</artifactId><version>7.7</version></parent>
<artifactId>inner-library</artifactId></project>"""
# 同じ JAR に含めた、license を書かない pom。groupId も版も JAR と同じでも、maven-licenses の nested の行がある物（sample-shaded）だけが
# その行の license になり、行の無い物（sample-unlisted）と版の違う物（sample-old）は NOASSERTION のまま
SHADED_POM = """<project><parent><groupId>org.example.sample</groupId><artifactId>sample-parent</artifactId><version>1.2.3</version></parent>
<artifactId>sample-shaded</artifactId></project>"""
UNLISTED_POM = """<project><parent><groupId>org.example.sample</groupId><artifactId>other-parent</artifactId><version>1.2.3</version></parent>
<artifactId>sample-unlisted</artifactId></project>"""
OLD_POM = """<project><groupId>org.example.sample</groupId><artifactId>sample-old</artifactId><version>0.9</version></project>"""
# 同じ JAR に含めた、自分の license を書く pom（その license を使う。nested の行は要らない）
LICENSED_PART_POM = """<project><groupId>org.example.licensed</groupId><artifactId>licensed-part</artifactId><version>3.0</version>
<licenses><license><name>MIT License</name><url>https://opensource.org/licenses/MIT</url></license></licenses></project>"""
# license を書かず親の pom に任せる library（Maven の repository の親の pom の license は、maven-licenses の表から読む）
PARENTED_POM = """<project><parent><groupId>org.example.parented</groupId><artifactId>parent</artifactId><version>5.0</version></parent>
<artifactId>parented-library</artifactId></project>"""
# JAR に含めた別の物の license の file（全文として写すが、library の license の判断にも、全文の有無にも、固定の文の有無にも使わない。
# MPL-2.0 の固定の文の印を含めても、MPL-2.0 の全文があるとは数えない）
VENDORED = ("Vendored Thing License\n\nLicensed under the Apache License, Version 2.0 (only the vendored part).\n"
            "Parts: Mozilla Public License Version 2.0\n1. Definitions\n")
MAVEN_LICENSES = {
    "libraries": [{"coordinate": "org.example.parented:parented-library:5.0", "declaredIn": "org.example.parented:parent:5.0",
                   "licenses": [{"name": "MIT License", "url": "https://opensource.org/licenses/MIT"}]}],
    "nested": [{"coordinate": "org.example.sample:sample-shaded:1.2.3", "in": "org.example.sample:sample-library:1.2.3", "evidence": "pom",
                "declaredIn": "org.example.sample:sample-parent:1.2.3",
                "licenses": [{"name": "The Apache Software License, Version 2.0", "url": "https://www.apache.org/licenses/LICENSE-2.0.txt"}]}],
    # Bundle-License に版の分からない LGPL の URL を並べる bundle-library は、license が NOASSERTION でも source の入手先が要る（D7）
    "sources": [{"coordinate": "org.example.bundle:bundle-library:2.0",
                 "urls": ["https://repo1.maven.org/maven2/org/example/bundle/bundle-library/2.0/bundle-library-2.0-sources.jar"]}],
}
MIT = """The MIT License

Copyright (c) 2026 Sample Authors

Permission is hereby granted, free of charge, to any person obtaining a copy of this software.
"""


def archive(entries):
    data = io.BytesIO()
    with zipfile.ZipFile(data, "w", zipfile.ZIP_STORED) as out:
        for name, body in entries:
            out.writestr(zipfile.ZipInfo(name), body)
    return data.getvalue()


def make_jar(arguments):
    """同梱の file（bundled-components.json の watched）は repo の本物を入れ、library は 5 つの小さい偽物にする。"""
    with open(os.path.join(HERE, "bundled-components.json"), encoding="utf-8") as stream:
        table = json.load(stream)
    libraries = [
        ("sample-library-1.2.3.jar", archive([
            ("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\n\r\n"),
            ("META-INF/maven/org.example.sample/sample-library/pom.xml", POM),
            ("META-INF/maven/org.example.inner/inner-library/pom.xml", INNER_POM),
            ("META-INF/maven/org.example.sample/sample-shaded/pom.xml", SHADED_POM),
            ("META-INF/maven/org.example.sample/sample-shaded/pom.properties", "version=1.2.3\n"),
            ("META-INF/maven/org.example.sample/sample-unlisted/pom.xml", UNLISTED_POM),
            ("META-INF/maven/org.example.sample/sample-unlisted/pom.properties", "version=1.2.3\n"),
            ("META-INF/maven/org.example.sample/sample-old/pom.xml", OLD_POM),
            ("META-INF/maven/org.example.licensed/licensed-part/pom.xml", LICENSED_PART_POM),
        ])),
        ("bundle-library-2.0.jar", archive([
            ("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nBundle-License: \"BSD-3-Clause\";link=\"https://asm.ow2.io/LICE\r\n NSE.txt\", http://www.gnu.org/licenses/old-licenses/lgpl-2.1.html\r\n\r\n"),
        ])),
        ("text-library-3.1-RC1.jar", archive([("META-INF/LICENSE.txt", MIT), ("META-INF/NOTICE", "Sample notice\n")])),
        ("silent-library-4.jar", archive([("a/B.class", "x")])),
        ("parented-library-5.0.jar", archive([
            ("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\n\r\n"),
            ("META-INF/maven/org.example.parented/parented-library/pom.xml", PARENTED_POM),
            ("META-INF/vendored-LICENSE", VENDORED),
        ])),
    ]
    manifest = ("Manifest-Version: 1.0\r\nSES-Release-Artifact: true\r\nSES-Product-Version: %s\r\nSES-Product-Commit: %s\r\n\r\n"
                % (arguments.version, arguments.commit))
    classes = "BOOT-INF/classes/"
    entries = [("META-INF/MANIFEST.MF", manifest)]
    entries += [("BOOT-INF/lib/" + name, body) for name, body in libraries]
    entries += [
        (classes + "application.yml", "spring:\n  datasource:\n    url: ${DB_URL:jdbc:x}\n    password: ${DB_PASSWORD}\n"),
        (classes + "application-prod.yml", "a: ${OIDC_ISSUER_URI}\nb: ${DB_URL}\n"),
        (classes + "db/migration/V1__create_tables.sql", "select 1;\n"),
        (classes + "db/migration/V74_3__java.class", "x"),
        (classes + "db/migration/V9__last_by_name.sql", "select 1;\n"),
        (classes + "db/migration/V206__latest.sql", "select 1;\n"),
        (classes + "db/migration-prod/R__repeat.sql", "select 1;\n"),
        (classes + "db/privacy-journal/V1__journal.sql", "select 1;\n"),
    ]
    # 同梱の物の license の全文（licenseText。licenses/ の下）も本物を入れる。maven-licenses.json の texts だけが指す物（本物の library の
    # 全文）は、偽物の library には当たらないので入れない。licenseText は path 1 つか path の配列
    texts = {path for item in table["components"] for part in [item] + item.get("bundled", []) if part.get("licenseText")
             for path in ([part["licenseText"]] if isinstance(part["licenseText"], str) else part["licenseText"])}
    # image の application（ClamAV）の license の全文（image-licenses.json の texts と、Rust の部品（crates）の texts と、Rust の標準 library
    # （rustStandardLibrary）の texts。最後の物は前の 2 つの全文だけを指すが、表の通りに入れる）も本物を入れる
    with open(os.path.join(HERE, "image-licenses.json"), encoding="utf-8") as stream:
        clamav = json.load(stream)["clamav"]
    texts |= {row["licenseText"] for row in clamav["texts"]}
    texts |= {text["licenseText"] for row in clamav.get("crates", {}).get("rows", []) for text in row["texts"]}
    texts |= {text["licenseText"] for text in clamav.get("rustStandardLibrary", {}).get("texts", [])}
    texts = sorted(texts)
    for item in table["components"]:
        for path in item["files"]:
            with open(os.path.join(ROOT, "src", "main", "resources", *path.split("/")), "rb") as stream:
                entries.append((classes + path, stream.read()))
    for path in texts:
        with open(os.path.join(ROOT, "src", "main", "resources", *path.split("/")), "rb") as stream:
            entries.append((classes + path, stream.read()))
    with open(arguments.out, "wb") as stream:
        stream.write(archive(entries))
    with open(arguments.groups, "w", encoding="utf-8", newline="\n") as stream:
        stream.write("# 試験用\nbundle-library org.example.bundle\ntext-library org.example.text\nsilent-library org.example.silent\n")
    with open(arguments.maven_licenses, "w", encoding="utf-8", newline="\n") as stream:
        json.dump(MAVEN_LICENSES, stream, ensure_ascii=False, indent=2)


def layer(files):
    data = io.BytesIO()
    with tarfile.open(fileobj=data, mode="w", format=tarfile.USTAR_FORMAT) as tar:
        for name, body in files:
            info = tarfile.TarInfo(name)
            if body is None:
                info.type, info.mode = tarfile.DIRTYPE, 0o755
                tar.addfile(info)
            elif isinstance(body, str):
                info.type, info.linkname = tarfile.SYMTYPE, body
                tar.addfile(info)
            else:
                info.size = len(body)
                tar.addfile(info, io.BytesIO(body))
    plain = data.getvalue()
    return gzip.compress(plain, mtime=0), "sha256:" + hashlib.sha256(plain).hexdigest()


DEBIAN = [
    ("etc", None),
    ("etc/os-release", b'ID=ubuntu\nVERSION_ID="22.04"\n'),
    # Source: は source package の名前（binary と違う物）。libgcc-s1 の doc の dir は、同じ source（gcc-12）の gcc-12-base への symbolic link
    ("var/lib/dpkg/status", b"Package: libc6\nStatus: install ok installed\nArchitecture: amd64\nSource: glibc\nVersion: 2.35-0ubuntu3\n\n"
                            b"Package: removed\nStatus: deinstall ok config-files\nArchitecture: amd64\nVersion: 1\n\n"
                            b"Package: libgcc-s1\nStatus: install ok installed\nArchitecture: amd64\nSource: gcc-12\nVersion: 12-20220319-1ubuntu1\n\n"
                            b"Package: gcc-12-base\nStatus: install ok installed\nArchitecture: amd64\nSource: gcc-12\nVersion: 12-20220319-1ubuntu1\n"),
    ("usr/share/doc/libc6/copyright", b"Format: https://www.debian.org/doc/packaging-manuals/copyright-format/1.0/\n\nFiles: *\nLicense: LGPL-2.1+\n text\n\nLicense: BSD-3-clause\n"),
    ("usr/share/doc/gcc-12-base/copyright", b"Format: x\nLicense: GPL-3+\n"),
    ("usr/share/doc/libgcc-s1", "gcc-12-base"),
    ("opt/java/openjdk/release", b'IMPLEMENTOR="Eclipse Adoptium"\nIMPLEMENTOR_VERSION="Temurin-21.0.5+11"\nJAVA_VERSION="21.0.5"\n'
                                 b'JAVA_RUNTIME_VERSION="21.0.5+11-LTS"\n'),
    ("opt/java/openjdk/legal/java.base/LICENSE", b'The GNU General Public License (GPL)\nVersion 2, June 1991\n"CLASSPATH" EXCEPTION TO THE GPL\n'),
    ("tmp/removed-later", b"x"),
]
# Dockerfile の target ごとの起動の形（inspect_delivery.py が、app と移行用の image の取違えを見つけるために読む）
ROLES = {
    "app": {"User": "ses:ses", "Entrypoint": ["java", "-Dserver.shutdown=graceful", "-jar", "/app/app.jar"]},
    "migrator": {"User": "ses:ses", "Entrypoint": ["java", "-Dloader.main=com.ses.migrator.MigratorMain", "-cp", "/app/app.jar",
                                                   "org.springframework.boot.loader.launch.PropertiesLauncher"], "Cmd": ["help"]},
    "clamav": {"User": "clamav:clamav", "Entrypoint": ["/usr/local/bin/ses-clamav-entrypoint.sh"]},
}
ALPINE = [
    ("etc/os-release", b"ID=alpine\nVERSION_ID=3.21.0\n"),
    # o: は aports の origin、c: は aports の commit（source の入手先を作る）
    ("lib/apk/db/installed", b"C:Q1x=\nP:musl\nV:1.2.5-r9\nA:x86_64\nL:MIT\no:musl\nc:" + b"1" * 40 + b"\n\n"
                             b"C:Q1y=\nP:busybox\nV:1.37.0-r13\nA:x86_64\nL:GPL-2.0-only\no:busybox\nc:" + b"2" * 40 + b"\n\n"),
]
# ClamAV の image の base（署名を含まない _base の tag。版は tag から読む。自己試験は、版の無い物に替えて入手先の無い場合を確かめる）
CLAMAV_BASE = "docker.io/clamav/clamav:1.4.7_base@sha256:" + "0" * 64
# ClamAV の image の ClamAV の file（公式の image と同じく UnRAR の library を持つ。署名の dir は空。自己試験は、UnRAR の無い物と署名の
# file のある物に替えて確かめる）
CLAMAV_FILES = [
    ("usr/lib/libclamav.so.12", b"fixture libclamav\n"),
    ("usr/lib/libclamunrar.so.12", b"fixture libclamunrar\n"),
    ("usr/lib/libclamunrar_iface.so.12", b"fixture libclamunrar_iface\n"),
    ("var/lib/clamav", None),
]
# 後の層（自己試験が、下の層の file を消した印（whiteout）を置いて確かめる）。ClamAV の image は空でなければ 2 つ目の層を足し、app と
# 移行用の image は JAR の層に足す
CLAMAV_UPPER = []
APP_UPPER = []


def make_layout(arguments):
    layers = [layer(ALPINE + CLAMAV_FILES if arguments.name == "clamav" else DEBIAN)]
    if arguments.name == "clamav" and CLAMAV_UPPER:
        layers.append(layer(CLAMAV_UPPER))
    if arguments.name != "clamav":
        with open(arguments.jar, "rb") as stream:
            files = [("tmp/.wh.removed-later", b""), ("app", None), ("app/app.jar", stream.read())] + APP_UPPER
        # 本物の image は、Dockerfile の rds-ca の段で作る RDS の証明書の truststore を持つ（--without-truststore は欠けた image の試験）
        if not arguments.without_truststore:
            files += [("app/rds-ca", None), ("app/rds-ca/rds-ca.p12", b"fixture truststore\n")]
        layers.append(layer(files))
    if arguments.padding:
        # 縮まない byte 列（分割の試験に使う）。同じ入力から同じ byte 列になる
        body, block = bytearray(), hashlib.sha256(b"padding").digest()
        while len(body) < arguments.padding:
            block = hashlib.sha256(block).digest()
            body += block
        layers.append(layer([("padding.bin", bytes(body[:arguments.padding]))]))
    labels = {"org.opencontainers.image.version": arguments.version, "org.opencontainers.image.revision": arguments.commit}
    if arguments.name == "clamav":
        labels["org.opencontainers.image.base.name"] = CLAMAV_BASE
    if arguments.placeholder:
        labels["ses.placeholder"] = "true"
    blobs = os.path.join(arguments.out, "blobs", "sha256")
    os.makedirs(blobs)

    def put(body):
        digest = hashlib.sha256(body).hexdigest()
        with open(os.path.join(blobs, digest), "wb") as stream:
            stream.write(body)
        return {"digest": "sha256:" + digest, "size": len(body)}

    settings = {"Labels": labels, "Env": ["PATH=/usr/bin"]}
    settings.update(ROLES[arguments.name])
    config = put(json.dumps({
        "architecture": "amd64", "os": "linux", "config": settings,
        "rootfs": {"type": "layers", "diff_ids": [diff for _, diff in layers]},
        "history": [{"created_by": "fixture"} for _ in layers],
    }).encode())
    manifest_type = "application/vnd.oci.image.manifest.v1+json"
    manifest = put(json.dumps({
        "schemaVersion": 2, "mediaType": manifest_type,
        "config": dict(mediaType="application/vnd.oci.image.config.v1+json", **config),
        "layers": [dict(mediaType="application/vnd.oci.image.layer.v1.tar+gzip", **put(body)) for body, _ in layers],
    }).encode())
    with open(os.path.join(arguments.out, "oci-layout"), "w", encoding="utf-8", newline="\n") as stream:
        stream.write('{"imageLayoutVersion":"1.0.0"}')
    with open(os.path.join(arguments.out, "index.json"), "w", encoding="utf-8", newline="\n") as stream:
        json.dump({"schemaVersion": 2, "mediaType": "application/vnd.oci.image.index.v1+json",
                   "manifests": [dict(mediaType=manifest_type, platform={"architecture": "amd64", "os": "linux"}, **manifest)]}, stream)
    print(manifest["digest"])


def main(argv):
    parser = argparse.ArgumentParser(allow_abbrev=False)
    commands = parser.add_subparsers(dest="command", required=True)
    jar = commands.add_parser("jar")
    jar.add_argument("--version", required=True)
    jar.add_argument("--commit", required=True)
    jar.add_argument("--out", required=True)
    jar.add_argument("--groups", required=True)
    jar.add_argument("--maven-licenses", required=True)
    jar.set_defaults(run=make_jar)
    image = commands.add_parser("layout")
    image.add_argument("--name", choices=("app", "migrator", "clamav"), required=True)
    image.add_argument("--version", required=True)
    image.add_argument("--commit", required=True)
    image.add_argument("--out", required=True)
    image.add_argument("--jar")
    image.add_argument("--placeholder", action="store_true")
    image.add_argument("--padding", type=int, default=0)
    image.add_argument("--without-truststore", action="store_true")
    image.set_defaults(run=make_layout)
    arguments = parser.parse_args(argv)
    arguments.run(arguments)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
