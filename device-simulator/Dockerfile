FROM quay.io/fedora/fedora:45

RUN dnf install -y nodejs npm ffmpeg-free \
    && dnf clean all \
    && rm -rf /var/cache/dnf

WORKDIR /app

COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund

COPY tsconfig.json ./
COPY src ./src
RUN npm run build \
    && npm prune --omit=dev

ENV NODE_ENV=production \
    SIM_CONFIG=/app/runtime-config.json \
    CONTROL_PORT=4100 \
    TCP_PORT=9099 \
    RTMP_BASE_URL=rtmp://rtmp:1935/live \
    TEST_VIDEO=/media/no-helmet-demo.mp4

EXPOSE 4100

HEALTHCHECK --interval=30s --timeout=3s --start-period=10s --retries=3 \
  CMD node -e "fetch('http://127.0.0.1:' + (process.env.CONTROL_PORT || '4100') + '/health').then((res) => { if (!res.ok) process.exit(1); }).catch(() => process.exit(1))"

CMD ["node", "dist/index.js"]
