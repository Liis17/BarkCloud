"""Loopback dependencies for the Users comparison. Use only with disposable databases and keys."""
import json
import sys
import time
from concurrent import futures

import grpc

from availability import load
from common import Signer


def main():
    protoc, folder, port, settings = sys.argv[1:]
    contracts = load(protoc)
    signer = Signer(folder)
    settings = json.load(open(settings, encoding="utf-8"))
    server = grpc.server(futures.ThreadPoolExecutor(16))

    def serve(service, methods):
        handlers = {}
        for name, answer in methods.items():
            _, request, response = contracts.method(service, name)

            def run(message, context, answer=answer, response=response):
                if answer is token and message.target_service == 5 and settings.pop('deny_files_token', False):
                    context.abort(grpc.StatusCode.PERMISSION_DENIED, 'Identity refused token')
                if answer is file_data:
                    if message.file_id.endswith('6'):
                        context.abort(grpc.StatusCode.UNAUTHENTICATED, 'Files refused token')
                    if message.file_id.endswith('7'):
                        context.abort(grpc.StatusCode.UNAVAILABLE, 'Files offline')
                    errors = {
                        '3': '91E25C73-FC80-43C1-893D-F26F39726F03',
                        '4': '4E6B7B02-D071-446A-858D-E97D2F154120',
                        '5': 'D4F1E2A8-9C5B-4A77-83BB-5E6F7A8B9C01',
                    }
                    code = errors.get(message.file_id[-1:])
                    if code:
                        context.set_trailing_metadata((('x-error-code', code),))
                        context.abort(grpc.StatusCode.FAILED_PRECONDITION, 'Files error')
                result = response()
                answer(message, result)
                return result

            handlers[name] = grpc.unary_unary_rpc_method_handler(run, request.FromString, response.SerializeToString)
        server.add_generic_rpc_handlers([grpc.method_handlers_generic_handler(service, handlers)])

    def readiness(_, result):
        result.ready = True

    def configuration(_, result):
        for name, value in settings["settings"].items():
            section, _, key = name.partition(":")
            result.configurations.add(section=section, key=key, value=str(value), has_value=True)

    def token(request, result):
        result.token = signer.sign({"x-token-type": "Service", "x-service-id": "2", "x-target-service": str(request.target_service), "x-permissions": "all"})
        result.expires_at.FromSeconds(int(time.time()) + 600)

    def sessions(_, result):
        result.server_time.FromSeconds(int(time.time()))
        for user in settings.get("revoked", []):
            session = result.sessions.add(user_id=user, device_id="revoked", max_session_id=5)
            session.revoked_at.FromSeconds(int(time.time()))
            session.expires_at.FromSeconds(int(time.time()) + 3600)

    def file_data(request, result):
        result.file_info.type = 1 if request.file_id.endswith('1') else 2
        result.file_info.file_url = 'new-avatar'
        result.file_info.preview_url = 'new-preview'

    serve("barkcloud.configuration.ConfigurationApi", {"GetReadiness": readiness, "GetConfiguration": configuration})
    serve("barkcloud.identity.ServiceCredentialsApi", {"GetServiceToken": token})
    serve("barkcloud.session_revocation.SessionRevocationApi", {"GetRevokedSessions": sessions})
    serve("barkcloud.files.FilesServerApi", {"GetFileData": file_data})
    server.add_insecure_port(f"127.0.0.1:{port}")
    server.start()
    print(f"listening on {port}", flush=True)
    server.wait_for_termination()


if __name__ == "__main__":
    main()
