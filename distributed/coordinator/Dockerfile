FROM python:3.14-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
WORKDIR /app
COPY requirements.txt .
COPY contracts/ contracts/
COPY distributed/coordinator/coordinator.py distributed/coordinator/state.py ./
RUN pip install --no-cache-dir -r requirements.txt \
    && python -m grpc_tools.protoc -I contracts --python_out=. --grpc_python_out=. contracts/federated_learning.proto
EXPOSE 50051
STOPSIGNAL SIGINT
ENTRYPOINT ["python", "coordinator.py"]
