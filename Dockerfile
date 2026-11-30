# syntax=docker/dockerfile:1

# ---- Online MVP backend (phone <-> responder dashboard + Whisper/weather/quake enrichment) ----
FROM python:3.11-slim AS server

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    DATABASE_PATH=/data/trata.db \
    AUDIO_DIR=/data/audio

WORKDIR /app

COPY server/requirements.txt server/requirements.txt
RUN pip install --no-cache-dir -U pip \
    && pip install --no-cache-dir -r server/requirements.txt

COPY server/ server/

RUN mkdir -p /data/audio

EXPOSE 8000

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/healthz')" || exit 1

CMD ["uvicorn", "server.trata_server:app", "--host", "0.0.0.0", "--port", "8000"]


# ---- Offline LoRa / SIM base station (base/ + sim/ + packet/python) ----
FROM python:3.11-slim AS base

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    TRATA_HOST=0.0.0.0 \
    TRATA_HTTP_PORT=8000 \
    TRATA_DB=/data/base.db

WORKDIR /app

COPY packet/python/ packet/python/
COPY base/requirements.txt base/requirements.txt
RUN pip install --no-cache-dir -U pip \
    && pip install --no-cache-dir -e packet/python -r base/requirements.txt

COPY base/ base/
COPY sim/ sim/

RUN mkdir -p /data

EXPOSE 8000

CMD ["python", "-m", "base", "--host", "0.0.0.0", "--http", "8000"]
