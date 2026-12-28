package dev.ledgerline.api;

import java.util.List;
import java.util.function.Function;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * Splits long lists into pages. A page starts after a given item instead of at
 * a page number, so new payments arriving meanwhile cannot shift or repeat items.
 */
final class Page {
    static final String DEFAULT_LIMIT = "50";
    static final int MAX_LIMIT = 100;

    private Page() {}

    /** Links to the next page in the Link header, unless this page is not full. */
    static <T> ResponseEntity<List<T>> of(List<T> items, int limit, Function<T, String> id) {
        // Counts ids because one event has a line for each endpoint.
        if (items.stream().map(id).distinct().count() < limit) {
            return ResponseEntity.ok(items);
        }
        String next = ServletUriComponentsBuilder.fromCurrentRequest()
                .replaceQueryParam("starting_after", id.apply(items.getLast())).toUriString();
        return ResponseEntity.ok().header(HttpHeaders.LINK, "<" + next + ">; rel=\"next\"").body(items);
    }
}
