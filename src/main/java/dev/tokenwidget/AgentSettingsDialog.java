package dev.tokenwidget;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.KeyEvent;
import java.io.File;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

final class AgentSettingsDialog extends JDialog {
    private final AgentInstallations agents;
    private final Preferences installations;
    private final Map<String, JTextField> pathFields = new LinkedHashMap<>();

    AgentSettingsDialog(JFrame owner, List<String> agents, Preferences preferences) {
        super(owner, "설정", true);
        this.agents = new AgentInstallations(preferences);
        installations = this.agents.preferences();
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        JPanel form = new JPanel(new GridBagLayout());
        int row = 0;
        for (String agent : agents) {
            addPathRow(form, agent, row++);
        }

        JPanel content = new JPanel(new BorderLayout(0, 10));
        content.setBorder(BorderFactory.createEmptyBorder(16, 16, 10, 16));
        content.add(new JLabel("AI 에이전트 설치 경로"), BorderLayout.NORTH);
        content.add(form, BorderLayout.CENTER);

        JButton save = new JButton("저장");
        save.addActionListener(event -> savePaths());
        JButton cancel = new JButton("취소");
        cancel.addActionListener(event -> dispose());
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        actions.add(save);
        actions.add(cancel);

        JPanel footer = new JPanel(new BorderLayout(0, 12));
        footer.add(new JLabel("자동 검색에 실패한 에이전트만 설치 폴더 또는 실행 파일을 지정하세요."),
                BorderLayout.NORTH);
        footer.add(actions, BorderLayout.SOUTH);
        content.add(footer, BorderLayout.SOUTH);
        setContentPane(content);
        getRootPane().setDefaultButton(save);
        getRootPane().registerKeyboardAction(event -> dispose(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        pack();
        setMinimumSize(getSize());
        setLocationRelativeTo(owner);
    }

    private void addPathRow(JPanel form, String agent, int row) {
        String displayName = "Copilot".equals(agent) ? "GitHub Copilot" : agent;
        var detected = agents.autoLocation(agent);
        JTextField field = new JTextField(detected.map(Path::toString).orElseGet(
                () -> installations.get(agent, "")), 34);
        field.setEditable(detected.isEmpty());
        field.setToolTipText(detected.isPresent() ? "자동 감지된 경로" : "경로를 비워 두면 자동 검색합니다.");
        if (detected.isEmpty()) pathFields.put(agent, field);

        JLabel label = new JLabel(displayName);
        label.setLabelFor(field);
        JButton browse = new JButton(detected.isPresent() ? "자동 감지" : "찾아보기");
        browse.setEnabled(detected.isEmpty());
        browse.getAccessibleContext().setAccessibleName(displayName + " 설치 경로 찾아보기");
        browse.addActionListener(event -> browsePath(displayName, field));

        GridBagConstraints constraints = new GridBagConstraints();
        constraints.gridy = row;
        constraints.anchor = GridBagConstraints.LINE_START;
        constraints.insets = new Insets(4, 0, 4, 10);
        form.add(label, constraints);

        constraints.gridx = 1;
        constraints.weightx = 1;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        form.add(field, constraints);

        constraints.gridx = 2;
        constraints.weightx = 0;
        constraints.fill = GridBagConstraints.NONE;
        constraints.insets.right = 0;
        form.add(browse, constraints);
    }

    private void browsePath(String agent, JTextField field) {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(agent + " 설치 경로 선택");
        chooser.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES);
        String currentPath = unquote(field.getText());
        if (!currentPath.isEmpty()) {
            File selected = new File(currentPath);
            if (selected.isDirectory()) {
                chooser.setCurrentDirectory(selected);
            } else if (selected.isFile()) {
                chooser.setSelectedFile(selected);
            }
        }
        if (chooser.showDialog(this, "선택") == JFileChooser.APPROVE_OPTION) {
            field.setText(chooser.getSelectedFile().getAbsolutePath());
        }
    }

    private void savePaths() {
        Map<String, String> paths = new LinkedHashMap<>();
        for (Map.Entry<String, JTextField> entry : pathFields.entrySet()) {
            JTextField field = entry.getValue();
            String path = unquote(field.getText());
            if (!isValidPath(path)) {
                JOptionPane.showMessageDialog(this, entry.getKey() + "의 전체 경로를 입력하세요.",
                        "경로 확인", JOptionPane.WARNING_MESSAGE);
                field.requestFocusInWindow();
                field.selectAll();
                return;
            }
            paths.put(entry.getKey(), path);
        }

        try {
            paths.forEach((agent, path) -> {
                if (path.isEmpty()) {
                    installations.remove(agent);
                } else {
                    installations.put(agent, path);
                }
            });
            installations.flush();
            dispose();
        } catch (BackingStoreException | SecurityException e) {
            JOptionPane.showMessageDialog(this, "설정을 저장하지 못했습니다. 다시 시도해 주세요.",
                    "저장 오류", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static String unquote(String input) {
        String path = input.strip();
        if (path.length() >= 2 && path.startsWith("\"") && path.endsWith("\"")) {
            return path.substring(1, path.length() - 1);
        }
        return path;
    }

    private static boolean isValidPath(String path) {
        if (path.isEmpty()) return true;
        try {
            return path.length() <= Preferences.MAX_VALUE_LENGTH && Path.of(path).isAbsolute();
        } catch (InvalidPathException e) {
            return false;
        }
    }
}
