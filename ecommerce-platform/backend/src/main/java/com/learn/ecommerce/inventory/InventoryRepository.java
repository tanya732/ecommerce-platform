package com.learn.ecommerce.inventory;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface InventoryRepository extends JpaRepository<Inventory, Long> {

    /**
     * Pessimistic write lock (SELECT ... FOR UPDATE). When two orders race to
     * buy the last unit, the DB serializes them so we never oversell. This is
     * the database-level locking primitive; Phase 2 contrasts it with a Redis
     * distributed lock that works across services that don't share a DB.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Inventory i where i.productId = :productId")
    Optional<Inventory> findByIdForUpdate(@Param("productId") Long productId);
}
