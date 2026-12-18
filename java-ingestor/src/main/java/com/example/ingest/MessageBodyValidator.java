package com.example.ingest;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.*;
import jakarta.validation.constraints.*;

import java.util.List;
import java.util.Set;


public class MessageBodyValidator {
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    public record EventPayload(
        @NotBlank(message = "order_id is empty") String order_id,
        @NotNull(message = "amount is empty") 
        @Positive(message = "amount is not positive")
        Double amount,
        @NotBlank(message = "currency is empty") String currency
    ){}

    public record EventData(
        @NotBlank(message = "event_id is empty") String event_id,
        @NotBlank(message = "event_type is empty") String event_type,
        @NotNull(message = "payload is null") EventPayload payload,
        @NotNull(message = "timestamp is missing") String timestamp
    ){}

    public sealed interface ValidationResult {
        record Valid(EventData event) implements ValidationResult {}
        record Invalid(List<String> errors) implements ValidationResult {}
    }

    public static ValidationResult validate(String json) {
        if (json == null || json.isBlank()) {
            return new ValidationResult.Invalid(List.of("JSON body is blank"));
        }

        EventData event;
        try {
            event = MAPPER.readValue(json, EventData.class);
        } catch (JacksonException exception) {
            return new ValidationResult.Invalid(
                    List.of("JSON parse/type error: " + exception.getOriginalMessage())
            );
        }

        Set<ConstraintViolation<EventData>> violations = VALIDATOR.validate(event);
        if (!violations.isEmpty()) {
            List<String> errors = violations.stream()
                    .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                    .toList();
            return new ValidationResult.Invalid(errors);
        }

        return new ValidationResult.Valid(event);
    }
}
