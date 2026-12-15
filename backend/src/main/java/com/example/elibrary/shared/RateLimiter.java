package com.example.elibrary.shared;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Fixed-window counter per key (a user id).
 * shortcut: counts live in this instance's memory and a client can burst up to twice the limit across a
 * window boundary; move to a gateway or a shared store such as Redis once there is more than one instance.
 */
class RateLimiter {

    private record Window(long startMillis, int count) {
    }

    private static final long WINDOW_MILLIS = Duration.ofMinutes(1).toMillis();

    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
    private final AtomicLong nextCleanup = new AtomicLong();
    private final int limit;
    private final Clock clock;

    RateLimiter(int limit, Clock clock) {
        this.limit = limit;
        this.clock = clock;
    }

    /** Returns {@link Duration#ZERO} if the request is allowed, otherwise how long until the window resets. */
    Duration tryAcquire(String key) {
        long now = clock.millis();
        var wait = new AtomicLong();
        windows.compute(key, (k, window) -> {
            if (window == null || now - window.startMillis() >= WINDOW_MILLIS) {
                return new Window(now, 1);
            }
            if (window.count() < limit) {
                return new Window(window.startMillis(), window.count() + 1);
            }
            wait.set(window.startMillis() + WINDOW_MILLIS - now);
            return window;
        });
        // Sweep expired windows at most once per window, so one request in a minute pays for it, not every request.
        long due = nextCleanup.get();
        if (now >= due && nextCleanup.compareAndSet(due, now + WINDOW_MILLIS)) {
            windows.values().removeIf(window -> now - window.startMillis() >= WINDOW_MILLIS);
        }
        return Duration.ofMillis(wait.get());
    }

    int size() {
        return windows.size();
    }
}
