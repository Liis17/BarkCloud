"""Check Identity reflection. Regenerate with python tests/reflection.py <Grpc.Tools protoc> --write."""

import argparse
import base64
import subprocess
import tempfile
from pathlib import Path
from queue import Queue

from google.protobuf import descriptor_pb2, descriptor_pool, message_factory

ROOT = Path(__file__).resolve().parents[1]
OUTPUT = ROOT / "src/descriptors.txt"
FILES = (
    "identity_api.proto",
    "service_credentials_api.proto",
    "session_revocation_api.proto",
)
TIMESTAMP = "google/protobuf/timestamp.proto"


def messages(items, prefix=""):
    for item in items:
        name = prefix + item.name
        yield name, item
        yield from messages(item.nested_type, name + ".")


def descriptors(protoc):
    # Shared Google.Protobuf and Grpc.Reflection descriptors from the same .NET host libraries.
    shared = ROOT.parent / "BarkCloud.Users.Rattle/src/descriptors.txt"
    lines = [
        s
        for s in shared.read_text().splitlines()
        if s.startswith((TIMESTAMP + " ", "grpc/reflection/"))
    ]
    includes = Path(protoc).resolve().parents[2] / "build/native/include"
    with tempfile.TemporaryDirectory() as folder:
        output = Path(folder) / "identity.pb"
        subprocess.run(
            [
                protoc,
                f"-I{ROOT.parents[1] / 'Shared/BarkCloud.Proto'}",
                f"-I{includes}",
                f"--descriptor_set_out={output}",
                *FILES,
            ],
            check=True,
        )
        files = descriptor_pb2.FileDescriptorSet.FromString(output.read_bytes())
    for file in files.file:
        assert list(file.dependency) == [TIMESTAMP], (
            "Update dependency handling in reflection.rt"
        )
        symbols = []
        for name, message in messages(file.message_type):
            symbols.append(name)
            # protoc's C# generator omits implicit JSON field names.
            for field in message.field:
                field.ClearField("json_name")
        symbols.extend(e.name for e in file.enum_type)
        symbols.extend(s.name for s in file.service)
        symbols.extend(f"{s.name}.{m.name}" for s in file.service for m in s.method)
        encoded = base64.b64encode(file.SerializeToString()).decode()
        lines.append(f"{file.name} {file.package} {','.join(symbols)} {encoded}")
    return "\n".join(lines) + "\n"


def verify(protoc):
    expected = descriptors(protoc)
    assert OUTPUT.read_text() == expected, (
        "Regenerate with tests/reflection.py <protoc> --write"
    )
    pool = descriptor_pool.DescriptorPool()
    files = {}
    for line in expected.splitlines():
        filename, package, symbols, data = line.split()
        raw = base64.b64decode(data)
        file = pool.AddSerializedFile(raw)
        assert file.name == filename and file.package == package
        names = [f"{package}.{symbol}" for symbol in symbols.split(",")]
        for name in names:
            assert pool.FindFileContainingSymbol(name).name == filename, name
        files[filename] = raw, names
    return pool, files


def check_reflection(channel, protoc):
    pool, files = verify(protoc)
    factory = message_factory.MessageFactory(pool)
    for version in ("v1", "v1alpha"):
        package = f"grpc.reflection.{version}"
        request = factory.GetPrototype(
            pool.FindMessageTypeByName(package + ".ServerReflectionRequest")
        )
        response = factory.GetPrototype(
            pool.FindMessageTypeByName(package + ".ServerReflectionResponse")
        )
        call = channel.stream_stream(
            f"/{package}.ServerReflection/ServerReflectionInfo",
            request_serializer=request.SerializeToString,
            response_deserializer=response.FromString,
        )
        queue = Queue()
        stream = call(iter(queue.get, None), timeout=20)
        try:
            queue.put(request(list_services=""))
            assert [s.name for s in next(stream).list_services_response.service] == [
                "grpc.reflection.v1alpha.ServerReflection",
                "grpc.reflection.v1.ServerReflection",
                "barkcloud.identity.IdentityApi",
                "barkcloud.identity.ServiceCredentialsApi",
                "barkcloud.session_revocation.SessionRevocationApi",
            ]
            for filename, (raw, names) in files.items():
                expected = [raw, files[TIMESTAMP][0]] if filename in FILES else [raw]
                queue.put(request(file_by_filename=filename))
                assert (
                    list(next(stream).file_descriptor_response.file_descriptor_proto)
                    == expected
                ), filename
                for name in names:
                    queue.put(request(file_containing_symbol=name))
                    assert (
                        list(
                            next(stream).file_descriptor_response.file_descriptor_proto
                        )
                        == expected
                    ), name
            for query, code in [
                (request(file_by_filename="missing"), 5),
                (request(file_containing_symbol="barkcloud.identity.Missing"), 5),
                (request(all_extension_numbers_of_type="unknown"), 12),
            ]:
                queue.put(query)
                assert next(stream).error_response.error_code == code
        finally:
            queue.put(None)
        assert not list(stream)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("protoc")
    parser.add_argument("--write", action="store_true")
    args = parser.parse_args()
    if args.write:
        OUTPUT.write_text(descriptors(args.protoc), newline="\n")
    verify(args.protoc)
