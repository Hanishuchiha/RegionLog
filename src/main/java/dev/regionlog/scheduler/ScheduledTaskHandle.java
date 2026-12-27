package dev.regionlog.scheduler;

/**
 * Handle to a scheduled task that can be cancelled safely.
 */
@FunctionalInterface
public interface ScheduledTaskHandle {
    ScheduledTaskHandle NOOP = () -> {};

    void cancel();
}
