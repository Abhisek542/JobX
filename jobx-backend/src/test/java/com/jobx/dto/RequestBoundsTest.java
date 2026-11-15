package com.jobx.dto;

import com.jobx.enums.AtsPlatform;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Security audit 2026-11-14 #4: every user-supplied string and list is bounded. */
class RequestBoundsTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void registerPasswordIsCappedAtBcryptsLimit() {
        assertThat(validator.validate(new RegisterRequest("a@b.co", "x".repeat(72)))).isEmpty();
        assertThat(validator.validate(new RegisterRequest("a@b.co", "x".repeat(73)))).isNotEmpty();
    }

    @Test
    void loginPasswordIsBounded() {
        assertThat(validator.validate(new LoginRequest("a@b.co", "x".repeat(128)))).isEmpty();
        assertThat(validator.validate(new LoginRequest("a@b.co", "x".repeat(129)))).isNotEmpty();
    }

    @Test
    void filterProfileListsAndEntriesAreBounded() {
        List<String> fifty = Collections.nCopies(50, "java");
        assertThat(validator.validate(new FilterProfileRequest(fifty, fifty, 0, 60))).isEmpty();

        assertThat(validator.validate(new FilterProfileRequest(
                Collections.nCopies(51, "java"), List.of(), null, null))).isNotEmpty();
        assertThat(validator.validate(new FilterProfileRequest(
                List.of("x".repeat(101)), List.of(), null, null))).isNotEmpty();
        assertThat(validator.validate(new FilterProfileRequest(
                List.of("java"), List.of("y".repeat(101)), null, null))).isNotEmpty();
        assertThat(validator.validate(new FilterProfileRequest(
                List.of("java"), List.of(), 0, 61))).isNotEmpty();
    }

    @Test
    void watchAndMoveFieldsAreBounded() {
        assertThat(validator.validate(new WatchedCompanyRequest(
                "x".repeat(200), AtsPlatform.GREENHOUSE, "t".repeat(2000)))).isEmpty();
        assertThat(validator.validate(new WatchedCompanyRequest(
                "x".repeat(201), AtsPlatform.GREENHOUSE, "razorpay"))).isNotEmpty();
        assertThat(validator.validate(new WatchedCompanyRequest(
                "Razorpay", AtsPlatform.GREENHOUSE, "t".repeat(2001)))).isNotEmpty();
        assertThat(validator.validate(new MoveWatchRequest(
                AtsPlatform.LEVER, "t".repeat(2001)))).isNotEmpty();
    }
}
