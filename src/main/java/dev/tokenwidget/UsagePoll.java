package dev.tokenwidget;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

final class UsagePoll {
    private final Supplier<ProviderUsage> reader;
    private volatile ProviderUsage latest;
    private CompletableFuture<Void> inFlight;

    UsagePoll(String provider, Supplier<ProviderUsage> reader) {
        this.reader = reader;
        this.latest = ProviderUsage.waiting(provider, "조회 대기 중");
    }

    ProviderUsage latest() {
        return latest;
    }

    CompletableFuture<Void> refresh(Executor executor) {
        CompletableFuture<Void> result;
        synchronized (this) {
            if (inFlight != null) return inFlight;
            result = new CompletableFuture<>();
            inFlight = result;
        }

        try {
            executor.execute(() -> {
                RuntimeException failure = null;
                try {
                    latest = reader.get();
                } catch (RuntimeException e) {
                    failure = e;
                } finally {
                    finish(result, failure);
                }
            });
        } catch (RuntimeException e) {
            finish(result, e);
        }
        return result;
    }

    private void finish(CompletableFuture<Void> result, RuntimeException failure) {
        synchronized (this) {
            inFlight = null;
        }
        if (failure == null) {
            result.complete(null);
        } else {
            result.completeExceptionally(failure);
        }
    }
}
