FROM python:3.12.10-alpine3.21
ARG BUILD_ID=unknown
ENV BUILD_ID=$BUILD_ID
COPY server.py /app/server.py
USER nobody
EXPOSE 8080
CMD ["python3", "/app/server.py"]
