package dev.tokenwidget;

import java.io.BufferedReader;
import java.io.IOException;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

final class SignedInUsageReader {
    private static final Duration TIMEOUT = Duration.ofSeconds(25);
    private static final String CODEX_INIT = """
            {"method":"initialize","id":0,"params":{"clientInfo":{
            "name":"ai_usage_widget","title":"AI Usage Widget","version":"1"}}}
            """.strip().replace("\n", "");
    private static final String CLAUDE_INIT = """
            {"type":"control_request","request_id":"init","request":{"subtype":"initialize"}}
            """.strip();
    private static final String CLAUDE_USAGE = """
            {"type":"control_request","request_id":"usage","request":{"subtype":"get_usage","skip_behaviors":true}}
            """.strip();
    private final AgentInstallations installations;

    SignedInUsageReader(AgentInstallations installations) {
        this.installations = installations;
    }

    ProviderUsage readAntigravity() {
        return readCommand("Antigravity", command -> AgentProcess.run(command,
                List.of("usage", "--json"), TIMEOUT,
                (output, input) -> {
                    input.close();
                    return parseAntigravity(AgentProcess.readAll(output));
                }));
    }

    ProviderUsage readCodex() {
        return readCommand("Codex", command -> AgentProcess.run(command, List.of("app-server", "--listen", "stdio://"),
                TIMEOUT, (output, input) -> {
                    AgentProcess.send(input, CODEX_INIT);
                    Map<?, ?> initialized = readResponse(output, message -> idIs(message.get("id"), 0));
                    if (!initialized.containsKey("result")) throw new IOException("Codex App Server 초기화 실패");
                    AgentProcess.send(input, "{\"method\":\"initialized\",\"params\":{}}");
                    AgentProcess.send(input, "{\"method\":\"account/rateLimits/read\",\"id\":1}");
                    return parseCodex(readResponse(output, message -> idIs(message.get("id"), 1)));
                }));
    }

    ProviderUsage readClaude() {
        ProviderUsage cli = readCommand("Claude", command -> AgentProcess.run(command, List.of(
                "--print", "--input-format", "stream-json", "--output-format", "stream-json",
                "--verbose", "--no-session-persistence", "--setting-sources", "",
                "--strict-mcp-config", "--mcp-config", "{\"mcpServers\":{}}"), TIMEOUT,
                (output, input) -> {
                    AgentProcess.send(input, CLAUDE_INIT);
                    readResponse(output, message -> claudeResponseIs(message, "init"));
                    AgentProcess.send(input, CLAUDE_USAGE);
                    return parseClaude(readResponse(output, message -> claudeResponseIs(message, "usage")));
                }));
        if (cli.hasData() || Thread.currentThread().isInterrupted() || !AgentInstallations.WINDOWS) return cli;
        return ClaudeDesktopUsage.read(installations);
    }

    private ProviderUsage readCommand(String name, UsageCommand operation) {
        try {
            Optional<AgentInstallations.Command> command = installations.command(name);
            if (command.isEmpty()) return ProviderUsage.waiting(name, "사용량 조회 CLI를 찾지 못했습니다");
            return operation.read(command.get().prefix());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ProviderUsage.waiting(name, "조회 중단");
        } catch (IOException | IllegalArgumentException e) {
            return ProviderUsage.error(name, "로그인 세션으로 사용량을 조회할 수 없습니다");
        }
    }

    @FunctionalInterface
    private interface UsageCommand {
        ProviderUsage read(List<String> command) throws IOException, InterruptedException;
    }

    private static Map<?, ?> readResponse(BufferedReader output, Predicate<Map<?, ?>> matches) throws IOException {
        for (String line; (line = output.readLine()) != null;) {
            if (!line.stripLeading().startsWith("{")) continue;
            Map<?, ?> message = UsageJson.parse(line);
            if (matches.test(message)) return message;
        }
        throw new IOException("사용량 응답 없음");
    }

    private static boolean idIs(Object value, int id) {
        return value instanceof Number number && number.doubleValue() == id;
    }

    private static boolean claudeResponseIs(Map<?, ?> message, String id) {
        return "control_response".equals(message.get("type"))
                && id.equals(UsageJson.object(message.get("response")).get("request_id"));
    }

    static ProviderUsage parseAntigravity(String json) {
        Map<?, ?> message = UsageJson.parse(json);
        if (!"SUCCESS".equalsIgnoreCase(UsageJson.text(message.get("status")))) {
            return ProviderUsage.waiting("Antigravity", "Antigravity 계정 한도 조회 대기 중");
        }

        Map<String, UsageLimit> limits = new LinkedHashMap<>();
        for (String row : UsageJson.text(message.get("response")).split("\\R")) {
            String[] columns = row.split("\\t", -1);
            if (columns.length < 3 || !columns[2].strip().endsWith("%")) continue;

            String label = switch (columns[1].strip()) {
                case "Five Hour Limit Remaining" -> "5시간";
                case "Weekly Limit Remaining" -> "주간";
                default -> "";
            };
            if (label.isEmpty()) continue;

            String group = columns[0].strip();
            String title = "Gemini Models".equalsIgnoreCase(group) ? label : group + " · " + label;
            String remaining = columns[2].strip();
            try {
                double used = 100 - Double.parseDouble(remaining.substring(0, remaining.length() - 1));
                if (Double.isFinite(used)) {
                    limits.put(title, new UsageLimit(title, clamp(used),
                            columns.length >= 4 ? resetAt(columns[3].strip()) : null));
                }
            } catch (NumberFormatException ignored) {
                // Keep other model groups if one row lacks a usable percentage.
            }
        }
        return usage("Antigravity", new ArrayList<>(limits.values()), "Antigravity CLI");
    }

    static ProviderUsage parseCodex(Map<?, ?> message) {
        Map<?, ?> rates = UsageJson.object(UsageJson.object(message.get("result")).get("rateLimits"));
        Map<String, UsageLimit> limits = new LinkedHashMap<>();
        for (String key : List.of("primary", "secondary")) {
            Map<?, ?> window = UsageJson.object(rates.get(key));
            if (!(window.get("windowDurationMins") instanceof Number minutes) || minutes.intValue() <= 0) continue;
            int duration = minutes.intValue();
            String label = duration == 7 * 24 * 60 ? "주간"
                    : duration % 60 == 0 ? (duration / 60) + "시간" : duration + "분";
            UsageLimit limit = limit(label, window.get("usedPercent"), window.get("resetsAt"));
            if (limit != null) limits.putIfAbsent(label, limit);
        }
        return usage("Codex", new ArrayList<>(limits.values()), "Codex App Server");
    }

    static ProviderUsage parseClaude(Map<?, ?> message) {
        Map<?, ?> reply = UsageJson.object(message.get("response"));
        Map<?, ?> detail = UsageJson.object(reply.get("response"));
        Map<?, ?> rates = UsageJson.object(detail.get("rate_limits"));
        List<UsageLimit> limits = new ArrayList<>();
        for (String key : List.of("five_hour", "seven_day")) {
            Map<?, ?> window = UsageJson.object(rates.get(key));
            UsageLimit limit = limit("five_hour".equals(key) ? "5시간" : "주간",
                    window.get("utilization"), window.get("resets_at"));
            if (limit != null) limits.add(limit);
        }
        return usage("Claude", limits, "Claude Code");
    }

    private static UsageLimit limit(String label, Object percent, Object reset) {
        return percent instanceof Number number && Double.isFinite(number.doubleValue())
                ? new UsageLimit(label, clamp(number.doubleValue()), resetAt(reset)) : null;
    }

    private static double clamp(double percent) {
        return Math.max(0, Math.min(100, percent));
    }

    private static Instant resetAt(Object value) {
        try {
            if (value instanceof Number number && number.longValue() > 0) {
                return Instant.ofEpochSecond(number.longValue());
            }
            if (value instanceof String text && !text.isBlank()) {
                return OffsetDateTime.parse(text).toInstant();
            }
        } catch (DateTimeException ignored) {
            // Some plans report a percentage without a reset timestamp.
        }
        return null;
    }

    static ProviderUsage usage(String name, List<UsageLimit> limits, String source) {
        return limits.isEmpty() ? ProviderUsage.waiting(name, "계정 한도 데이터 대기 중")
                : new ProviderUsage(name, limits, source, Instant.now(), null);
    }
}
