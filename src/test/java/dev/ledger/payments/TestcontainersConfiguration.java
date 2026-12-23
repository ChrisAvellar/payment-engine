package dev.ledger.payments;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {

	@Bean
	GenericContainer<?> bankContainer() {
		return new GenericContainer<>(DockerImageName.parse("python:3.13-alpine"))
				.withCopyFileToContainer(MountableFile.forHostPath("bank-simulator/bank.py"), "/bank.py")
				.withCommand("python", "/bank.py")
				.withExposedPorts(8000)
				.waitingFor(Wait.forHttp("/health"));
	}

	@Bean
	DynamicPropertyRegistrar bankUrl(GenericContainer<?> bankContainer) {
		return registry -> registry.add("bank.url",
				() -> "http://" + bankContainer.getHost() + ":" + bankContainer.getMappedPort(8000));
	}

	@Bean
	@ServiceConnection
	KafkaContainer kafkaContainer() {
		return new KafkaContainer(DockerImageName.parse("apache/kafka:4.1.0"));
	}

	@Bean
	@ServiceConnection
	PostgreSQLContainer postgresContainer() {
		return new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));
	}

}
