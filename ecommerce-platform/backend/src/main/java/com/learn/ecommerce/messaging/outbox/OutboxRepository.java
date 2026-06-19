package com.learn.ecommerce.messaging.outbox;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface OutboxRepository extends JpaRepository<OutboxEvent, Long> {

    // Oldest-first batch of unpublished events for the poller to ship.
    // Ordering by id preserves the sequence in which events were produced.
    @Query("select e from OutboxEvent e where e.published = false order by e.id asc")
    List<OutboxEvent> findUnpublished(Pageable pageable);
}
