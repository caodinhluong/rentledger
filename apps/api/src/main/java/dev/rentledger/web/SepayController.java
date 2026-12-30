package dev.rentledger.web;

import dev.rentledger.security.AuthInterceptor;
import dev.rentledger.security.AuthPrincipal;
import dev.rentledger.security.RequireRole;
import dev.rentledger.service.SepayConnections;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@RestController
public class SepayController {

    private final SepayConnections connections;

    public SepayController(SepayConnections connections) {
        this.connections = connections;
    }

    @GetMapping("/v1/sepay-connection")
    @RequireRole("LANDLORD")
    public Map<String, Object> connection(@RequestAttribute(AuthInterceptor.ATTR_PRINCIPAL) AuthPrincipal user) {
        Map<String, Object> body = new HashMap<>();
        body.put("connection", connections.of(user.organizationId()).orElse(null));
        return body;
    }

    @PostMapping("/v1/sepay-connection")
    @RequireRole("LANDLORD")
    @ResponseStatus(HttpStatus.CREATED)
    public SepayConnections.NewConnection connect(@RequestAttribute(AuthInterceptor.ATTR_PRINCIPAL) AuthPrincipal user) {
        return connections.connect(user);
    }

    @DeleteMapping("/v1/sepay-connection")
    @RequireRole("LANDLORD")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disconnect(@RequestAttribute(AuthInterceptor.ATTR_PRINCIPAL) AuthPrincipal user) {
        connections.disconnect(user);
    }

    /** Public, but signed. SePay counts a delivery as done only if the answer is exactly this. */
    @PostMapping("/v1/webhooks/sepay/{id}")
    public Map<String, Object> receive(
            @PathVariable UUID id,
            @RequestHeader(value = "X-SePay-Signature", required = false) String signature,
            @RequestHeader(value = "X-SePay-Timestamp", required = false) String timestamp,
            @RequestBody String rawBody
    ) {
        connections.receive(id, signature, timestamp, rawBody);
        return Map.of("success", true);
    }
}
