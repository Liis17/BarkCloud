FROM ubuntu:24.04
COPY --from=mwader/static-ffmpeg:latest /ffmpeg /usr/local/bin/ffmpeg
COPY --from=mwader/static-ffmpeg:latest /ffprobe /usr/local/bin/ffprobe
COPY publish/service /service
COPY publish/LICENSE publish/NOTICE publish/NOTICE.rattle /licenses/
COPY Backend/BarkCloud.Transcoder.Rattle/run.sh /run-transcoder.sh
RUN mkdir -p /mnt/transcode && chown 1654:1654 /mnt/transcode
ENV ASPNETCORE_HTTP_PORTS=8080
EXPOSE 8080
USER 1654:1654
ENTRYPOINT ["/bin/bash", "/run-transcoder.sh"]
