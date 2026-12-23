package dev.tokenwidget;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.prefs.Preferences;
import java.util.regex.Pattern;
import java.util.stream.Stream;

final class AgentInstallations {
    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    private final Preferences configuredPaths;
    private final List<Path> searchDirectories;

    record Command(Path location, List<String> prefix) {}

    AgentInstallations(Preferences preferences) {
        configuredPaths = preferences.node("agent-installations");
        searchDirectories = searchDirectories();
    }

    static AgentInstallations forWidget() {
        return new AgentInstallations(Preferences.userNodeForPackage(UsageWidget.class));
    }

    Preferences preferences() {
        return configuredPaths;
    }

    Optional<Command> command(String agent) {
        return autoCommand(agent).or(() -> configuredPath(agent).flatMap(path -> {
            if (Files.isDirectory(path)) {
                return Stream.of(path, path.resolve("bin"), path.resolve("Contents/MacOS"))
                        .flatMap(directory -> commandIn(agent, directory).stream())
                        .findFirst();
            }
            String file = path.getFileName().toString().toLowerCase(Locale.ROOT);
            String program = programName(agent);
            boolean cli = (file.equals(program) || file.equals(program + ".exe"))
                    && !("Claude".equals(agent) && path.toString().toLowerCase(Locale.ROOT).contains("windowsapps"));
            return cli && isRunnable(path) ? Optional.of(new Command(path, List.of(path.toString())))
                    : Optional.ofNullable(path.getParent()).flatMap(directory -> commandIn(agent, directory));
        }));
    }

    Optional<Path> autoLocation(String agent) {
        Optional<Path> command = autoCommand(agent).map(Command::location);
        return "Antigravity".equals(agent) || "Codex".equals(agent) ? command
                : command.or(() -> runningApplication(agent));
    }

    Optional<Path> configuredPath(String agent) {
        return path(configuredPaths.get(agent, "")).filter(Path::isAbsolute);
    }

    private Optional<Command> autoCommand(String agent) {
        return searchDirectories.stream().flatMap(dir -> commandIn(agent, dir).stream()).findFirst();
    }

    private Optional<Command> commandIn(String agent, Path dir) {
        String name = programName(agent);
        if (name.isEmpty()) return Optional.empty();

        Path executable = dir.resolve(name + (WINDOWS ? ".exe" : ""));
        if (isRunnable(executable)
                && !("Claude".equals(agent) && executable.toString().toLowerCase(Locale.ROOT).contains("windowsapps"))) {
            return Optional.of(new Command(executable, List.of(executable.toString())));
        }

        if (!WINDOWS) return Optional.empty();
        // Windows npm shims point at a JavaScript entry point. Invoke Node directly.
        List<Path> entries = switch (agent) {
            case "Codex" -> List.of(dir.resolve("node_modules/@openai/codex/bin/codex.js"));
            case "Claude" -> List.of(
                    dir.resolve("node_modules/@anthropic-ai/claude-code/cli-wrapper.cjs"),
                    dir.resolve("node_modules/@anthropic-ai/claude-code/cli.js"));
            default -> List.of();
        };
        if ("Claude".equals(agent)) {
            Path nativeCli = dir.resolve("node_modules/@anthropic-ai/claude-code/bin/claude.exe");
            if (isRunnable(nativeCli)) {
                return Optional.of(new Command(nativeCli, List.of(nativeCli.toString())));
            }
        }
        Optional<Path> entry = entries.stream().filter(Files::isRegularFile).findFirst();
        if (entry.isEmpty()) return Optional.empty();
        return Stream.concat(Stream.of(dir), searchDirectories.stream())
                .map(folder -> folder.resolve("node.exe")).filter(AgentInstallations::isRunnable)
                .findFirst().map(node -> new Command(entry.get(), List.of(node.toString(), entry.get().toString())));
    }

    private static String programName(String agent) {
        return switch (agent) {
            case "Antigravity" -> "agy";
            case "Codex" -> "codex";
            case "Claude" -> "claude";
            case "Cursor" -> "cursor";
            case "Copilot" -> "copilot";
            default -> "";
        };
    }

    private static boolean isRunnable(Path path) {
        return Files.isRegularFile(path) && Files.isExecutable(path)
                && (!WINDOWS || path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".exe"));
    }

    private static Optional<Path> runningApplication(String agent) {
        if (!WINDOWS) return Optional.empty();
        String executable = switch (agent) {
            case "Claude", "Antigravity", "Codex", "Cursor", "Copilot" -> agent + ".exe";
            default -> "";
        };
        try (Stream<ProcessHandle> processes = ProcessHandle.allProcesses()) {
            return processes.flatMap(process -> process.info().command().flatMap(AgentInstallations::path).stream())
                    .filter(file -> file.getFileName() != null
                            && executable.equalsIgnoreCase(file.getFileName().toString()))
                    .findFirst();
        }
    }

    private static List<Path> searchDirectories() {
        Set<Path> directories = new LinkedHashSet<>();
        for (String entry : Optional.ofNullable(System.getenv("PATH")).orElse("").split(Pattern.quote(File.pathSeparator))) {
            path(entry).filter(Path::isAbsolute).ifPresent(directories::add);
        }
        Path home = Path.of(System.getProperty("user.home"));
        directories.add(home.resolve(".local/bin"));
        if (WINDOWS) {
            path(System.getenv("LOCALAPPDATA")).ifPresent(base -> {
                directories.add(base.resolve("agy/bin"));
                directories.add(base.resolve("Microsoft/WindowsApps"));
            });
            path(System.getenv("APPDATA")).ifPresent(base -> directories.add(base.resolve("npm")));
        } else {
            directories.add(Path.of("/opt/homebrew/bin"));
            directories.add(Path.of("/usr/local/bin"));
        }
        return new ArrayList<>(directories);
    }

    private static Optional<Path> path(String value) {
        if (value == null || value.isBlank()) return Optional.empty();
        try {
            return Optional.of(Path.of(value.replaceFirst("^\"(.*)\"$", "$1")));
        } catch (InvalidPathException e) {
            return Optional.empty();
        }
    }
}
