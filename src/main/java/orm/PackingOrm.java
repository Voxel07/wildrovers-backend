package orm;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import model.Event;
import model.Packing.InventoryItem;
import model.Packing.PackingCheck;
import model.Packing.PackingEntry;
import model.Packing.PackingList;
import model.Packing.PackingProgress;
import model.User;
import model.Users.Roles;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@ApplicationScoped
public class PackingOrm {
    private static final int MAX_QUANTITY = 9999;
    private static final int MAX_ENTRIES = 100;

    @Inject EntityManager em;

    public record InventoryData(Long id, String name, int quantity, String storageLocation, LocalDate purchaseDate,
                                String purchaseLocation, BigDecimal purchasePrice) {}
    /** {@code id} names an existing entry of an event's list; it is ignored for templates. */
    public record EntryData(Long id, String name, int quantity, boolean shared, Long inventoryId) {}
    public record TemplateData(Long id, String name, List<EntryData> items) {}
    public record CheckInput(int quantity, int packedQuantity, boolean fromInventory) {}
    public record Contribution(String member, boolean mine, int quantity, int packedQuantity, boolean fromInventory) {}
    public record EventEntry(Long id, String name, int quantity, boolean shared, Long inventoryId, String storageLocation,
                             Integer inventoryQuantity, boolean checked, List<Contribution> contributions) {}
    /** {@code canAttach}: no list yet and the viewer may attach one; {@code canManage}: the viewer may edit or remove it. */
    public record EventList(String eventTitle, boolean canAttach, boolean canManage, String name, List<EventEntry> items) {}

    public List<InventoryData> inventory() {
        return em.createQuery("FROM InventoryItem i ORDER BY LOWER(i.name), i.id", InventoryItem.class)
                .getResultList().stream().map(PackingOrm::inventoryData).toList();
    }

    @Transactional
    public InventoryData saveInventory(Long id, InventoryData input) {
        if (input == null || input.quantity() < 0 || input.quantity() > MAX_QUANTITY) {
            throw error(400, "Ungültige Inventarmenge.");
        }
        InventoryItem item = id == null ? new InventoryItem() : findInventory(id);
        item.name = requiredText(input.name(), 150, "Bezeichnung");
        item.storageLocation = requiredText(input.storageLocation(), 200, "Lagerort");
        item.purchaseLocation = optionalText(input.purchaseLocation(), 200, "Kaufort");
        item.quantity = input.quantity();
        item.purchaseDate = input.purchaseDate();
        BigDecimal price = input.purchasePrice();
        if (price != null && (price.signum() < 0 || price.stripTrailingZeros().scale() > 2
                || price.compareTo(new BigDecimal("9999999999.99")) > 0)) {
            throw error(400, "Ungültiger Kaufpreis.");
        }
        item.purchasePrice = price;
        if (id == null) em.persist(item);
        return inventoryData(item);
    }

    @Transactional
    public void deleteInventory(Long id) {
        em.remove(findInventory(id));
    }

    private InventoryItem findInventory(Long id) {
        InventoryItem item = em.find(InventoryItem.class, id);
        if (item == null) throw error(404, "Inventargegenstand nicht gefunden.");
        return item;
    }

    private static InventoryData inventoryData(InventoryItem item) {
        return new InventoryData(item.id, item.name, item.quantity, item.storageLocation, item.purchaseDate,
                item.purchaseLocation, item.purchasePrice);
    }

    @Transactional
    public List<TemplateData> templates() {
        return em.createQuery("SELECT l FROM PackingList l LEFT JOIN FETCH l.entries i LEFT JOIN FETCH i.inventory"
                        + " WHERE l.event IS NULL ORDER BY LOWER(l.name), l.id", PackingList.class)
                .getResultList().stream().map(PackingOrm::templateData).toList();
    }

    @Transactional
    public TemplateData saveTemplate(Long id, TemplateData input) {
        String name = validateList(input, "Vorlagenname");
        PackingList list = id == null ? new PackingList() : lockTemplate(id);
        list.name = name;
        list.entries.clear();
        for (EntryData item : input.items()) {
            addEntry(list, requiredText(item.name(), 150, "Bezeichnung"), item.quantity(), item.shared(), inventoryOf(item));
        }
        if (id == null) em.persist(list);
        em.flush();
        return templateData(list);
    }

    @Transactional
    public void deleteTemplate(Long id) {
        em.remove(lockTemplate(id));
    }

    /** Checks name, size and every item of a template or event list; returns the stripped name. */
    private static String validateList(TemplateData input, String nameField) {
        if (input == null || input.items() == null || input.items().isEmpty() || input.items().size() > MAX_ENTRIES) {
            throw error(400, "Eine Packliste braucht 1 bis " + MAX_ENTRIES + " Gegenstände.");
        }
        for (EntryData item : input.items()) {
            if (item == null || item.quantity() < 1 || item.quantity() > MAX_QUANTITY) {
                throw error(400, "Ungültige Menge auf der Packliste.");
            }
            if (!item.shared() && item.inventoryId() != null) {
                throw error(400, "Teaminventar kann nur für gemeinsame Gegenstände verwendet werden.");
            }
            requiredText(item.name(), 150, "Bezeichnung");
        }
        return requiredText(input.name(), 150, nameField);
    }

    private InventoryItem inventoryOf(EntryData item) {
        return item.inventoryId() == null ? null : findInventory(item.inventoryId());
    }

    private PackingList lockTemplate(Long id) {
        PackingList list = em.find(PackingList.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (list == null || list.event != null) throw error(404, "Packlistenvorlage nicht gefunden.");
        return list;
    }

    private static TemplateData templateData(PackingList list) {
        return new TemplateData(list.id, list.name, list.entries.stream()
                .map(item -> new EntryData(item.id, item.name, item.quantity, item.shared,
                        item.inventory == null ? null : item.inventory.id)).toList());
    }

    private static void addEntry(PackingList list, String name, int quantity, boolean shared, InventoryItem inventory) {
        PackingEntry entry = new PackingEntry();
        entry.list = list;
        entry.name = name;
        entry.quantity = quantity;
        entry.shared = shared;
        entry.inventory = inventory;
        list.entries.add(entry);
    }

    @Transactional
    public EventList eventList(Long eventId, User viewer) {
        Event event = findEvent(eventId, LockModeType.NONE);
        return eventList(event, viewer);
    }

    @Transactional
    public EventList attach(Long eventId, Long templateId, User user) {
        Event event = findEvent(eventId, LockModeType.PESSIMISTIC_WRITE);
        if (!canManage(event, user)) {
            throw error(403, "Nur der Event-Ersteller oder ein Moderator darf eine Packliste anhängen.");
        }
        if (listForEvent(eventId) != null) throw error(409, "Für dieses Event gibt es bereits eine Packliste.");
        PackingList template = lockTemplate(templateId);
        PackingList list = new PackingList();
        list.event = event;
        list.name = template.name;
        for (PackingEntry entry : template.entries) {
            addEntry(list, entry.name, entry.quantity, entry.shared, entry.inventory);
        }
        em.persist(list);
        em.flush();
        return eventList(event, user);
    }

    /**
     * Replaces name and items of an event's list. Items with an id keep their pledges and ticks;
     * items left out are removed together with them. Shared items cannot drop below what members
     * already pledged, and an item with pledges or ticks cannot switch between shared and personal.
     */
    @Transactional
    public EventList updateEventList(Long eventId, TemplateData input, User user) {
        Event event = findEvent(eventId, LockModeType.PESSIMISTIC_WRITE);
        if (!canManage(event, user)) {
            throw error(403, "Nur der Event-Ersteller oder ein Moderator darf die Packliste bearbeiten.");
        }
        String name = validateList(input, "Name der Packliste");
        // Lock the entries before the first snapshot read (see saveCheck), so concurrent pledges
        // are either counted below or wait until this change is committed.
        Map<Long, PackingEntry> existing = new HashMap<>();
        em.createQuery("FROM PackingEntry i WHERE i.list.event.id = :event", PackingEntry.class)
                .setParameter("event", eventId).setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList().forEach(entry -> existing.put(entry.id, entry));
        PackingList list = listForEvent(eventId);
        if (list == null) throw error(404, "Für dieses Event gibt es keine Packliste.");
        Map<Long, Long> reserved = new HashMap<>();
        for (Object[] row : em.createQuery("SELECT c.entry.id, SUM(c.quantity) FROM PackingCheck c"
                        + " WHERE c.entry.list.id = :list GROUP BY c.entry.id", Object[].class)
                .setParameter("list", list.id).getResultList()) {
            reserved.put((Long) row[0], (Long) row[1]);
        }

        java.util.Set<Long> kept = new java.util.HashSet<>();
        List<EntryData> added = new ArrayList<>();
        for (EntryData item : input.items()) {
            if (item.id() == null) {
                added.add(item);
                continue;
            }
            PackingEntry entry = existing.get(item.id());
            if (entry == null || !kept.add(entry.id)) {
                throw error(400, "Unbekannter Gegenstand auf der Packliste. Lade die Seite neu.");
            }
            Long pledged = reserved.get(entry.id);
            if (pledged != null && entry.shared != item.shared()) {
                throw error(409, "„" + entry.name + "“ hat schon Zusagen oder Haken. Entferne den Gegenstand"
                        + " und lege ihn neu an, um ihn zwischen Team und pro Person zu wechseln.");
            }
            if (pledged != null && entry.shared && pledged > item.quantity()) {
                throw error(409, "Für „" + entry.name + "“ sind schon " + pledged + " Stück zugesagt.");
            }
            if (!entry.shared && entry.quantity != item.quantity()) {
                // A personal tick always covers the whole quantity (see saveCheck).
                em.createQuery("UPDATE PackingCheck c SET c.quantity = :quantity, c.packedQuantity = :quantity"
                                + " WHERE c.entry = :entry")
                        .setParameter("quantity", item.quantity()).setParameter("entry", entry).executeUpdate();
            }
            entry.name = requiredText(item.name(), 150, "Bezeichnung");
            entry.quantity = item.quantity();
            entry.shared = item.shared();
            entry.inventory = inventoryOf(item);
        }
        list.name = name;
        list.entries.removeIf(entry -> !kept.contains(entry.id));
        for (EntryData item : added) {
            addEntry(list, requiredText(item.name(), 150, "Bezeichnung"), item.quantity(), item.shared(), inventoryOf(item));
        }
        em.flush();
        return eventList(event, user);
    }

    /** Removes the event's list with all pledges and ticks; a template can be attached again afterwards. */
    @Transactional
    public EventList detach(Long eventId, User user) {
        Event event = findEvent(eventId, LockModeType.PESSIMISTIC_WRITE);
        if (!canManage(event, user)) {
            throw error(403, "Nur der Event-Ersteller oder ein Moderator darf die Packliste entfernen.");
        }
        PackingList list = listForEvent(eventId);
        if (list == null) throw error(404, "Für dieses Event gibt es keine Packliste.");
        em.remove(list);
        em.flush();
        return eventList(event, user);
    }

    private Event findEvent(Long eventId, LockModeType lock) {
        Event event = em.find(Event.class, eventId, lock);
        if (event == null) throw error(404, "Event nicht gefunden.");
        return event;
    }

    private PackingList listForEvent(Long eventId) {
        return em.createQuery("SELECT l FROM PackingList l LEFT JOIN FETCH l.entries i LEFT JOIN FETCH i.inventory"
                        + " WHERE l.event.id = :event", PackingList.class)
                .setParameter("event", eventId).getSingleResultOrNull();
    }

    private static boolean canManage(Event event, User user) {
        return Roles.isModerator(user.getRole())
                || (event.getCreator() != null && user.getId().equals(event.getCreator().getId()));
    }

    private EventList eventList(Event event, User viewer) {
        PackingList list = listForEvent(event.getId());
        boolean canManage = canManage(event, viewer);
        if (list == null) return new EventList(event.getTitle(), canManage, canManage, null, List.of());

        Map<Long, List<Contribution>> shared = new HashMap<>();
        java.util.Set<Long> checked = new java.util.HashSet<>();
        List<Object[]> rows = em.createQuery(
                        "SELECT c.entry.id, c.entry.shared, u.id, u.userName, c.quantity, c.packedQuantity, c.fromInventory"
                                + " FROM PackingCheck c JOIN c.user u WHERE c.entry.list.id = :list"
                                + " AND (c.entry.shared = true OR u.id = :viewer) ORDER BY u.userName, c.fromInventory",
                        Object[].class)
                .setParameter("list", list.id).setParameter("viewer", viewer.getId()).getResultList();
        for (Object[] row : rows) {
            Long entryId = (Long) row[0];
            if ((Boolean) row[1]) {
                shared.computeIfAbsent(entryId, ignored -> new ArrayList<>()).add(new Contribution(
                        (String) row[3], viewer.getId().equals(row[2]), (Integer) row[4], (Integer) row[5], (Boolean) row[6]));
            } else {
                checked.add(entryId);
            }
        }
        List<EventEntry> items = list.entries.stream()
                .map(entry -> new EventEntry(entry.id, entry.name, entry.quantity, entry.shared,
                        entry.inventory == null ? null : entry.inventory.id,
                        entry.inventory == null ? null : entry.inventory.storageLocation,
                        entry.inventory == null ? null : entry.inventory.quantity,
                        checked.contains(entry.id), shared.getOrDefault(entry.id, List.of())))
                .toList();
        return new EventList(event.getTitle(), false, canManage, list.name, items);
    }

    @Transactional
    public EventList saveCheck(Long eventId, Long entryId, User user, CheckInput input) {
        if (input == null || input.quantity() < 0 || input.quantity() > MAX_QUANTITY
                || input.packedQuantity() < 0 || input.packedQuantity() > input.quantity()) {
            throw error(400, "Die gepackte Menge muss zwischen null und der zugesagten Menge liegen.");
        }
        // Take the entry lock before the first snapshot read so concurrent reservations see
        // the last committed quantities, including under MariaDB's repeatable-read isolation.
        PackingEntry entry = em.createQuery("FROM PackingEntry i WHERE i.id = :id AND i.list.event.id = :event",
                        PackingEntry.class)
                .setParameter("id", entryId).setParameter("event", eventId)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).getSingleResultOrNull();
        if (entry == null) throw error(404, "Gegenstand auf der Packliste nicht gefunden.");
        Event event = findEvent(eventId, LockModeType.NONE);
        if (!entry.shared && (input.fromInventory() || input.packedQuantity() != input.quantity()
                || (input.quantity() != 0 && input.quantity() != entry.quantity))) {
            throw error(400, "Persönliche Gegenstände können abgehakt oder wieder geöffnet werden.");
        }

        List<PackingCheck> checks = em.createQuery("FROM PackingCheck c WHERE c.entry.id = :entry"
                        + " AND (c.entry.shared = true OR c.user.id = :user)", PackingCheck.class)
                .setParameter("entry", entryId).setParameter("user", user.getId()).getResultList();
        PackingCheck current = checks.stream().filter(check -> user.getId().equals(check.user.getId())
                && check.fromInventory == input.fromInventory()).findFirst().orElse(null);
        if (input.fromInventory() && entry.inventory == null && current == null) {
            throw error(400, "Für diesen Gegenstand ist kein Teaminventar hinterlegt.");
        }
        if (entry.shared) {
            long reservedByOthers = checks.stream().filter(check -> check != current)
                    .mapToLong(check -> check.quantity).sum();
            if (reservedByOthers + input.quantity() > entry.quantity) {
                throw error(409, "So viele Stück werden nicht mehr benötigt. Lade die Packliste neu.");
            }
        }
        if (input.quantity() == 0) {
            if (current != null) em.remove(current);
        } else {
            PackingCheck check = current == null ? new PackingCheck() : current;
            check.entry = entry;
            check.user = em.getReference(User.class, user.getId());
            check.fromInventory = input.fromInventory();
            check.quantity = input.quantity();
            check.packedQuantity = input.packedQuantity();
            if (current == null) em.persist(check);
        }
        em.flush();
        return eventList(event, user);
    }

    public Map<Long, PackingProgress> progress(Collection<Long> eventIds) {
        if (eventIds.isEmpty()) return Map.of();
        List<Object[]> rows = em.createQuery("SELECT l.event.id, l.name, i.quantity, SUM(c.packedQuantity)"
                        + " FROM PackingList l LEFT JOIN l.entries i ON i.shared = true"
                        + " LEFT JOIN PackingCheck c ON c.entry = i WHERE l.event.id IN :events"
                        + " GROUP BY l.event.id, l.name, i.id, i.quantity", Object[].class)
                .setParameter("events", eventIds).getResultList();
        Map<Long, PackingProgress> progress = new HashMap<>();
        for (Object[] row : rows) {
            int required = row[2] == null ? 0 : (Integer) row[2];
            long packed = row[3] == null ? 0 : (Long) row[3];
            progress.merge((Long) row[0], new PackingProgress((String) row[1], required, packed),
                    (a, b) -> new PackingProgress(a.name(), a.sharedRequired() + b.sharedRequired(),
                            a.sharedPacked() + b.sharedPacked()));
        }
        return progress;
    }

    private static String requiredText(String value, int limit, String field) {
        String text = optionalText(value, limit, field);
        if (text == null) throw error(400, field + " fehlt.");
        return text;
    }

    private static String optionalText(String value, int limit, String field) {
        if (value == null || value.isBlank()) return null;
        String text = value.strip();
        if (text.length() > limit) throw error(400, field + " darf höchstens " + limit + " Zeichen lang sein.");
        return text;
    }

    private static WebApplicationException error(int status, String message) {
        return new WebApplicationException(Response.status(status).entity(message).build());
    }
}
