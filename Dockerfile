FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    RENDER=1 \
    HOST=0.0.0.0 \
    PORT=5050

# Install real ffmpeg (+ ffprobe), curl, unzip for Deno & yt-dlp
RUN apt-get update && apt-get install -y --no-install-recommends \
    ffmpeg \
    curl \
    unzip \
    ca-certificates \
    && rm -rf /var/lib/apt/lists/*

# Install Deno JS runtime (preferred by yt-dlp 2026+ for YouTube challenge solving)
RUN curl -fsSL https://deno.land/install.sh | DENO_INSTALL=/usr/local sh

WORKDIR /app

COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY . .

RUN mkdir -p /app/downloads

EXPOSE 5050

# Single worker with multiple threads keeps Telegram polling & in-memory jobs synchronized
CMD ["sh", "-c", "gunicorn -w 1 --threads 12 --timeout 300 -b 0.0.0.0:${PORT:-5050} wsgi:app"]
