package com.aero.model;

public record SafetyAdvisory(
    Long id,
    String category,
    String title,
    String content,
    String severity,
    String sourceLabel
) {}
