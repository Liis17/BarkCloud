FROM ubuntu:24.04
RUN apt-get update && apt-get install -y --no-install-recommends \
    python3 ca-certificates librsvg2-bin fonts-dejavu-core util-linux tini \
    && rm -rf /var/lib/apt/lists/*
COPY --from=mwader/static-ffmpeg:latest /ffmpeg /usr/local/bin/ffmpeg
COPY --from=mwader/static-ffmpeg:latest /ffprobe /usr/local/bin/ffprobe
WORKDIR /app
COPY publish/service Backend/BarkCloud.Files.Rattle/tools.sh Backend/BarkCloud.Files.Rattle/start.sh Backend/BarkCloud.Files.Rattle/tls.py ./
COPY publish/LICENSE publish/NOTICE publish/NOTICE.rattle /licenses/
USER 1654:1654
ENTRYPOINT ["/usr/bin/tini", "-g", "--", "bash", "start.sh"]
