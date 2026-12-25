"""Stands in for Configuration, Identity and Users, which the service asks for its settings, tokens and limits.

    python stubs.py PROTOC FOLDER PORT SETTINGS

FOLDER keeps the key for tokens. SETTINGS is a file of JSON: `{"settings": {"Section:Key": ".."}, "profiles": [..],
"limits": {"user": gigabytes}}`.
"""

import json
import os
import sys
import time
from concurrent import futures

import grpc

import common


def main():
    protoc, folder, port, settings = sys.argv[1:]
    contracts = common.load(protoc)
    signer = common.Signer(folder)
    settings = json.load(open(settings, encoding="utf-8"))
    server = grpc.server(futures.ThreadPoolExecutor(16))

    def serve(service, methods):
        handlers = {}
        for name, answer in methods.items():
            _, request, response = contracts.method(service, name)

            def run(message, context, answer=answer, response=response):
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

    def profiles(_, result):
        for profile in settings["profiles"]:
            result.profiles.add(**profile)
        for group in settings.get("groups", []):
            result.quota_groups.add(**group)

    def token(request, result):
        result.token = signer.sign({"x-token-type": "Service", "x-service-id": "5", "x-target-service": str(request.target_service), "x-permissions": "all"})
        result.expires_at.FromSeconds(int(time.time()) + 600)

    def sessions(_, result):
        result.server_time.FromSeconds(int(time.time()))
        for user in settings.get("revoked", []):
            session = result.sessions.add(user_id=user, device_id="revoked", max_session_id=5)
            session.revoked_at.FromSeconds(int(time.time()))
            session.expires_at.FromSeconds(int(time.time()) + 3600)

    def user(request, result):
        result.user.id = request.user_id
        result.user.storage_limit_gb = settings.get("limits", {}).get(str(request.user_id), 0)

    serve("barkcloud.configuration.ConfigurationApi", {"GetReadiness": readiness, "GetConfiguration": configuration, "GetStorageProfiles": profiles})
    serve("barkcloud.identity.ServiceCredentialsApi", {"GetServiceToken": token})
    serve("barkcloud.session_revocation.SessionRevocationApi", {"GetRevokedSessions": sessions})
    serve("barkcloud.users.UsersServerApi", {"GetById": user})
    server.add_insecure_port(f"127.0.0.1:{port}")
    server.start()
    print(f"listening on {port}", flush=True)
    server.wait_for_termination()


if __name__ == "__main__":
    main()
