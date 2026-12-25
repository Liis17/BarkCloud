"""What the stand-ins and the tests share: messages of the contracts, tokens, and clients of the service."""

import base64
import datetime
import json
import os
import subprocess
import tempfile
import time

import grpc
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa
from google.protobuf import descriptor_pb2, descriptor_pool, message_factory

PROTO = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../../Shared/BarkCloud.Proto"))
ISSUER = "test-issuer"
AUDIENCE = "test-audience"


def load(protoc):
    """Reads the contracts with a `protoc`, such as the one of the package Grpc.Tools."""
    pool = descriptor_pool.DescriptorPool()
    includes = os.path.join(os.path.dirname(os.path.dirname(protoc)), "..", "build", "native", "include")
    with tempfile.TemporaryDirectory() as folder:
        out = os.path.join(folder, "all.pb")
        names = [name for name in os.listdir(PROTO) if name.endswith(".proto")]
        subprocess.run([protoc, f"-I{PROTO}", f"-I{includes}", "--include_imports", f"--descriptor_set_out={out}", *names], check=True)
        files = descriptor_pb2.FileDescriptorSet.FromString(open(out, "rb").read())
    for file in files.file:
        pool.Add(file)
    return Contracts(pool, message_factory.MessageFactory(pool))


class Contracts:
    def __init__(self, pool, factory):
        self.pool = pool
        self.factory = factory

    def type(self, name):
        return self.factory.GetPrototype(self.pool.FindMessageTypeByName(name))

    def method(self, service, name):
        """A method's path, and the types of its request and response."""
        method = self.pool.FindServiceByName(service).methods_by_name[name]
        return f"/{service}/{name}", self.factory.GetPrototype(method.input_type), self.factory.GetPrototype(method.output_type)


def b64(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


class Signer:
    def __init__(self, folder):
        path = os.path.join(folder, "jwt.key")
        if os.path.exists(path):
            self.key = serialization.load_pem_private_key(open(path, "rb").read(), None)
        else:
            self.key = rsa.generate_private_key(65537, 2048)
            with open(path, "wb") as file:
                file.write(self.key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
            with open(os.path.join(folder, "jwt.pub"), "wb") as file:
                file.write(self.key.public_key().public_bytes(serialization.Encoding.PEM, serialization.PublicFormat.SubjectPublicKeyInfo))

    def sign(self, claims, seconds=86400 * 30):
        now = int(time.time())
        payload = {"iss": ISSUER, "aud": AUDIENCE, "iat": now, "nbf": now - 5, "exp": now + seconds, **claims}
        signed = b64(json.dumps({"alg": "RS256", "typ": "JWT"}).encode()) + "." + b64(json.dumps(payload).encode())
        return signed + "." + b64(self.key.sign(signed.encode(), padding.PKCS1v15(), hashes.SHA256()))

    def user(self, user, device="device"):
        return self.sign({"x-token-type": "User", "x-user-id": str(user), "x-device-id": device, "x-session-id": "1"})

    def service(self, permissions="files-server.read files-server.write files-server.storage-admin"):
        return self.sign({"x-token-type": "Service", "x-service-id": "6", "x-target-service": "5", "x-permissions": permissions})


class Client:
    """Calls the service as somebody. An answer is a dictionary, or the code and message of a failure."""

    def __init__(self, contracts, address, token, metadata=()):
        self.contracts = contracts
        self.channel = grpc.insecure_channel(address, options=[("grpc.max_receive_message_length", -1), ("grpc.max_send_message_length", -1)])
        self.metadata = [("x-auth-token", token), *metadata]

    def call(self, service, name, /, **fields):
        path, request, response = self.contracts.method(f"barkcloud.files.{service}", name)
        run = self.channel.unary_unary(path, request.SerializeToString, response.FromString)
        message = request(**{key: value for key, value in fields.items() if not isinstance(value, datetime.datetime)})
        for key, value in fields.items():
            if isinstance(value, datetime.datetime):
                getattr(message, key).FromDatetime(value)
        return run(message, metadata=self.metadata, timeout=60)
