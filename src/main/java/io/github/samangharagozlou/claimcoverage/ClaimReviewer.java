package io.github.samangharagozlou.claimcoverage;

import java.util.List;

/** Only claim passages cross this boundary. The provider cannot propose a decision. */
@FunctionalInterface
interface ClaimReviewer {
    int MAX_FINDINGS = 6;

    enum Topic { PAID_WORK, WRITTEN_ENDORSEMENT, THIRD_PARTY_INSURANCE }
    enum Actor { DRIVER, THIRD_PARTY, UNKNOWN }
    enum Polarity { AFFIRMED, NEGATED, UNKNOWN }
    enum Time { AT_INCIDENT, BEFORE_INCIDENT, AFTER_INCIDENT, UNKNOWN }

    record Passage(int line, String text) {}
    record Finding(Topic topic, Actor actor, Polarity polarity, Time time, int line, String quote) {}

    List<Finding> extract(List<Passage> passages);
}
