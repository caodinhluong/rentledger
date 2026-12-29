package dev.rentledger.web;

import dev.rentledger.security.OrganizationGuard;
import dev.rentledger.security.TooManyAttemptsException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.sql.SQLException;
import java.util.Map;
import java.util.stream.Collectors;

/** Every error of a controller as {"error": "..."}. What is not listed here stays a 500 without details. */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }

    @ExceptionHandler
    public ResponseEntity<?> invalidFields(MethodArgumentNotValidException e) {
        return error(HttpStatus.BAD_REQUEST, e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + " " + f.getDefaultMessage())
                .sorted()
                .collect(Collectors.joining("; ")));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<?> unreadable(Exception e) {
        return error(HttpStatus.BAD_REQUEST, "The request is not valid JSON, or a value has the wrong type");
    }

    /** Also for what belongs to another landlord. */
    @ExceptionHandler
    public ResponseEntity<?> notFound(OrganizationGuard.NotFoundException e) {
        return error(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler
    public ResponseEntity<?> badInput(IllegalArgumentException e) {
        return error(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler
    public ResponseEntity<?> wrongState(IllegalStateException e) {
        return error(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler
    public ResponseEntity<?> notSignedIn(SecurityException e) {
        return error(HttpStatus.UNAUTHORIZED, e.getMessage());
    }

    @ExceptionHandler
    public ResponseEntity<?> tooMany(TooManyAttemptsException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(e.getRetryAfterSeconds()))
                .body(Map.of("error", e.getMessage()));
    }

    /** Two requests at once: the unique constraints of the database decided. */
    @ExceptionHandler
    public ResponseEntity<?> alreadyThere(DataIntegrityViolationException e) {
        if (e.getMostSpecificCause() instanceof SQLException sql && "22021".equals(sql.getSQLState())) {
            return error(HttpStatus.BAD_REQUEST, "The text contains a character that cannot be stored");
        }
        log.warn("Refused by the database: {}", e.getMostSpecificCause().getMessage());
        return error(HttpStatus.CONFLICT, "This conflicts with existing data. Please reload and check");
    }

    /** Nothing was saved. A 5xx makes the sender of a bank webhook try again. */
    @ExceptionHandler
    public ResponseEntity<?> tryAgain(ConcurrencyFailureException e) {
        log.warn("Gave way to another transaction: {}", e.getMostSpecificCause().getMessage());
        return error(HttpStatus.SERVICE_UNAVAILABLE, "Somebody else changed this at the same moment. Please try again");
    }
}
