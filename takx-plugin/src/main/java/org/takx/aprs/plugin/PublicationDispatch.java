package org.takx.aprs.plugin;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

final class PublicationDispatch {
    record Result(boolean radio, boolean internet, String detail) {
        boolean submitted() { return radio || internet; }
    }

    @FunctionalInterface
    interface Send { boolean write() throws IOException; }

    static Result send(Send radio, Send internet, boolean internetRequested, Executor internetWorker, Runnable abortInternet) {
        CompletableFuture<String> pending = null;
        if (internetRequested && internet != null) {
            try {
                pending = CompletableFuture.supplyAsync(() -> attempt(internet), internetWorker);
            } catch (java.util.concurrent.RejectedExecutionException stopped) {
                // RF can still submit independently.
            }
        }
        String radioResult = radio == null ? "disconnected" : attempt(radio);
        String internetResult = null;
        if (internetRequested) {
            internetResult = "unavailable or unauthorized";
            if (pending != null) {
                try {
                    internetResult = pending.get(2, TimeUnit.SECONDS);
                } catch (InterruptedException stopped) {
                    pending.cancel(false);
                    Thread.currentThread().interrupt();
                    internetResult = "interrupted";
                } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
                    pending.cancel(false);
                    abortInternet.run();
                    internetResult = "write unconfirmed";
                }
            }
        }
        return new Result("submitted".equals(radioResult), "submitted".equals(internetResult),
                "RF: " + radioResult + (internetResult == null ? "" : " · APRS-IS: " + internetResult));
    }

    private static String attempt(Send operation) {
        try {
            return operation.write() ? "submitted" : "suppressed";
        } catch (IOException | RuntimeException failure) {
            return "failed (" + failure.getClass().getSimpleName() + ")";
        }
    }

    private PublicationDispatch() {}
}
