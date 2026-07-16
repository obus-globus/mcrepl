package dev.mcrepl.universal;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.UIManager;
import javax.swing.table.AbstractTableModel;

/** Small dependency-free launcher for selecting a JVM and loading this JAR as an agent. */
final class InjectorUi {
    private final JFrame frame = new JFrame("Universal mcREPL Injector");
    private final CandidateTableModel model = new CandidateTableModel();
    private final JTable table = new JTable(model);
    private final JTextArea log = new JTextArea();
    private final JLabel status = new JLabel("Looking for running JVMs…");
    private final JButton refresh = new JButton("Refresh");
    private final JButton inject = new JButton("Inject mcREPL");
    private final JCheckBox showAll = new JCheckBox("Show all JVMs");
    private boolean busy;

    private InjectorUi() {
        build();
    }

    static void open() {
        if (GraphicsEnvironment.isHeadless()) {
            throw new IllegalStateException("the injector UI requires a graphical desktop");
        }
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                try {
                    UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
                } catch (Exception ignored) {}
                InjectorUi ui = new InjectorUi();
                ui.frame.setVisible(true);
                ui.refreshCandidates();
            }
        });
    }

    private void build() {
        frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        frame.setMinimumSize(new Dimension(680, 420));
        frame.setSize(820, 520);
        frame.setLocationByPlatform(true);

        JPanel heading = new JPanel(new BorderLayout(0, 4));
        heading.setBorder(BorderFactory.createEmptyBorder(12, 12, 8, 12));
        JLabel title = new JLabel("Inject mcREPL into a running Minecraft JVM");
        title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() + 2.0f));
        heading.add(title, BorderLayout.NORTH);
        heading.add(new JLabel("Select an instance below. Likely Minecraft processes are shown first."),
            BorderLayout.SOUTH);
        frame.add(heading, BorderLayout.NORTH);

        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setAutoCreateRowSorter(true);
        table.getColumnModel().getColumn(0).setPreferredWidth(90);
        table.getColumnModel().getColumn(0).setMaxWidth(120);
        table.getColumnModel().getColumn(1).setPreferredWidth(140);
        table.getSelectionModel().addListSelectionListener(event -> updateButtons());
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(event) && inject.isEnabled()) {
                    injectSelected();
                }
            }
        });

        log.setEditable(false);
        log.setLineWrap(true);
        log.setWrapStyleWord(true);
        log.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        log.setText("Ready. Refresh if Minecraft was started after this window opened.\n");

        JScrollPane candidates = new JScrollPane(table);
        candidates.setBorder(BorderFactory.createTitledBorder("Running JVMs"));
        JScrollPane output = new JScrollPane(log);
        output.setBorder(BorderFactory.createTitledBorder("Status log"));
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, candidates, output);
        split.setResizeWeight(0.62d);
        split.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));
        frame.add(split, BorderLayout.CENTER);

        JPanel actions = new JPanel(new BorderLayout());
        actions.setBorder(BorderFactory.createEmptyBorder(8, 12, 12, 12));
        actions.add(status, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.add(showAll);
        buttons.add(refresh);
        buttons.add(inject);
        actions.add(buttons, BorderLayout.EAST);
        frame.add(actions, BorderLayout.SOUTH);

        refresh.addActionListener(event -> refreshCandidates());
        showAll.addActionListener(event -> applyFilter());
        inject.addActionListener(event -> injectSelected());
        frame.getRootPane().setDefaultButton(inject);
        frame.getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
            .put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "close");
        frame.getRootPane().getActionMap().put("close", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                frame.dispose();
            }
        });
        updateButtons();
    }

    private void refreshCandidates() {
        if (busy) return;
        setBusy(true, "Scanning running JVMs…");
        new SwingWorker<List<Candidate>, Void>() {
            @Override
            protected List<Candidate> doInBackground() {
                List<Candidate> found = new ArrayList<Candidate>();
                String self = ProcessIds.current();
                for (JvmDiscovery.Jvm descriptor : JvmDiscovery.list()) {
                    if (self.equals(descriptor.pid)) continue;
                    String displayName = descriptor.command;
                    boolean active = hasLiveDiscovery(descriptor.pid);
                    found.add(new Candidate(
                        descriptor.pid,
                        displayName == null || displayName.trim().isEmpty() ? "(command unavailable)" : displayName,
                        isLikelyMinecraftCommand(displayName),
                        active));
                }
                Collections.sort(found, Candidate.ORDER);
                return found;
            }

            @Override
            protected void done() {
                try {
                    model.setAll(get());
                    applyFilter();
                    int likely = model.likelyCount();
                    status.setText(likely == 0
                        ? "No obvious Minecraft JVM found; use “Show all JVMs” if it is running."
                        : likely + " likely Minecraft JVM" + (likely == 1 ? "" : "s") + " found.");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    showFailure("JVM scan interrupted", interrupted);
                } catch (ExecutionException failure) {
                    showFailure("Could not list running JVMs", failure.getCause());
                } finally {
                    setBusy(false, status.getText());
                }
            }
        }.execute();
    }

    private void applyFilter() {
        String selectedPid = selectedPid();
        model.applyFilter(showAll.isSelected());
        if (model.getRowCount() == 0 && !showAll.isSelected() && model.hasAny()) {
            showAll.setSelected(true);
            model.applyFilter(true);
        }
        restoreSelection(selectedPid);
        if (table.getSelectedRow() < 0 && model.getRowCount() > 0) table.setRowSelectionInterval(0, 0);
        updateButtons();
    }

    private void injectSelected() {
        final String pid = selectedPid();
        if (pid == null || busy) return;
        append("Injecting into PID " + pid + "…");
        setBusy(true, "Attaching to PID " + pid + "…");
        new SwingWorker<String, Void>() {
            @Override
            protected String doInBackground() throws Exception {
                return Main.attach(pid, new Main.ProgressListener() {
                    @Override
                    public void message(final String message) {
                        SwingUtilities.invokeLater(new Runnable() {
                            @Override
                            public void run() {
                                append(message);
                            }
                        });
                    }
                });
            }

            @Override
            protected void done() {
                boolean refreshAfter = false;
                try {
                    String info = get();
                    append("Injection complete.\n" + info);
                    status.setText("mcREPL is active in PID " + pid + '.');
                    JOptionPane.showMessageDialog(
                        frame,
                        "mcREPL is now active in JVM " + pid + ".",
                        "Injection complete",
                        JOptionPane.INFORMATION_MESSAGE);
                    refreshAfter = true;
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    showFailure("Injection interrupted", interrupted);
                } catch (ExecutionException failure) {
                    showFailure("Injection failed", failure.getCause());
                } finally {
                    setBusy(false, status.getText());
                }
                if (refreshAfter) refreshCandidates();
            }
        }.execute();
    }

    private void setBusy(boolean value, String message) {
        busy = value;
        status.setText(message);
        updateButtons();
    }

    private void updateButtons() {
        refresh.setEnabled(!busy);
        showAll.setEnabled(!busy);
        inject.setEnabled(!busy && selectedPid() != null);
    }

    private String selectedPid() {
        int viewRow = table.getSelectedRow();
        if (viewRow < 0) return null;
        int modelRow = table.convertRowIndexToModel(viewRow);
        return model.pidAt(modelRow);
    }

    private void restoreSelection(String pid) {
        if (pid == null) return;
        int modelRow = model.indexOf(pid);
        if (modelRow < 0) return;
        int viewRow = table.convertRowIndexToView(modelRow);
        if (viewRow >= 0) table.setRowSelectionInterval(viewRow, viewRow);
    }

    private void append(String message) {
        log.append(message);
        if (!message.endsWith("\n")) log.append("\n");
        log.setCaretPosition(log.getDocument().getLength());
    }

    private void showFailure(String title, Throwable failure) {
        Throwable real = failure == null ? new IllegalStateException("unknown failure") : failure;
        append(title + ": " + real);
        status.setText(title + '.');
        JOptionPane.showMessageDialog(frame, String.valueOf(real), title, JOptionPane.ERROR_MESSAGE);
    }

    private static boolean hasLiveDiscovery(String pid) {
        if (!Discovery.exists(pid)) return false;
        try {
            return pid.equals(Discovery.read(pid).getProperty("pid"));
        } catch (Exception ignored) {
            return false;
        }
    }

    static boolean isLikelyMinecraftCommand(String command) {
        if (command == null) return false;
        String value = command.toLowerCase(Locale.ROOT);
        return value.contains("minecraft")
            || value.contains("org.prismlauncher.entrypoint")
            || value.contains("org.multimc.entrypoint")
            || value.contains("fabric-server-launch")
            || value.contains("knotclient")
            || value.contains("knotserver")
            || value.contains("forge")
            || value.contains("fmlloader")
            || value.contains("modlauncher")
            || value.contains("bootstraplauncher")
            || value.contains("launchwrapper")
            || value.matches(".*(^|[\\/ ])server\\.jar($| ).*");
    }

    private static final class Candidate {
        static final Comparator<Candidate> ORDER = new Comparator<Candidate>() {
            @Override
            public int compare(Candidate left, Candidate right) {
                int rank = Integer.compare(right.rank(), left.rank());
                if (rank != 0) return rank;
                try {
                    return Long.compare(Long.parseLong(left.pid), Long.parseLong(right.pid));
                } catch (NumberFormatException ignored) {
                    return left.pid.compareTo(right.pid);
                }
            }
        };

        final String pid;
        final String command;
        final boolean likelyMinecraft;
        final boolean active;

        Candidate(String pid, String command, boolean likelyMinecraft, boolean active) {
            this.pid = pid;
            this.command = command;
            this.likelyMinecraft = likelyMinecraft;
            this.active = active;
        }

        int rank() {
            return active ? 2 : likelyMinecraft ? 1 : 0;
        }

        String detection() {
            if (active) return "mcREPL active";
            return likelyMinecraft ? "Minecraft likely" : "Other JVM";
        }
    }

    @SuppressWarnings("serial")
    private static final class CandidateTableModel extends AbstractTableModel {
        private final List<Candidate> all = new ArrayList<Candidate>();
        private final List<Candidate> visible = new ArrayList<Candidate>();

        void setAll(List<Candidate> candidates) {
            all.clear();
            all.addAll(candidates);
        }

        void applyFilter(boolean showAll) {
            visible.clear();
            for (Candidate candidate : all) {
                if (showAll || candidate.likelyMinecraft || candidate.active) visible.add(candidate);
            }
            fireTableDataChanged();
        }

        boolean hasAny() {
            return !all.isEmpty();
        }

        int likelyCount() {
            int result = 0;
            for (Candidate candidate : all) {
                if (candidate.likelyMinecraft || candidate.active) result++;
            }
            return result;
        }

        String pidAt(int row) {
            return row >= 0 && row < visible.size() ? visible.get(row).pid : null;
        }

        int indexOf(String pid) {
            for (int i = 0; i < visible.size(); i++) {
                if (visible.get(i).pid.equals(pid)) return i;
            }
            return -1;
        }

        @Override
        public int getRowCount() {
            return visible.size();
        }

        @Override
        public int getColumnCount() {
            return 3;
        }

        @Override
        public String getColumnName(int column) {
            if (column == 0) return "PID";
            if (column == 1) return "Detected as";
            return "Java command";
        }

        @Override
        public Object getValueAt(int row, int column) {
            Candidate candidate = visible.get(row);
            if (column == 0) return candidate.pid;
            if (column == 1) return candidate.detection();
            return candidate.command;
        }
    }
}
