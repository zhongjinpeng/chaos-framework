package com.chaos.ai.rag;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * 进程内向量存储，逐条计算相似度；重启后丢失，只适用于开发与测试。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class InMemoryVectorStore implements VectorStore {

    private final Map<Collection, Map<String, List<Entry>>> data = new LinkedHashMap<>();
    private final ReadWriteLock lock = new ReentrantReadWriteLock();

    @Override
    public void replace(Collection collection, String documentId, List<Entry> entries) {
        lock.writeLock().lock();
        try {
            remove(collection, documentId);
            if (!entries.isEmpty()) {
                data.computeIfAbsent(collection, key -> new LinkedHashMap<>()).put(documentId, List.copyOf(entries));
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public int delete(Collection collection, String documentId) {
        lock.writeLock().lock();
        try {
            return remove(collection, documentId);
        } finally {
            lock.writeLock().unlock();
        }
    }

    private int remove(Collection collection, String documentId) {
        int removed = 0;
        for (Map.Entry<Collection, Map<String, List<Entry>>> entry : data.entrySet()) {
            if (entry.getKey().tenantId().equals(collection.tenantId())
                    && entry.getKey().knowledgeBase().equals(collection.knowledgeBase())) {
                List<Entry> chunks = entry.getValue().remove(documentId);
                removed += chunks == null ? 0 : chunks.size();
            }
        }
        return removed;
    }

    @Override
    public List<KnowledgeHit> search(Query query) {
        List<KnowledgeHit> hits = new ArrayList<>();
        lock.readLock().lock();
        try {
            for (List<Entry> entries : data.getOrDefault(query.collection(), Map.of()).values()) {
                for (Entry entry : entries) {
                    KnowledgeChunk chunk = entry.chunk();
                    boolean visible = query.access().unrestricted()
                            || !Collections.disjoint(chunk.readers(), query.access().readers());
                    if (visible && chunk.metadata().entrySet().containsAll(query.metadata().entrySet())) {
                        double score = cosine(entry.vector(), query.vector());
                        if (score >= query.minScore()) {
                            hits.add(new KnowledgeHit(chunk, score));
                        }
                    }
                }
            }
        } finally {
            lock.readLock().unlock();
        }
        return hits.stream().sorted(Comparator.comparingDouble(KnowledgeHit::score).reversed())
                .limit(query.topK()).toList();
    }

    private static double cosine(float[] a, float[] b) {
        if (a.length != b.length) {
            throw new IllegalArgumentException("vector dimensions differ: " + a.length + " and " + b.length);
        }
        double dot = 0;
        double normA = 0;
        double normB = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        return normA == 0 || normB == 0 ? 0 : dot / Math.sqrt(normA * normB);
    }
}
