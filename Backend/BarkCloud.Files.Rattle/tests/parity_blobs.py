"""Files on their own: hashes, links, metadata and what is stored."""

import seed
from parity import seeded

ME = 5
OTHER = 6


def sorted_by(field, name):
    def order(view):
        view.get(field, []).sort(key=lambda item: item[name])

    return order


def by_names(view):
    """Which of several copies comes first means nothing."""
    view.pop("file_id", None)
    view.get("existing_locations", []).sort(key=lambda item: item["name"])


def plain(view):
    """The machines differ, and so does what earlier runs have left in the buckets."""
    for name in ("total_available_storage", "disk_used_storage", "s3_used_storage"):
        view.pop(name, None)
    for group in view.get("s3_quota_groups", []):
        group.pop("used_bytes", None)
    view.get("storage_by_types", []).sort(key=lambda item: item["file_type"])


def run(parity):
    def files(name, who=ME, order=None, /, **numbers):
        return parity.raw(who, "FilesApi", name, order, **numbers)

    seed.library(parity)
    hashes = ["%064x" % number for number in range(1, 30)]
    text = "".join(parity.insert("FileHashes", FileId=seeded(number), Hash=hashes[number // 2]) for number in range(1, 40))
    parity.run_sql(text)
    for value in (hashes[0], hashes[1].upper(), hashes[2], hashes[5], hashes[28], hashes[3] + "\n", "", "zz", hashes[4][1:]):
        files("CheckFileHash", ME, by_names, f1=value)
        files("CheckFileHash", OTHER, by_names, f1=value)
    for who in (ME, OTHER):
        files("CheckFileHashes", who, f1=[*hashes, "x", hashes[3].upper(), "%064x" % 999])
    files("CheckFileHashes")
    files("CheckFileHashes", f1=["%064x" % number for number in range(510)])
    for number in range(1, 42):
        files("GetFileMetadata", f1=seeded(number))
        parity.raw("service", "FilesServerApi", "GetFileData", f1=seeded(number), f2=ME)
    files("GetFileMetadata", f1="x")
    parity.raw("service", "FilesServerApi", "GetFileData", f1=seeded(1))
    parity.raw("service", "FilesServerApi", "GetFileData", f1="x", f2=ME)
    parity.raw(ME, "FilesServerApi", "GetFileData", f1=seeded(1), f2=ME)
    by_file = sorted_by("file_urls", "file_id")
    files("GetTempDownloadUrl", ME, by_file, f1=[seeded(number) for number in range(1, 10)])
    for number in range(1, 42):
        files("GetTempDownloadUrl", ME, by_file, f1=[seeded(number)])
    files("GetTempDownloadUrl", OTHER, by_file, f1=[seeded(1)])
    files("GetTempDownloadUrl", ME, by_file)
    files("GetTempDownloadUrl", ME, by_file, f1=[seeded(1), "x"])
    parity.compare_tables("links", ["TempFiles"])
    for kind in (1, 2, 3, 0, 9):
        files("GetUploadUrl", f1=kind)
    parity.compare_tables("upload addresses", ["UploadedFiles"])
    for who in (ME, OTHER, 7, 999):
        for is_quick in (False, True):
            files("GetUserStorageInfo", who, plain, f1=is_quick)
