FROM ubuntu:24.04
RUN apt-get update && apt-get install -y --no-install-recommends \
    python3 python3-pil ca-certificates librsvg2-bin fonts-dejavu-core util-linux tini \
    && python3 -c 'from PIL import features; assert features.check("webp_anim")' \
    && rm -rf /var/lib/apt/lists/*
COPY --from=mwader/static-ffmpeg:latest /ffmpeg /usr/local/bin/ffmpeg
COPY --from=mwader/static-ffmpeg:latest /ffprobe /usr/local/bin/ffprobe
WORKDIR /app
COPY publish/service Backend/BarkCloud.Files.Rattle/tools.sh Backend/BarkCloud.Files.Rattle/start.sh Backend/BarkCloud.Files.Rattle/tls.py ./
COPY publish/LICENSE publish/NOTICE publish/NOTICE.rattle /licenses/
USER 1654:1654
ENTRYPOINT ["/usr/bin/tini", "-g", "--", "bash", "start.sh"]
