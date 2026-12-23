package dev.ledger.payments.account;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/accounts")
class AccountController {

    record OpenAccount(@NotBlank String owner, @NotNull @Pattern(regexp = "BRL|USD") String currency) {
    }

    private final AccountRepository accounts;

    AccountController(AccountRepository accounts) {
        this.accounts = accounts;
    }

    @PostMapping
    ResponseEntity<Account> open(@Valid @RequestBody OpenAccount request) {
        Account account = accounts.create(request.owner(), request.currency());
        return ResponseEntity.created(URI.create("/accounts/" + account.id())).body(account);
    }

    @GetMapping("/{id}")
    Account get(@PathVariable UUID id) {
        return accounts.find(id).orElseThrow(() -> new AccountNotFoundException(id));
    }

    /** Newest first. To get the next page, pass the last id received as {@code before}. */
    @GetMapping("/{id}/entries")
    List<LedgerEntry> entries(@PathVariable UUID id,
            @RequestParam(defaultValue = "" + Long.MAX_VALUE) long before,
            @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
        get(id);
        return accounts.entries(id, before, limit);
    }
}
