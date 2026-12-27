"""Differential checks on two fresh, disposable Users databases with test dependencies."""
from collections import Counter
from queue import Queue
import sys
import uuid

import grpc

from availability import load
from common import Signer


def compare_reflection(channels):
    # Keep the request side open while receiving each response, as grpcurl does.
    queries = [(7, ''), (4, 'barkcloud.users.UsersApi'), (4, 'barkcloud.users.UsersApi.GetUser'),
               (4, 'barkcloud.users.GetUserRequest'), (4, 'barkcloud.users.PrivacyVisibility'),
               (3, 'users_api.proto'), (3, 'shared.proto'), (3, 'google/protobuf/timestamp.proto'),
               (4, 'grpc.reflection.v1.ServerReflection'), (4, 'grpc.reflection.v1alpha.ServerReflection'),
               (4, 'unknown'), (3, 'unknown'), (6, 'unknown'), (5, '')]
    for version in ('v1', 'v1alpha'):
        path = f'/grpc.reflection.{version}.ServerReflection/ServerReflectionInfo'
        queues = [Queue() for _ in channels]
        streams = [channel.stream_stream(path)(iter(q.get, None), timeout=15)
                   for channel, q in zip(channels, queues)]
        try:
            for field, name in queries:
                for q in queues:
                    q.put(bytes([field * 8 + 2, len(name)]) + name.encode())
                left, right = (next(stream) for stream in streams)
                if left != right:
                    raise AssertionError((version, field, name, len(left), len(right)))
        finally:
            for q in queues:
                q.put(None)
        for stream in streams:
            if list(stream):
                raise AssertionError('Unexpected extra reflection response')
    print(f'{len(queries) * 2} matching reflection responses')


def compare(protoc, folder, net_port, rattle_port):
    contracts = load(protoc)
    signer = Signer(folder)
    device = str(uuid.uuid4())
    channels = [grpc.insecure_channel(f'127.0.0.1:{port}') for port in (net_port, rattle_port)]
    for channel in channels:
        grpc.channel_ready_future(channel).result(timeout=45)
    seen = set()
    requests = Counter()
    count = 0
    server = 'barkcloud.users.UsersServerApi'
    client = 'barkcloud.users.UsersApi'

    def service(permissions='users-server.read users-server.write', target='2'):
        return signer.sign({'x-token-type': 'Service', 'x-service-id': '1', 'x-target-service': target,
                            'x-permissions': permissions})

    def call(name, token=None, *, error=None, headers=(), **kwargs):
        nonlocal count
        api = server if name in contracts.pool.FindServiceByName(server).methods_by_name else client
        path, request, response = contracts.method(api, name)
        metadata = [('x-auth-token', token)] if token else []
        metadata.extend(headers)
        results = []
        for channel in channels:
            rpc = channel.unary_unary(path, request.SerializeToString, response.FromString)
            try:
                result = rpc(request(**kwargs), metadata=metadata, timeout=10)
                for item in ([result.user] if hasattr(result, 'user') else getattr(result, 'users', [])):
                    if item.HasField('registration_date'):
                        item.registration_date.Clear()
                for item in ([result.device] if hasattr(result, 'device') else getattr(result, 'devices', [])):
                    if item.HasField('authorized_at'):
                        item.authorized_at.Clear()
            except grpc.RpcError as exc:
                code = dict(exc.trailing_metadata() or ()).get('x-error-code')
                result = (exc.code().name, code, exc.details())
            results.append(result)
        if results[0] != results[1]:
            raise AssertionError((count, name, results))
        result = results[0]
        if (result[0] if isinstance(result, tuple) else None) != error:
            raise AssertionError((name, result, error))
        if error not in ('UNAUTHENTICATED', 'PERMISSION_DENIED'):
            requests['grpc_requests_total'] += 1
            if error:
                requests['grpc_requests_failed' if error == 'FAILED_PRECONDITION' else 'grpc_requests_errors'] += 1
        seen.add(path)
        count += 1
        return result

    auth = service()
    fail = 'FAILED_PRECONDITION'
    denied = 'PERMISSION_DENIED'
    call('GetUser', error='UNAUTHENTICATED')
    call('GetUser', signer.user(1, 'revoked'), error='UNAUTHENTICATED')
    call('GetUser', auth, error=denied)
    call('GetUser', signer.user(1) + 'invalid', error='UNAUTHENTICATED')
    call('GetUser', signer.sign({'x-token-type': 'User', 'x-user-id': '1'}, seconds=-10), error='UNAUTHENTICATED')
    call('GetById', signer.user(1), user_id=1, error=denied)
    call('GetById', service(target='5'), user_id=1, error=denied)
    call('ConfirmUser', service('users-server.read'), user_id=1, error=denied)
    call('GetById', auth, user_id=999, error=fail)
    call('CheckExistUsername', headers=[('x-device-name', '!')], error='UNKNOWN')
    call('CheckExistUsername', username=' AdMiN ')
    call('CheckExistEmail', email='nonexistent@example.test')
    call('AddDraftUser', auth, username='Admin', error=fail)
    alice = dict(username='Alice', email='alice@example.test', first_name=' Alice ', last_name='Example')
    bob = dict(username='Bob', email='bob@example.test', first_name=r'Bob%_\!', last_name='Person')
    uid = call('AddDraftUser', auth, **alice).user_id
    call('AddDraftUser', auth, **alice, error=fail)
    call('AddDraftUser', auth, **dict(bob, username='Alice'), error=fail)
    call('OverrideDraftUser', auth, **bob, error=fail)
    call('OverrideDraftUser', auth, **alice)
    call('CheckExistEmail', email=alice['email'])
    call('CheckExistUsername', username='alice')
    call('FindByLogin', auth, username=' ALICE ')
    call('FindByLogin', auth, email=' ALICE@example.test ')
    call('FindByLogin', auth, error=fail)
    call('ConfirmUser', auth, user_id=uid)
    call('CheckExistEmail', email=alice['email'])
    call('CheckExistUsername', username='alice')
    call('OverrideDraftUser', auth, **alice, error=fail)
    call('AddDraftUser', auth, **alice, error=fail)
    second = call('AddDraftUser', auth, **bob).user_id
    call('ConfirmUser', auth, user_id=second)
    me, other = signer.user(uid, device), signer.user(second, device)
    for term in ('b%', '%_', '_\\', '\\!', 'Person', 'b_', 'b\\', 'b!'):
        matches = call('SearchUsers', me, query=term).users
        assert [u.id for u in matches] == ([] if term in ('b_', 'b\\', 'b!') else [second]), term
    call('GetUser', me)
    call('GetUserContacts', auth, user_id=uid)
    call('GetUserContacts', auth, user_id=999, error=fail)
    call('ListByIds', auth, ids=[second, uid, uid, 999, 2**40])
    call('ListByIds', auth)
    call('ChangeUsername', me, username=' admin ', error=fail)
    call('ChangeUsername', me, username=' BOB ', error=fail)
    call('ChangeUsername', me, username=' alice123 ')
    call('ChangeName', me, first_name=' First ', last_name=' Last ')
    call('ChangeBio', me, bio='😀' * 101, error=fail)
    call('ChangeBio', me, bio=' About ')
    call('SetProfilePictureServer', auth, user_id=uid, profile_picture_url='pic', profile_picture_preview_url='preview')
    call('GetUser', other, user_id=uid)
    call('GetPrivacySettings', me)
    for visibility in (1, 2, 0):
        call('UpdatePrivacySettings', me, settings=dict(profile_visibility=visibility, email_visibility=2,
                                                        last_seen_visibility=1, searchable_by_username=True))
        call('GetPrivacySettings', me)
        call('GetUser', other, user_id=uid)
        call('GetById', auth, user_id=uid)
        for term in (' a ', ' AliCe ', 'First', '%%'):
            call('SearchUsers', other, query=term, limit=100)
    call('UpdatePrivacySettings', me)
    call('SearchUsers', other, query='Alice')
    call('SetProfilePicture', me)
    # The first exchange with Identity for a Files token is rejected, the next succeeds.
    for suffix in ('1', '6', '7'):
        error = call('SetProfilePicture', me, file_id='00000000-0000-0000-0000-00000000000' + suffix, error='UNKNOWN')
        assert error[1] == 'BDF4009D-24D0-4E0C-A10C-AEF33E0D0022', error
    call('SetProfilePicture', me, file_id='00000000-0000-0000-0000-000000000001')
    call('GetUser', me)
    call('SetProfilePicture', me, file_id='00000000-0000-0000-0000-000000000002', error=fail)
    for suffix in ('3', '4', '5'):
        call('SetProfilePicture', me, file_id='00000000-0000-0000-0000-00000000000' + suffix, error=fail)
    call('GetDevices', me)
    call('GetCurrentDevice', me)
    call('DeleteDevice', me, device_id='broken', error='UNKNOWN')
    call('RenameDevice', me, device_id=device, custom_name='x', error='UNKNOWN')
    call('SetFirebaseToken', me, firebase_token='missing', error='UNKNOWN')
    call('SetFirebaseToken', signer.user(uid), firebase_token='missing', error='UNKNOWN')
    call('SetProfilePicture', me, file_id='broken', error='UNKNOWN')
    registration = dict(device_id=device, user_id=uid, original_name='Laptop', app_name='Cloud',
                        operation_system='Windows', location='Local')
    call('RegisterDevice', auth, **registration)
    call('RegisterDevice', auth, **dict(registration, user_id=second), error='UNKNOWN')
    call('RenameDevice', me, device_id=device, custom_name='Mine')
    call('RegisterDevice', auth, **dict(registration, original_name='Desktop'))
    call('GetCurrentDevice', me)
    call('GetCurrentDevice', other)
    call('SetFirebaseToken', me, firebase_token='test')
    call('GetUserDevices', auth, user_id=uid)
    call('SetFirebaseToken', me)
    call('RenameDevice', other, device_id=device, custom_name='Other', error='UNKNOWN')
    call('DeleteDevice', other, device_id=device)
    call('GetDevices', me)
    call('DeleteDevice', me, device_id=device)
    call('GetCurrentDevice', me)
    call('RegisterDevice', auth, **registration)
    call('DeleteUserDevice', auth, device_id=device, user_id=uid)
    call('DeleteUserDevice', auth, device_id=device, user_id=uid)
    call('DeleteAccount', other)
    call('GetUser', other, error=fail)
    call('DeleteAccount', other, error=fail)
    call('GetPrivacySettings', other, error=fail)
    call('ListByIds', auth, ids=[uid, second])
    compare_reflection(channels)
    for channel in channels:
        channel.close()
    expected = {f'/{api}/{method.name}' for api in (client, server)
                for method in contracts.pool.FindServiceByName(api).methods}
    if seen != expected:
        raise AssertionError(expected - seen)
    print(f'{count} matching calls, {len(seen)} RPCs')
    return requests


if __name__ == '__main__':
    compare(*sys.argv[1:])
