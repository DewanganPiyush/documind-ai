package com.documind.chat.dto;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

/**
 * Validates {@link TrimmedSize}. Returns {@code true} for {@code null} or blank values so {@code @NotBlank}
 * produces a single required-field validation error without duplicate messages.
 */
public class TrimmedSizeValidator implements ConstraintValidator<TrimmedSize, String> {

    private int min;
    private int max;

    @Override
    public void initialize(TrimmedSize annotation) {
        this.min = annotation.min();
        this.max = annotation.max();
    }

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        if (value == null || value.isBlank()) {
            return true;
        }
        int length = value.trim().length();
        return length >= min && length <= max;
    }
}
