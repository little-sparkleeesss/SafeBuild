FROM quay.io/fedora/fedora:45 AS build
RUN dnf install -y --setopt=install_weak_deps=False gcc make pcre2-devel zlib-devel openssl-devel curl tar \
    && dnf clean all
WORKDIR /build
RUN curl -fsSL https://nginx.org/download/nginx-1.30.9.tar.gz -o nginx.tar.gz \
    && curl -fsSL https://codeload.github.com/arut/nginx-rtmp-module/tar.gz/refs/tags/v1.2.2 -o rtmp.tar.gz \
    && echo "ac9d2bdee6da1f98e12eedf25775048dab2ca2253a4979f54f0402eaaf414039  nginx.tar.gz" | sha256sum -c - \
    && echo "07f19b7bffec5e357bb8820c63e5281debd45f5a2e6d46b1636d9202c3e09d78  rtmp.tar.gz" | sha256sum -c - \
    && tar -xzf nginx.tar.gz && tar -xzf rtmp.tar.gz
RUN cd nginx-1.30.9 \
    && ./configure --prefix=/opt/nginx --with-threads --with-cc-opt="-Wno-error" \
       --add-module=/build/nginx-rtmp-module-1.2.2 \
    && make -j"$(nproc)" && make install

FROM quay.io/fedora/fedora:45
RUN dnf install -y --setopt=install_weak_deps=False pcre2 zlib openssl-libs curl-minimal && dnf clean all
COPY --from=build /opt/nginx/sbin/nginx /usr/sbin/nginx
COPY nginx.conf.template /etc/nginx/nginx.conf.template
COPY entrypoint.sh /entrypoint.sh
RUN chmod +x /entrypoint.sh && mkdir -p /opt/nginx/logs
EXPOSE 1935 8080
ENTRYPOINT ["/entrypoint.sh"]
