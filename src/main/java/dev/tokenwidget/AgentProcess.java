package dev.tokenwidget;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class AgentProcess {
    private static final int MAX_OUTPUT = 512 * 1024;

    @FunctionalInterface
    interface Exchange<T> {
        T read(BufferedReader output, BufferedWriter input) throws IOException;
    }

    private AgentProcess() {}

    static <T> T run(List<String> prefix, List<String> arguments, Duration timeout,
                     Exchange<T> exchange) throws IOException, InterruptedException {
        return run(prefix, arguments, timeout, Map.of(), exchange);
    }

    static <T> T run(List<String> prefix, List<String> arguments, Duration timeout,
                     Map<String, String> environment, Exchange<T> exchange)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(prefix);
        command.addAll(arguments);
        ProcessBuilder builder = new ProcessBuilder(command)
                .directory(Path.of(System.getProperty("java.io.tmpdir")).toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().putAll(environment);
        Process process = builder.start();
        FutureTask<T> work = new FutureTask<>(() -> {
            try (var output = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
                 var input = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8))) {
                return exchange.read(output, input);
            }
        });
        Thread exchangeThread = new Thread(work, "usage-command-io");
        exchangeThread.setDaemon(true);
        exchangeThread.start();
        try {
            return work.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IOException("사용량 조회 시간 초과", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException error) throw error;
            throw new IOException("사용량 응답을 읽을 수 없음", e.getCause());
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
            work.cancel(true);
        }
    }

    static String readAll(BufferedReader reader) throws IOException {
        StringBuilder text = new StringBuilder();
        char[] buffer = new char[4096];
        for (int n; (n = reader.read(buffer)) >= 0;) {
            if (text.length() + n > MAX_OUTPUT) throw new IOException("사용량 응답 크기 초과");
            text.append(buffer, 0, n);
        }
        return text.toString();
    }

    static void send(BufferedWriter input, String message) throws IOException {
        input.write(message);
        input.newLine();
        input.flush();
    }
}
