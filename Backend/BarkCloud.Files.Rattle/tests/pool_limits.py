import os
import subprocess
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class Storage(BaseHTTPRequestHandler):
    def do_PUT(self):
        assert self.rfile.read(int(self.headers["Content-Length"])) == b"x"
        self.server.attempts += 1
        self.send_response(503 if self.server.attempts == 1 else 200)
        self.send_header("ETag", "part")
        self.send_header("Content-Length", "0")
        self.end_headers()


with ThreadingHTTPServer(("127.0.0.1", 0), Storage) as server:
    server.attempts = 0
    threading.Thread(target=server.serve_forever, daemon=True).start()
    url = f"http://127.0.0.1:{server.server_port}"
    env = dict(JWT_PUBLIC_KEY_FILE=sys.argv[2], SERVICE_CREDENTIAL="fixture",
               IdentityService__Host=url, UsersService__Host=url)
    for name in ("first", "second"):
        profile = dict(ServiceUrl=url, BucketName=name, Role=name, AccessKey="test", SecretKey="test")
        env.update({f"StorageProfiles__{name}__{key}": value for key, value in profile.items()})
    for limit in (1, 20):
        env["FilesDb"] = os.environ["BARKCLOUD_TEST_POSTGRES"] + f";Maximum Pool Size={limit}"
        env["LIMIT"] = str(limit)
        subprocess.run([sys.argv[1]], env=env, check=True, timeout=60)
        print(f"Maximum Pool Size={limit} passed")
    server.shutdown()
