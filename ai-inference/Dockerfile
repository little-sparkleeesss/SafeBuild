FROM quay.io/sclorg/python-312-c9s:latest

# The base image defaults to uid 1001 (non-root). Build steps run as root so
# dependencies can be installed under /opt/app-root; the runtime drops back to
# uid 1001 via USER below.

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    PIP_DISABLE_PIP_VERSION_CHECK=1 \
    PIP_DEFAULT_TIMEOUT=120 \
    MPLCONFIGDIR=/tmp/matplotlib \
    MODELSCOPE_LOG_LEVEL=40 \
    MODEL_ID=iic/cv_tinynas_object-detection_damoyolo_safety-helmet \
    MODEL_DIR=/models/models/iic--cv_tinynas_object-detection_damoyolo_safety-helmet/snapshots/013e3f401e6aaf81dc03f8048515e33b78a09052 \
    PORT=5000

USER 0

WORKDIR /app

# Upgrade pip to the version used to verify the dependency pins, then install
# CPU-only PyTorch and the rest of the runtime dependencies (see the index
# options at the top of requirements.txt: PyTorch CPU index + Tsinghua mirror).
COPY requirements.txt /app/requirements.txt
RUN /opt/app-root/bin/python3 -m pip install \
        --no-cache-dir --timeout 120 --retries 5 \
        -i https://pypi.tuna.tsinghua.edu.cn/simple \
        "pip==26.3.1" \
    && /opt/app-root/bin/python3 -m pip install \
        --no-cache-dir --timeout 120 --retries 5 \
        -r /app/requirements.txt \
    && /opt/app-root/bin/python3 -m pip check

COPY app.py prepare_model.py model-files.sha256 README.md /app/
COPY tests /app/tests

RUN chown -R 1001:0 /app && chmod -R g+rwX /app

USER 1001

EXPOSE 5000

# Podman's default OCI image format ignores HEALTHCHECK; build with
# `podman build --format docker` to keep it, or declare an equivalent
# healthcheck on the Compose service (GET /health -> 200).
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
    CMD /opt/app-root/bin/python3 -c "import os, urllib.request; urllib.request.urlopen('http://127.0.0.1:%s/health' % os.environ.get('PORT', '5000'), timeout=4)"

# Single process (model loaded once) with 4 request threads; the model call is
# serialized inside app.py with a lock.
CMD ["sh", "-c", "exec gunicorn -w 1 --threads 4 -b 0.0.0.0:${PORT:-5000} --timeout 120 --access-logfile - --error-logfile - app:app"]
