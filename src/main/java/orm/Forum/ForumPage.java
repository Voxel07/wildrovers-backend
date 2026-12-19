package orm.Forum;

import java.util.List;

import jakarta.persistence.Query;

/**
 * One page of a forum list plus the total number of matching rows. Visibility is part of the
 * query, so the total and the page only contain rows the reader may see.
 */
public record ForumPage<T>(List<T> items, long total) {

    public static final int DEFAULT_SIZE = 50;
    public static final int MAX_SIZE = 200;
    /** Response header with the total row count of a paged list. */
    public static final String TOTAL_HEADER = "X-Total-Count";

    /** Pages beyond this are clamped; a list that far out is empty anyway, and the offset must not overflow. */
    public static final int MAX_PAGE = 100_000;

    public static int firstResult(Integer page, Integer size) {
        int clamped = Math.min(MAX_PAGE, Math.max(0, page == null ? 0 : page));
        // At most 100000 * 200, well inside int; multiplyExact would only ever trip if the limits grow.
        return (int) Math.min(Integer.MAX_VALUE, (long) clamped * pageSize(size));
    }

    public static int pageSize(Integer size) {
        if (size == null || size <= 0) return DEFAULT_SIZE;
        return Math.min(size, MAX_SIZE);
    }

    /**
     * The page plus its total, running {@code count} only when the page cannot tell: a page that
     * is not full and not past the end is the last one, so the total is its offset plus its size.
     * Most lists fit on their first page, which saves a COUNT query per request.
     */
    public static <T> ForumPage<T> of(List<T> items, Integer page, Integer size, java.util.function.LongSupplier count) {
        int first = firstResult(page, size);
        if (items.size() < pageSize(size) && (!items.isEmpty() || first == 0)) {
            return new ForumPage<>(items, (long) first + items.size());
        }
        return new ForumPage<>(items, count.getAsLong());
    }

    /**
     * JPQL condition that keeps rows whose category the reader may see. Rows without a category
     * and categories without a visibility count as public, as in the per-item checks.
     */
    static String visibilityClause(String categoryAlias, List<String> visibleRoles) {
        if (visibleRoles.isEmpty()) return "(" + categoryAlias + " IS NULL)";
        return "(" + categoryAlias + " IS NULL OR " + categoryAlias + ".visibility IS NULL OR "
                + categoryAlias + ".visibility = '' OR " + categoryAlias + ".visibility IN :visibleRoles)";
    }

    static void bindVisibility(Query query, List<String> visibleRoles) {
        if (!visibleRoles.isEmpty()) query.setParameter("visibleRoles", visibleRoles);
    }
}
