FROM scratch
COPY publish/service /service
COPY publish/LICENSE publish/NOTICE publish/NOTICE.rattle /licenses/
USER 1654:1654
ENTRYPOINT ["/service"]
