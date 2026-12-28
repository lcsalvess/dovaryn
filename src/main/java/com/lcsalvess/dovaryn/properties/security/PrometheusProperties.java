package com.lcsalvess.dovaryn.properties.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for Prometheus metric scraping.
 *
 * @param enabled  whether dedicated Prometheus scraping authentication is enabled
 * @param username the technical username used for scraping
 * @param password the technical password used for scraping
 */
@ConfigurationProperties(prefix = "core.security.prometheus")
public record PrometheusProperties(
    boolean enabled,
    String username,
    String password
) {
}
