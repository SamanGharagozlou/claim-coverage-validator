package io.github.samangharagozlou.claimcoverage;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static io.github.samangharagozlou.claimcoverage.Assessment.Source;

final class DocumentStore {
    record Document(String id, Source source, String text) {}

    private final Map<String, Document> originals = new ConcurrentHashMap<>();

    String save(Source source, String text) {
        String id = UUID.randomUUID().toString();
        originals.put(id, new Document(id, source, text));
        return id;
    }

    Optional<Document> find(String id, Source source) {
        return Optional.ofNullable(originals.get(id)).filter(document -> document.source() == source);
    }
}
