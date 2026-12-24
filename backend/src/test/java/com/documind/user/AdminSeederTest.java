package com.documind.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.documind.auth.password.BcryptSafePasswordValidator;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.sql.SQLException;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/** Unit tests for {@link AdminSeeder}, {@link AdminAccountCreator}, and {@link AdminSeedProperties}. */
@ExtendWith(OutputCaptureExtension.class)
class AdminSeederTest {

    private static final String VALID_EMAIL = "AdminSeed-Secret@Example.COM";
    private static final String NORMALISED_EMAIL = "adminseed-secret@example.com";
    private static final String VALID_PASSWORD = "AdminStr0ngPass!";

    private static final ValidatorFactory VALIDATOR_FACTORY = Validation.buildDefaultValidatorFactory();
    private static final Validator VALIDATOR = VALIDATOR_FACTORY.getValidator();

    private final UserRepository users = mock(UserRepository.class);
    private final PasswordEncoder encoder = new BCryptPasswordEncoder(10);
    private final AdminAccountCreator realCreator = new AdminAccountCreator(users);

    @AfterAll
    static void closeValidatorFactory() {
        VALIDATOR_FACTORY.close();
    }

    @Test
    void skipsWhenBothValuesAreAbsent() {
        seeder(null, null, realCreator).run(args());

        verifyNoInteractions(users);
    }

    @Test
    void skipsWhenBothValuesAreEmptyOrBlank() {
        seeder("", "", realCreator).run(args());
        seeder("   ", "   ", realCreator).run(args());

        verifyNoInteractions(users);
    }

    @Test
    void failsStartupWhenOnlyAdminEmailIsConfiguredWithoutLeakingValue(CapturedOutput output) {
        assertThatThrownBy(() -> seeder(VALID_EMAIL, "", realCreator).run(args()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ADMIN_EMAIL")
                .hasMessageContaining("ADMIN_PASSWORD")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(VALID_EMAIL));

        assertThat(output.getAll()).doesNotContain(VALID_EMAIL);
        verifyNoInteractions(users);
    }

    @Test
    void failsStartupWhenOnlyAdminPasswordIsConfiguredWithoutLeakingValue(CapturedOutput output) {
        assertThatThrownBy(() -> seeder("  ", VALID_PASSWORD, realCreator).run(args()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ADMIN_EMAIL")
                .hasMessageContaining("ADMIN_PASSWORD")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(VALID_PASSWORD));

        assertThat(output.getAll()).doesNotContain(VALID_PASSWORD);
        verifyNoInteractions(users);
    }

    @Test
    void failsStartupOnInvalidEmailWithoutLeakingValues(CapturedOutput output) {
        String invalidEmail = "not-an-email-secret";

        assertThatThrownBy(() -> seeder(invalidEmail, VALID_PASSWORD, realCreator).run(args()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ADMIN_EMAIL")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(invalidEmail, VALID_PASSWORD));

        assertThat(output.getAll()).doesNotContain(invalidEmail, VALID_PASSWORD);
        verifyNoInteractions(users);
    }

    @Test
    void failsStartupOnInvalidPasswordWithoutLeakingValues(CapturedOutput output) {
        String weakPassword = "weaksecret";
        assertThatThrownBy(() -> seeder(VALID_EMAIL, weakPassword, realCreator).run(args()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ADMIN_PASSWORD")
                .hasMessageContaining(BcryptSafePasswordValidator.NO_DIGIT)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(weakPassword, VALID_EMAIL));

        String tooLong = "a1b" + "\u20AC".repeat(23) + "x";              // 73 UTF-8 bytes
        assertThatThrownBy(() -> seeder(VALID_EMAIL, tooLong, realCreator).run(args()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ADMIN_PASSWORD")
                .hasMessageContaining(BcryptSafePasswordValidator.TOO_LONG)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(tooLong, VALID_EMAIL));

        assertThat(output.getAll()).doesNotContain(weakPassword, tooLong, VALID_EMAIL);
        verifyNoInteractions(users);
    }

    @Test
    void existingUserAccountRemainsUnchanged(CapturedOutput output) {
        verifyExistingAccountSkipped(Role.USER, true, output);
    }

    @Test
    void existingAdminAccountRemainsUnchanged(CapturedOutput output) {
        verifyExistingAccountSkipped(Role.ADMIN, true, output);
    }

    @Test
    void existingDisabledAccountRemainsUnchanged(CapturedOutput output) {
        verifyExistingAccountSkipped(Role.USER, false, output);
    }

    @Test
    void createsAdminAccountWithNormalisedEmailNfcBcrypt10HashAndSafeFullName(CapturedOutput output) {
        String nfdPassword = "e\u0301bcdefg1";
        String nfcPassword = "\u00E9bcdefg1";
        when(users.existsByEmail(NORMALISED_EMAIL)).thenReturn(false);
        when(users.saveAndFlush(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

        seeder("  " + VALID_EMAIL + " ", nfdPassword, realCreator).run(args());

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(users).saveAndFlush(saved.capture());
        User admin = saved.getValue();
        assertThat(admin.getEmail()).isEqualTo(NORMALISED_EMAIL);
        assertThat(admin.getRole()).isEqualTo(Role.ADMIN);
        assertThat(admin.isEnabled()).isTrue();
        assertThat(admin.getFullName()).isEqualTo(AdminAccountCreator.DEFAULT_FULL_NAME);
        assertThat(admin.getPasswordHash()).startsWith("$2a$10$");
        assertThat(encoder.matches(nfcPassword, admin.getPasswordHash())).isTrue();
        assertThat(output.getAll()).doesNotContain(VALID_EMAIL, NORMALISED_EMAIL, nfdPassword, nfcPassword);
    }

    @Test
    void duplicateEmailRaceIsHandledSafelyWithoutLeakingValues(CapturedOutput output) {
        AdminAccountCreator creator = mock(AdminAccountCreator.class);
        when(users.existsByEmail(NORMALISED_EMAIL)).thenReturn(false);
        when(creator.create(any(), any())).thenThrow(integrityViolation("uk_users_email", "23505"));

        seeder(VALID_EMAIL, VALID_PASSWORD, creator).run(args());

        verify(creator).create(any(), any());
        assertThat(output.getAll()).doesNotContain(VALID_EMAIL, NORMALISED_EMAIL, VALID_PASSWORD);
    }

    @Test
    void unrelatedDatabaseIntegrityFailureIsRethrownUnchanged() {
        AdminAccountCreator creator = mock(AdminAccountCreator.class);
        DataIntegrityViolationException checkFailure = integrityViolation("ck_users_role", "23514");
        when(users.existsByEmail(NORMALISED_EMAIL)).thenReturn(false);
        when(creator.create(any(), any())).thenThrow(checkFailure);

        assertThatThrownBy(() -> seeder(VALID_EMAIL, VALID_PASSWORD, creator).run(args()))
                .isSameAs(checkFailure);

        DataIntegrityViolationException generic = new DataIntegrityViolationException("unexpected db error");
        doThrow(generic).when(creator).create(any(), any());

        assertThatThrownBy(() -> seeder(VALID_EMAIL, VALID_PASSWORD, creator).run(args()))
                .isSameAs(generic);
    }

    @Test
    void propertiesMaskBothValuesInToString() {
        AdminSeedProperties configured = new AdminSeedProperties(VALID_EMAIL, VALID_PASSWORD);
        assertThat(configured.toString())
                .doesNotContain(VALID_EMAIL, VALID_PASSWORD)
                .isEqualTo("AdminSeedProperties[email=***, password=***]");

        AdminSeedProperties unset = new AdminSeedProperties(null, "   ");
        assertThat(unset.toString()).isEqualTo("AdminSeedProperties[email=<unset>, password=<unset>]");
    }

    private void verifyExistingAccountSkipped(Role role, boolean enabled, CapturedOutput output) {
        AdminAccountCreator creator = mock(AdminAccountCreator.class);
        when(users.existsByEmail(NORMALISED_EMAIL)).thenReturn(true);

        seeder(VALID_EMAIL, VALID_PASSWORD, creator).run(args());

        verify(users).existsByEmail(NORMALISED_EMAIL);
        verify(users, never()).save(any());
        verify(users, never()).saveAndFlush(any());
        verifyNoInteractions(creator);
        assertThat(output.getAll()).doesNotContain(VALID_EMAIL, NORMALISED_EMAIL, VALID_PASSWORD);
    }

    private AdminSeeder seeder(String email, String password, AdminAccountCreator creator) {
        return new AdminSeeder(new AdminSeedProperties(email, password), users, creator, encoder, VALIDATOR);
    }

    private static DefaultApplicationArguments args() {
        return new DefaultApplicationArguments();
    }

    private static DataIntegrityViolationException integrityViolation(String constraint, String sqlState) {
        return new DataIntegrityViolationException("violation",
                new ConstraintViolationException("violation", new SQLException("violation", sqlState), constraint));
    }
}
