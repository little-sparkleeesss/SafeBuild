FROM quay.io/fedora/fedora:45 AS web-build
RUN dnf install -y --setopt=install_weak_deps=False nodejs npm && dnf clean all
WORKDIR /web
COPY web/package*.json ./
RUN npm ci --no-audit --no-fund
COPY web/ .
RUN npm run build

FROM quay.io/sclorg/nginx-124-c9s:latest
COPY deploy/nginx-gateway/nginx.conf /etc/nginx/nginx.conf.template
COPY deploy/nginx-gateway/entrypoint.sh /entrypoint.sh
COPY --from=web-build /web/dist /usr/share/nginx/html
EXPOSE 8080
ENTRYPOINT ["/entrypoint.sh"]
