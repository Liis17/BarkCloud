"""Run against the loopback test service with fixture.sql and reserved names Admin, Owner."""
from pathlib import Path
import sys

import grpc

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'BarkCloud.Files.Rattle' / 'tests'))
from common import load


def check(protoc, port):
    contracts = load(protoc)
    with grpc.insecure_channel(f'127.0.0.1:{port}') as channel:
        grpc.channel_ready_future(channel).result(timeout=15)
        for field, cases in {
            'username': [(' Alice ', True), ('ALICE', True), ('Bob', False), ('unknown', False),
                         ('', False), ('  ', False), (' AdMIN ', True), ('owner', True)],
            'email': [(' ALICE@example.test ', True), ('bob@example.test', False),
                      ('admin', False), ('unknown@example.test', False), ('', False)],
        }.items():
            path, request, response = contracts.method('barkcloud.users.UsersApi', 'CheckExist' + field.title())
            call = channel.unary_unary(path, request.SerializeToString, response.FromString)
            for value, expected in cases:
                actual = call(request(**{field: value}), timeout=5).exist
                if actual != expected:
                    raise AssertionError((field, value, expected, actual))
        for path in ('UsersApi/UnknownMethod', 'UsersServerApi/UnknownMethod'):
            try:
                channel.unary_unary('/barkcloud.users.' + path)(b'', timeout=5)
            except grpc.RpcError as error:
                if error.code() != grpc.StatusCode.UNIMPLEMENTED:
                    raise
            else:
                raise AssertionError(path)
    print('13 availability cases and 2 unsupported RPCs passed')


if __name__ == '__main__':
    check(sys.argv[1], int(sys.argv[2]))
