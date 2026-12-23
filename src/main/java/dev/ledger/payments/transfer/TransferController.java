package dev.ledger.payments.transfer;

import java.net.URI;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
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
public class TransferController {

    private static final String KEY = "Idempotency-Key";
    private static final String CLIENT_KEY = "(?!" + TransferService.INTERNAL_KEY_PREFIX + ").*";

    public static final long MAX_AMOUNT = 1_000_000_000_00L; // one billion, in cents

    record TransferRequest(@NotNull UUID fromAccount, @NotNull UUID toAccount,
            @Positive @Max(MAX_AMOUNT) long amount, @NotNull @Pattern(regexp = "BRL|USD") String currency) {
    }

    record DepositRequest(@Positive @Max(MAX_AMOUNT) long amount) {
    }

    private final TransferService service;

    TransferController(TransferService service) {
        this.service = service;
    }

    @PostMapping("/transfers")
    ResponseEntity<Transfer> transfer(@RequestHeader(KEY) @NotBlank @Size(max = 100) @Pattern(regexp = CLIENT_KEY) String key,
            @Valid @RequestBody TransferRequest request) {
        return respond(service.transfer(key, request.fromAccount(), request.toAccount(),
                request.amount(), request.currency()));
    }

    @PostMapping("/accounts/{id}/deposits")
    ResponseEntity<Transfer> deposit(@RequestHeader(KEY) @NotBlank @Size(max = 100) @Pattern(regexp = CLIENT_KEY) String key,
            @PathVariable UUID id, @Valid @RequestBody DepositRequest request) {
        return respond(service.deposit(key, id, request.amount()));
    }

    @GetMapping("/transfers/{id}")
    ResponseEntity<Transfer> get(@PathVariable UUID id) {
        return ResponseEntity.of(service.find(id));
    }

    private static ResponseEntity<Transfer> respond(TransferService.Result result) {
        Transfer transfer = result.transfer();
        if (result.replayed()) {
            return ResponseEntity.ok().header("Idempotency-Replayed", "true").body(transfer);
        }
        return ResponseEntity.created(URI.create("/transfers/" + transfer.id())).body(transfer);
    }
}
