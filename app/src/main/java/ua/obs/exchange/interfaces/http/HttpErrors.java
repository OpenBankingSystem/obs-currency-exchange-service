package ua.obs.exchange.interfaces.http;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import ua.obs.exchange.domain.ExchangeProblem;
import ua.obs.exchange.domain.Issue;

/** Every error is a stable code; validation errors also list the fields. */
@RestControllerAdvice
class HttpErrors {
    private static final Logger LOG = LoggerFactory.getLogger(HttpErrors.class);
    record ErrorResponse(String code, @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Issue> issues) { }

    static int status(ExchangeProblem.Kind kind) {
        return switch (kind) {
            case INVALID -> 400;
            case UNAUTHENTICATED -> 401;
            case FORBIDDEN -> 403;
            case NOT_FOUND -> 404;
            case CONFLICT -> 409;
            case UNPROCESSABLE -> 422;
            case UNAVAILABLE -> 503;
        };
    }

    @ExceptionHandler ResponseEntity<ErrorResponse> problem(ExchangeProblem problem) {
        return ResponseEntity.status(status(problem.kind())).body(new ErrorResponse(problem.code(), problem.issues()));
    }
    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class, ServletRequestBindingException.class})
    ResponseEntity<ErrorResponse> invalid(Exception error) { return answer(400, "INVALID_REQUEST"); }
    @ExceptionHandler ResponseEntity<ErrorResponse> method(HttpRequestMethodNotSupportedException error) { return answer(405, "METHOD_NOT_ALLOWED"); }
    @ExceptionHandler ResponseEntity<ErrorResponse> media(HttpMediaTypeNotSupportedException error) { return answer(415, "UNSUPPORTED_MEDIA_TYPE"); }
    @ExceptionHandler ResponseEntity<ErrorResponse> missing(NoResourceFoundException error) { return answer(404, "RESOURCE_NOT_FOUND"); }
    @ExceptionHandler({DataAccessException.class, CannotCreateTransactionException.class})
    ResponseEntity<ErrorResponse> store(Exception error) {
        LOG.error("Exchange store failed: {}", error.getClass().getName());
        return answer(503, "STORE_UNAVAILABLE");
    }
    @ExceptionHandler ResponseEntity<ErrorResponse> unexpected(Exception error) {
        LOG.error("Exchange request failed: {}", error.getClass().getName());
        return answer(500, "INTERNAL_ERROR");
    }
    private static ResponseEntity<ErrorResponse> answer(int status, String code) { return ResponseEntity.status(status).body(new ErrorResponse(code, List.of())); }
}
