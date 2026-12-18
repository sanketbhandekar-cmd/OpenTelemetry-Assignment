package com.example.observability.service;

import com.example.observability.dto.UserRequest;
import com.example.observability.dto.UserResponse;
import com.example.observability.entity.User;
import com.example.observability.exception.DuplicateEmailException;
import com.example.observability.exception.UserNotFoundException;
import com.example.observability.repository.UserRepository;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Service layer that contains business logic for User operations.
 */
@Service
public class UserService {

    private static final Logger logger = LoggerFactory.getLogger(UserService.class);
    private static final AttributeKey<String> OPERATION_ATTR = AttributeKey.stringKey("operation");
    private static final AttributeKey<String> STATUS_ATTR = AttributeKey.stringKey("status");

    private final UserRepository userRepository;
    private final Tracer tracer;
    private final LongCounter operationCount;
    private final DoubleHistogram operationDuration;

    public UserService(UserRepository userRepository) {
        this.userRepository = userRepository;
        OpenTelemetry openTelemetry = GlobalOpenTelemetry.get();
        this.tracer = openTelemetry.getTracer("com.example.observability.service.UserService");
        Meter meter = openTelemetry.getMeter("com.example.observability.service.UserService");
        this.operationCount = meter.counterBuilder("users.operation.count")
                .setDescription("Count of user operations by operation type and status")
                .setUnit("1")
                .build();
        this.operationDuration = meter.histogramBuilder("users.operation.duration")
                .setDescription("Duration of user operations in milliseconds")
                .setUnit("ms")
                .build();
    }

    /**
     * Create a new user with manual tracing, metrics, and trace-correlated logging.
     *
     * @param request request containing name and email
     * @return created user response
     */
    @Transactional
    public UserResponse createUser(UserRequest request) {
        long startNanos = System.nanoTime();
        String status = "error";
        Span span = tracer.spanBuilder("create-user")
                .setAttribute("operation.name", "create-user")
                .startSpan();

        try (Scope scope = span.makeCurrent()) {
            logger.info("Operation started: operation=create trace_id={} span_id={}", traceId(), spanId());

            if (userRepository.existsByEmail(request.getEmail())) {
                throw new DuplicateEmailException("Email already exists: " + request.getEmail());
            }

            User user = new User();
            user.setName(request.getName());
            user.setEmail(request.getEmail());

            User saved = userRepository.save(user);
            if (saved.getId() != null) {
                span.setAttribute("user.id", saved.getId());
            }

            status = "success";
            span.setStatus(StatusCode.OK);
            logger.info("Operation succeeded: operation=create user.id={} trace_id={} span_id={}",
                    saved.getId(), traceId(), spanId());
            return toResponse(saved);
        } catch (RuntimeException ex) {
            span.recordException(ex);
            span.setStatus(StatusCode.ERROR, ex.getClass().getSimpleName());
            logger.error("Operation failed: operation=create error={} trace_id={} span_id={}",
                    ex.getClass().getSimpleName(), traceId(), spanId());
            throw ex;
        } finally {
            recordMetrics("create", status, startNanos);
            span.end();
        }
    }

    /**
     * Retrieve a user by id.
     * Uses automatic HTTP/server instrumentation only (no manual span).
     *
     * @param id user id
     * @return user response
     */
    @Transactional(readOnly = true)
    public UserResponse getUser(Long id) {
        long startNanos = System.nanoTime();
        String status = "error";
        logger.info("Operation started: operation=get user.id={} trace_id={} span_id={}",
                id, traceId(), spanId());

        try {
            User user = userRepository.findById(id)
                    .orElseThrow(() -> new UserNotFoundException("User not found with id: " + id));
            status = "success";
            logger.info("Operation succeeded: operation=get user.id={} trace_id={} span_id={}",
                    id, traceId(), spanId());
            return toResponse(user);
        } catch (RuntimeException ex) {
            logger.error("Operation failed: operation=get user.id={} error={} trace_id={} span_id={}",
                    id, ex.getMessage(), traceId(), spanId());
            throw ex;
        } finally {
            recordMetrics("get", status, startNanos);
        }
    }

    /**
     * Delete a user by id with manual service span nested under the automatic HTTP span.
     *
     * @param id user id
     */
    @Transactional
    public void deleteUser(Long id) {
        long startNanos = System.nanoTime();
        String status = "error";
        Span span = tracer.spanBuilder("delete-user")
                .setAttribute("operation.name", "delete-user")
                .startSpan();
        if (id != null) {
            span.setAttribute("user.id", id);
        }

        try (Scope scope = span.makeCurrent()) {
            logger.info("Operation started: operation=delete user.id={} trace_id={} span_id={}",
                    id, traceId(), spanId());

            User user = userRepository.findById(id)
                    .orElseThrow(() -> new UserNotFoundException("User not found with id: " + id));
            userRepository.delete(user);

            status = "success";
            span.setStatus(StatusCode.OK);
            logger.info("Operation succeeded: operation=delete user.id={} trace_id={} span_id={}",
                    id, traceId(), spanId());
        } catch (RuntimeException ex) {
            span.recordException(ex);
            span.setStatus(StatusCode.ERROR, ex.getMessage());
            logger.error("Operation failed: operation=delete user.id={} error={} trace_id={} span_id={}",
                    id, ex.getMessage(), traceId(), spanId());
            throw ex;
        } finally {
            recordMetrics("delete", status, startNanos);
            span.end();
        }
    }

    private void recordMetrics(String operation, String status, long startNanos) {
        Attributes attributes = Attributes.of(OPERATION_ATTR, operation, STATUS_ATTR, status);
        operationCount.add(1, attributes);
        double durationMs = (System.nanoTime() - startNanos) / 1_000_000.0;
        operationDuration.record(durationMs, attributes);
    }

    private String traceId() {
        SpanContext ctx = Span.current().getSpanContext();
        return ctx.isValid() ? ctx.getTraceId() : "none";
    }

    private String spanId() {
        SpanContext ctx = Span.current().getSpanContext();
        return ctx.isValid() ? ctx.getSpanId() : "none";
    }

    /**
     * Map entity to response DTO.
     */
    private UserResponse toResponse(User user) {
        return new UserResponse(user.getId(), user.getName(), user.getEmail());
    }
}
