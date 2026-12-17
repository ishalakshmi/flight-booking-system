package com.aero.model;

import java.math.BigDecimal;

public record Meal(
    Long id,
    String name,
    String category,
    String description,
    BigDecimal price,
    String ingredients,
    boolean available,
    String imageUrl
) {}
