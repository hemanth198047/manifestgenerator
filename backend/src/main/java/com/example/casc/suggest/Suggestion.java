package com.example.casc.suggest;

/** One proposed value with the level of confidence, a score between 0 and 1 and the evidence in words. */
public record Suggestion(String value, Confidence confidence, double score, String why) {}
