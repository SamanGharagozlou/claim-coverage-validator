package io.github.samangharagozlou.claimcoverage;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static io.github.samangharagozlou.claimcoverage.Assessment.Source;
import static java.nio.charset.StandardCharsets.UTF_8;

final class DocumentStore {
    record Document(String id, Source source, String text) {}

    static final class TooLarge extends RuntimeException {}
    static final class Full extends RuntimeException {}

    private final Map<String, Document> originals = new HashMap<>();
    private final int maxDocuments;
    private final int maxDocumentBytes;
    private final long maxStoredBytes;
    private long storedBytes;

    DocumentStore(int maxDocuments, int maxDocumentBytes, long maxStoredBytes) {
        if (maxDocuments < 1 || maxDocumentBytes < 1 || maxStoredBytes < maxDocumentBytes) {
            throw new IllegalArgumentException("Positive limits must allow at least one full-size document");
        }
        this.maxDocuments = maxDocuments;
        this.maxDocumentBytes = maxDocumentBytes;
        this.maxStoredBytes = maxStoredBytes;
    }

    String save(Source source, String text) {
        int bytes = text.getBytes(UTF_8).length;
        if (bytes > maxDocumentBytes) throw new TooLarge();
        String id = UUID.randomUUID().toString();
        // Both limits and the write share one lock. Parsing and review run outside it.
        synchronized (this) {
            if (originals.size() >= maxDocuments || bytes > maxStoredBytes - storedBytes) throw new Full();
            originals.put(id, new Document(id, source, text));
            storedBytes += bytes;
        }
        return id;
    }

    synchronized Optional<Document> find(String id, Source source) {
        return Optional.ofNullable(originals.get(id)).filter(document -> document.source() == source);
    }
}
