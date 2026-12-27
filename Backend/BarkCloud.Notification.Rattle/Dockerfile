FROM ubuntu:24.04
RUN apt-get update && apt-get install -y --no-install-recommends curl ca-certificates idn2 \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY publish/service /service
COPY publish/LICENSE publish/NOTICE publish/NOTICE.rattle /licenses/
COPY Backend/BarkCloud.Notification/Templates/ Templates/
COPY Backend/BarkCloud.Notification.Rattle/run.sh /run-notification.sh
USER 1654:1654
ENTRYPOINT ["/bin/bash", "/run-notification.sh"]
