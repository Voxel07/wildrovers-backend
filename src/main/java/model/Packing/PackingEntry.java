package model.Packing;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

@Entity
@Table(name = "PACKING_ENTRY")
public class PackingEntry {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "list_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    public PackingList list;

    @Column(nullable = false, length = 150)
    public String name;

    @Column(length = 100)
    public String category;

    @Column(name = "material_set_group")
    public Integer materialSetGroup;

    @Column(name = "material_set_name", length = 150)
    public String materialSetName;

    @Column(nullable = false)
    public int quantity;

    @Column(name = "is_shared", nullable = false)
    public boolean shared;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "inventory_id")
    @OnDelete(action = OnDeleteAction.SET_NULL)
    public InventoryItem inventory;
}
