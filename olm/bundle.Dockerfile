FROM scratch
ARG CHANNEL=preview
LABEL operators.operatorframework.io.bundle.mediatype.v1=registry+v1 \
      operators.operatorframework.io.bundle.manifests.v1=manifests/ \
      operators.operatorframework.io.bundle.metadata.v1=metadata/ \
      operators.operatorframework.io.bundle.package.v1=grantlapse \
      operators.operatorframework.io.bundle.channels.v1=$CHANNEL \
      operators.operatorframework.io.bundle.channel.default.v1=$CHANNEL \
      org.opencontainers.image.source=https://github.com/ahmershahdev/grantlapse
COPY manifests /manifests/
COPY metadata /metadata/
COPY tests /tests/
USER 65532:65532
