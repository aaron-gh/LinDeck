#!/usr/bin/env python3
"""Downloads a distribution's root file system for vm-host.py install, as the iOS app does
(RootfsSource.swift): DIR/install.list and the archives it lists.

  fetch-rootfs.py debian DIR      Docker Hub's library/debian:trixie, arm64 layers
  fetch-rootfs.py ubuntu DIR      library/ubuntu:resolute
  fetch-rootfs.py fedora DIR      library/fedora:45
  fetch-rootfs.py arch-image DIR  LinDeck's Arch Linux ARM image (image.json's parts, joined)
"""

import hashlib
import json
import os
import sys
import urllib.request

DOCKER = {"debian": ("library/debian", "trixie"), "ubuntu": ("library/ubuntu", "resolute"),
          "fedora": ("library/fedora", "45")}
IMAGE = "https://github.com/aaron-gh/LinDeck/releases/download/image-arch/"
ACCEPT = ", ".join(["application/vnd.oci.image.index.v1+json",
                    "application/vnd.docker.distribution.manifest.list.v2+json",
                    "application/vnd.oci.image.manifest.v1+json",
                    "application/vnd.docker.distribution.manifest.v2+json"])


def get(url, headers=None):
    req = urllib.request.Request(url, headers=headers or {})
    return urllib.request.urlopen(req)


def download(url, path, headers=None, sha256=None):
    if os.path.exists(path) and sha256 and file_sha256(path) == sha256:
        return
    with get(url, headers) as r, open(path + ".part", "wb") as f:
        while True:
            b = r.read(1 << 20)
            if not b:
                break
            f.write(b)
    os.rename(path + ".part", path)
    if sha256 and file_sha256(path) != sha256:
        raise SystemExit(f"{path}: SHA-256 doesn't match")


def file_sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def docker(name, out):
    repo, tag = DOCKER[name]
    token = json.load(get(f"https://auth.docker.io/token?service=registry.docker.io&scope=repository:{repo}:pull"))["token"]
    h = {"Authorization": f"Bearer {token}", "Accept": ACCEPT}
    base = f"https://registry-1.docker.io/v2/{repo}"
    m = json.load(get(f"{base}/manifests/{tag}", h))
    if "manifests" in m:
        d = next(x for x in m["manifests"] if x["platform"]["architecture"] == "arm64"
                 and x["platform"].get("variant", "v8") == "v8")
        m = json.load(get(f"{base}/manifests/{d['digest']}", h))
    lines = []
    for i, layer in enumerate(m["layers"]):
        digest = layer["digest"]
        ext = ".tar.zst" if "zstd" in layer["mediaType"] else ".tar.gz"
        file = f"layer{i}{ext}"
        print("Downloading", file, layer["size"], file=sys.stderr)
        download(f"{base}/blobs/{digest}", os.path.join(out, file), {"Authorization": h["Authorization"]},
                 digest.split(":", 1)[1])
        lines.append(f"layer {file}")
    return lines


def arch_image(out):
    info = json.load(get(IMAGE + "image.json"))
    path = os.path.join(out, "image.tar.zst")
    with open(path, "wb") as joined:
        for part in info["parts"]:
            p = os.path.join(out, part["file"])
            print("Downloading", part["file"], part["size"], file=sys.stderr)
            download(IMAGE + part["file"], p, sha256=part["sha256"])
            with open(p, "rb") as f:
                for b in iter(lambda: f.read(1 << 20), b""):
                    joined.write(b)
            os.remove(p)
    return ["tar image.tar.zst"]


def main():
    name, out = sys.argv[1], sys.argv[2]
    os.makedirs(out, exist_ok=True)
    lines = arch_image(out) if name == "arch-image" else docker(name, out)
    with open(os.path.join(out, "install.list"), "w") as f:
        f.write("\n".join(lines) + "\n")


if __name__ == "__main__":
    main()
