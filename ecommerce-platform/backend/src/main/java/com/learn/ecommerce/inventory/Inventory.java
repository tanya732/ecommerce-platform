package com.learn.ecommerce.inventory;

import jakarta.persistence.*;
import lombok.*;

/**
 * Stock level for a product. Kept in its own table (1:1 with product) so that
 * high-frequency stock updates don't contend with product catalog reads.
 */
@Entity
@Table(name = "inventory")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor @Builder
public class Inventory {

    @Id
    private Long productId; // shared PK with product

    @Column(nullable = false)
    private int availableQuantity;

    @Column(nullable = false)
    private int reservedQuantity;

    @Version
    private Long version;
}
