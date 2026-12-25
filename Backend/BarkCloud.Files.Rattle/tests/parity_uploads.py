"""Uploads in parts, what becomes of them, and downloads."""

import hashlib
import time
import urllib.error
import urllib.request
import uuid

ME = 5
OTHER = 6
SHOWN = ("content-type", "content-disposition", "content-range", "accept-ranges", "allow", "connection")


def http(parity, title, method, path, body=None, headers=None, shows_body=True):
    """Makes the same HTTP request to both sides, and compares the answers."""
    shown = []
    for side in (0, 1):
        url = parity.sides[side]["http"] + parity.of(path, side).replace(" ", "%20")
        request = urllib.request.Request(url, body, parity.of(headers or {}, side), method=method)
        try:
            answer = urllib.request.urlopen(request, timeout=60)
        except urllib.error.HTTPError as error:
            answer = error
        content = answer.read()
        kept = {name.lower(): value for name, value in answer.headers.items() if name.lower() in SHOWN}
        text = content.decode(errors="replace") if shows_body else hashlib.sha256(content).hexdigest()
        shown.append({"status": answer.status, "headers": kept, "body": text})
    parity.check(f"{method} {title}", shown)
    return shown


def create(parity, name, body, who=ME, key=None, **changes):
    fields = dict(f1=key or uuid.uuid4().hex, f2=name, f3=len(body), f4="", f5=hashlib.sha256(body).hexdigest())
    fields.update(changes)
    return parity.raw(who, "FilesApi", "CreateUploadSession", hide_token, **fields)


def hide_token(view):
    if view.get("upload_token"):
        view["upload_token"] = len(view["upload_token"])


def put(parity, session, body, number=1, start=0, total=None, token=None, **headers):
    sent = {
        "X-Upload-Token": token if token is not None else session.at(7),
        "Content-Type": "application/octet-stream",
        "Content-Range": f"bytes {start}-{start + len(body) - 1}/{len(body) if total is None else total}",
    }
    sent.update({name.replace("_", "-"): value for name, value in headers.items()})
    sent = {name: value for name, value in sent.items() if value is not None}
    path = session.at(1).map(lambda id: f"/file-upload/{id}/parts/{number}")
    return http(parity, f"part {number} {start} {headers}", "PUT", path, body, sent)


def wait(parity, session, seconds=90, who=ME):
    """Waits until both sides have processed a file."""
    end = time.time() + seconds
    while time.time() < end:
        states = [parity.client(who, side).call("FilesApi", "GetUploadSession", session_id=session.at(1).values[side]).status for side in (0, 1)]
        if all(state >= 3 for state in states):
            break
        time.sleep(0.2)
    # Metadata and activities are stored before the state changes.
    parity.raw(who, "FilesApi", "GetUploadSession", f1=session.at(1))


def upload(parity, name, body, who=ME, **changes):
    session = create(parity, name, body, who, **changes)
    put(parity, session, body)
    parity.raw(who, "FilesApi", "CompleteUploadSession", hide_token, f1=session.at(1))
    wait(parity, session, who=who)
    return session


def compare(parity, title):
    parity.compare_tables(title, ["UploadedFiles", "FileHashes", "FilePreviews", "FileMetadata", "FileActivityEvents", "TempFiles"])
    parity.compare_tables(title, ["UploadSessions"], without=["UploadTokenHash", "ConcurrencyToken", "MultipartUploadId"])
    parity.compare_tables(title, ["UploadSessionParts"])


def run(parity):
    def files(name, who=ME, /, **numbers):
        return parity.raw(who, "FilesApi", name, **numbers)

    text = "привет, мир".encode() * 100
    key = uuid.uuid4().hex
    session = create(parity, "папка/заметка.txt", text, key=key)
    again = create(parity, "папка/заметка.txt", text, key=key)
    create(parity, "другое.txt", text, key=key)
    for change in (dict(f1=" "), dict(f1="x" * 129), dict(f2=" "), dict(f2="a/"), dict(f3=0), dict(f3=-1), dict(f3=5 * 2**40 + 1),
                   dict(f5="zz"), dict(f5=""), dict(f6=3), dict(f6=0), dict(f6=1, f3=20 * 2**20 + 1), dict(f4="x" * 256)):
        create(parity, "a.txt", text, **change)
    put(parity, session, text)
    put(parity, again, text, token="нет".encode("utf-8").hex())
    put(parity, again, text, token="")
    put(parity, again, text, number=2)
    put(parity, again, text, number=0)
    put(parity, again, text, total=5000)
    put(parity, again, text[:10], total=len(text))
    put(parity, again, text, Content_Type="text/plain")
    put(parity, again, text, Content_Range=None)
    put(parity, again, text, Content_Range="bytes */100")
    put(parity, again, text, Content_Range="bytes 0-*/100")
    files("CompleteUploadSession", f1=again.at(1))
    put(parity, again, text)
    files("GetUploadSession", f1=again.at(1))
    compare(parity, "part")
    resumed = parity.raw(ME, "FilesApi", "ResumeUploadSession", hide_token, f1=again.at(1))
    put(parity, again, text)
    put(parity, resumed, text)
    for name in ("GetUploadSession", "ResumeUploadSession", "CompleteUploadSession", "CancelUploadSession"):
        files(name, OTHER, f1=again.at(1))
        files(name, f1="не guid")
        files(name, f1=str(uuid.UUID(int=77)))
    files("CompleteUploadSession", f1=again.at(1))
    wait(parity, again)
    files("CompleteUploadSession", f1=again.at(1))
    files("ResumeUploadSession", f1=again.at(1))
    files("CancelUploadSession", f1=again.at(1))
    put(parity, resumed, text)
    compare(parity, "ready")

    gone = create(parity, "b.bin", b"123")
    files("CancelUploadSession", f1=gone.at(1))
    files("CancelUploadSession", f1=gone.at(1))
    files("ResumeUploadSession", f1=gone.at(1))
    put(parity, gone, b"123")
    wrong = upload(parity, "c.bin", b"1234", f5="0" * 64)
    files("ResumeUploadSession", f1=wrong.at(1))
    compare(parity, "failed")

    big = bytes(range(256)) * 65536 * 2 + b"end"
    session = create(parity, "большой файл (1).bin", big, f4=" Application/Octet-Stream ")
    size = session.at(5).values[0]
    put(parity, session, big[size:2 * size], 2, size, len(big))
    files("CompleteUploadSession", f1=session.at(1))
    session = parity.raw(ME, "FilesApi", "ResumeUploadSession", hide_token, f1=session.at(1))
    put(parity, session, big[:size], 1, 0, len(big))
    put(parity, session, big[2 * size:], 3, 2 * size, len(big))
    files("CompleteUploadSession", f1=session.at(1))
    wait(parity, session)

    # Quotas: the owner 7 has a gigabyte.
    create(parity, "g.bin", b"1", 7, f3=2**30 - 10)
    create(parity, "h.bin", b"1", 7, f3=11)
    create(parity, "h.bin", b"1", 7, f3=10)

    file = again.at(2)
    parity.run_sql(parity.insert("TempFiles", Id=str(uuid.UUID(int=900)), OriginalFileId=str(uuid.UUID(int=1)), ExpiresAt="2100-01-01T00:00:00Z"))
    for side in (0, 1):
        for number, target, until in ((901, again, "2100-01-01"), (902, again, "2020-01-01"), (903, session, "2100-01-01"), (904, wrong, "2100-01-01")):
            parity.sql(side, parity.insert("TempFiles", Id=str(uuid.UUID(int=number)), OriginalFileId=target.at(2).values[side], ExpiresAt=until + "T00:00:00Z"))
    http(parity, "original", "GET", file.map(lambda id: f"/download/{id}"))
    for number in (900, 901, 902, 903, 904, 905):
        http(parity, f"link {number}", "GET", f"/download/{uuid.UUID(int=number)}", shows_body=number != 903)
    for value in ("bytes=0-9", "bytes=5-", "bytes=-5", "bytes=2090-99999", "bytes=99999-", "bytes=9-3", "bytes=0-1,3-4", "items=0-1", "bytes=x"):
        http(parity, f"range {value}", "GET", f"/download/{uuid.UUID(int=901)}", headers={"Range": value})
    http(parity, "range of a long file", "GET", f"/download/{uuid.UUID(int=903)}", headers={"Range": "bytes=16000000-"}, shows_body=False)
    for method, path in (("GET", "/download/none"), ("GET", "/download"), ("GET", "/"), ("GET", "/nothing/here"),
                         ("HEAD", f"/download/{uuid.UUID(int=901)}"), ("POST", f"/download/{uuid.UUID(int=901)}"), ("DELETE", f"/upload/{uuid.UUID(int=1)}"),
                         ("POST", f"/upload/{uuid.UUID(int=1)}"), ("POST", "/upload/x"), ("GET", f"/file-upload/{uuid.UUID(int=1)}/parts/1"),
                         ("PUT", f"/file-upload/{uuid.UUID(int=1)}/parts/x")):
        http(parity, path, method, path, b"" if method in ("POST", "PUT") else None)
    for name in ('кавычки "и".txt', "a;b.txt", "просто.txt", "plain.txt", "sp ace.PDF", "😀.png", "100%'*.csv", ""):
        for side in (0, 1):
            parity.sql(side, f"""UPDATE "UploadedFiles" SET "Filename" = '{name.replace("'", "''")}' WHERE "Id" = '{file.values[side]}'""")
        http(parity, f"name {name}", "GET", f"/download/{uuid.UUID(int=901)}")
    compare(parity, "end")
