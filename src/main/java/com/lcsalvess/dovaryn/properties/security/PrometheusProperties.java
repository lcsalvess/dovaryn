package com.lcsalvess.dovaryn.properties.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for Prometheus metric scraping.
 *
 * @param enabled  whether dedicated Prometheus scraping authentication is enabled
 * @param password the technical password used for scraping
 */
@ConfigurationProperties(prefix = "core.security.prometheus")
public record PrometheusProperties(
    boolean enabled,
    String password
) {
}
