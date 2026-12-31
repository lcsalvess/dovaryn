package com.lcsalvess.dovaryn.repository.operations;

import java.time.Instant;

/**
 * Summary of the most recent successful execution of a job.
 */
public record LastSuccessfulExecution(
    Instant finishedAt,
    int affectedCount
) {
}
