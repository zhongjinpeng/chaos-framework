package com.chaos.examples.mall.inventory.domain.model.skuinventory;

import com.chaos.domain.model.AggregateRoot;
import com.chaos.domain.model.DomainException;
import java.util.Objects;

/**
 * 库存子模块内部聚合根（仅限 {@code mall-inventory} 内部访问）。
 *
 * @author Michael
 * @since 1.0.0
 */
public class SkuInventory extends AggregateRoot<String> {

    private final String skuCode;

    private int available;

    public SkuInventory(String skuCode, int initialAvailable) {
        this.skuCode = Objects.requireNonNull(skuCode, "skuCode must not be null");
        if (initialAvailable < 0) {
            throw new DomainException("initialAvailable must not be negative");
        }
        this.available = initialAvailable;
    }

    @Override
    public String id() {
        return skuCode;
    }

    /**
     * 扣减可用库存。
     */
    public synchronized int deduct(int quantity) {
        if (quantity <= 0) {
            throw new DomainException("deduct quantity must be positive");
        }
        if (available < quantity) {
            throw new DomainException("insufficient stock for sku: " + skuCode);
        }
        available -= quantity;
        return available;
    }

    /**
     * 归还库存。
     */
    public synchronized int restore(int quantity) {
        if (quantity <= 0) {
            throw new DomainException("restore quantity must be positive");
        }
        available += quantity;
        return available;
    }

    public synchronized int available() {
        return available;
    }
}
