package com.creatorhub.shared.exception;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.Errors;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
class RestExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(RestExceptionHandler.class);
    private static final URI ABOUT_BLANK = URI.create("about:blank");

    @ExceptionHandler(ApiProblem.class)
    ResponseEntity<ProblemDetail> apiProblem(ApiProblem exception) {
        ProblemDetail body = problem(exception.status(), exception.getMessage());
        body.setProperty("code", exception.code());
        var response = ResponseEntity.status(exception.status());
        if (exception.retryAfter() != null) {
            response.header(HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1, exception.retryAfter().toSeconds())));
        }
        return response.body(body);
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    ProblemDetail resourceNotFound(ResourceNotFoundException exception) {
        return problem(HttpStatus.NOT_FOUND, exception.getMessage());
    }

    @ExceptionHandler(ConflictException.class)
    ProblemDetail conflict(ConflictException exception) {
        return problem(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler(BusinessRuleViolationException.class)
    ProblemDetail businessRuleViolation(BusinessRuleViolationException exception) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, exception.getMessage());
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpectedFailure(Exception exception) throws Exception {
        if (exception instanceof AccessDeniedException || exception instanceof AuthenticationException) {
            throw exception;
        }
        return serverProblem(HttpStatus.INTERNAL_SERVER_ERROR, exception);
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException exception, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = validationProblem(violations(exception.getBindingResult()));
        return super.handleExceptionInternal(exception, problem, headers, status, request);
    }

    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(
            HandlerMethodValidationException exception, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        if (exception.isForReturnValue()) {
            return handleExceptionInternal(exception, null, headers, status, request);
        }
        List<Violation> violations = new ArrayList<>();
        for (ParameterValidationResult result : exception.getParameterValidationResults()) {
            if (result instanceof ParameterErrors errors) {
                violations.addAll(violations(errors));
            } else {
                String parameter = Objects.requireNonNullElse(result.getMethodParameter().getParameterName(), "request");
                violations.add(new Violation(parameter, "The value is invalid."));
            }
        }
        if (!exception.getCrossParameterValidationResults().isEmpty()) {
            violations.add(new Violation("request", "The values are invalid together."));
        }
        return super.handleExceptionInternal(exception, validationProblem(violations), headers, status, request);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception exception, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = status.is5xxServerError()
                ? serverProblem(status, exception)
                : problem(status, null);
        if (status.is4xxClientError()) {
            problem.setProperty("code", "invalid_request");
        }
        return super.handleExceptionInternal(exception, problem, headers, status, request);
    }

    private static ProblemDetail serverProblem(HttpStatusCode status, Exception exception) {
        UUID incident = UUID.randomUUID();
        LOG.atError()
                .addKeyValue("incident_id", incident)
                .addKeyValue("exception_type", exception.getClass().getName())
                .log("Request handling failed (incident_id={})", incident);
        ProblemDetail problem = problem(status, "The server could not complete the request.");
        problem.setProperty("code", "internal_error");
        problem.setInstance(URI.create("urn:uuid:" + incident));
        return problem;
    }

    private static ProblemDetail validationProblem(List<Violation> violations) {
        ProblemDetail problem = problem(HttpStatus.BAD_REQUEST, "Request validation failed.");
        problem.setProperty("errors", violations.stream().distinct().toList());
        problem.setProperty("code", "validation_failed");
        return problem;
    }

    private static ProblemDetail problem(HttpStatusCode status, String detail) {
        ProblemDetail problem = ProblemDetail.forStatus(status);
        problem.setType(ABOUT_BLANK);
        problem.setDetail(detail);
        return problem;
    }

    private static List<Violation> violations(Errors errors) {
        List<Violation> violations = new ArrayList<>();
        errors.getFieldErrors().forEach(error ->
                violations.add(new Violation(error.getField(), validationMessage(error.getCode()))));
        if (errors.hasGlobalErrors()) {
            violations.add(new Violation("request", "The values are invalid together."));
        }
        return violations;
    }

    private static String validationMessage(String code) {
        return switch (code) {
            case "NotBlank", "NotEmpty", "NotNull" -> "A value is required.";
            case "Size" -> "The value has an invalid length or size.";
            case "Email" -> "Enter a valid email address.";
            case "Pattern" -> "The value has an invalid format.";
            case "Min", "Max", "DecimalMin", "DecimalMax", "Positive", "PositiveOrZero", "Negative",
                 "NegativeOrZero" -> "The value is out of range.";
            case null, default -> "The value is invalid.";
        };
    }

    private record Violation(String field, String message) {}
}
