"""OCI image layout を読む（ENT-AWS-P8）。展開した directory と、それを固めた tar の両方を、同じ検査で開く。

Python の標準 library だけを使う。docker・network は使わない。欠けた blob・digest や大きさの違い・複数の image・余分な file は、
全て LayoutError にする（企業が受け取る image は、一覧の digest と 1 byte も違わないことが前提になる）。
"""
import gzip
import hashlib
import io
import json
import os
import re
import tarfile

MANIFEST_TYPES = (
    "application/vnd.oci.image.manifest.v1+json",
    "application/vnd.docker.distribution.manifest.v2+json",
)
LAYER_TYPES = (
    "application/vnd.oci.image.layer.v1.tar+gzip",
    "application/vnd.oci.image.layer.v1.tar",
    "application/vnd.docker.image.rootfs.diff.tar.gzip",
)
DIGEST = re.compile(r"\Asha256:[0-9a-f]{64}\Z")
BLOB_NAME = re.compile(r"\Ablobs/sha256/[0-9a-f]{64}\Z")
# manifest・設定は小さい。壊れた入力で memory を使い切らない
SMALL_BLOB_LIMIT = 4 * 1024 * 1024
CHUNK = 1024 * 1024
# read_files の heads に残す、各 file の先頭の byte 数（圧縮した file の中の先頭を読める長さ）
HEAD_BYTES = 4096


class LayoutError(Exception):
    """OCI layout が期待した形でない。"""


class _Directory:
    def __init__(self, path):
        self.path = path

    def names(self):
        found = []
        for base, directories, files in os.walk(self.path):
            for name in directories:
                if os.path.islink(os.path.join(base, name)):
                    raise LayoutError("symbolic link がある: " + name)
            for name in files:
                full = os.path.join(base, name)
                if os.path.islink(full):
                    raise LayoutError("symbolic link がある: " + name)
                found.append(os.path.relpath(full, self.path).replace(os.sep, "/"))
        return found

    def size(self, name):
        return os.path.getsize(os.path.join(self.path, name))

    def open(self, name):
        return open(os.path.join(self.path, name), "rb")


class _Tar:
    def __init__(self, path=None, stream=None):
        self.tar = tarfile.open(path, "r:") if stream is None else tarfile.open(fileobj=stream, mode="r:")
        self.members = {}
        for member in self.tar.getmembers():
            if member.isdir():
                continue
            if not member.isreg():
                raise LayoutError("通常の file でない物がある: " + member.name)
            if member.name in self.members:
                raise LayoutError("同じ名前の file が 2 つある: " + member.name)
            self.members[member.name] = member

    def names(self):
        return list(self.members)

    def size(self, name):
        return self.members[name].size

    def open(self, name):
        return self.tar.extractfile(self.members[name])


class OciLayout:
    """検査済みの OCI layout（image は 1 つだけ）。"""

    def __init__(self, path=None, stream=None):
        try:
            self.store = _Directory(path) if stream is None and os.path.isdir(path) else _Tar(path, stream)
        except (OSError, tarfile.TarError) as error:
            raise LayoutError("OCI layout を開けない: %s" % error) from None
        self._check()

    def _json(self, name, limit=SMALL_BLOB_LIMIT):
        if name not in self._names:
            raise LayoutError("file が無い: " + name)
        if self.store.size(name) > limit:
            raise LayoutError("file が大きすぎる: " + name)
        with self.store.open(name) as stream:
            data = stream.read()
        try:
            return json.loads(data), data
        except ValueError:
            raise LayoutError("JSON として読めない: " + name) from None

    @staticmethod
    def _blob_name(digest):
        if not isinstance(digest, str) or not DIGEST.match(digest):
            raise LayoutError("digest の形が違う: %r" % (digest,))
        return "blobs/sha256/" + digest[len("sha256:"):]

    def _check(self):
        names = self.store.names()
        self._names = set(names)
        for name in names:
            if name not in ("oci-layout", "index.json") and not BLOB_NAME.match(name):
                raise LayoutError("OCI layout に無いはずの file: " + name)
        if self._json("oci-layout")[0].get("imageLayoutVersion") != "1.0.0":
            raise LayoutError("oci-layout の版が 1.0.0 でない")
        index, _ = self._json("index.json")
        manifests = index.get("manifests") if isinstance(index, dict) else None
        if not isinstance(manifests, list) or len(manifests) != 1:
            raise LayoutError("index.json の image が 1 つでない（複数の platform・来歴の添付は入れない）")
        descriptor = manifests[0]
        self.digest = descriptor.get("digest")
        self.media_type = descriptor.get("mediaType")
        if self.media_type not in MANIFEST_TYPES:
            raise LayoutError("image の manifest でない: %r" % (self.media_type,))
        manifest_name = self._blob_name(self.digest)
        self.manifest, self.manifest_bytes = self._json(manifest_name)
        if "sha256:" + hashlib.sha256(self.manifest_bytes).hexdigest() != self.digest:
            raise LayoutError("manifest の digest が違う")
        if descriptor.get("size") != len(self.manifest_bytes):
            raise LayoutError("manifest の大きさが違う")
        if self.manifest.get("schemaVersion") != 2 or self.manifest.get("mediaType", self.media_type) != self.media_type:
            raise LayoutError("manifest の形が違う")
        config = self.manifest.get("config")
        layers = self.manifest.get("layers")
        if not isinstance(config, dict) or not isinstance(layers, list) or not layers:
            raise LayoutError("manifest に設定か層が無い")
        self.layers = []
        expected = {manifest_name}
        for blob in [config] + layers:
            name = self._blob_name(blob.get("digest"))
            if blob.get("urls"):
                raise LayoutError("外の URL を指す層がある: " + blob["digest"])
            if name not in self._names:
                raise LayoutError("blob が無い: " + blob["digest"])
            if blob.get("size") != self.store.size(name):
                raise LayoutError("blob の大きさが違う: " + blob["digest"])
            expected.add(name)
        for layer in layers:
            if layer.get("mediaType") not in LAYER_TYPES:
                raise LayoutError("読めない種類の層がある: %r" % (layer.get("mediaType"),))
            self.layers.append(layer)
        extra = self._names - expected - {"oci-layout", "index.json"}
        if extra:
            raise LayoutError("manifest から指されていない blob がある: " + sorted(extra)[0])
        self.config, config_bytes = self._json(self._blob_name(config["digest"]))
        if "sha256:" + hashlib.sha256(config_bytes).hexdigest() != config["digest"]:
            raise LayoutError("設定の digest が違う")
        if self.config.get("os") != "linux" or self.config.get("architecture") != "amd64":
            raise LayoutError("platform が linux/amd64 でない: %s/%s" % (self.config.get("os"), self.config.get("architecture")))
        self.labels = (self.config.get("config") or {}).get("Labels") or {}
        self.size = len(self.manifest_bytes) + config["size"] + sum(layer["size"] for layer in layers)

    def verify_layers(self):
        """層の byte 列を全て読み、digest を確かめる。"""
        for layer in self.layers:
            digest = hashlib.sha256()
            with self.store.open(self._blob_name(layer["digest"])) as stream:
                for chunk in iter(lambda: stream.read(CHUNK), b""):
                    digest.update(chunk)
            if "sha256:" + digest.hexdigest() != layer["digest"]:
                raise LayoutError("層の digest が違う: " + layer["digest"])

    def read_files(self, wanted, hashed=lambda path: False, heads=None):
        """重ねた後の image の file を読む。

        wanted(path) が真の file は中身を、hashed(path) が真の file は SHA-256 だけを返す。戻り値は (中身の dict, SHA-256 の dict,
        全ての path の集合, /usr/share/doc の下の symbolic link の dict)。消した印（whiteout）を、層の順に反映する。

        後の層で消した file も、下の層の blob として一式に入る。そのため、消した印を反映する前の、どれかの層にある名前（通常の file・
        symbolic link・hard link 等。dir と消した印は除く）を self.layer_paths に残す。heads（dict）を渡せば、全ての層の通常の file の
        先頭（HEAD_BYTES まで）を heads[path] の list に足す（同じ名前が複数の層にあれば、層の順に全て）。
        """
        contents, hashes, paths, links = {}, {}, set(), {}
        self.layer_paths = set()

        def remove(matches):
            for path in [p for p in paths if matches(p)]:
                paths.discard(path)
                contents.pop(path, None)
                hashes.pop(path, None)
                links.pop(path, None)

        for layer in self.layers:
            with self.store.open(self._blob_name(layer["digest"])) as raw:
                opened = gzip.GzipFile(fileobj=raw) if layer["mediaType"].endswith("gzip") else raw
                added = {}
                try:
                    with tarfile.open(fileobj=opened, mode="r|") as tar:
                        for member in tar:
                            path = member.name
                            while path.startswith("./"):
                                path = path[2:]
                            path = path.strip("/")
                            if not path or path == ".":
                                continue
                            base, _, name = path.rpartition("/")
                            if name == ".wh..wh..opq":
                                prefix = base + "/" if base else ""
                                remove(lambda p, prefix=prefix: p.startswith(prefix))
                                continue
                            if name.startswith(".wh."):
                                target = (base + "/" if base else "") + name[len(".wh."):]
                                remove(lambda p, target=target: p == target or p.startswith(target + "/"))
                                continue
                            if member.isdir():
                                continue
                            self.layer_paths.add(path)
                            data, digest, link = None, None, None
                            if member.issym() and path.startswith("usr/share/doc/"):
                                link = member.linkname
                            if member.isreg() and wanted(path):
                                data = tar.extractfile(member).read()
                                if heads is not None:
                                    heads.setdefault(path, []).append(data[:HEAD_BYTES])
                            elif member.isreg() and (hashed(path) or heads is not None):
                                stream = tar.extractfile(member)
                                head = stream.read(HEAD_BYTES)
                                if heads is not None:
                                    heads.setdefault(path, []).append(head)
                                if hashed(path):
                                    sha = hashlib.sha256(head)
                                    for chunk in iter(lambda: stream.read(CHUNK), b""):
                                        sha.update(chunk)
                                    digest = sha.hexdigest()
                            added[path] = (data, digest, link)
                except (OSError, EOFError, tarfile.TarError) as error:
                    raise LayoutError("層を読めない（%s）: %s" % (layer["digest"], error)) from None
                for path, (data, digest, link) in added.items():
                    if path in paths:
                        contents.pop(path, None)
                        hashes.pop(path, None)
                        links.pop(path, None)
                    paths.add(path)
                    if link is not None:
                        links[path] = link
                    if data is not None:
                        contents[path] = data
                    if digest is not None:
                        hashes[path] = digest
        return contents, hashes, paths, links


def write_tar(directory, destination):
    """展開した OCI layout を、同じ入力から同じ byte 列になる tar に固める（層は既に圧縮されているので、圧縮しない）。"""
    names = sorted(_Directory(directory).names())
    with tarfile.open(destination, "w", format=tarfile.USTAR_FORMAT) as tar:
        for name in names:
            info = tarfile.TarInfo(name)
            info.size = os.path.getsize(os.path.join(directory, name))
            info.mode = 0o644
            info.mtime = 0
            with open(os.path.join(directory, name), "rb") as stream:
                tar.addfile(info, stream)


def extract(path, directory):
    """OCI layout の tar を、層の digest を確かめてから directory に展開する（write_tar の逆。名前は検査済みの物だけ）。"""
    layout = OciLayout(path)
    layout.verify_layers()
    if os.path.exists(directory):
        raise LayoutError("展開先が既にある: " + directory)
    for name in sorted(layout.store.names()):
        target = os.path.join(directory, *name.split("/"))
        os.makedirs(os.path.dirname(target), exist_ok=True)
        with layout.store.open(name) as source, open(target, "wb") as stream:
            for chunk in iter(lambda: source.read(CHUNK), b""):
                stream.write(chunk)
    return OciLayout(directory)


def read_tar_stream(stream):
    """seek できる stream（zip の中の tar を取り出した物など）から開く。"""
    return OciLayout(stream=stream if stream.seekable() else io.BytesIO(stream.read()))
