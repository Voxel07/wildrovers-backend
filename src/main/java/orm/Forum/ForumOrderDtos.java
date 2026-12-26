package orm.Forum;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import io.quarkus.runtime.annotations.RegisterForReflection;

/** Request bodies and views of collective orders (see {@link ForumOrderOrm}). */
public final class ForumOrderDtos {
    private ForumOrderDtos() { }

    /** One item of a create or update request; items with an id keep their entries. */
    @RegisterForReflection
    public static class ItemRequest {
        public Long id;
        public String name;
        public BigDecimal price;
        /** Optional http(s) link to the item. */
        public String link;
    }

    /** Body of POST /forum/order/create and /forum/order/update. */
    @RegisterForReflection
    public static class OrderRequest {
        public String title;
        public String description;
        public String link;
        public LocalDate closingDate;
        /** Members from Frischling up may add items; null keeps the current setting (false on create). */
        public Boolean allowMemberItems;
        public List<ItemRequest> items;
        /** Update only: items to delete with their entries. Items neither here nor in {@code items} stay. */
        public List<Long> removedItemIds;
    }

    /** Body of POST /forum/order/items: items appended to an existing order. */
    @RegisterForReflection
    public static class AddItemsRequest {
        public List<ItemRequest> items;
    }

    /** Body of PUT /forum/order/entry. Without userId the entry is the caller's own. */
    @RegisterForReflection
    public static class EntryRequest {
        public Long itemId;
        public Integer quantity;
        public Long userId;
    }

    /**
     * Body of PUT /forum/order/paid: marks all entries of one member. {@code seen} lists the entries
     * the organizer had on screen; marking them as paid is refused (409) when they changed since.
     */
    @RegisterForReflection
    public static class PaidRequest {
        public Long userId;
        public Boolean paid;
        public List<SeenEntry> seen;
    }

    /** One entry as the organizer saw it: quantity and price per piece (null without a price). */
    @RegisterForReflection
    public static class SeenEntry {
        public Long itemId;
        public Integer quantity;
        public BigDecimal price;
    }

    /**
     * Body of PUT /forum/order/ordered: marks items as ordered at the shop (ordered true) or not.
     * orderedOn defaults to today; trackingLink is an optional http(s) link to the shipment.
     */
    @RegisterForReflection
    public static class OrderedRequest {
        public List<Long> itemIds;
        public Boolean ordered;
        public LocalDate orderedOn;
        public String trackingLink;
    }

    /** Body of PUT /forum/order/delivered: marks ordered items as delivered (deliveredOn defaults to today) or not. */
    @RegisterForReflection
    public static class DeliveredRequest {
        public List<Long> itemIds;
        public Boolean delivered;
        public LocalDate deliveredOn;
    }

    /** Body of PUT /forum/order/handout: hands out (or takes back) the delivered entries of one member. */
    @RegisterForReflection
    public static class HandoutRequest {
        public Long userId;
        public Boolean handedOut;
    }

    /** Body of PUT /forum/order/received: the caller confirms (or takes back) receipt of their delivered entries. */
    @RegisterForReflection
    public static class ReceivedRequest {
        public Boolean received;
    }

    /** handedOut: the organizer handed the item out to the member; received: the member confirmed it. */
    @RegisterForReflection
    public record EntryView(Long id, Long userId, String userName, int quantity, boolean paid, boolean handedOut,
            boolean received) { }

    /**
     * addedById/addedByName: the member who added the item to the open order; null for the organizer's items.
     * orderedOn: day the organizer ordered it at the shop, null while not ordered; trackingLink: shipment link;
     * deliveredOn: day it arrived with the organizer, null while not delivered.
     */
    @RegisterForReflection
    public record ItemView(Long id, String name, BigDecimal price, String link, int quantity, Long addedById,
            String addedByName, LocalDate orderedOn, String trackingLink, LocalDate deliveredOn,
            List<EntryView> entries) { }

    /** An order as the viewer sees it; the overview (totals per item and member) is built from the items. */
    @RegisterForReflection
    public record OrderView(Long id, Long postId, String title, String description, String link,
            LocalDate closingDate, boolean closed, Long closedAt, Long creatorId, String creatorName,
            boolean canManage, boolean canJoin, boolean allowMemberItems, boolean canAddItems,
            List<ItemView> items) { }
}
