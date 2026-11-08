#!/usr/bin/env python3
"""So version plugin trong archive bundle với plugin đang cài; in JSON các plugin sẽ bị HẠ cấp.

Dùng: plugin_downgrades.py <plugins.tar.gz> <thư mục plugins>
Chỉ dùng thư viện chuẩn (chạy trên VM offline).
"""
import io
import json
import os
import re
import sys
import tarfile
import zipfile


def version_of(fileobj):
    with zipfile.ZipFile(fileobj) as z:
        for line in z.read("META-INF/MANIFEST.MF").decode("utf-8", "replace").splitlines():
            if line.startswith("Plugin-Version:"):
                return line.split(":", 1)[1].strip()
    return None


def key(v):
    # "1293.vd5a_f5e1a_f0b_d" / "4.13.0" / "2.6-rc1": so từng đoạn, số theo số, chữ theo chữ (số < chữ)
    return [(0, int(p), "") if p.isdigit() else (1, 0, p) for p in re.split(r"[.\-_+]", v) if p]


archive, plugins_dir = sys.argv[1], sys.argv[2]
bundle = {}
with tarfile.open(archive) as tar:
    for m in tar.getmembers():
        name = os.path.basename(m.name)
        if m.isfile() and name.endswith((".jpi", ".hpi")):
            bundle[name[:-4]] = version_of(io.BytesIO(tar.extractfile(m).read()))

downgrades = []
for name, new in sorted(bundle.items()):
    path = os.path.join(plugins_dir, name + ".jpi")
    if not new or not os.path.isfile(path):
        continue
    try:
        old = version_of(path)
    except (zipfile.BadZipFile, KeyError):
        continue
    if old and key(old) > key(new):
        downgrades.append(f"{name}: {old} → {new}")

print(json.dumps(downgrades, ensure_ascii=False))
