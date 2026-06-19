package com.learn.ecommerce.product;

import com.learn.ecommerce.common.exception.ApiExceptions;
import com.learn.ecommerce.config.CacheConfig;
import com.learn.ecommerce.inventory.Inventory;
import com.learn.ecommerce.inventory.InventoryRepository;
import com.learn.ecommerce.product.dto.ProductDtos.*;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class ProductService {

    private final ProductRepository productRepository;
    private final InventoryRepository inventoryRepository;

    /**
     * Creating a product + its inventory row must be atomic: either both rows
     * exist or neither does. @Transactional wraps both inserts in one DB
     * transaction that rolls back entirely on any failure.
     *
     * @CacheEvict on the list cache: a new product invalidates any cached
     * catalog listing. We don't pre-populate the single-product cache here —
     * it'll be filled lazily on the first read.
     */
    @CacheEvict(cacheNames = CacheConfig.PRODUCT_LIST_CACHE, allEntries = true)
    @Transactional
    public ProductResponse create(CreateProductRequest req) {
        if (productRepository.existsBySku(req.sku())) {
            throw new ApiExceptions.ConflictException("SKU already exists: " + req.sku());
        }
        Product product = Product.builder()
                .name(req.name())
                .description(req.description())
                .price(req.price())
                .sku(req.sku())
                .build();
        product = productRepository.save(product);

        Inventory inventory = Inventory.builder()
                .productId(product.getId())
                .availableQuantity(req.initialQuantity())
                .reservedQuantity(0)
                .build();
        inventoryRepository.save(inventory);

        return toResponse(product, inventory.getAvailableQuantity());
    }

    /**
     * @Cacheable: the first call hits Postgres and stores the result in Redis
     * under cache "productList"; subsequent calls within the TTL return straight
     * from Redis without touching the DB. The catalog is read far more often
     * than it changes, so this removes the dominant read load from Postgres.
     *
     * Caveat: cached listings show a snapshot of stock. For exact stock the
     * client reads a single product (shorter-lived data) or we rely on the
     * order path, which always re-reads inventory under a lock before selling.
     */
    @Cacheable(cacheNames = CacheConfig.PRODUCT_LIST_CACHE)
    @Transactional(readOnly = true)
    public List<ProductResponse> findAll() {
        return productRepository.findAll().stream()
                .map(p -> toResponse(p, inventoryRepository.findById(p.getId())
                        .map(Inventory::getAvailableQuantity).orElse(0)))
                .toList();
    }

    // key = the product id; each product gets its own Redis entry.
    @Cacheable(cacheNames = CacheConfig.PRODUCT_CACHE, key = "#id")
    @Transactional(readOnly = true)
    public ProductResponse findById(Long id) {
        Product p = productRepository.findById(id)
                .orElseThrow(() -> new ApiExceptions.NotFoundException("Product not found: " + id));
        int qty = inventoryRepository.findById(id).map(Inventory::getAvailableQuantity).orElse(0);
        return toResponse(p, qty);
    }

    private ProductResponse toResponse(Product p, int qty) {
        return new ProductResponse(p.getId(), p.getName(), p.getDescription(),
                p.getPrice(), p.getSku(), qty, p.getCreatedAt());
    }
}
