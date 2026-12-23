package dev.tokenwidget;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

final class ClaudeDesktopUsage {
    private static final String SCRIPT = """
            $ErrorActionPreference = 'Stop'
            [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false)
            Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
            $trueCondition = [Windows.Automation.Condition]::TrueCondition
            $program = [Windows.Automation.AutomationElement]::RootElement
            $windows = $program.FindAll([Windows.Automation.TreeScope]::Children, $trueCondition)
            $configured = $env:AI_USAGE_WIDGET_CLAUDE_INSTALL
            $selected = foreach ($window in $windows) {
                try {
                    $process = Get-Process -Id $window.Current.ProcessId -ErrorAction Stop
                    if ($process.ProcessName -eq 'Claude') { $window }
                    elseif ($configured -and $process.Path -and
                        ($process.Path -eq $configured -or
                        $process.Path.StartsWith($configured.TrimEnd('\\\\') + '\\\\', [StringComparison]::OrdinalIgnoreCase))) {
                        $window
                    }
                } catch {}
            }
            $scope = [Windows.Automation.TreeScope]::Descendants
            $nameProperty = [Windows.Automation.AutomationElement]::NameProperty
            $typeProperty = [Windows.Automation.AutomationElement]::ControlTypeProperty

            function Find-NamedControl($window, $names, $type) {
                $byType = [Windows.Automation.PropertyCondition]::new($typeProperty, $type)
                foreach ($name in $names) {
                    $byName = [Windows.Automation.PropertyCondition]::new($nameProperty, $name)
                    $match = $window.FindFirst($scope, [Windows.Automation.AndCondition]::new([Windows.Automation.Condition[]]@($byType, $byName)))
                    if ($match -and -not $match.Current.IsOffscreen) { return $match }
                }
                return $null
            }

            function Read-UsageBars($window) {
                $byType = [Windows.Automation.PropertyCondition]::new(
                    $typeProperty, [Windows.Automation.ControlType]::ProgressBar)
                $result = @{}
                foreach ($bar in $window.FindAll($scope, $byType)) {
                    $label = $bar.Current.Name
                    if ($bar.Current.IsOffscreen) { continue }
                    $range = $null
                    if (-not $bar.TryGetCurrentPattern(
                        [Windows.Automation.RangeValuePattern]::Pattern, [ref]$range)) { continue }
                    $value = $range.Current
                    if ($value.Maximum -le $value.Minimum) { continue }
                    $percent = ($value.Value - $value.Minimum) * 100 / ($value.Maximum - $value.Minimum)
                    if ($label -match '^(현재 세션|Current session)$') {
                        $result.session = $percent
                    } elseif ($label -match '모든 모델|전체 모델|all models|^(이번 주|주간 한도|Current week|This week|Weekly limit)$') {
                        $result.weekly = $percent
                    }
                }
                return $result
            }

            function Invoke-Control($control) {
                $action = $null
                if ($control -and $control.TryGetCurrentPattern(
                    [Windows.Automation.InvokePattern]::Pattern, [ref]$action)) {
                    $action.Invoke()
                    return $true
                }
                return $false
            }

            function Open-UsagePage($window) {
                $menuItem = [Windows.Automation.ControlType]::MenuItem
                $button = [Windows.Automation.ControlType]::Button
                $names = @('사용량', 'Usage')
                $settingsTab = Find-NamedControl $window $names $button
                if ($settingsTab) { return (Invoke-Control $settingsTab) }

                $profile = $window.FindAll($scope, [Windows.Automation.PropertyCondition]::new(
                    $typeProperty, $button)) | Where-Object {
                        $_.Current.ClassName -match '(^|\\s)df-user-menu-btn(\\s|$)' -and -not $_.Current.IsOffscreen
                    } | Select-Object -First 1
                $expand = $null
                if (-not $profile -or -not $profile.TryGetCurrentPattern(
                    [Windows.Automation.ExpandCollapsePattern]::Pattern, [ref]$expand)) { return $false }

                $openedMenu = $expand.Current.ExpandCollapseState -ne [Windows.Automation.ExpandCollapseState]::Expanded
                if ($openedMenu) { $expand.Expand() }
                try {
                    for ($attempt = 0; $attempt -lt 4; $attempt++) {
                        Start-Sleep -Milliseconds 220
                        if (Invoke-Control (Find-NamedControl $window $names $menuItem)) { return $true }
                    }
                    $settings = Find-NamedControl $window @('설정', 'Settings') $menuItem
                    if (-not (Invoke-Control $settings)) { return $false }
                    for ($attempt = 0; $attempt -lt 4; $attempt++) {
                        Start-Sleep -Milliseconds 220
                        if (Invoke-Control (Find-NamedControl $window $names $button)) { return $true }
                    }
                    return $false
                } finally {
                    if ($openedMenu) {
                        try {
                            if ($expand.Current.ExpandCollapseState -eq
                                [Windows.Automation.ExpandCollapseState]::Expanded) { $expand.Collapse() }
                        } catch {}
                    }
                }
            }

            foreach ($window in $selected) {
                try {
                    $result = Read-UsageBars $window
                    if (-not $result.Count -and (Open-UsagePage $window)) {
                        for ($attempt = 0; $attempt -lt 8 -and -not $result.Count; $attempt++) {
                            Start-Sleep -Milliseconds 225
                            $result = Read-UsageBars $window
                        }
                    }
                    if ($result.Count) {
                        $result | ConvertTo-Json -Compress
                        exit 0
                    }
                } catch {}
            }
            '{}'
            """;

    private ClaudeDesktopUsage() {}

    static ProviderUsage read(AgentInstallations installations) {
        String windowsDir = System.getenv().getOrDefault("SystemRoot", "C:\\Windows");
        Path shell = Path.of(windowsDir, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        if (!Files.isRegularFile(shell)) return waiting();

        String encoded = Base64.getEncoder().encodeToString(SCRIPT.getBytes(StandardCharsets.UTF_16LE));
        String selected = installations.autoLocation("Claude").isEmpty()
                ? installations.configuredPath("Claude").map(Path::toString).orElse("") : "";
        List<String> args = List.of("-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
                "-EncodedCommand", encoded);
        try {
            return AgentProcess.run(List.of(shell.toString()), args, Duration.ofSeconds(12),
                    Map.of("AI_USAGE_WIDGET_CLAUDE_INSTALL", selected), (output, input) -> {
                        input.close();
                        Map<?, ?> values = UsageJson.parse(AgentProcess.readAll(output));
                        List<UsageLimit> limits = new ArrayList<>();
                        append(limits, "5시간", values.get("session"));
                        append(limits, "주간", values.get("weekly"));
                        return limits.isEmpty() ? waiting()
                                : SignedInUsageReader.usage("Claude", limits, "Claude Desktop 사용량");
                    });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return waiting();
        } catch (IOException | IllegalArgumentException e) {
            return waiting();
        }
    }

    private static void append(List<UsageLimit> limits, String label, Object value) {
        if (value instanceof Number percent && Double.isFinite(percent.doubleValue())) {
            limits.add(new UsageLimit(label, percent.doubleValue(), null));
        }
    }

    private static ProviderUsage waiting() {
        return ProviderUsage.waiting("Claude", "Claude Desktop 사용량 화면 대기 중");
    }
}
