FROM python:3.12.10-alpine3.21
ARG BUILD_ID=unknown
ENV BUILD_ID=$BUILD_ID
COPY client.py /app/client.py
USER nobody
CMD ["python3", "/app/client.py"]
