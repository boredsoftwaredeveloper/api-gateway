package dev.bored.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.List;

/**
 * The services the warm-up job keeps awake.
 *
 * @param targets base URLs of the services; each is called at {@code /actuator/health}. To warm a new service, add its
 *                URL here
 * @param timeout how long to wait for one service before giving up on it; keep it below the deadline of the
 *                scheduler job
 * @author Bored Software Developer
 * @since 2026-12-26
 */
@ConfigurationProperties(prefix = "bored.warmup")
public record WarmupProperties(@DefaultValue List<String> targets, @DefaultValue("45s") Duration timeout) {
}
