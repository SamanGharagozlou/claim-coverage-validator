package io.github.samangharagozlou.claimcoverage;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static io.github.samangharagozlou.claimcoverage.DocumentStore.Source.*;
import static org.junit.jupiter.api.Assertions.*;

class DocumentStoreTest {
    @Test
    void rejectsInvalidLimits() {
        assertThrows(IllegalArgumentException.class, () -> new DocumentStore(0, 4, 8));
        assertThrows(IllegalArgumentException.class, () -> new DocumentStore(1, 0, 8));
        assertThrows(IllegalArgumentException.class, () -> new DocumentStore(1, 4, 3));
    }

    @Test
    void utf8LimitIsInclusiveAndRejectedUploadsDoNotConsumeSpace() {
        var store = new DocumentStore(2, 4, 5);
        assertThrows(DocumentStore.TooLarge.class, () -> store.save(POLICY, "€ab"));
        String policy = store.save(POLICY, "€a");
        assertThrows(DocumentStore.Full.class, () -> store.save(CLAIM, "é"));
        String claim = store.save(CLAIM, "x");
        assertEquals("€a", store.find(policy, POLICY).orElseThrow().text());
        assertEquals("x", store.find(claim, CLAIM).orElseThrow().text());
        assertTrue(store.find(claim, POLICY).isEmpty());
    }

    @Test
    void duplicateUploadsHaveDistinctIdsAndCountAgainstTheSameQuota() {
        var store = new DocumentStore(2, 10, 100);
        String first = store.save(CLAIM, "same");
        String second = store.save(CLAIM, "same");
        assertNotEquals(first, second);
        assertThrows(DocumentStore.Full.class, () -> store.save(POLICY, "a"));
        assertTrue(store.find(first, CLAIM).isPresent());
        assertTrue(store.find(second, CLAIM).isPresent());
    }

    @Test
    void concurrentUploadsCannotOverrunTheLastSlot() throws Exception {
        race(new DocumentStore(2, 4, 1024));
    }

    @Test
    void concurrentUploadsCannotOverrunTheRemainingBytes() throws Exception {
        race(new DocumentStore(100, 4, 7));
    }

    private void race(DocumentStore store) throws Exception {
        String original = store.save(POLICY, "base");
        var gate = new CountDownLatch(1);
        var writes = new ArrayList<Future<String>>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 32; i++) {
                writes.add(pool.submit(() -> {
                    gate.await();
                    try {
                        return store.save(CLAIM, "€");
                    } catch (DocumentStore.Full expected) {
                        return null;
                    }
                }));
            }
            gate.countDown();
            var successes = new ArrayList<String>();
            for (var write : writes) {
                String id = write.get(5, TimeUnit.SECONDS);
                if (id != null) successes.add(id);
            }
            assertEquals(1, successes.size());
            assertEquals("€", store.find(successes.getFirst(), CLAIM).orElseThrow().text());
            assertEquals("base", store.find(original, POLICY).orElseThrow().text());
        }
    }
}
