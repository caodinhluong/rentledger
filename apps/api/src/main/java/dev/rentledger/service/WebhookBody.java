package dev.rentledger.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validator;
import org.springframework.stereotype.Component;

import java.util.stream.Collectors;

/** Reads a signed message after its signature is checked. The signature is over the text, so Spring cannot parse it before. */
@Component
public class WebhookBody {

    private final ObjectMapper objectMapper;
    private final Validator validator;

    public WebhookBody(ObjectMapper objectMapper, Validator validator) {
        this.objectMapper = objectMapper;
        this.validator = validator;
    }

    public <T> T read(String rawBody, Class<T> type) {
        T message;
        try {
            message = objectMapper.readValue(rawBody, type);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("The body is not a bank transfer in JSON");
        }
        if (message == null) throw new IllegalArgumentException("The body is empty");
        String problems = validator.validate(message).stream()
                .map(v -> v.getPropertyPath() + " " + v.getMessage())
                .sorted()
                .collect(Collectors.joining("; "));
        if (!problems.isEmpty()) throw new IllegalArgumentException(problems);
        return message;
    }
}
