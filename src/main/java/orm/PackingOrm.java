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
import model.Packing.PackingOffer;
import model.Packing.PackingProgress;
import model.User;
import model.Users.Roles;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@ApplicationScoped
public class PackingOrm {
    private static final int MAX_QUANTITY = 9999;
    private static final int MAX_ENTRIES = 100;
    /** Lists attached to one event, besides the automatic standard list. */
    private static final int MAX_EVENT_LISTS = 20;
    private static final BigDecimal MAX_LEGACY_PRICE = new BigDecimal("9999999999.99");
    private static final BigDecimal MAX_UNIT_PRICE = new BigDecimal("9999999999.999999");

    @Inject EntityManager em;

    /** Event dates are local wall-clock times of the team (as in EventOrm). */
    @org.eclipse.microprofile.config.inject.ConfigProperty(name = "notification.time-zone", defaultValue = "Europe/Berlin")
    java.time.ZoneId timeZone;

    public record InventoryData(Long id, String name, int quantity, String storageLocation, LocalDate purchaseDate,
                                String purchaseLocation, BigDecimal purchasePrice, String category,
                                BigDecimal unitPrice, BigDecimal totalPrice) {}
    /** Each insertion has its own group within the list, with the name saved at insertion time. */
    public record MaterialSetGroup(Integer id, String name) {}
    /** {@code id} identifies an entry to keep when editing a list. */
    public record EntryData(Long id, String name, int quantity, boolean shared, Long inventoryId,
                            String category, MaterialSetGroup materialSet) {}
    /**
     * {@code revision} identifies the saved state of the list. Sent back when saving, the save is
     * refused if someone else changed the list since. {@code discardPledges} (requests only) confirms
     * that removed items lose their pledges and ticks.
     */
    public record TemplateData(Long id, String name, List<EntryData> items, String category,
                               String revision, Boolean discardPledges) {}
    public record CheckInput(int quantity, int packedQuantity, boolean fromInventory) {}
    public record Contribution(String member, boolean mine, int quantity, int packedQuantity, boolean fromInventory) {}
    public record EventEntry(Long id, String name, int quantity, boolean shared, Long inventoryId, String storageLocation,
                             Integer inventoryQuantity, boolean checked, List<Contribution> contributions,
                             String category, String inventoryCategory, MaterialSetGroup materialSet) {}
    /** A template or set copied to an event; its items can be changed for that event only. */
    public record AttachedList(Long id, String name, String category, boolean assembly, List<EventEntry> items,
                               String revision) {}
    /**
     * {@code canAttach}: the viewer may attach another list; {@code canManage}: the viewer may edit
     * or remove the attached lists. {@code lists} are in the order they were attached.
     */
    public record EventList(String eventTitle, boolean canAttach, boolean canManage, List<AttachedList> lists,
                            String standardName, List<EventEntry> standardItems, List<OfferData> offers) {}
    public record OfferInput(String name, String details, String category) {}
    public record OfferData(Long id, String name, String details, String member, boolean mine, String category) {}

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
        item.category = optionalText(input.category(), 100, "Kategorie");
        item.storageLocation = requiredText(input.storageLocation(), 200, "Lagerort");
        item.purchaseLocation = optionalText(input.purchaseLocation(), 200, "Kaufort");
        item.quantity = input.quantity();
        item.purchaseDate = input.purchaseDate();
        item.purchasePrice = checkedPrice(input.purchasePrice(), MAX_LEGACY_PRICE, 2);
        item.unitPrice = checkedPrice(input.unitPrice(), MAX_UNIT_PRICE, 6);
        if (item.unitPrice == null && item.purchasePrice != null && item.quantity > 0) {
            item.unitPrice = item.purchasePrice.divide(BigDecimal.valueOf(item.quantity), 6, RoundingMode.HALF_UP);
        }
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
        BigDecimal total = item.unitPrice == null ? null
                : item.unitPrice.multiply(BigDecimal.valueOf(item.quantity)).setScale(2, RoundingMode.HALF_UP);
        return new InventoryData(item.id, item.name, item.quantity, item.storageLocation, item.purchaseDate,
                item.purchaseLocation, item.purchasePrice, item.category, item.unitPrice, total);
    }

    @Transactional
    public List<TemplateData> templates(boolean assembly) {
        return em.createQuery("SELECT l FROM PackingList l LEFT JOIN FETCH l.entries i LEFT JOIN FETCH i.inventory"
                        + " WHERE l.event IS NULL AND l.assembly = :assembly ORDER BY LOWER(l.name), l.id", PackingList.class)
                .setParameter("assembly", assembly).getResultList().stream().map(PackingOrm::templateData).toList();
    }

    @Transactional
    public TemplateData saveTemplate(Long id, TemplateData input) {
        return saveTemplate(id, input, false);
    }

    @Transactional
    public TemplateData saveTemplate(Long id, TemplateData input, boolean assembly) {
        String name = validateList(input, assembly ? "Setname" : "Vorlagenname");
        PackingList list = id == null ? new PackingList() : lockTemplate(id, assembly);
        Map<Long, PackingEntry> existing = id == null ? Map.of() : lockEntries(id);
        requireUnchanged(list, existing.values(), input);
        if ((id == null || !list.name.equalsIgnoreCase(name))
                && em.createQuery("SELECT COUNT(l) FROM PackingList l WHERE l.event IS NULL AND l.assembly = :assembly"
                        + " AND l.name = :name AND l.id <> :id", Long.class)
                .setParameter("name", name).setParameter("id", id == null ? 0L : id)
                .setParameter("assembly", assembly).getSingleResult() > 0) {
            throw error(409, assembly ? "Es gibt bereits ein Set mit diesem Namen."
                    : "Für diesen Eventnamen gibt es bereits eine Vorlage.");
        }
        list.name = name;
        list.category = optionalText(input.category(), 100, "Kategorie");
        list.assembly = assembly;
        replaceEntries(list, existing, input);
        if (id == null) em.persist(list);
        em.flush();
        return templateData(list);
    }

    @Transactional
    public void deleteTemplate(Long id) {
        deleteTemplate(id, false);
    }

    @Transactional
    public void deleteTemplate(Long id, boolean assembly) {
        PackingList list = lockTemplate(id, assembly);
        lockEntries(id);
        em.remove(list);
    }

    /** Checks name, size and every item of a template or event list; returns the stripped name. */
    private static String validateList(TemplateData input, String nameField) {
        if (input == null || input.items() == null || input.items().isEmpty() || input.items().size() > MAX_ENTRIES) {
            throw error(400, "Eine Packliste braucht 1 bis " + MAX_ENTRIES + " Gegenstände.");
        }
        Map<Integer, String> setNames = new HashMap<>();
        for (EntryData item : input.items()) {
            if (item == null || item.quantity() < 1 || item.quantity() > MAX_QUANTITY) {
                throw error(400, "Ungültige Menge auf der Packliste.");
            }
            if (!item.shared() && item.inventoryId() != null) {
                throw error(400, "Teaminventar kann nur für gemeinsame Gegenstände verwendet werden.");
            }
            requiredText(item.name(), 150, "Bezeichnung");
            MaterialSetGroup set = item.materialSet();
            if (set != null) {
                if (set.id() == null || set.id() < 1) throw error(400, "Ungültige Materialset-Gruppe.");
                String name = requiredText(set.name(), 150, "Setname");
                String previous = setNames.putIfAbsent(set.id(), name);
                if (previous != null && !previous.equals(name)) {
                    throw error(400, "Eine Materialset-Gruppe braucht einen einheitlichen Namen.");
                }
            }
        }
        return requiredListName(input.name(), nameField);
    }

    private InventoryItem inventoryOf(EntryData item) {
        return item.inventoryId() == null ? null : findInventory(item.inventoryId());
    }

    private PackingList lockTemplate(Long id, boolean assembly) {
        PackingList list = em.find(PackingList.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (list == null || list.event != null || list.assembly != assembly) {
            throw error(404, assembly ? "Materialset nicht gefunden." : "Packlistenvorlage nicht gefunden.");
        }
        return list;
    }

    private static TemplateData templateData(PackingList list) {
        return new TemplateData(list.id, list.name, list.entries.stream().map(PackingOrm::entryData).toList(), list.category,
                revision(list, list.entries), null);
    }

    /** Fingerprint of everything the list form edits (not of pledges, which change all the time). */
    private static String revision(PackingList list, Collection<PackingEntry> entries) {
        StringBuilder state = new StringBuilder();
        append(state, list.name, list.category);
        entries.stream().sorted(java.util.Comparator.comparing((PackingEntry entry) -> entry.id)).forEach(entry ->
                append(state, entry.id, entry.name, entry.quantity, entry.shared,
                        entry.inventory == null ? null : entry.inventory.id, entry.category,
                        entry.materialSetGroup, entry.materialSetName));
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(state.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(hash, 0, 16);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void append(StringBuilder state, Object... values) {
        for (Object value : values) state.append(value == null ? "" : value).append('\u0000');
    }

    private static void requireUnchanged(PackingList list, Collection<PackingEntry> entries, TemplateData input) {
        if (list.id != null && input.revision() != null && !input.revision().equals(revision(list, entries))) {
            throw error(409, "„" + list.name + "“ wurde inzwischen von jemand anderem geändert. Deine Änderungen"
                    + " sind noch nicht gespeichert: Schließe das Formular, öffne es neu und trage sie noch einmal ein.");
        }
    }

    private static EntryData entryData(PackingEntry item) {
        return new EntryData(item.id, item.name, item.quantity, item.shared,
                item.inventory == null ? null : item.inventory.id, item.category, materialSetOf(item));
    }

    private static MaterialSetGroup materialSetOf(PackingEntry item) {
        return item.materialSetGroup == null ? null : new MaterialSetGroup(item.materialSetGroup, item.materialSetName);
    }

    private static void addEntry(PackingList list, EntryData item, InventoryItem inventory) {
        PackingEntry entry = new PackingEntry();
        entry.list = list;
        applyEntry(entry, item, inventory);
        list.entries.add(entry);
    }

    private static void applyEntry(PackingEntry entry, EntryData input, InventoryItem inventory) {
        entry.name = requiredText(input.name(), 150, "Bezeichnung");
        entry.quantity = input.quantity();
        entry.shared = input.shared();
        entry.inventory = inventory;
        entry.category = optionalText(input.category(), 100, "Kategorie");
        MaterialSetGroup set = input.materialSet();
        entry.materialSetGroup = set == null ? null : set.id();
        entry.materialSetName = set == null ? null : set.name().strip();
    }

    @Transactional
    public EventList eventList(Long eventId, User viewer) {
        Event event = findEvent(eventId, LockModeType.NONE);
        return eventList(event, viewer);
    }

    /**
     * Copies any template or material set to the event, whatever its name. The event keeps its
     * automatic standard list and the lists attached before; the copy can then be changed for this
     * event only. The standard list itself and a second list of the same name are refused.
     */
    @Transactional
    public EventList attach(Long eventId, Long templateId, User user) {
        Event event = findEvent(eventId, LockModeType.PESSIMISTIC_WRITE);
        if (!canManage(event, user)) {
            throw error(403, "Nur der Event-Ersteller oder ein Moderator darf eine Packliste anhängen.");
        }
        PackingList template = em.find(PackingList.class, templateId, LockModeType.PESSIMISTIC_WRITE);
        if (template == null || template.event != null) throw error(404, "Packliste nicht gefunden.");
        PackingList standard = standardList(event.getTitle());
        if (standard != null && standard.id.equals(templateId)) {
            throw error(409, "Diese Vorlage gilt bereits automatisch für das Event.");
        }
        List<PackingList> attached = listsForEvent(eventId);
        if (attached.size() >= MAX_EVENT_LISTS) {
            throw error(409, "An ein Event können höchstens " + MAX_EVENT_LISTS + " Packlisten angehängt werden.");
        }
        if (attached.stream().anyMatch(l -> l.name.equalsIgnoreCase(template.name.strip()))) {
            throw error(409, "„" + template.name + "“ ist bereits an dieses Event angehängt.");
        }
        PackingList list = new PackingList();
        list.event = event;
        list.name = template.name;
        list.category = template.category;
        list.assembly = template.assembly;
        for (PackingEntry entry : template.entries) {
            addEntry(list, entryData(entry), entry.inventory);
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
    public EventList updateEventList(Long eventId, Long listId, TemplateData input, User user) {
        Event event = findEvent(eventId, LockModeType.PESSIMISTIC_WRITE);
        if (!canManage(event, user)) {
            throw error(403, "Nur der Event-Ersteller oder ein Moderator darf die Packliste bearbeiten.");
        }
        String name = validateList(input, "Name der Packliste");
        PackingList list = lockEventList(eventId, listId);
        if (em.createQuery("SELECT COUNT(l) FROM PackingList l WHERE l.event.id = :event AND l.id <> :id"
                        + " AND l.name = :name", Long.class)
                .setParameter("event", eventId).setParameter("id", listId).setParameter("name", name)
                .getSingleResult() > 0) {
            throw error(409, "An dieses Event ist bereits eine Packliste mit diesem Namen angehängt.");
        }
        Map<Long, PackingEntry> existing = lockEntries(list.id);
        requireUnchanged(list, existing.values(), input);
        replaceEntries(list, existing, input);
        list.name = name;
        list.category = optionalText(input.category(), 100, "Kategorie");
        em.flush();
        return eventList(event, user);
    }

    private Map<Long, PackingEntry> lockEntries(Long listId) {
        Map<Long, PackingEntry> entries = new HashMap<>();
        em.createQuery("FROM PackingEntry i WHERE i.list.id = :list ORDER BY i.id", PackingEntry.class)
                .setParameter("list", listId).setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList().forEach(entry -> entries.put(entry.id, entry));
        return entries;
    }

    private void replaceEntries(PackingList list, Map<Long, PackingEntry> existing, TemplateData input) {
        List<EntryData> items = input.items();
        Map<Long, Long> reserved = new HashMap<>();
        if (!existing.isEmpty()) {
            // A template serves every event of its name. Events that are over must not block changes.
            java.time.LocalDateTime since = list.event != null ? java.time.LocalDateTime.of(1, 1, 1, 0, 0)
                    : LocalDate.now(timeZone).atStartOfDay();
            for (Object[] row : em.createQuery("SELECT c.entry.id, SUM(c.quantity) FROM PackingCheck c"
                            + " WHERE c.entry.list.id = :list AND COALESCE(c.event.eventEndDate, c.event.eventDate) >= :since"
                            + " GROUP BY c.entry.id, c.event.id", Object[].class)
                    .setParameter("list", list.id).setParameter("since", since).getResultList()) {
                reserved.merge((Long) row[0], (Long) row[1], Math::max);
            }
        }

        Set<Long> kept = new HashSet<>();
        List<EntryData> added = new ArrayList<>();
        for (EntryData item : items) {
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
            if (entry.shared != item.shared()) {
                // Only events that are over still have some: a pledge is no personal tick, nor the reverse.
                em.createStatement("DELETE FROM PackingCheck c WHERE c.entry = :entry")
                        .setParameter("entry", entry).execute();
            } else if (!entry.shared && entry.quantity != item.quantity()) {
                // A personal tick always covers the whole quantity (see saveCheck).
                em.createStatement("UPDATE PackingCheck c SET c.quantity = :quantity, c.packedQuantity = :quantity"
                                + " WHERE c.entry = :entry")
                        .setParameter("quantity", item.quantity()).setParameter("entry", entry).execute();
            }
            applyEntry(entry, item, inventoryOf(item));
        }
        String pledged = existing.values().stream()
                .filter(entry -> !kept.contains(entry.id) && reserved.containsKey(entry.id))
                .map(entry -> "„" + entry.name + "“").sorted().collect(java.util.stream.Collectors.joining(", "));
        if (!pledged.isEmpty() && !Boolean.TRUE.equals(input.discardPledges())) {
            throw new WebApplicationException(Response.status(409).entity(
                    tools.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                            .put("status", "error").put("code", "PLEDGES_LOST")
                            .put("message", "Für " + pledged + " gibt es schon Zusagen oder Haken. Sie gehen verloren,"
                                    + " wenn du die Gegenstände entfernst.")).build());
        }
        list.entries.removeIf(entry -> !kept.contains(entry.id));
        for (EntryData item : added) {
            addEntry(list, item, inventoryOf(item));
        }
    }

    /** Removes one attached list with all its pledges and ticks; it can be attached again afterwards. */
    @Transactional
    public EventList detach(Long eventId, Long listId, User user) {
        Event event = findEvent(eventId, LockModeType.PESSIMISTIC_WRITE);
        if (!canManage(event, user)) {
            throw error(403, "Nur der Event-Ersteller oder ein Moderator darf die Packliste entfernen.");
        }
        PackingList list = lockEventList(eventId, listId);
        lockEntries(list.id);
        em.remove(list);
        em.flush();
        return eventList(event, user);
    }

    private Event findEvent(Long eventId, LockModeType lock) {
        Event event = em.find(Event.class, eventId, lock);
        if (event == null) throw error(404, "Event nicht gefunden.");
        return event;
    }

    /** The lists attached to the event, oldest first, with their items. */
    private List<PackingList> listsForEvent(Long eventId) {
        return em.createQuery("SELECT DISTINCT l FROM PackingList l LEFT JOIN FETCH l.entries i LEFT JOIN FETCH i.inventory"
                        + " WHERE l.event.id = :event ORDER BY l.id", PackingList.class)
                .setParameter("event", eventId).getResultList();
    }

    private PackingList lockEventList(Long eventId, Long listId) {
        PackingList list = listId == null ? null : em.find(PackingList.class, listId, LockModeType.PESSIMISTIC_WRITE);
        if (list == null || list.event == null || !eventId.equals(list.event.getId())) {
            throw error(404, "Diese Packliste gehört nicht (mehr) zu dem Event. Lade die Seite neu.");
        }
        return list;
    }

    private PackingList standardList(String eventTitle) {
        // Existing databases may have several old templates of the same name.
        return em.createQuery("SELECT l FROM PackingList l LEFT JOIN FETCH l.entries i LEFT JOIN FETCH i.inventory"
                        + " WHERE l.id = (SELECT MIN(t.id) FROM PackingList t WHERE t.event IS NULL AND t.assembly = false"
                        + " AND t.name = :title)", PackingList.class)
                .setParameter("title", eventTitle == null ? null : eventTitle.strip()).getSingleResultOrNull();
    }

    private static boolean canManage(Event event, User user) {
        return Roles.isModerator(user.getRole())
                || (event.getCreator() != null && user.getId().equals(event.getCreator().getId()));
    }

    private EventList eventList(Event event, User viewer) {
        List<PackingList> lists = listsForEvent(event.getId());
        PackingList standard = standardList(event.getTitle());
        boolean canManage = canManage(event, viewer);
        Map<Long, List<Contribution>> shared = new HashMap<>();
        Set<Long> checked = new HashSet<>();
        if (!lists.isEmpty() || standard != null) {
            List<Object[]> rows = em.createQuery(
                            "SELECT c.entry.id, c.entry.shared, u.id, u.userName, c.quantity, c.packedQuantity, c.fromInventory"
                                    + " FROM PackingCheck c JOIN c.user u WHERE c.event.id = :event"
                                    + " AND (c.entry.shared = true OR u.id = :viewer) ORDER BY u.userName, c.fromInventory",
                            Object[].class)
                    .setParameter("event", event.getId()).setParameter("viewer", viewer.getId()).getResultList();
            for (Object[] row : rows) {
                Long entryId = (Long) row[0];
                if ((Boolean) row[1]) {
                    shared.computeIfAbsent(entryId, _ -> new ArrayList<>()).add(new Contribution(
                            (String) row[3], viewer.getId().equals(row[2]), (Integer) row[4], (Integer) row[5], (Boolean) row[6]));
                } else {
                    checked.add(entryId);
                }
            }
        }
        List<OfferData> offers = em.createQuery("SELECT o.id, o.name, o.details, u.id, u.userName, o.category"
                        + " FROM PackingOffer o JOIN o.user u WHERE o.event.id = :event ORDER BY o.id", Object[].class)
                .setParameter("event", event.getId()).getResultList().stream()
                .map(row -> new OfferData((Long) row[0], (String) row[1], (String) row[2],
                        (String) row[4], viewer.getId().equals(row[3]), (String) row[5])).toList();
        List<AttachedList> attached = lists.stream()
                .map(l -> new AttachedList(l.id, l.name, l.category, l.assembly, eventEntries(l, shared, checked),
                        revision(l, l.entries)))
                .toList();
        return new EventList(event.getTitle(), canManage && lists.size() < MAX_EVENT_LISTS, canManage, attached,
                standard == null ? null : standard.name, eventEntries(standard, shared, checked), offers);
    }

    private static List<EventEntry> eventEntries(PackingList list, Map<Long, List<Contribution>> shared, Set<Long> checked) {
        return list == null ? List.of() : list.entries.stream()
                .map(entry -> new EventEntry(entry.id, entry.name, entry.quantity, entry.shared,
                        entry.inventory == null ? null : entry.inventory.id,
                        entry.inventory == null ? null : entry.inventory.storageLocation,
                        entry.inventory == null ? null : entry.inventory.quantity,
                        checked.contains(entry.id), shared.getOrDefault(entry.id, List.of()), entry.category,
                        entry.inventory == null ? null : entry.inventory.category, materialSetOf(entry)))
                .toList();
    }

    @Transactional
    public EventList saveOffer(Long eventId, Long offerId, User user, OfferInput input) {
        if (input == null) throw error(400, "Mitbringsel fehlt.");
        String name = requiredText(input.name(), 150, "Bezeichnung");
        String details = optionalText(input.details(), 200, "Menge oder Details");
        Event event = findEvent(eventId, LockModeType.PESSIMISTIC_READ);
        PackingOffer offer = offerId == null ? new PackingOffer() : ownOffer(eventId, offerId, user);
        offer.name = name;
        offer.details = details;
        offer.category = optionalText(input.category(), 100, "Kategorie");
        if (offerId == null) {
            offer.event = event;
            offer.user = em.getReference(User.class, user.getId());
            em.persist(offer);
        }
        em.flush();
        return eventList(event, user);
    }

    @Transactional
    public EventList deleteOffer(Long eventId, Long offerId, User user) {
        Event event = findEvent(eventId, LockModeType.PESSIMISTIC_READ);
        em.remove(ownOffer(eventId, offerId, user));
        em.flush();
        return eventList(event, user);
    }

    private PackingOffer ownOffer(Long eventId, Long offerId, User user) {
        PackingOffer offer = em.createQuery("FROM PackingOffer o WHERE o.id = :id AND o.event.id = :event"
                        + " AND o.user.id = :user", PackingOffer.class)
                .setParameter("id", offerId).setParameter("event", eventId).setParameter("user", user.getId())
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).getSingleResultOrNull();
        if (offer == null) throw error(404, "Eigenes Mitbringsel für dieses Event nicht gefunden.");
        return offer;
    }

    @Transactional
    public EventList saveCheck(Long eventId, Long entryId, User user, CheckInput input) {
        if (input == null || input.quantity() < 0 || input.quantity() > MAX_QUANTITY
                || input.packedQuantity() < 0 || input.packedQuantity() > input.quantity()) {
            throw error(400, "Die gepackte Menge muss zwischen null und der zugesagten Menge liegen.");
        }
        // Take the entry lock before the first snapshot read so concurrent reservations see
        // the last committed quantities, including under MariaDB's repeatable-read isolation.
        Event event = findEvent(eventId, LockModeType.PESSIMISTIC_READ);
        PackingEntry entry = em.find(PackingEntry.class, entryId, LockModeType.PESSIMISTIC_WRITE);
        PackingList standard = standardList(event.getTitle());
        boolean attached = entry != null && entry.list.event != null && eventId.equals(entry.list.event.getId());
        if (entry == null || !(attached || (standard != null && standard.entries.contains(entry)))) {
            throw error(404, "Gegenstand auf der Packliste nicht gefunden.");
        }
        if (!entry.shared && (input.fromInventory() || input.packedQuantity() != input.quantity()
                || (input.quantity() != 0 && input.quantity() != entry.quantity))) {
            throw error(400, "Persönliche Gegenstände können abgehakt oder wieder geöffnet werden.");
        }

        List<PackingCheck> checks = em.createQuery("FROM PackingCheck c WHERE c.entry.id = :entry"
                        + " AND c.event.id = :event AND (c.entry.shared = true OR c.user.id = :user)", PackingCheck.class)
                .setParameter("entry", entryId).setParameter("event", eventId).setParameter("user", user.getId()).getResultList();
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
            check.event = event;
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
        Map<Long, PackingProgress> progress = new HashMap<>();
        addProgress(progress, em.createQuery("SELECT e.id, l.name, i.quantity, SUM(c.packedQuantity)"
                        + " FROM Event e JOIN PackingList l ON l.event IS NULL AND l.assembly = false"
                        + " AND l.name = e.title"
                        + " LEFT JOIN l.entries i ON i.shared = true"
                        + " LEFT JOIN PackingCheck c ON c.entry = i AND c.event.id = e.id WHERE e.id IN :events"
                        + " AND l.id = (SELECT MIN(t.id) FROM PackingList t WHERE t.event IS NULL AND t.assembly = false"
                        + " AND t.name = e.title)"
                        + " GROUP BY e.id, l.name, i.id, i.quantity", Object[].class)
                .setParameter("events", eventIds).getResultList());
        addProgress(progress, em.createQuery("SELECT l.event.id, l.name, i.quantity, SUM(c.packedQuantity)"
                        + " FROM PackingList l LEFT JOIN l.entries i ON i.shared = true"
                        + " LEFT JOIN PackingCheck c ON c.entry = i AND c.event.id = l.event.id"
                        + " WHERE l.event.id IN :events"
                        + " GROUP BY l.event.id, l.name, i.id, i.quantity", Object[].class)
                .setParameter("events", eventIds).getResultList());
        return progress;
    }

    private static void addProgress(Map<Long, PackingProgress> progress, List<Object[]> rows) {
        for (Object[] row : rows) {
            int required = row[2] == null ? 0 : (Integer) row[2];
            long packed = row[3] == null ? 0 : (Long) row[3];
            progress.merge((Long) row[0], new PackingProgress((String) row[1], required, packed),
                    (a, b) -> new PackingProgress(a.name(), a.sharedRequired() + b.sharedRequired(),
                            a.sharedPacked() + b.sharedPacked()));
        }
    }

    private static BigDecimal checkedPrice(BigDecimal price, BigDecimal max, int scale) {
        if (price != null && (price.signum() < 0 || price.stripTrailingZeros().scale() > scale
                || price.compareTo(max) > 0)) {
            throw error(400, "Ungültiger Preis.");
        }
        return price;
    }

    /** Plain-text list names are trimmed before the equality join with event titles. */
    private static String requiredListName(String value, int limit, String field) {
        String text = optionalText(value, limit, field);
        if (text == null) throw error(400, field + " fehlt.");
        return text;
    }

    private static String requiredListName(String value, String field) {
        return requiredListName(value, 150, field);
    }

    /** A required text field (names and locations): HTML is stripped as in post titles before the checks. */
    private static String requiredText(String value, int limit, String field) {
        String text = optionalText(value, limit, field);
        if (text == null) throw error(400, field + " fehlt.");
        return text;
    }

    private static String optionalText(String value, int limit, String field) {
        if (value == null || value.isBlank()) return null;
        String text = tools.HtmlSanitizer.plainText(value);
        if (text.isBlank()) return null;
        if (text.length() > limit) throw error(400, field + " darf höchstens " + limit + " Zeichen lang sein.");
        return text;
    }

    private static WebApplicationException error(int status, String message) {
        return new WebApplicationException(Response.status(status).entity(message).build());
    }
}
