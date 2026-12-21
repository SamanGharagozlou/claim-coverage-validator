package io.github.samangharagozlou.claimcoverage.llm;

/** A model that can both analyse a claim and challenge a payout. */
public interface ClaimModel extends ClaimAnalyzer, ClaimChallenger {}
