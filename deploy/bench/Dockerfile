FROM python:3.12.10-alpine3.21
RUN apk add --no-cache curl
WORKDIR /bench
COPY summary.py workload.py client.py ./
COPY scenarios ./scenarios
ENV PYTHONPATH=/bench
ENTRYPOINT ["python3", "/bench/client.py"]
