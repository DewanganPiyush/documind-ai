package com.documind.auth.password;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Password rules (docs/api-documentation.md §6.3), all checked on the NFC-normalised password:
 * at least 8 Unicode code points, at least one letter, at least one digit (both Unicode-aware) and at most
 * 72 bytes in UTF-8, the limit of BCrypt.
 *
 * <p>Each failed rule becomes its own field error. {@code null} is considered valid; combine with
 * {@code @NotNull} where a value is required.
 */
@Documented
@Constraint(validatedBy = BcryptSafePasswordValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
public @interface BcryptSafePassword {

    String message() default "Password does not meet the password rules";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
