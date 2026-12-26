# syntax=docker/dockerfile:1
FROM mcr.microsoft.com/dotnet/sdk:10.0 AS crypto
WORKDIR /src
COPY Directory.Build.props ./
COPY Shared/BarkCloud.Shared.Identity/ Shared/BarkCloud.Shared.Identity/
COPY Shared/BarkCloud.Proto/identity_api.proto Shared/BarkCloud.Proto/
COPY Backend/BarkCloud.Identity/Domain/ValidatedTotpCode.cs Backend/BarkCloud.Identity/Domain/
COPY Backend/BarkCloud.Identity/Settings/JwtSettings.cs Backend/BarkCloud.Identity/Settings/
COPY Backend/BarkCloud.Identity/Services/ Backend/BarkCloud.Identity/Services/
COPY Backend/BarkCloud.Identity.Rattle/Crypto/ Backend/BarkCloud.Identity.Rattle/Crypto/
RUN --mount=type=cache,target=/root/.nuget/packages,sharing=locked \
    dotnet publish Backend/BarkCloud.Identity.Rattle/Crypto/Identity.Crypto.csproj \
        -c Release -r linux-x64 --self-contained true -o /out

FROM mcr.microsoft.com/dotnet/runtime-deps:10.0-noble
WORKDIR /app
COPY --from=crypto /out/ ./
COPY publish/service Backend/BarkCloud.Identity.Rattle/run.sh ./
COPY publish/LICENSE publish/NOTICE publish/NOTICE.rattle /licenses/
ENV IDENTITY_PRODUCTION=true
USER 1654:1654
ENTRYPOINT ["/bin/bash", "/app/run.sh", "/app/service", "/app/Identity.Crypto"]
