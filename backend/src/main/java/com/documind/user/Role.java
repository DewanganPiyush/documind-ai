package com.documind.user;

/** Account roles, stored as text in {@code users.role} (CHECK constraint: {@code USER} or {@code ADMIN}). */
public enum Role {
    USER,
    ADMIN
}
