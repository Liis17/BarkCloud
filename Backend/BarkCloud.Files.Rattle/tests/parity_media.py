"""Run with 'parity.py SETTINGS media'. Requires ffmpeg on the test machine."""

import subprocess
import tempfile
from pathlib import Path

from parity_uploads import upload


def run(parity):
    def check(name, body, expected=3):
        parity.empty()
        session = upload(parity, name, body)
        for side in (0, 1):
            result = parity.client(5, side).call("FilesApi", "GetUploadSession", session_id=session.at(1).values[side])
            if result.status != expected:
                raise AssertionError(f"{name} on side {side}: {result.status} {result.error_message}")
        parity.compare_tables(name, ["FileMetadata", "FilePreviews"],
                              without=["Id", "FileId", "PreviewFileId", "OriginalFileId"])

    with tempfile.TemporaryDirectory() as folder:
        for name, source in [
            ("track.mp3", "sine=frequency=330:duration=4"),
            ("track.opus", "sine=frequency=330:duration=3"),
            ("clip.webm", "testsrc2=size=320x240:rate=24:duration=2"),
        ]:
            path = Path(folder) / name
            subprocess.run(["ffmpeg", "-loglevel", "error", "-f", "lavfi", "-i", source, str(path)], check=True)
            check(name, path.read_bytes())

    check("icon.svg", b'<svg xmlns="http://www.w3.org/2000/svg" width="40" height="20"><rect width="20" height="20"/></svg>')
    check("broken.mp4", b"not a video", expected=4)
