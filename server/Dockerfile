FROM python:3.12-slim-bookworm
LABEL org.opencontainers.image.title="ORA Music" \
      org.opencontainers.image.description="Selbst gehosteter Musikserver mit Webplayer, Android-App, Android Auto und Subsonic." \
      org.opencontainers.image.version="2.0.0"
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
RUN apt-get update && apt-get install -y --no-install-recommends mpv libasound2 alsa-utils ffmpeg \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 1000 ora && useradd --uid 1000 --gid ora --groups audio --create-home ora \
    && install -d -o ora -g ora -m 0700 /data
WORKDIR /opt/ora-music
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
# YouTube ändert sich oft: yt-dlp bei jedem Image-Bau (auch beim wöchentlichen) auf den neuesten Stand bringen.
ARG YTDLP_REFRESH=0
RUN echo "yt-dlp refresh ${YTDLP_REFRESH}" && pip install --no-cache-dir -U "yt-dlp[default,deno]" && pip check && yt-dlp --version
COPY app/ app/
# Android-App fuer Updates ueber den Server (siehe apk/README.md)
COPY apk/ apk/
COPY --chmod=0755 entrypoint.sh /usr/local/bin/ora-entrypoint
EXPOSE 8780
HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
    CMD ["python", "-c", "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8780/healthz',timeout=3).close()"]
ENTRYPOINT ["/usr/local/bin/ora-entrypoint"]
CMD ["python", "-m", "app"]
