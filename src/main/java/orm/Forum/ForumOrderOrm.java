package orm.Forum;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import io.opentelemetry.instrumentation.annotations.WithSpan;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import model.User;
import model.Forum.ForumPost;
import model.Forum.Orders.CollectiveOrder;
import model.Forum.Orders.OrderEntry;
import model.Forum.Orders.OrderItem;
import model.Users.Roles;
import tools.Telemetry;

/**
 * Collective orders (Sammelbestellungen) in forum posts. Everyone who can read the post signs up
 * for items with a quantity while the order is open. The organizer (creator of the order or of the
 * post) and moderators edit the order, close it, change any entry and mark who has paid. When the
 * organizer allows it, members from Frischling up add items to an open order as well. The organizer
 * marks items as ordered at the shop, with the day and an optional tracking link; members can then
 * no longer change their entries for those items. Later the organizer marks items as delivered and
 * hands them out per member; members confirm themselves what they received once it is delivered.
 */
@ApplicationScoped
public class ForumOrderOrm {

    public static final int MAX_ITEMS = 50;
    public static final int MAX_QUANTITY = 99;
    static final int TITLE_MAX = 200;
    static final int DESCRIPTION_MAX = 1000;
    static final int ITEM_NAME_MAX = 200;
    static final BigDecimal PRICE_MAX = new BigDecimal("100000");

    @Inject
    EntityManager em;

    @Inject
    ForumPostOrm forumPostOrm;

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

    // ── Reads ──────────────────────────────────────────────────────────────

    /** The orders of a post, oldest first; 404 when the post is missing or hidden from the viewer. */
    @WithSpan
    public List<OrderView> forPost(Long postId, User viewer) {
        Telemetry.attrs("forum.post.id", postId, "user.id", viewer.getId());
        // Only the audience is needed here, not the post with its text and author.
        ForumPostOrm.NotificationInfo info = forumPostOrm.notificationInfo(postId);
        if (info == null || !Roles.hasRequiredRole(viewer.getRole(), info.requiredRole())) {
            throw error(404, "Post nicht gefunden");
        }
        List<CollectiveOrder> orders = em.createQuery(
                "SELECT o FROM CollectiveOrder o WHERE o.post.id = :postId ORDER BY o.id", CollectiveOrder.class)
                .setParameter("postId", postId).getResultList();
        return views(orders, viewer);
    }

    private List<OrderView> views(List<CollectiveOrder> orders, User viewer) {
        if (orders.isEmpty()) return List.of();
        List<Long> orderIds = orders.stream().map(CollectiveOrder::getId).toList();

        Map<Long, List<OrderItem>> itemsByOrder = new HashMap<>();
        for (OrderItem item : em.createQuery(
                "SELECT i FROM OrderItem i WHERE i.collectiveOrder.id IN :ids ORDER BY i.position, i.id", OrderItem.class)
                .setParameter("ids", orderIds).getResultList()) {
            itemsByOrder.computeIfAbsent(item.getCollectiveOrder().getId(), _ -> new ArrayList<>()).add(item);
        }

        // Entries without loading whole users: id, item, user id, user name, quantity, paid, handed out, received.
        Map<Long, List<EntryView>> entriesByItem = new HashMap<>();
        for (Object[] row : em.createQuery(
                "SELECT e.id, e.item.id, u.id, u.userName, e.quantity, e.paid, e.handedOutAt, e.receivedAt "
                        + "FROM OrderEntry e JOIN e.user u "
                        + "WHERE e.collectiveOrder.id IN :ids ORDER BY LOWER(u.userName), e.id", Object[].class)
                .setParameter("ids", orderIds).getResultList()) {
            entriesByItem.computeIfAbsent((Long) row[1], _ -> new ArrayList<>()).add(new EntryView(
                    (Long) row[0], (Long) row[2], (String) row[3], (Integer) row[4], Boolean.TRUE.equals(row[5]),
                    row[6] != null, row[7] != null));
        }

        // Names of the organizers and of members who added items.
        Set<Long> creatorIds = new HashSet<>();
        for (CollectiveOrder order : orders) if (order.getCreatorId() != null) creatorIds.add(order.getCreatorId());
        for (List<OrderItem> items : itemsByOrder.values()) {
            for (OrderItem item : items) if (item.getAddedBy() != null) creatorIds.add(item.getAddedBy());
        }
        Map<Long, String> creatorNames = new HashMap<>();
        if (!creatorIds.isEmpty()) {
            for (Object[] row : em.createQuery("SELECT u.id, u.userName FROM User u WHERE u.id IN :ids", Object[].class)
                    .setParameter("ids", creatorIds).getResultList()) {
                creatorNames.put((Long) row[0], (String) row[1]);
            }
        }

        List<OrderView> result = new ArrayList<>();
        for (CollectiveOrder order : orders) {
            List<ItemView> items = new ArrayList<>();
            for (OrderItem item : itemsByOrder.getOrDefault(order.getId(), List.of())) {
                List<EntryView> entries = entriesByItem.getOrDefault(item.getId(), List.of());
                int quantity = entries.stream().mapToInt(EntryView::quantity).sum();
                items.add(new ItemView(item.getId(), item.getName(), item.getPrice(), item.getLink(), quantity,
                        item.getAddedBy(), creatorNames.get(item.getAddedBy()), item.getOrderedOn(),
                        item.getTrackingLink(), item.getDeliveredOn(), entries));
            }
            boolean closed = order.isClosed();
            result.add(new OrderView(order.getId(), order.getPost().getId(), order.getTitle(),
                    order.getDescription(), order.getLink(), order.getClosingDate(), closed, order.getClosedAt(),
                    order.getCreatorId(), creatorNames.get(order.getCreatorId()), canManage(order, viewer),
                    !closed, order.isAllowMemberItems(), canAddItems(order, viewer), items));
        }
        return result;
    }

    private OrderView view(CollectiveOrder order, User viewer) {
        em.flush();
        return views(List.of(order), viewer).getFirst();
    }

    // ── Organizer actions ──────────────────────────────────────────────────

    /** Creates an order in a post: the creator of the post or a moderator. */
    @Transactional
    @WithSpan
    public OrderView create(Long postId, OrderRequest req, User user) {
        Telemetry.attrs("forum.post.id", postId, "user.id", user.getId());
        ForumPost post = postId == null ? null : em.find(ForumPost.class, postId);
        if (post == null || !canView(post, user.getRole())) {
            throw error(404, "Post nicht gefunden");
        }
        if (!isPostCreator(post, user.getId()) && !Roles.isModerator(user.getRole())) {
            throw error(403, "Nur der Ersteller des Beitrags kann eine Sammelbestellung anlegen.");
        }
        String validationError = validate(req);
        if (validationError != null) throw error(400, validationError);
        if (req.closingDate != null && req.closingDate.isBefore(CollectiveOrder.today())) {
            throw error(400, "Der Bestellschluss liegt in der Vergangenheit.");
        }

        CollectiveOrder order = new CollectiveOrder();
        order.setPost(post);
        order.setCreatorId(user.getId());
        order.setCreatedAt(System.currentTimeMillis());
        order.setAllowMemberItems(Boolean.TRUE.equals(req.allowMemberItems));
        applyFields(order, req);
        int position = 0;
        for (ItemRequest incoming : req.items) {
            order.getItems().add(newItem(order, incoming, position++));
        }
        em.persist(order);
        return view(order, user);
    }

    /**
     * Changes title, description, link, deadline and items. Items with an id are renamed or
     * repriced and keep their entries; a new price resets their payment marks. Only the items in
     * {@code removedItemIds} are deleted, with their entries. Items the request does not mention
     * (e.g. added by a member while the organizer was editing) stay at the end of the list.
     */
    @Transactional
    @WithSpan
    public OrderView update(Long orderId, OrderRequest req, User user) {
        CollectiveOrder order = lockManaged(orderId, user);
        String validationError = validate(req);
        if (validationError != null) throw error(400, validationError);
        if (!Objects.equals(req.closingDate, order.getClosingDate()) && req.closingDate != null
                && req.closingDate.isBefore(CollectiveOrder.today())) {
            throw error(400, "Der Bestellschluss liegt in der Vergangenheit.");
        }
        Map<Long, OrderItem> existing = new LinkedHashMap<>();
        for (OrderItem item : order.getItems()) existing.put(item.getId(), item);
        for (ItemRequest incoming : req.items) {
            if (incoming.id != null && !existing.containsKey(incoming.id)) {
                throw error(400, "Ungültiger Artikel");
            }
        }

        Set<Long> sent = new HashSet<>();
        for (ItemRequest incoming : req.items) if (incoming.id != null) sent.add(incoming.id);
        // Ids that are gone already are ignored: someone else removed the item first.
        Set<Long> removed = new HashSet<>(req.removedItemIds == null ? List.of() : req.removedItemIds);
        removed.retainAll(existing.keySet());
        if (removed.stream().anyMatch(sent::contains)) throw error(400, "Ungültiger Artikel");
        List<OrderItem> unmentioned = existing.values().stream()
                .filter(item -> !sent.contains(item.getId()) && !removed.contains(item.getId())).toList();
        if (req.items.size() + unmentioned.size() > MAX_ITEMS) {
            throw error(400, "Eine Sammelbestellung darf höchstens " + MAX_ITEMS + " Artikel haben.");
        }

        applyFields(order, req);
        List<Long> repriced = new ArrayList<>();
        List<OrderItem> ordered = new ArrayList<>();
        int position = 0;
        for (ItemRequest incoming : req.items) {
            if (incoming.id != null) {
                OrderItem item = existing.get(incoming.id);
                if (!samePrice(item.getPrice(), incoming.price)) repriced.add(item.getId());
                item.setName(incoming.name);
                item.setPrice(incoming.price);
                item.setLink(incoming.link);
                item.setPosition(position++);
                ordered.add(item);
            } else {
                ordered.add(newItem(order, incoming, position++));
            }
        }
        for (OrderItem item : unmentioned) {
            item.setPosition(position++);
            ordered.add(item);
        }
        if (!repriced.isEmpty()) {
            em.createStatement("UPDATE OrderEntry e SET e.paid = false, e.paidAt = NULL WHERE e.item.id IN :ids AND e.paid = true")
                    .setParameter("ids", repriced).execute();
        }
        if (!removed.isEmpty()) {
            em.createStatement("DELETE FROM OrderEntry e WHERE e.item.id IN :ids")
                    .setParameter("ids", removed).execute();
        }
        // orphanRemoval deletes the items that are no longer in the list.
        order.getItems().clear();
        order.getItems().addAll(ordered);
        return view(order, user);
    }

    /** Deletes the order with its items and entries. */
    @Transactional
    @WithSpan
    public void delete(Long orderId, User user) {
        CollectiveOrder order = lockManaged(orderId, user);
        em.createStatement("DELETE FROM OrderEntry e WHERE e.collectiveOrder.id = :id")
                .setParameter("id", order.getId()).execute();
        em.remove(order);
    }

    /** Closes the order: members can no longer sign up or change their entries. */
    @Transactional
    @WithSpan
    public OrderView close(Long orderId, User user) {
        CollectiveOrder order = lockManaged(orderId, user);
        if (order.getClosedAt() == null) order.setClosedAt(System.currentTimeMillis());
        return view(order, user);
    }

    /** Opens a closed order again; a deadline that has passed is removed. */
    @Transactional
    @WithSpan
    public OrderView reopen(Long orderId, User user) {
        CollectiveOrder order = lockManaged(orderId, user);
        order.setClosedAt(null);
        if (order.getClosingDate() != null && order.getClosingDate().isBefore(CollectiveOrder.today())) {
            order.setClosingDate(null);
        }
        return view(order, user);
    }

    /** Marks all entries of one member as paid or unpaid. */
    @Transactional
    @WithSpan
    public OrderView setPaid(Long orderId, PaidRequest req, User user) {
        CollectiveOrder order = lockManaged(orderId, user);
        if (req == null || req.userId == null || req.paid == null) {
            throw error(400, "Mitglied und Zahlungsstatus angeben.");
        }
        List<OrderEntry> entries = em.createQuery(
                "SELECT e FROM OrderEntry e WHERE e.collectiveOrder.id = :orderId AND e.user.id = :userId", OrderEntry.class)
                .setParameter("orderId", order.getId()).setParameter("userId", req.userId).getResultList();
        if (entries.isEmpty()) {
            throw error(404, "Dieses Mitglied hat nichts bestellt.");
        }
        if (req.paid && req.seen != null && !matches(entries, req.seen)) {
            throw error(409, "Die Bestellung dieses Mitglieds hat sich geändert. Bitte prüfe den Betrag und markiere sie dann erneut.");
        }
        long now = System.currentTimeMillis();
        for (OrderEntry entry : entries) {
            if (!req.paid.equals(entry.getPaid())) {
                entry.setPaid(req.paid);
                entry.setPaidAt(req.paid ? now : null);
            }
        }
        return view(order, user);
    }

    /**
     * Marks items as ordered at the shop with the day (today when left out) and an optional
     * tracking link, or takes the mark back. Members can no longer change entries of ordered items.
     */
    @Transactional
    @WithSpan
    public OrderView setOrdered(Long orderId, OrderedRequest req, User user) {
        CollectiveOrder order = lockManaged(orderId, user);
        if (req == null || req.ordered == null || req.itemIds == null || req.itemIds.isEmpty()) {
            throw error(400, "Artikel und Bestellstatus angeben.");
        }
        List<OrderItem> targets = itemsOf(order, req.itemIds);
        if (!req.ordered) {
            for (OrderItem item : targets) {
                item.setOrderedOn(null);
                item.setTrackingLink(null);
                item.setDeliveredOn(null);
            }
            clearHandouts(targets);
            return view(order, user);
        }
        LocalDate orderedOn = req.orderedOn != null ? req.orderedOn : CollectiveOrder.today();
        if (orderedOn.isAfter(CollectiveOrder.today())) {
            throw error(400, "Das Bestelldatum liegt in der Zukunft.");
        }
        String trackingLink = req.trackingLink == null || req.trackingLink.isBlank() ? null : req.trackingLink.trim();
        if (trackingLink != null) {
            String linkError = ForumPollOrm.linkError(trackingLink);
            if (linkError != null) throw error(400, linkError);
        }
        for (OrderItem item : targets) {
            if (item.getDeliveredOn() != null && orderedOn.isAfter(item.getDeliveredOn())) {
                throw error(400, "Das Bestelldatum liegt nach dem Lieferdatum.");
            }
            item.setOrderedOn(orderedOn);
            item.setTrackingLink(trackingLink);
        }
        return view(order, user);
    }

    /**
     * Marks ordered items as delivered (arrived with the organizer) with the day (today when left
     * out), or takes the mark back. Taking it back also clears who got those items.
     */
    @Transactional
    @WithSpan
    public OrderView setDelivered(Long orderId, DeliveredRequest req, User user) {
        CollectiveOrder order = lockManaged(orderId, user);
        if (req == null || req.delivered == null || req.itemIds == null || req.itemIds.isEmpty()) {
            throw error(400, "Artikel und Liefermarkierung angeben.");
        }
        List<OrderItem> targets = itemsOf(order, req.itemIds);
        if (!req.delivered) {
            for (OrderItem item : targets) item.setDeliveredOn(null);
            clearHandouts(targets);
            return view(order, user);
        }
        for (OrderItem item : targets) {
            if (item.getOrderedOn() == null) throw error(409, "Erst bestellen, dann als geliefert markieren.");
        }
        LocalDate deliveredOn = req.deliveredOn != null ? req.deliveredOn : CollectiveOrder.today();
        if (deliveredOn.isAfter(CollectiveOrder.today())) {
            throw error(400, "Das Lieferdatum liegt in der Zukunft.");
        }
        for (OrderItem item : targets) {
            if (deliveredOn.isBefore(item.getOrderedOn())) {
                throw error(400, "Das Lieferdatum liegt vor dem Bestelldatum.");
            }
            item.setDeliveredOn(deliveredOn);
        }
        return view(order, user);
    }

    /**
     * Hands out all delivered entries of one member, or takes that back. The member's own
     * confirmation (setReceived) is independent of it.
     */
    @Transactional
    @WithSpan
    public OrderView setHandedOut(Long orderId, HandoutRequest req, User user) {
        CollectiveOrder order = lockManaged(orderId, user);
        if (req == null || req.userId == null || req.handedOut == null) {
            throw error(400, "Mitglied und Ausgabestatus angeben.");
        }
        List<OrderEntry> entries = em.createQuery(
                "SELECT e FROM OrderEntry e WHERE e.collectiveOrder.id = :orderId AND e.user.id = :userId", OrderEntry.class)
                .setParameter("orderId", order.getId()).setParameter("userId", req.userId).getResultList();
        if (entries.isEmpty()) {
            throw error(404, "Dieses Mitglied hat nichts bestellt.");
        }
        long now = System.currentTimeMillis();
        if (req.handedOut) {
            List<OrderEntry> delivered = entries.stream().filter(e -> e.getItem().getDeliveredOn() != null).toList();
            if (delivered.isEmpty()) {
                throw error(409, "Für dieses Mitglied ist noch nichts geliefert.");
            }
            for (OrderEntry entry : delivered) {
                if (entry.getHandedOutAt() == null) entry.setHandedOutAt(now);
            }
        } else {
            for (OrderEntry entry : entries) {
                entry.setHandedOutAt(null);
            }
        }
        return view(order, user);
    }

    // ── Member actions ─────────────────────────────────────────────────────

    /**
     * Sets how many pieces of an item a member orders; 0 removes the entry. Members change their
     * own entries while the order is open and not yet paid; the organizer changes any entry,
     * also for other members and after closing. A new quantity resets the payment, handout and
     * receipt marks.
     */
    @Transactional
    @WithSpan
    public OrderView setEntry(Long orderId, EntryRequest req, User user) {
        Telemetry.attrs("forum.order.id", orderId, "user.id", user.getId());
        // Row lock: changes to one order run one after the other (unique item + member entry).
        CollectiveOrder order = orderId == null ? null : em.find(CollectiveOrder.class, orderId, LockModeType.PESSIMISTIC_WRITE);
        if (order == null || !canView(order.getPost(), user.getRole())) {
            throw error(404, "Sammelbestellung nicht gefunden");
        }
        if (req == null || req.itemId == null || req.quantity == null) {
            throw error(400, "Artikel und Menge angeben.");
        }
        if (req.quantity < 0 || req.quantity > MAX_QUANTITY) {
            throw error(400, "Die Menge muss zwischen 0 und " + MAX_QUANTITY + " liegen.");
        }
        boolean manager = canManage(order, user);
        User target = user;
        if (req.userId != null && !req.userId.equals(user.getId())) {
            if (!manager) throw error(403, "Nur der Organisator kann für andere bestellen.");
            target = em.find(User.class, req.userId);
            if (target == null || !canView(order.getPost(), target.getRole())) {
                throw error(404, "Mitglied nicht gefunden");
            }
        }
        if (!manager && order.isClosed()) {
            throw error(409, "Die Sammelbestellung ist geschlossen.");
        }
        OrderItem item = em.find(OrderItem.class, req.itemId);
        if (item == null || !item.getCollectiveOrder().getId().equals(order.getId())) {
            throw error(400, "Ungültiger Artikel");
        }

        OrderEntry entry = em.createQuery(
                "SELECT e FROM OrderEntry e WHERE e.item.id = :itemId AND e.user.id = :userId", OrderEntry.class)
                .setParameter("itemId", item.getId()).setParameter("userId", target.getId())
                .getResultStream().findFirst().orElse(null);
        if (!manager && item.getOrderedOn() != null) {
            throw error(409, "Dieser Artikel ist schon bestellt. Für Änderungen wende dich bitte an den Organisator.");
        }
        if (entry != null && !manager && Boolean.TRUE.equals(entry.getPaid())
                && !entry.getQuantity().equals(req.quantity)) {
            throw error(409, "Dieser Artikel ist schon bezahlt. Für Änderungen wende dich bitte an den Organisator.");
        }

        long now = System.currentTimeMillis();
        if (req.quantity == 0) {
            if (entry != null) em.remove(entry);
        } else if (entry == null) {
            entry = new OrderEntry();
            entry.setCollectiveOrder(order);
            entry.setItem(item);
            entry.setUser(target);
            entry.setQuantity(req.quantity);
            entry.setPaid(false);
            entry.setUpdatedAt(now);
            em.persist(entry);
        } else if (!entry.getQuantity().equals(req.quantity)) {
            entry.setQuantity(req.quantity);
            entry.setPaid(false);
            entry.setPaidAt(null);
            entry.setHandedOutAt(null);
            entry.setReceivedAt(null);
            entry.setUpdatedAt(now);
        }
        return view(order, user);
    }

    /**
     * The member confirms having received their items, or takes that back. Possible as soon as an
     * item is delivered, whether or not the organizer marked the handout; it covers all of the
     * member's delivered items.
     */
    @Transactional
    @WithSpan
    public OrderView setReceived(Long orderId, ReceivedRequest req, User user) {
        Telemetry.attrs("forum.order.id", orderId, "user.id", user.getId());
        CollectiveOrder order = orderId == null ? null : em.find(CollectiveOrder.class, orderId, LockModeType.PESSIMISTIC_WRITE);
        if (order == null || !canView(order.getPost(), user.getRole())) {
            throw error(404, "Sammelbestellung nicht gefunden");
        }
        if (req == null || req.received == null) {
            throw error(400, "Empfangsstatus angeben.");
        }
        List<OrderEntry> delivered = em.createQuery(
                "SELECT e FROM OrderEntry e WHERE e.collectiveOrder.id = :orderId AND e.user.id = :userId "
                        + "AND e.item.deliveredOn IS NOT NULL", OrderEntry.class)
                .setParameter("orderId", order.getId()).setParameter("userId", user.getId()).getResultList();
        if (delivered.isEmpty()) {
            throw error(409, "Von deiner Bestellung ist noch nichts geliefert.");
        }
        long now = System.currentTimeMillis();
        for (OrderEntry entry : delivered) {
            if (!req.received) entry.setReceivedAt(null);
            else if (entry.getReceivedAt() == null) entry.setReceivedAt(now);
        }
        return view(order, user);
    }

    /**
     * Appends items to an order: the organizer at any time; members from Frischling up while the
     * order is open and the organizer allows it. Names already in the order are rejected.
     */
    @Transactional
    @WithSpan
    public OrderView addItems(Long orderId, AddItemsRequest req, User user) {
        Telemetry.attrs("forum.order.id", orderId, "user.id", user.getId());
        CollectiveOrder order = orderId == null ? null : em.find(CollectiveOrder.class, orderId, LockModeType.PESSIMISTIC_WRITE);
        if (order == null || !canView(order.getPost(), user.getRole())) {
            throw error(404, "Sammelbestellung nicht gefunden");
        }
        if (!canAddItems(order, user)) {
            if (!canManage(order, user) && order.isClosed()) throw error(409, "Die Sammelbestellung ist geschlossen.");
            throw error(403, "Du kannst dieser Sammelbestellung keine Artikel hinzufügen.");
        }
        if (req == null || req.items == null || req.items.isEmpty()) throw error(400, "Bitte mindestens einen Artikel angeben.");
        List<OrderItem> items = order.getItems();
        if (items.size() + req.items.size() > MAX_ITEMS) {
            throw error(400, "Eine Sammelbestellung darf höchstens " + MAX_ITEMS + " Artikel haben.");
        }
        String validationError = validateItems(req.items);
        if (validationError != null) throw error(400, validationError);
        Set<String> names = new HashSet<>();
        for (OrderItem item : items) names.add(item.getName().toLowerCase(java.util.Locale.ROOT));
        for (ItemRequest incoming : req.items) {
            if (incoming.id != null) throw error(400, "Ungültiger Artikel");
            if (!names.add(incoming.name.toLowerCase(java.util.Locale.ROOT))) {
                throw error(409, "„" + incoming.name + "“ gibt es schon in dieser Sammelbestellung.");
            }
        }
        int position = items.stream().mapToInt(OrderItem::getPosition).max().orElse(-1) + 1;
        for (ItemRequest incoming : req.items) {
            OrderItem item = newItem(order, incoming, position++);
            item.setAddedBy(user.getId());
            items.add(item);
        }
        return view(order, user);
    }

    /**
     * Removes an item a member added, while the order is open and nobody else has put themselves
     * down for it (the member's own entry goes with it). The organizer removes any item.
     */
    @Transactional
    @WithSpan
    public OrderView removeItem(Long orderId, Long itemId, User user) {
        Telemetry.attrs("forum.order.id", orderId, "user.id", user.getId());
        CollectiveOrder order = orderId == null ? null : em.find(CollectiveOrder.class, orderId, LockModeType.PESSIMISTIC_WRITE);
        if (order == null || !canView(order.getPost(), user.getRole())) {
            throw error(404, "Sammelbestellung nicht gefunden");
        }
        OrderItem item = itemId == null ? null : em.find(OrderItem.class, itemId);
        if (item == null || !item.getCollectiveOrder().getId().equals(order.getId())) {
            throw error(400, "Ungültiger Artikel");
        }
        if (!canManage(order, user)) {
            if (!user.getId().equals(item.getAddedBy())) {
                throw error(403, "Nur der Organisator kann diesen Artikel entfernen.");
            }
            if (order.isClosed()) throw error(409, "Die Sammelbestellung ist geschlossen.");
            if (item.getOrderedOn() != null) throw error(409, "Dieser Artikel ist schon bestellt.");
            Long others = em.createQuery("SELECT COUNT(e) FROM OrderEntry e WHERE e.item.id = :itemId AND e.user.id <> :userId",
                    Long.class).setParameter("itemId", item.getId()).setParameter("userId", user.getId()).getSingleResult();
            if (others > 0) {
                throw error(409, "Andere haben sich schon für diesen Artikel eingetragen. Wende dich an den Organisator.");
            }
        }
        if (order.getItems().size() <= 1) throw error(400, "Eine Sammelbestellung braucht mindestens einen Artikel.");
        em.createStatement("DELETE FROM OrderEntry e WHERE e.item.id = :itemId").setParameter("itemId", item.getId()).execute();
        order.getItems().remove(item);
        return view(order, user);
    }

    // ── Helpers ────────────────────────────────────────────────────────────

    /** Loads and row-locks an order the user may manage: 404 when hidden, 403 when not the organizer. */
    private CollectiveOrder lockManaged(Long orderId, User user) {
        Telemetry.attrs("forum.order.id", orderId, "user.id", user.getId());
        CollectiveOrder order = orderId == null ? null : em.find(CollectiveOrder.class, orderId, LockModeType.PESSIMISTIC_WRITE);
        if (order == null || !canView(order.getPost(), user.getRole())) {
            throw error(404, "Sammelbestellung nicht gefunden");
        }
        if (!canManage(order, user)) {
            throw error(403, "Nur der Organisator kann die Sammelbestellung verwalten.");
        }
        return order;
    }

    /** The items of the order with these ids; 400 when one does not belong to it. */
    private static List<OrderItem> itemsOf(CollectiveOrder order, List<Long> itemIds) {
        Map<Long, OrderItem> byId = new HashMap<>();
        for (OrderItem item : order.getItems()) byId.put(item.getId(), item);
        List<OrderItem> items = new ArrayList<>();
        for (Long itemId : new java.util.LinkedHashSet<>(itemIds)) {
            OrderItem item = itemId == null ? null : byId.get(itemId);
            if (item == null) throw error(400, "Ungültiger Artikel");
            items.add(item);
        }
        return items;
    }

    /** Takes back the handout and receipt marks of all entries of the given items. */
    private void clearHandouts(List<OrderItem> items) {
        List<Long> ids = items.stream().map(OrderItem::getId).toList();
        if (ids.isEmpty()) return;
        em.createStatement("UPDATE OrderEntry e SET e.handedOutAt = NULL, e.receivedAt = NULL WHERE e.item.id IN :ids")
                .setParameter("ids", ids).execute();
    }

    private static boolean samePrice(BigDecimal a, BigDecimal b) {
        return a == null || b == null ? a == b : a.compareTo(b) == 0;
    }

    /** Whether the member's entries are exactly the ones the organizer saw. */
    private static boolean matches(List<OrderEntry> entries, List<SeenEntry> seen) {
        if (entries.size() != seen.size()) return false;
        Map<Long, SeenEntry> byItem = new HashMap<>();
        for (SeenEntry entry : seen) if (entry != null) byItem.put(entry.itemId, entry);
        return entries.stream().allMatch(entry -> {
            SeenEntry shown = byItem.get(entry.getItem().getId());
            return shown != null && entry.getQuantity().equals(shown.quantity)
                    && samePrice(entry.getItem().getPrice(), shown.price);
        });
    }

    private static OrderItem newItem(CollectiveOrder order, ItemRequest incoming, int position) {
        OrderItem item = new OrderItem();
        item.setCollectiveOrder(order);
        item.setName(incoming.name);
        item.setPrice(incoming.price);
        item.setLink(incoming.link);
        item.setPosition(position);
        return item;
    }

    private static void applyFields(CollectiveOrder order, OrderRequest req) {
        order.setTitle(req.title);
        order.setDescription(req.description);
        order.setLink(req.link);
        order.setClosingDate(req.closingDate);
        if (req.allowMemberItems != null) order.setAllowMemberItems(req.allowMemberItems);
    }

    /**
     * Deletes the orders of posts that are about to be deleted, with their items and entries.
     * The foreign keys cascade as well; this keeps post deletion independent of that.
     */
    public static void deleteForPosts(EntityManager em, java.util.Collection<Long> postIds) {
        if (postIds == null || postIds.isEmpty()) return;
        em.createStatement("DELETE FROM OrderEntry e WHERE e.collectiveOrder.id IN "
                + "(SELECT o.id FROM CollectiveOrder o WHERE o.post.id IN :ids)")
                .setParameter("ids", postIds).execute();
        em.createStatement("DELETE FROM OrderItem i WHERE i.collectiveOrder.id IN "
                + "(SELECT o.id FROM CollectiveOrder o WHERE o.post.id IN :ids)")
                .setParameter("ids", postIds).execute();
        em.createStatement("DELETE FROM CollectiveOrder o WHERE o.post.id IN :ids")
                .setParameter("ids", postIds).execute();
    }

    /** The organizer any time; members from Frischling up while the order is open and allows it. */
    static boolean canAddItems(CollectiveOrder order, User user) {
        if (canManage(order, user)) return true;
        return order.isAllowMemberItems() && !order.isClosed() && Roles.hasRequiredRole(user.getRole(), Roles.FRESHMAN);
    }

    /** Creator of the order or of its post, or a moderator. */
    static boolean canManage(CollectiveOrder order, User user) {
        return user.getId().equals(order.getCreatorId())
                || isPostCreator(order.getPost(), user.getId())
                || Roles.isModerator(user.getRole());
    }

    private static boolean isPostCreator(ForumPost post, Long userId) {
        User creator = post.getCreatorObj();
        return creator != null && creator.getId().equals(userId);
    }

    /** Same rule as post reads: the category's visibility, Besucher when unset. */
    private static boolean canView(ForumPost post, String role) {
        if (post == null || post.getTopic() == null || post.getTopic().getCategory() == null) return false;
        String visibility = post.getTopic().getCategory().getVisibility();
        if (visibility == null || visibility.isBlank()) visibility = Roles.VSISITOR;
        return Roles.hasRequiredRole(role, visibility);
    }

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

    private static WebApplicationException error(int status, String message) {
        return new WebApplicationException(Response.status(status).entity(message).build());
    }
}
