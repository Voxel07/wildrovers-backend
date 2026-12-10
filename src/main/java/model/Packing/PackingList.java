package model.Packing;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import model.Event;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.util.ArrayList;
import java.util.List;

/**
 * Templates and assemblies (Materialsets) have no event. Only templates supply automatic standard
 * items, to the events with their name. A list with an event is a copy of a template or set that
 * was attached to that event; an event can have several.
 */
@Entity
@Table(name = "PACKING_LIST", indexes = @jakarta.persistence.Index(name = "IDX_PACKING_LIST_NAME", columnList = "name"))
public class PackingList {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(nullable = false, length = 150)
    public String name;

    @Column(length = 100)
    public String category;

    @Column(name = "is_assembly", nullable = false)
    public boolean assembly;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "event_id")
    @OnDelete(action = OnDeleteAction.CASCADE)
    public Event event;

    @OneToMany(mappedBy = "list", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("id")
    public List<PackingEntry> entries = new ArrayList<>();
}
