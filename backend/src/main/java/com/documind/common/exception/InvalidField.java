package com.documind.common.exception;

/**
 * One entry of the {@code fieldErrors} list in a {@code 400 VALIDATION_FAILED} response.
 * Deliberately has no "rejected value": submitted values (for example passwords) are never echoed back.
 *
 * @param field   name of the request field, e.g. {@code email}
 * @param message user-facing description of the rule that failed
 */
public record InvalidField(String field, String message) {
}
