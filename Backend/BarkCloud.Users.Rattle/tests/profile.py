"""Check access to profiles on an isolated instance using the fixture and a temporary test key."""
import sys

import grpc

from availability import load
from common import Signer


def check(protoc, port, folder):
    contracts = load(protoc)
    signer = Signer(folder)
    owner, other = signer.user(1), signer.user(2)
    with grpc.insecure_channel(f'127.0.0.1:{port}') as channel:
        def call(method, token, **kwargs):
            path, request, response = contracts.method('barkcloud.users.UsersApi', method)
            rpc = channel.unary_unary(path, request.SerializeToString, response.FromString)
            metadata = [('x-auth-token', token)] if token else []
            return rpc(request(**kwargs), metadata=metadata, timeout=5)

        def rejected(method, token, expected):
            try:
                call(method, token)
            except grpc.RpcError as error:
                assert error.code() == expected, error
                if expected == grpc.StatusCode.FAILED_PRECONDITION:
                    assert dict(error.trailing_metadata())['x-error-code'] == 'A4DAB334-1067-4838-A782-C4257DC838F7'
            else:
                raise AssertionError(method)

        for method in ('GetUser', 'GetPrivacySettings', 'UpdatePrivacySettings'):
            rejected(method, None, grpc.StatusCode.UNAUTHENTICATED)
            rejected(method, signer.service(), grpc.StatusCode.PERMISSION_DENIED)
            rejected(method, signer.user(99), grpc.StatusCode.FAILED_PRECONDITION)
        rejected('GetUser', owner + 'invalid', grpc.StatusCode.UNAUTHENTICATED)
        expired = signer.sign({'x-token-type': 'User', 'x-user-id': '1'}, seconds=-1)
        rejected('GetUser', expired, grpc.StatusCode.UNAUTHENTICATED)
        full = call('GetUser', owner).user
        assert full.id == 1 and full.username == 'Alice' and full.bio == 'private bio'
        assert full.first_name == 'Test' and full.last_name == 'Person'
        assert full.profile_picture == 'avatar' and full.profile_picture_preview == 'preview'
        assert full.registration_date.seconds == 1704067200 and full.storage_limit_gb == 25
        assert call('GetUser', other, user_id=1).user == full
        defaults = call('GetPrivacySettings', owner).settings
        assert defaults.email_visibility == 2 and defaults.searchable_by_username
        for visibility in (1, 2):
            settings = dict(profile_visibility=visibility, email_visibility=1, last_seen_visibility=2)
            saved = call('UpdatePrivacySettings', owner, settings=settings).settings
            assert saved.profile_visibility == visibility and not saved.searchable_by_username
            assert saved.email_visibility == 1 and saved.last_seen_visibility == 2
            assert call('GetPrivacySettings', owner).settings == saved
            assert call('GetPrivacySettings', other).settings == defaults
            assert call('GetUser', owner).user == full
            hidden = call('GetUser', other, user_id=1).user
            assert hidden.id == 1 and hidden.username == 'Alice' and hidden.storage_limit_gb == 25
            assert not (hidden.first_name or hidden.last_name or hidden.bio or hidden.profile_picture
                        or hidden.profile_picture_preview)
        assert call('UpdatePrivacySettings', owner).settings.ByteSize() == 0
        assert call('GetUser', other, user_id=1).user == full
        call('UpdatePrivacySettings', owner, settings=defaults)
    print('Profile, privacy and JWT checks passed')


if __name__ == '__main__':
    check(sys.argv[1], int(sys.argv[2]), sys.argv[3])
