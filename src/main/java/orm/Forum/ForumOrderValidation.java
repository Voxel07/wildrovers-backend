package orm.Forum;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import orm.Forum.ForumOrderDtos.ItemRequest;
import orm.Forum.ForumOrderDtos.OrderRequest;

/** Checks and normalisation of collective order requests. */
public final class ForumOrderValidation {
    private ForumOrderValidation() { }

    public static final int MAX_ITEMS = 50;
    static final int TITLE_MAX = 200;
    static final int DESCRIPTION_MAX = 1000;
    static final int ITEM_NAME_MAX = 200;
    static final BigDecimal PRICE_MAX = new BigDecimal("100000");

    /**
     * Checks and normalises a create or update request in place: trimmed texts, blank optional
     * texts become null, prices get two decimals.
     *
     * @return an error message for the client, or null if the request is valid
     */
    static String validate(OrderRequest req) {
        if (req == null) return "Keine Daten übermittelt.";
        req.title = clean(req.title);
        if (req.title == null) return "Bitte einen Titel angeben.";
        if (req.title.length() > TITLE_MAX) return "Der Titel darf höchstens " + TITLE_MAX + " Zeichen lang sein.";
        req.description = clean(req.description);
        if (req.description != null && req.description.length() > DESCRIPTION_MAX) {
            return "Die Beschreibung darf höchstens " + DESCRIPTION_MAX + " Zeichen lang sein.";
        }
        req.link = req.link == null || req.link.isBlank() ? null : req.link.trim();
        if (req.link != null) {
            String linkError = ForumPollOrm.linkError(req.link);
            if (linkError != null) return linkError;
        }
        if (req.items == null || req.items.isEmpty()) return "Bitte mindestens einen Artikel angeben.";
        if (req.items.size() > MAX_ITEMS) return "Eine Sammelbestellung darf höchstens " + MAX_ITEMS + " Artikel haben.";
        return validateItems(req.items);
    }

    /** Checks and normalises items in place (see {@link #validate}); null if they are valid. */
    static String validateItems(List<ItemRequest> items) {
        Set<Long> ids = new HashSet<>();
        for (ItemRequest item : items) {
            if (item == null) return "Ungültiger Artikel";
            if (item.id != null && !ids.add(item.id)) return "Ungültiger Artikel";
            item.name = clean(item.name);
            if (item.name == null) return "Jeder Artikel braucht einen Namen.";
            if (item.name.length() > ITEM_NAME_MAX) {
                return "Ein Artikelname darf höchstens " + ITEM_NAME_MAX + " Zeichen lang sein.";
            }
            if (item.price != null) {
                if (item.price.signum() < 0 || item.price.compareTo(PRICE_MAX) > 0) {
                    return "Der Preis muss zwischen 0 und " + PRICE_MAX.toPlainString() + " € liegen.";
                }
                if (item.price.stripTrailingZeros().scale() > 2) return "Preise haben höchstens zwei Nachkommastellen.";
                item.price = item.price.setScale(2, RoundingMode.UNNECESSARY);
            }
            item.link = item.link == null || item.link.isBlank() ? null : item.link.trim();
            if (item.link != null) {
                String linkError = ForumPollOrm.linkError(item.link);
                if (linkError != null) return linkError;
            }
        }
        return null;
    }

    /**
     * Plain text like every other non-HTML field (see {@link tools.HtmlSanitizer#plainText}): tags
     * stripped, control characters removed (line breaks stay), trimmed; null when blank.
     */
    private static String clean(String text) {
        if (text == null) return null;
        String cleaned = tools.HtmlSanitizer.plainText(text.replaceAll("[\\p{Cntrl}&&[^\\r\\n\\t]]", ""));
        if (cleaned == null) return null;
        cleaned = cleaned.strip();
        return cleaned.isEmpty() ? null : cleaned;
    }
}
