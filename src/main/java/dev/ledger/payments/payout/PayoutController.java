package dev.ledger.payments.payout;

import java.net.URI;
import java.util.UUID;

import dev.ledger.payments.transfer.TransferController;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
class PayoutController {

    record PayoutRequest(@NotNull UUID accountId, @NotBlank @Size(max = 100) String destination,
            @Positive @Max(TransferController.MAX_AMOUNT) long amount) {
    }

    private final PayoutService service;

    PayoutController(PayoutService service) {
        this.service = service;
    }

    /** 202: the money is reserved, the bank answers later. Follow it at the returned Location. */
    @PostMapping("/payouts")
    ResponseEntity<Payout> request(@RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String key,
            @Valid @RequestBody PayoutRequest request) {
        PayoutService.Result result = service.request(key, request.accountId(), request.destination(), request.amount());
        ResponseEntity.BodyBuilder response = ResponseEntity.accepted()
                .location(URI.create("/payouts/" + result.payout().id()));
        if (result.replayed()) {
            response.header("Idempotency-Replayed", "true");
        }
        return response.body(result.payout());
    }

    @GetMapping("/payouts/{id}")
    ResponseEntity<Payout> get(@PathVariable UUID id) {
        return ResponseEntity.of(service.find(id));
    }
}
