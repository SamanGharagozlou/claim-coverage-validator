package io.github.samangharagozlou.claimcoverage.llm;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Test double for the model. Replies come from canned JSON and pass through the same strict
 * parser as production, so malformed canned output fails exactly like malformed model output.
 */
public final class FakeClaimAnalyzer implements ClaimAnalyzer {
    public record Call(String policyText, String claimText) {}

    private final Deque<Supplier<ClaimAnalysis>> queued = new ConcurrentLinkedDeque<>();
    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private volatile Supplier<ClaimAnalysis> fallback = () -> {
        throw new AssertionError("FakeClaimAnalyzer has no reply configured");
    };

    /** Next call returns this JSON (parsed strictly). */
    public FakeClaimAnalyzer thenJson(String json) {
        queued.add(() -> AnalysisJson.parse(json));
        return this;
    }

    /** Next call throws this failure. */
    public FakeClaimAnalyzer thenFail(AnalyzerException.Kind kind) {
        queued.add(() -> {
            throw new AnalyzerException(kind, "fake " + kind);
        });
        return this;
    }

    /** Every call without a queued reply returns this JSON. */
    public FakeClaimAnalyzer alwaysJson(String json) {
        fallback = () -> AnalysisJson.parse(json);
        return this;
    }

    @Override
    public ClaimAnalysis analyze(String policyText, String claimText) {
        calls.add(new Call(policyText, claimText));
        var next = queued.poll();
        return (next == null ? fallback : next).get();
    }

    public List<Call> calls() {
        return List.copyOf(calls);
    }

    public void reset() {
        queued.clear();
        calls.clear();
    }

    /** Reads src/test/resources/fixtures/{name}. */
    public static String fixture(String name) {
        try (InputStream in = FakeClaimAnalyzer.class.getResourceAsStream("/fixtures/" + name)) {
            if (in == null) throw new IllegalArgumentException("Missing fixture " + name);
            return new String(in.readAllBytes(), UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
