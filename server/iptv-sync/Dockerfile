FROM python:3.12-alpine

WORKDIR /app
COPY silo_iptv_sync.py /app/silo_iptv_sync.py

ENV HOST=0.0.0.0 \
    PORT=8787 \
    DATA_DIR=/data

VOLUME ["/data"]
EXPOSE 8787

USER 1000:1000
CMD ["python3", "/app/silo_iptv_sync.py"]
