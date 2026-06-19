package com.learn.ecommerce.order;

public enum OrderStatus {
    PENDING,    // created, awaiting payment/processing
    CONFIRMED,  // stock reserved, payment ok
    SHIPPED,
    DELIVERED,
    CANCELLED
}
