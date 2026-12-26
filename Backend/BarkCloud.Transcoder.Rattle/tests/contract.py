"""Black-box HTTP checks against a dedicated local instance and its shared test volume."""
import http.client
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import uuid


def check(port, root):
    token = os.environ["TRANSCODER_TOKEN"]

    def call(method="GET", path="/jobs", body=None, auth=token, chunks=False, expected=200):
        client = http.client.HTTPConnection("127.0.0.1", port, timeout=20)
        headers = {"X-Transcoder-Token": auth, "Content-Type": "application/json"}
        payload = json.dumps(body).encode() if body is not None else None
        if chunks:
            payload = iter([payload[:7], payload[7:]])
        try:
            client.request(method, path, payload, headers, encode_chunked=chunks)
            response = client.getresponse()
            data = response.read()
            assert response.status == expected, (method, path, response.status, data)
            value = json.loads(data) if data else None
            if expected == 202:
                assert response.getheader("Location") == "/jobs/" + value["id"]
                assert uuid.UUID(value["id"]).version == 4
                assert value == dict(id=value["id"], generation=body["generation"],
                                     progress=0, status="running", error=None)
            return value
        finally:
            client.close()

    def finish(job, final):
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline:
            current = call(path="/jobs/" + job["id"])
            if current["status"] != "running":
                assert current["status"] == final, current
                assert current == call()
                return current
            assert 0 <= current["progress"] < 100
            time.sleep(.05)
        raise TimeoutError(job)

    for method, path in [("GET", "/jobs"), ("GET", "/jobs/no"), ("DELETE", "/jobs/no"),
                         ("POST", "/jobs")]:
        call(method, path, auth="invalid", expected=401)
    call(expected=404)
    call("DELETE", "/jobs/no", expected=404)
    call("GET", "/jobs/no", expected=404)
    call("PUT", "/jobs", expected=405)
    with tempfile.TemporaryDirectory(dir=root) as folder:
        work = Path(folder)
        source = work / "input ' $file.mp4"
        subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc2=size=320x180:rate=10",
                        "-f", "lavfi", "-i", "sine=frequency=440", "-t", "2", "-c:v", "mpeg4", source],
                       check=True)
        start = dict(input=f"{work.name}/{source.name}", output=f"{work.name}/sub/out.webm",
                     generation=9223372036854775806, height=360)
        for params, error in [
            (dict(generation=0), "Поколение задания должно быть положительным. (Parameter 'Generation')"),
            (dict(height=500), "Высота не входит в поддерживаемую лестницу. (Parameter 'Height')"),
            (dict(input=None), "Value cannot be null. (Parameter 'relativePath')"),
            (dict(input="/tmp/a"), "Путь должен быть относительным. (Parameter 'relativePath')"),
            (dict(input="C:/a"), "Путь должен быть относительным. (Parameter 'relativePath')"),
            (dict(input=f"{work.name}/missing"), "Входной файл не найден."),
            (dict(output=work.name), "Путь выходного файла указывает на каталог. (Parameter 'relativePath')"),
            (dict(output="..\\x"), "Путь содержит недопустимый сегмент. (Parameter 'relativePath')"),
        ]:
            reply = call("POST", body=start | params, expected=400)
            assert reply == {"error": error}, (params, reply)
        if os.name == "posix":
            with tempfile.TemporaryDirectory() as outside:
                (work / "link").symlink_to(outside)
                call("POST", body=start | dict(output=f"{work.name}/link/out.webm"), expected=400)
                (work / "dangling").symlink_to(Path(outside) / "missing.webm")
                call("POST", body=start | dict(output=f"{work.name}/dangling"), expected=400)
                assert not list(Path(outside).iterdir())
        first = call("POST", body=start, chunks=True, expected=202)
        call("POST", body=start, expected=409)
        result = call("DELETE", "/jobs/" + first["id"])
        assert result["status"] == "cancelled"
        assert result == call("DELETE", "/jobs/" + first["id"])
        bad = work / "bad"
        bad.write_bytes(b"invalid")
        failed = call("POST", body=start | dict(input=f"{work.name}/bad"), expected=202)
        assert finish(failed, "failed")["error"]
        if os.name == "posix":
            (work / "result").symlink_to("sub/out.webm")
            start["output"] = f"{work.name}/result"
        job = call("POST", body=start, expected=202)
        call(path="/jobs/" + first["id"], expected=404)
        assert finish(job, "completed")["progress"] == 100
        streams = json.loads(subprocess.check_output([
            "ffprobe", "-v", "error", "-show_streams", "-of", "json", work / "sub/out.webm"
        ]))["streams"]
        assert [s["codec_name"] for s in streams] == ["av1", "opus"]
        assert streams[0]["height"] == 360 and streams[0]["pix_fmt"] == "yuv420p10le"
    print("HTTP, validation, conflict, cancellation, failure, AV1/Opus passed")


if __name__ == "__main__":
    check(int(sys.argv[1]), Path(sys.argv[2]))
