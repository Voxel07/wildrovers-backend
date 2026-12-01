package model.Packing;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.LocalDate;

@Entity
@Table(name = "PACKING_INVENTORY")
public class InventoryItem {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(nullable = false, length = 150)
    public String name;

    @Column(length = 100)
    public String category;

    @Column(nullable = false)
    public int quantity;

    @Column(name = "storage_location", nullable = false, length = 200)
    public String storageLocation;

    @Column(name = "purchase_date")
    public LocalDate purchaseDate;

    @Column(name = "purchase_location", length = 200)
    public String purchaseLocation;

    @Column(name = "purchase_price", precision = 12, scale = 2)
    public BigDecimal purchasePrice;

    @Column(name = "unit_price", precision = 16, scale = 6)
    public BigDecimal unitPrice;
}
