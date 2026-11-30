# Hugging Face Space (Docker SDK). Runs as user 1000, so every writable path is opened up.
FROM python:3.11-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    DATABASE_PATH=/data/trata.db \
    AUDIO_DIR=/data/audio \
    HF_HOME=/app/hf \
    WHISPER_MODEL=small \
    FORWARDED_ALLOW_IPS=*

WORKDIR /app

COPY server/requirements.txt server/requirements.txt
RUN pip install --no-cache-dir -r server/requirements.txt

# Bake the Whisper model into the image: no download at start.
RUN python -c "from faster_whisper import WhisperModel; WhisperModel('small', device='cpu', compute_type='int8')"

COPY server/__init__.py server/trata_server.py server/analysis.py server/storage.py \
     server/responder.html server/dash.css server/logo.jpg server/

RUN mkdir -p /data/audio && chmod -R 777 /data /app/hf

EXPOSE 8000

CMD ["uvicorn", "server.trata_server:app", "--host", "0.0.0.0", "--port", "8000", "--workers", "1", "--proxy-headers"]
