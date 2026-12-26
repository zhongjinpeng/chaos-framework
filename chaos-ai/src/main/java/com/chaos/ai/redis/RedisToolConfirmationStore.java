package com.chaos.ai.redis;

import com.chaos.ai.support.ToolConfirmation;
import com.chaos.ai.support.ToolConfirmationOutcome;
import com.chaos.ai.support.ToolConfirmationStore;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * Redis 存储，多实例共享。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class RedisToolConfirmationStore implements ToolConfirmationStore {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private final RedissonClient redissonClient;
    private final String keyPrefix;

    public RedisToolConfirmationStore(RedissonClient redissonClient, String keyPrefix) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient");
        this.keyPrefix = Objects.requireNonNull(keyPrefix, "keyPrefix");
    }

    @Override
    public void save(ToolConfirmation confirmation, Duration ttl) {
        bucket(confirmation.id()).set(MAPPER.writeValueAsString(confirmation), ttl);
    }

    @Override
    public Optional<ToolConfirmation> find(String id) {
        return Optional.ofNullable(bucket(id).get()).map(json -> MAPPER.readValue(json, ToolConfirmation.class));
    }

    @Override
    public boolean remove(String id) {
        return bucket(id).delete();
    }

    @Override
    public void saveOutcome(ToolConfirmationOutcome outcome, Duration ttl) {
        bucket("outcome:" + outcome.confirmationId()).set(MAPPER.writeValueAsString(outcome), ttl);
    }

    @Override
    public Optional<ToolConfirmationOutcome> findOutcome(String id) {
        return Optional.ofNullable(bucket("outcome:" + id).get())
                .map(json -> MAPPER.readValue(json, ToolConfirmationOutcome.class));
    }

    private RBucket<String> bucket(String id) {
        return redissonClient.getBucket(keyPrefix + id, StringCodec.INSTANCE);
    }
}
