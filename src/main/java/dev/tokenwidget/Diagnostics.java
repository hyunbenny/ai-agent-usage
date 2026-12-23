package dev.tokenwidget;

public final class Diagnostics {
    private Diagnostics() {
    }

    public static void main(String[] args) {
        SignedInUsageReader signedIn = new SignedInUsageReader(AgentInstallations.forWidget());
        java.util.List<String> agents = java.util.Arrays.asList(args);
        if (agents.isEmpty() || agents.contains("Codex")) print(signedIn.readCodex());
        if (agents.isEmpty() || agents.contains("Antigravity")) print(signedIn.readAntigravity());
        if (agents.isEmpty() || agents.contains("Claude")) print(signedIn.readClaude());
        if (agents.isEmpty() || agents.contains("Copilot")) print(new CopilotUsageReader().readLatest());
    }

    private static void print(ProviderUsage usage) {
        System.out.println("provider=" + usage.provider());
        for (UsageLimit limit : usage.limits()) {
            System.out.println("limit[" + limit.label() + "] percent=" + limit.percent()
                    + " resetAt=" + limit.resetAt());
        }
        System.out.println("detail=" + usage.detail());
        System.out.println("error=" + usage.error());
        System.out.println("visible=" + usage.hasData());
        System.out.println();
    }
}
