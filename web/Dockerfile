FROM node:24.24.0-alpine@sha256:deb5d6677935319519001805859a80efb24b45a7e9e291f574809f3b938eba6f
LABEL org.opencontainers.image.source="https://github.com/ahmershahdev/grantlapse"
WORKDIR /app
COPY --chown=node:node package.json site.js pages.js guide.js site-config.js dashboard-server.js logo.svg social.png site.css network.js worker.js ./
COPY --chown=node:node dist/dashboard/browser/ dist/dashboard/browser/
USER node
ENV HOST=0.0.0.0
EXPOSE 4173
CMD ["node", "site.js"]
