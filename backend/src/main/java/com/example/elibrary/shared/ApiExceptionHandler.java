package com.example.elibrary.shared;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.Nullable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Every error the API returns is an RFC 9457 problem detail with a stable {@code code} and a {@code requestId}.
 *
 * <ul>
 * <li>Business errors ({@link ApiException}) carry their own code.</li>
 * <li>Spring MVC's own errors (bad JSON, bad types, validation, unknown route, wrong method) come from the base class,
 * so they keep their own 4xx status; this only adds the code, and for validation the failing fields.</li>
 * <li>Anything else is a bug or an outage. It is logged in full with the request id, and the client gets a generic 500
 * that says nothing about the cause.</li>
 * </ul>
 */
@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler
    ProblemDetail handle(ApiException exception) {
        return decorate(ProblemDetail.forStatusAndDetail(exception.code().status(), exception.getMessage()),
                exception.code());
    }

    /**
     * The last resort. More specific handlers (this class's and the base class's) win, so this sees only what nothing
     * else claims. Security's own exceptions are passed on to the security filters, which answer 401 and 403.
     */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnexpected(Exception exception, HttpServletRequest request) throws Exception {
        if (exception instanceof AccessDeniedException || exception instanceof AuthenticationException) {
            throw exception;
        }
        log.atError().addKeyValue("requestId", RequestIdFilter.current()).addKeyValue("method", request.getMethod())
                .addKeyValue("path", request.getRequestURI()).setCause(exception).log("Unexpected server error");
        ErrorCode code = ErrorCode.INTERNAL_ERROR;
        return ResponseEntity.status(code.status())
                .body(decorate(ProblemDetail.forStatusAndDetail(code.status(), code.message()), code));
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        ex.getBindingResult().getFieldErrors().forEach(error -> errors.add(fieldError(error)));
        ex.getBindingResult().getGlobalErrors().forEach(error -> errors.add(error(error.getObjectName(), error.getDefaultMessage())));
        return validationFailed(ex, errors, headers, status, request);
    }

    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(HandlerMethodValidationException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        ex.getParameterValidationResults().forEach(result -> {
            if (result instanceof ParameterErrors parameterErrors) {
                parameterErrors.getFieldErrors().forEach(error -> errors.add(fieldError(error)));
            } else {
                String name = result.getMethodParameter().getParameterName();
                result.getResolvableErrors().forEach(error -> errors.add(error(name, error.getDefaultMessage())));
            }
        });
        return validationFailed(ex, errors, headers, status, request);
    }

    @Override
    protected ResponseEntity<Object> handleTypeMismatch(TypeMismatchException ex, HttpHeaders headers, HttpStatusCode status,
            WebRequest request) {
        ProblemDetail problem = createProblemDetail(ex, status, "The request has an invalid value", null, null, request);
        problem.setProperty("errors", List.of(error(ex.getPropertyName(), "has an invalid value")));
        return handleExceptionInternal(ex, problem, headers, status, request);
    }

    /** The single place every Spring MVC error passes through: add the code and the request id. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, @Nullable Object body, HttpHeaders headers,
            HttpStatusCode statusCode, WebRequest request) {
        if (body == null && ex instanceof org.springframework.web.ErrorResponse errorResponse) {
            body = errorResponse.getBody();
        }
        if (body instanceof ProblemDetail problem) {
            decorate(problem, statusCode.is4xxClientError() ? ErrorCode.INVALID_REQUEST : ErrorCode.INTERNAL_ERROR);
        }
        return super.handleExceptionInternal(ex, body, headers, statusCode, request);
    }

    private ResponseEntity<Object> validationFailed(Exception ex, List<Map<String, String>> errors, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED.message());
        decorate(problem, ErrorCode.VALIDATION_FAILED);
        problem.setProperty("errors", errors);
        return handleExceptionInternal(ex, problem, headers, status, request);
    }

    /** Sets the code unless one is already set, and the request id. */
    private static ProblemDetail decorate(ProblemDetail problem, ErrorCode defaultCode) {
        Map<String, Object> properties = problem.getProperties();
        if (properties == null || !properties.containsKey("code")) {
            problem.setProperty("code", defaultCode.name());
        }
        problem.setProperty("requestId", RequestIdFilter.current());
        return problem;
    }

    private static Map<String, String> fieldError(FieldError error) {
        return error(error.getField(), error.getDefaultMessage());
    }

    private static Map<String, String> error(@Nullable String field, @Nullable String message) {
        Map<String, String> error = new LinkedHashMap<>();
        error.put("field", field == null ? "" : field);
        error.put("message", message == null ? "is invalid" : message);
        return error;
    }
}
