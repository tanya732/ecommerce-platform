package com.learn.ecommerce.order;

import com.learn.ecommerce.common.exception.ApiExceptions;
import com.learn.ecommerce.config.CacheConfig;
import com.learn.ecommerce.inventory.Inventory;
import com.learn.ecommerce.inventory.InventoryRepository;
import com.learn.ecommerce.messaging.event.OrderEvents;
import com.learn.ecommerce.messaging.outbox.OutboxAppender;
import com.learn.ecommerce.order.dto.OrderDtos.*;
import com.learn.ecommerce.product.Product;
import com.learn.ecommerce.product.ProductRepository;
import io.micrometer.core.annotation.Timed;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.annotation.Observed;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@Service
@RequiredArgsConstructor
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository orderRepository;
    private final ProductRepository productRepository;
    private final InventoryRepository inventoryRepository;
    private final CacheManager cacheManager;
    private final OutboxAppender outboxAppender;
    private final MeterRegistry meterRegistry;

    // Business metrics (Phase 5). They appear in /actuator/prometheus and feed
    // the Grafana dashboards. Counters are created up front so they exist at 0
    // before the first order — otherwise a panel reads "No data" until an event
    // fires, which looks like a broken dashboard.
    private Counter ordersPlaced;
    private Counter ordersRejectedStock;

    @PostConstruct
    void initMetrics() {
        ordersPlaced = Counter.builder("orders.placed")
                .description("Orders successfully placed")
                .register(meterRegistry);
        ordersRejectedStock = Counter.builder("orders.rejected")
                .description("Orders rejected due to insufficient stock")
                .tag("reason", "insufficient_stock")
                .register(meterRegistry);
    }

    /**
     * Place an order. The whole method is one transaction:
     *   1. lock + decrement inventory for each line (SELECT ... FOR UPDATE)
     *   2. build the order with captured prices
     *   3. persist the order
     *   4. append an OrderPlaced event to the OUTBOX (Phase 3)
     * Steps 3 and 4 commit atomically (same DB). The OutboxPoller later relays
     * the event to Kafka, where async processors pick it up. This is how the
     * synchronous write path stays fast while downstream work happens later.
     *
     * The order is created PENDING; an async consumer transitions it to
     * CONFIRMED (see OrderProcessingConsumer), demonstrating event-driven state
     * progression rather than doing everything inline.
     *
     * @Observed gives this method a dedicated span (visible in Zipkin) AND a
     * timer named "order.place" (visible in Prometheus/Grafana) in one shot —
     * see ObservabilityConfig for the aspect that makes the annotation work.
     */
    @Observed(name = "order.place", contextualName = "place-order")
    @Timed(value = "order.place", description = "Time spent placing an order")
    @Transactional
    public OrderResponse placeOrder(String customerId, CreateOrderRequest req) {
        Order order = Order.builder()
                .customerId(customerId)
                .status(OrderStatus.PENDING)
                .totalAmount(BigDecimal.ZERO)
                .build();

        BigDecimal total = BigDecimal.ZERO;

        for (OrderLineRequest line : req.items()) {
            Product product = productRepository.findById(line.productId())
                    .orElseThrow(() -> new ApiExceptions.NotFoundException(
                            "Product not found: " + line.productId()));

            // Pessimistic lock so concurrent orders can't oversell.
            Inventory inv = inventoryRepository.findByIdForUpdate(line.productId())
                    .orElseThrow(() -> new ApiExceptions.NotFoundException(
                            "Inventory not found: " + line.productId()));

            if (inv.getAvailableQuantity() < line.quantity()) {
                ordersRejectedStock.increment();
                log.warn("Order rejected: insufficient stock product={} have={} need={}",
                        line.productId(), inv.getAvailableQuantity(), line.quantity());
                throw new ApiExceptions.InsufficientStockException(
                        "Not enough stock for product " + line.productId()
                                + " (have " + inv.getAvailableQuantity()
                                + ", need " + line.quantity() + ")");
            }
            inv.setAvailableQuantity(inv.getAvailableQuantity() - line.quantity());

            OrderItem item = OrderItem.builder()
                    .productId(product.getId())
                    .quantity(line.quantity())
                    .unitPrice(product.getPrice())
                    .build();
            order.addItem(item);

            total = total.add(product.getPrice().multiply(BigDecimal.valueOf(line.quantity())));
        }

        order.setTotalAmount(total);
        Order saved = orderRepository.save(order);

        // Emit OrderPlaced into the outbox — same transaction as the save above.
        List<OrderEvents.OrderLine> eventItems = saved.getItems().stream()
                .map(i -> new OrderEvents.OrderLine(i.getProductId(), i.getQuantity(), i.getUnitPrice()))
                .toList();
        OrderEvents.OrderPlaced placed = new OrderEvents.OrderPlaced(
                OutboxAppender.newEventId(), saved.getId(), saved.getCustomerId(),
                saved.getTotalAmount(), eventItems, Instant.now());
        outboxAppender.append("ORDER", String.valueOf(saved.getId()),
                OrderEvents.Type.ORDER_PLACED.name(), placed.eventId(), placed);

        // Stock changed, so any cached view of these products is now stale.
        // Evict the per-product entries and the whole catalog listing so the
        // next read reflects real stock. (Declarative @CacheEvict can't easily
        // target a dynamic set of keys, so we evict programmatically here.)
        evictProductCaches(req.items().stream().map(OrderLineRequest::productId).toList());

        ordersPlaced.increment();
        // Structured fields (orderId, customerId, total) ride along in the JSON
        // log via the message args, and the line is auto-stamped with the active
        // traceId so it can be correlated with the Zipkin trace.
        log.info("Order placed orderId={} customerId={} total={} lines={}",
                saved.getId(), customerId, total, req.items().size());

        return toResponse(saved);
    }

    /**
     * Transition PENDING → CONFIRMED, driven by the async consumer reacting to
     * OrderPlaced. Emits an OrderConfirmed event (outbox) so the read model and
     * any future consumers learn about the new state.
     */
    @Transactional
    public void confirmOrder(Long orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiExceptions.NotFoundException("Order not found: " + orderId));

        // Idempotent: if already past PENDING, do nothing (the event may be
        // redelivered under at-least-once semantics).
        if (order.getStatus() != OrderStatus.PENDING) return;

        order.setStatus(OrderStatus.CONFIRMED);

        OrderEvents.OrderConfirmed confirmed = new OrderEvents.OrderConfirmed(
                OutboxAppender.newEventId(), order.getId(), order.getCustomerId(), Instant.now());
        outboxAppender.append("ORDER", String.valueOf(order.getId()),
                OrderEvents.Type.ORDER_CONFIRMED.name(), confirmed.eventId(), confirmed);
    }

    private void evictProductCaches(List<Long> productIds) {
        Cache productCache = cacheManager.getCache(CacheConfig.PRODUCT_CACHE);
        if (productCache != null) {
            productIds.forEach(productCache::evict);
        }
        Cache listCache = cacheManager.getCache(CacheConfig.PRODUCT_LIST_CACHE);
        if (listCache != null) {
            listCache.clear();
        }
    }

    /**
     * Ownership enforced here in the service (defense in depth alongside the
     * controller's @PreAuthorize): a non-admin may only read their own order.
     * We throw NotFound rather than Forbidden so we don't reveal that an order
     * with this id exists for some other customer.
     */
    @Transactional(readOnly = true)
    public OrderResponse findById(Long id, String requesterId, boolean isAdmin) {
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new ApiExceptions.NotFoundException("Order not found: " + id));
        if (!isAdmin && !order.getCustomerId().equals(requesterId)) {
            throw new ApiExceptions.NotFoundException("Order not found: " + id);
        }
        return toResponse(order);
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> findByCustomer(String customerId) {
        return orderRepository.findByCustomerIdOrderByCreatedAtDesc(customerId)
                .stream().map(this::toResponse).toList();
    }

    private OrderResponse toResponse(Order order) {
        List<OrderLineResponse> items = order.getItems().stream()
                .map(i -> new OrderLineResponse(i.getProductId(), i.getQuantity(), i.getUnitPrice()))
                .toList();
        return new OrderResponse(order.getId(), order.getCustomerId(), order.getStatus(),
                order.getTotalAmount(), items, order.getCreatedAt());
    }
}
