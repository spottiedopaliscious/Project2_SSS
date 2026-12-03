FROM python:3.14-slim AS monolith
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
WORKDIR /app
COPY monolith/ monolith/
CMD ["python", "-m", "monolith"]
