"""Rebuilds yolo_darts.tar without the r1_/r2_ duplicate copies and with the real DeepDarts pictures inside.

The old tar keeps the DeepDarts originals (d1_*, d2_*) as symlinks into cropped_images, so training needs both uploads.
Here every symlink is replaced by the picture itself, taken from cropped_images.zip, and the repeated copies are dropped.

    python make_unique_tar.py D:/darts/yolo_darts.tar D:/darts/cropped_images.zip D:/darts/yolo_unique.tar
"""
import io
import re
import sys
import tarfile
import zipfile

source_tar, source_zip, out_tar = sys.argv[1:4]
repeat = re.compile(r"(^|/)r\d+_")

archive = zipfile.ZipFile(source_zip)
by_tail = {}
for name in archive.namelist():
    if not name.endswith("/"):
        parts = name.split("/")
        by_tail["/".join(parts[-2:])] = name

kept = dropped = resolved = missing = 0
with tarfile.open(source_tar) as src, tarfile.open(out_tar, "w") as out:
    for info in src:
        if repeat.search(info.name):
            dropped += 1
            continue
        if info.issym():
            tail = "/".join(info.linkname.split("/")[-2:])
            member = by_tail.get(tail)
            if member is None:
                missing += 1
                continue
            data = archive.read(member)
            copy = tarfile.TarInfo(info.name)
            copy.size = len(data)
            copy.mtime = info.mtime
            copy.mode = 0o644
            out.addfile(copy, io.BytesIO(data))
            resolved += 1
        elif info.isreg():
            out.addfile(info, src.extractfile(info))
            kept += 1
        else:
            out.addfile(info)
        if (kept + resolved) % 10000 == 0:
            print(f"kept {kept}, resolved {resolved}, dropped {dropped}, missing {missing}", flush=True)
print(f"done: kept {kept}, resolved {resolved}, dropped {dropped}, missing {missing}")
