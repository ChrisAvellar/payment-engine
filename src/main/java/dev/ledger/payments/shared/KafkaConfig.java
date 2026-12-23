package dev.ledger.payments.shared;

import dev.ledger.payments.transfer.TransferCompleted;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ProducerListener;
import org.springframework.util.backoff.ExponentialBackOff;
import tools.jackson.core.JacksonException;

@Configuration
class KafkaConfig {

    private static final int PARTITIONS = 3;

    @Bean
    NewTopic transfersCompleted() {
        return TopicBuilder.name(TransferCompleted.TOPIC).partitions(PARTITIONS).build();
    }

    @Bean
    NewTopic transfersCompletedDeadLetters() {
        return TopicBuilder.name(TransferCompleted.TOPIC + "-dlt").partitions(PARTITIONS).build();
    }

    /** Replaces the default listener, which logs the payload of every failed send. The relay reports failures. */
    @Bean
    ProducerListener<Object, Object> quietProducerListener() {
        return new ProducerListener<>() {
        };
    }

    /** Transient failures are retried with growing pauses; what still fails goes to the dead letter topic. */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafka) {
        ExponentialBackOff backOff = new ExponentialBackOff(500, 2);
        backOff.setMaxInterval(10_000);
        backOff.setMaxAttempts(6);
        DefaultErrorHandler handler = new DefaultErrorHandler(new DeadLetterPublishingRecoverer(kafka), backOff);
        handler.addNotRetryableExceptions(JacksonException.class); // malformed today, malformed tomorrow
        return handler;
    }
}
