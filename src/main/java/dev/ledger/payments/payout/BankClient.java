package dev.ledger.payments.payout;

import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.MediaType;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
class BankClient {

    sealed interface Answer {

        record Paid() implements Answer {
        }

        record Refused(String reason) implements Answer {
        }

        /** Timeout, server error, unreadable reply: the bank may or may not have paid. */
        record Unknown(String cause) implements Answer {
        }
    }

    private record Request(String destination, long amount, String currency) {
    }

    private record Reply(String status, String reason) {
    }

    private final RestClient http;

    BankClient(@Value("${bank.url}") String url, @Value("${bank.connect-timeout}") Duration connectTimeout,
            @Value("${bank.read-timeout}") Duration readTimeout) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(connectTimeout).build());
        factory.setReadTimeout(readTimeout);
        // Buffering sends a Content-Length instead of a chunked body, which not every server accepts.
        this.http = RestClient.builder().baseUrl(url).requestFactory(new BufferingClientHttpRequestFactory(factory)).build();
    }

    /** Safe to repeat: the payout id is the bank's idempotency key. */
    Answer pay(Payout payout) {
        Reply reply;
        try {
            reply = http.post().uri("/payments")
                    .header("Idempotency-Key", payout.id().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new Request(payout.destination(), payout.amount(), payout.currency()))
                    .retrieve().body(Reply.class);
        } catch (RestClientException e) {
            return new Answer.Unknown(NestedExceptionUtils.getMostSpecificCause(e).toString());
        }
        // Only these two explicit words are final. Anything else must not move money.
        return switch (reply == null || reply.status() == null ? "" : reply.status()) {
            case "PAID" -> new Answer.Paid();
            case "REFUSED" -> new Answer.Refused(reply.reason());
            default -> new Answer.Unknown("unexpected reply");
        };
    }
}
