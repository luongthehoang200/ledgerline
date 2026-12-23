package dev.ledgerline.idempotency;

import dev.ledgerline.Ids;
import dev.ledgerline.api.ApiException;
import dev.ledgerline.idempotency.IdempotencyStore.SavedRequest;
import dev.ledgerline.merchant.Merchants;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * Makes it safe to send the same POST twice. The first request with a given
 * Idempotency-Key runs; later ones get a copy of its response.
 */
@Component
class IdempotencyFilter extends OncePerRequestFilter {
    private static final int MAX_KEY_LENGTH = 255;

    private final IdempotencyStore store;
    private final Merchants merchants;
    private final HandlerExceptionResolver errors;

    IdempotencyFilter(IdempotencyStore store, Merchants merchants,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) {
        this.store = store;
        this.merchants = merchants;
        this.errors = errors;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getMethod().equals("POST")
                || !request.getRequestURI().startsWith("/v1/")
                || request.getHeader("Idempotency-Key") == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<String> merchantId = merchants.idForHeader(request.getHeader("Authorization"));
        if (merchantId.isEmpty()) {
            chain.doFilter(request, response); // ApiKeyInterceptor will answer 401
            return;
        }
        String key = request.getHeader("Idempotency-Key");
        if (key.isBlank() || key.length() > MAX_KEY_LENGTH) {
            fail(request, response, ApiException.badIdempotencyKey(MAX_KEY_LENGTH));
            return;
        }

        byte[] body = request.getInputStream().readAllBytes();
        String fingerprint = fingerprint(request, body);

        boolean mayRun = store.claim(Ids.next("req"), merchantId.get(), key, fingerprint)
                || store.takeOver(merchantId.get(), key, fingerprint);

        SavedRequest saved = store.find(merchantId.get(), key).orElse(null);
        if (saved == null) {
            fail(request, response, ApiException.stillRunning()); // it expired just now; a retry will work
        } else if (mayRun) {
            runAndSave(saved.id(), new RequestWithBody(request, body), response, chain);
        } else if (!saved.fingerprint().equals(fingerprint)) {
            fail(request, response, ApiException.keyReused());
        } else if (!saved.finished()) {
            fail(request, response, ApiException.stillRunning());
        } else {
            response.setStatus(saved.responseCode());
            response.setContentType("application/json");
            response.setHeader("Idempotency-Replayed", "true");
            response.getOutputStream().write(saved.responseBody().getBytes(StandardCharsets.UTF_8));
        }
    }

    /** If this throws, the key stays unfinished and a retry may take it over after a minute. */
    private void runAndSave(String id, HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        request.setAttribute("requestId", id);
        var recorded = new ContentCachingResponseWrapper(response);
        chain.doFilter(request, recorded);
        store.finish(id, recorded.getStatus(),
                new String(recorded.getContentAsByteArray(), StandardCharsets.UTF_8));
        recorded.copyBodyToResponse();
    }

    private void fail(HttpServletRequest request, HttpServletResponse response, ApiException error) {
        errors.resolveException(request, response, null, error);
    }

    private static String fingerprint(HttpServletRequest request, byte[] body) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update((request.getRequestURI() + "\n").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest(body));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
