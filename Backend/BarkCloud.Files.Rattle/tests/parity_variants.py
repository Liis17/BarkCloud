"""Optional integration case. Enable VideoVariants on Rattle and run its transcoder."""

from pathlib import Path
import subprocess
import tempfile
import time
import uuid

from parity_uploads import upload


def run(parity):
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "source.mp4"
        subprocess.run(["ffmpeg", "-loglevel", "error", "-f", "lavfi", "-i",
                        "testsrc2=size=1280x720:rate=24:duration=3", "-c:v", "libx264",
                        "-crf", "15", str(path)], check=True)
        session = upload(parity, path.name, path.read_bytes())
    original = uuid.UUID(session.at(2).values[1])
    deadline = time.monotonic() + 150
    while time.monotonic() < deadline:
        status = parity.sql(1, f'''SELECT "Status", "Attempts", "PendingVariantFileId" IS NULL
            FROM "VideoTranscodeStates" WHERE "FileId" = '{original}' ''').strip()
        if status == "1|0|t":
            break
        if status.startswith(("2|", "3|")):
            raise AssertionError(f"Transcoding skipped or failed: {status}")
        time.sleep(1)
    else:
        raise TimeoutError(f"No completed transcode for {original}")
    variants = parity.sql(1, f'''SELECT v."Height", v."Width", v."ActualHeight",
        f."Type", f."Size" > 0 AND f."Size" < o."Size", f."Uploaders" = o."Uploaders"
        FROM "VideoVariants" v JOIN "UploadedFiles" f ON f."Id" = v."VariantFileId"
        JOIN "UploadedFiles" o ON o."Id" = v."OriginalFileId" WHERE o."Id" = '{original}' ''')
    if variants.strip() != "360|640|360|3|t|t":
        raise AssertionError(f"Unexpected video variants: {variants}")
