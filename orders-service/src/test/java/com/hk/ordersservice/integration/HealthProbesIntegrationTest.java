package com.hk.ordersservice.integration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.ApplicationContext;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies Kubernetes liveness and readiness probe groups:
 * - liveness depends only on livenessState (never external DB/Redis)
 * - readiness requires readinessState + db, while excluding Redis to preserve fail-open behavior
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.data.redis.host=127.0.0.1",
                "spring.data.redis.port=65500"
        }
)
@ActiveProfiles("test")
class HealthProbesIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ApplicationContext applicationContext;

    @Test
    @SuppressWarnings("unchecked")
    void livenessProbeOnlyChecksLivenessState() {
        ResponseEntity<Map<String, Object>> response = getHealth("/actuator/health/liveness");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().get("status")).isEqualTo("UP");

        Map<String, Object> components = (Map<String, Object>) response.getBody().get("components");
        assertThat(components).containsOnlyKeys("livenessState");
    }

    @Test
    @SuppressWarnings("unchecked")
    void readinessProbeChecksDbAndIgnoresDownRedis() {
        ResponseEntity<Map<String, Object>> response = getHealth("/actuator/health/readiness");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().get("status")).isEqualTo("UP");

        Map<String, Object> components = (Map<String, Object>) response.getBody().get("components");
        assertThat(components).containsOnlyKeys("readinessState", "db");
    }

    @Test
    void readinessReturns503WhileLivenessStays200WhenDraining() {
        try {
            AvailabilityChangeEvent.publish(applicationContext, ReadinessState.REFUSING_TRAFFIC);

            ResponseEntity<Map<String, Object>> readiness = getHealth("/actuator/health/readiness");
            ResponseEntity<Map<String, Object>> liveness = getHealth("/actuator/health/liveness");

            assertThat(readiness.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(liveness.getStatusCode()).isEqualTo(HttpStatus.OK);
        } finally {
            AvailabilityChangeEvent.publish(applicationContext, ReadinessState.ACCEPTING_TRAFFIC);
        }
    }

    private ResponseEntity<Map<String, Object>> getHealth(String path) {
        return restTemplate.exchange(
                path,
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<>() {}
        );
    }
}

