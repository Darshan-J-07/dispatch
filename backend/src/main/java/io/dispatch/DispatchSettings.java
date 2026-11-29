package io.dispatch;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("dispatch")
public record DispatchSettings(
        @Min(1) @Max(64) int concurrency,
        @Min(1) @Max(10000) int queueLimit,
        @Min(5) @Max(120) int leaseSeconds,
        @Min(25) long tickMs,
        @Min(250) long heartbeatMs,
        @Min(2) int redeliverySeconds,
        String httpTargets, String origin,
        String adminPassword, String developerPassword, String viewerPassword) {

    public DispatchSettings {
        if (heartbeatMs * 2 >= leaseSeconds * 1000L) {
            throw new IllegalArgumentException("Heartbeat interval must be below half the lease duration");
        }
    }
}
