package com.documind.common.exception;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Turns every exception raised <b>inside Spring MVC</b> (controllers, services, request binding and validation)
 * into a {@code ProblemDetail} built by {@link ProblemDetailFactory}.
 *
 * <p>Extending {@link ResponseEntityExceptionHandler} gives us Spring's handling of ~15 standard MVC errors
 * (unreadable JSON, wrong HTTP method, unsupported media type, unknown route...). We only replace the body so
 * it carries our extra fields and our own user-safe detail text.
 *
 * <p>Errors raised in servlet filters (for example in the JWT filter) never reach this class; they are handled
 * by the Spring Security 401/403 handlers or by {@code ProblemDetailErrorController}.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final ProblemDetailFactory problems;

    public GlobalExceptionHandler(ProblemDetailFactory problems) {
        this.problems = problems;
    }

    /** Expected business errors: status and code come from the exception. */
    @ExceptionHandler(ApiException.class)
    ResponseEntity<ProblemDetail> handleApiException(ApiException ex, HttpServletRequest request) {
        ErrorCode code = ex.errorCode();
        ProblemDetail body = problems.create(request, code, code.status(), ex.getMessage(), ex.fieldErrors(),
                ex.properties());
        return problemResponse(code.status(), new HttpHeaders(), body);
    }

    /**
     * Last resort: anything unexpected becomes a generic {@code 500}. The exception (with stack trace) is logged
     * on the server together with the {@code traceId}; the client only sees the generic text and the ID.
     *
     * <p>Spring Security exceptions are re-thrown, so Spring Security can still turn them into 401/403.
     */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnexpected(Exception ex, HttpServletRequest request) throws Exception {
        if (ex instanceof AccessDeniedException || ex instanceof AuthenticationException) {
            throw ex;
        }
        log.error("Unhandled exception for {} {}", request.getMethod(), request.getRequestURI(), ex);
        ProblemDetail body = problems.create(request, ErrorCode.INTERNAL_ERROR);
        return problemResponse(ErrorCode.INTERNAL_ERROR.status(), new HttpHeaders(), body);
    }

    /** {@code @Valid @RequestBody} failed: one {@code fieldErrors} entry per failed rule. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<InvalidField> fieldErrors = new ArrayList<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            fieldErrors.add(new InvalidField(error.getField(), error.getDefaultMessage()));
        }
        for (ObjectError error : ex.getBindingResult().getGlobalErrors()) {
            fieldErrors.add(new InvalidField(error.getObjectName(), error.getDefaultMessage()));
        }
        return validationFailed(fieldErrors, headers, request);
    }

    /** Method-level validation (constraints on controller method parameters) failed. */
    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(HandlerMethodValidationException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<InvalidField> fieldErrors = new ArrayList<>();
        ex.getParameterValidationResults().forEach(result -> {
            String parameter = result.getMethodParameter().getParameterName();
            for (MessageSourceResolvable error : result.getResolvableErrors()) {
                fieldErrors.add(new InvalidField(parameter, error.getDefaultMessage()));
            }
        });
        return validationFailed(fieldErrors, headers, request);
    }

    /** Multipart upload exceeded the configured servlet size limit: return a user-safe {@code 413 FILE_TOO_LARGE}. */
    @Override
    protected ResponseEntity<Object> handleMaxUploadSizeExceededException(MaxUploadSizeExceededException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ErrorCode code = ErrorCode.FILE_TOO_LARGE;
        ProblemDetail body = problems.create(servletRequest(request), code);
        return ResponseEntity.status(code.status()).headers(headers).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    /**
     * Every other standard MVC error ends here. We keep Spring's status and headers (e.g. {@code Allow} for 405)
     * but replace the body with our own, so no framework-generated text reaches the client.
     */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
            HttpStatusCode statusCode, WebRequest request) {
        HttpServletRequest servletRequest = servletRequest(request);
        ErrorCode code = ErrorCode.forHttpStatus(statusCode.value());
        HttpStatusCode status = statusCode;
        if (code == ErrorCode.INTERNAL_ERROR && statusCode.is4xxClientError()) {
            code = ErrorCode.MALFORMED_REQUEST;          // a client error without a specific code of its own
        }
        if (code == ErrorCode.INTERNAL_ERROR) {
            log.error("Request failed with status {} for {} {}", statusCode.value(), servletRequest.getMethod(),
                    servletRequest.getRequestURI(), ex);
            status = ErrorCode.INTERNAL_ERROR.status();
        }
        ProblemDetail problem = problems.create(servletRequest, code, status, code.defaultDetail(), List.of());
        return ResponseEntity.status(status).headers(headers).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    private ResponseEntity<Object> validationFailed(List<InvalidField> fieldErrors, HttpHeaders headers,
            WebRequest request) {
        ErrorCode code = ErrorCode.VALIDATION_FAILED;
        ProblemDetail body = problems.create(servletRequest(request), code, code.status(), code.defaultDetail(),
                fieldErrors);
        return ResponseEntity.status(code.status()).headers(headers).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    private static ResponseEntity<ProblemDetail> problemResponse(HttpStatusCode status, HttpHeaders headers,
            ProblemDetail body) {
        return ResponseEntity.status(status).headers(headers).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }

    private static HttpServletRequest servletRequest(WebRequest request) {
        return ((NativeWebRequest) request).getNativeRequest(HttpServletRequest.class);
    }
}
