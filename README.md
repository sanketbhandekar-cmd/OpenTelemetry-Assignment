# User CRUD Application with OpenTelemetry

A Spring Boot CRUD application for managing users in an in-memory H2 database, instrumented with the OpenTelemetry Java Agent and manual service-layer telemetry.

## Prerequisites

- Java 17+ (tested with JDK 21)
- Maven
- [OpenTelemetry Java Agent](https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases) (`opentelemetry-javaagent.jar`)

Verify Java and Maven:

```bash
java -version
mvn -v
```

## Build and Run (Without Agent)

Build and test:

```bash
mvn clean package
```

Run the application:

```bash
mvn spring-boot:run
```

The application starts on `http://localhost:8080`.

## OpenTelemetry Configuration

Configure the OpenTelemetry Java Agent using environment variables (never commit real tokens or credentials):

```bash
export OTEL_SERVICE_NAME="crud-otel-application"
export OTEL_EXPORTER_OTLP_ENDPOINT="<your-otlp-endpoint>"
export OTEL_EXPORTER_OTLP_PROTOCOL="http/protobuf"
export OTEL_EXPORTER_OTLP_HEADERS="Authorization=Basic <your-base64-token>"
export OTEL_METRIC_EXPORT_INTERVAL=10000
```

- `OTEL_SERVICE_NAME`: Service name shown in traces, metrics and logs.
- `OTEL_EXPORTER_OTLP_ENDPOINT`: OTLP gateway endpoint (for example, Grafana Cloud OTLP URL or a local OpenTelemetry Collector).
- `OTEL_EXPORTER_OTLP_PROTOCOL`: Transport protocol (`http/protobuf` or `grpc`).
- `OTEL_EXPORTER_OTLP_HEADERS`: Authentication header if required by the backend.
- `OTEL_METRIC_EXPORT_INTERVAL`: Optional export interval in milliseconds (defaults to `60000`).

## Run with the OpenTelemetry Java Agent

Download the agent JAR outside the repository (for example, `/tmp/opentelemetry-javaagent.jar`):

```bash
curl -L -o /tmp/opentelemetry-javaagent.jar \
  https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/latest/download/opentelemetry-javaagent.jar
```

Export the OpenTelemetry environment variables above, then start the application with the agent attached:

```bash
mvn spring-boot:run -Dspring-boot.run.jvmArguments="-javaagent:/tmp/opentelemetry-javaagent.jar"
```

## Exposed Endpoints

| Method | Endpoint | Description |
|--------|----------|-------------|
| POST   | /users   | Create a user. Request JSON: `{"name":"...","email":"..."}`. Returns 201 and created user (409 on duplicate email). |
| GET    | /users/{id} | Retrieve a user by id. Returns 200 and user or 404 if not found. |
| DELETE | /users/{id} | Delete a user by id. Returns 204 on success or 404 if not found. |

## Generating API Traffic

Run both success and failure requests to verify traces, metrics and logs:

```bash
# Create user (201 Created)
curl -i -X POST http://localhost:8080/users \
  -H "Content-Type: application/json" \
  -d '{"name":"Alice","email":"alice@example.com"}'

# Get existing user (200 OK)
curl -i http://localhost:8080/users/1

# Get missing user (404 Not Found)
curl -i http://localhost:8080/users/999

# Delete existing user (204 No Content)
curl -i -X DELETE http://localhost:8080/users/1

# Delete missing user (404 Not Found)
curl -i -X DELETE http://localhost:8080/users/999
```

## Viewing Traces, Metrics and Logs

In Grafana Cloud (**Explore** or **Drilldown**):

- **Traces** (`...-traces` / Tempo): Filter by `service.name = crud-otel-application` to inspect request traces, parent-child spans and error details.
- **Metrics** (`...-prom` / Prometheus): Query `users_operation_count_total` and `users_operation_duration_milliseconds_*` grouped by `operation` (`create`, `get`, `delete`) and `status` (`success`, `error`).
- **Logs** (`...-logs` / Loki): Filter by `service_name = crud-otel-application` to view operation logs correlated with `trace_id` and `span_id`.

## Manual vs Automatic Instrumentation

This project uses a hybrid approach where the OpenTelemetry Java Agent and `opentelemetry-api` work together via `GlobalOpenTelemetry`:

- **Automatic instrumentation (Java Agent):** Captures incoming HTTP server spans (such as `GET /users/{id}`, `POST /users` and `DELETE /users/{id}`), exports all telemetry over OTLP and attaches trace context to logs. `GET /users/{id}` relies solely on automatic HTTP instrumentation with no manual span.
- **Manual instrumentation (`UserService`):** Adds business-level spans (`create-user` and `delete-user`) nested under the active HTTP span, records `operation.name` and `user.id` attributes, marks failed spans with `StatusCode.ERROR` and `recordException`, emits `users.operation.count` and `users.operation.duration` metrics (without `user.id` to avoid high cardinality) and logs start, success and failure events with `trace_id` and `span_id`.
