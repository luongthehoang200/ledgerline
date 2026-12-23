package dev.ledgerline.api;

import java.util.stream.Collectors;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Turns exceptions into {"error": {"code": ..., "message": ...}}. */
@RestControllerAdvice
class ApiErrors {
    record Body(Detail error) {}

    record Detail(String code, String message) {}

    @ExceptionHandler
    ResponseEntity<Body> handle(ApiException e) {
        return ResponseEntity.status(e.status).body(new Body(new Detail(e.code, e.getMessage())));
    }

    @ExceptionHandler
    ResponseEntity<Body> handle(MethodArgumentNotValidException e) {
        String message = e.getFieldErrors().stream()
                .map(error -> error.getField() + " " + error.getDefaultMessage())
                .sorted().collect(Collectors.joining("; "));
        return ResponseEntity.badRequest().body(new Body(new Detail("invalid_request", message)));
    }

    @ExceptionHandler
    ResponseEntity<Body> handle(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest()
                .body(new Body(new Detail("invalid_request", "The body is missing or is not valid JSON.")));
    }
}
