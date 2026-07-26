package dev.mcrepl.universal;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.TransferHandler;
import javax.swing.UIManager;
import javax.swing.table.AbstractTableModel;

/** Dependency-free launcher, artifact drop target, and resident REPL manager. */
final class InjectorUi {
    private final JFrame frame = new JFrame("Universal mcREPL Injector");
    private final CandidateTableModel model = new CandidateTableModel();
    private final JTable table = new JTable(model) {
        private static final long serialVersionUID = 1L;

        @Override
        public String getToolTipText(MouseEvent event) {
            int viewRow = rowAtPoint(event.getPoint());
            if (viewRow < 0) return null;
            TargetCandidates.Candidate candidate =
                model.candidateAt(convertRowIndexToModel(viewRow));
            if (candidate == null) return null;
            if (candidate.command.length() <= 240) {
                return "<html><div width=\"480\">" + html(candidate.command) + "</div></html>";
            }
            return "<html>" + html(candidate.summary())
                + "<br><i>Right-click to view the full Java command.</i></html>";
        }
    };
    private final JTextArea log = new JTextArea();
    private final JScrollPane logPane = new JScrollPane(log);
    private final JLabel status = new JLabel("Looking for running JVMs…");
    private final JButton refresh = new JButton("Refresh");
    private final JButton inject = new JButton("Inject");
    private final JButton showLog = new JButton("Show log");
    private final JCheckBox showAll = new JCheckBox("All JVMs");
    private final JPanel installedRows = new JPanel();
    private final List<JButton> installedButtons = new ArrayList<JButton>();
    private final List<File> pendingArtifacts = new ArrayList<File>();
    private final Timer installedTimer;
    private final Timer pendingTimer;
    private boolean busy;
    private boolean installedRefreshRunning;

    private InjectorUi() {
        build();
        installedTimer = new Timer(2_000, event -> refreshInstalled());
        installedTimer.start();
        pendingTimer = new Timer(1_500, event -> {
            if (!pendingArtifacts.isEmpty() && !busy) refreshCandidates();
        });
        pendingTimer.start();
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
        frame.setMinimumSize(new Dimension(540, 390));
        frame.setSize(620, 460);
        frame.setLocationByPlatform(true);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                installedTimer.stop();
                pendingTimer.stop();
            }
        });

        JPanel heading = new JPanel(new BorderLayout(0, 4));
        heading.setBorder(BorderFactory.createEmptyBorder(8, 10, 6, 10));
        JLabel title = new JLabel("mcREPL Injector");
        title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() + 1.0f));
        heading.add(title, BorderLayout.NORTH);
        heading.add(new JLabel(
            "Select Minecraft, then drop .mcrepl or .java anywhere in this window."),
            BorderLayout.SOUTH);
        frame.add(heading, BorderLayout.NORTH);

        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setAutoCreateRowSorter(true);
        table.getColumnModel().getColumn(0).setPreferredWidth(90);
        table.getColumnModel().getColumn(0).setMaxWidth(120);
        table.getColumnModel().getColumn(1).setPreferredWidth(115);
        table.getColumnModel().getColumn(1).setMaxWidth(140);
        table.getSelectionModel().addListSelectionListener(event -> {
            if (event.getValueIsAdjusting()) return;
            updateButtons();
            refreshInstalled();
            processPendingIfReady();
        });
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                showCandidateMenu(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                showCandidateMenu(event);
            }

            @Override
            public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2
                    && SwingUtilities.isLeftMouseButton(event)
                    && inject.isEnabled()) {
                    injectSelected();
                }
            }
        });

        log.setEditable(false);
        log.setLineWrap(true);
        log.setWrapStyleWord(true);
        log.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        log.setText("Ready. Drop a universal bundle or Java source anywhere in this window.\n");

        JScrollPane candidates = new JScrollPane(table);
        candidates.setBorder(BorderFactory.createTitledBorder("Running JVMs"));

        installedRows.setLayout(new BoxLayout(installedRows, BoxLayout.Y_AXIS));
        showInstalledMessage("Select a Minecraft JVM to inspect its installed REPLs.");
        JScrollPane installed = new JScrollPane(installedRows);
        installed.setBorder(BorderFactory.createTitledBorder("Installed REPLs in selected JVM"));
        installed.getVerticalScrollBar().setUnitIncrement(12);

        JSplitPane targets = new JSplitPane(JSplitPane.VERTICAL_SPLIT, candidates, installed);
        targets.setResizeWeight(0.52d);
        targets.setBorder(BorderFactory.createEmptyBorder());

        targets.setDividerSize(5);
        targets.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 6));
        logPane.setBorder(BorderFactory.createTitledBorder("Status log"));
        logPane.setPreferredSize(new Dimension(100, 135));
        logPane.setVisible(false);
        JPanel center = new JPanel(new BorderLayout(0, 4));
        center.add(targets, BorderLayout.CENTER);
        center.add(logPane, BorderLayout.SOUTH);
        frame.add(center, BorderLayout.CENTER);

        JPanel actions = new JPanel(new BorderLayout());
        actions.setBorder(BorderFactory.createEmptyBorder(6, 10, 8, 10));
        actions.add(status, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(showLog);
        buttons.add(showAll);
        buttons.add(refresh);
        buttons.add(inject);
        actions.add(buttons, BorderLayout.EAST);
        frame.add(actions, BorderLayout.SOUTH);

        refresh.addActionListener(event -> refreshCandidates());
        showLog.addActionListener(event -> toggleLog());
        showAll.addActionListener(event -> applyFilter());
        inject.addActionListener(event -> injectSelected());
        showAll.setToolTipText("Include JVMs that do not look like Minecraft");
        inject.setToolTipText("Attach mcREPL to the selected JVM");
        frame.getRootPane().setDefaultButton(inject);
        frame.getRootPane().getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
            .put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "close");
        frame.getRootPane().getActionMap().put("close", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                frame.dispose();
            }
        });

        TransferHandler drop = new ArtifactDropHandler();
        installDropHandler(frame.getRootPane(), drop);
        updateButtons();
    }

    private void showCandidateMenu(MouseEvent event) {
        if (!event.isPopupTrigger()) return;
        int viewRow = table.rowAtPoint(event.getPoint());
        if (viewRow < 0) return;
        table.setRowSelectionInterval(viewRow, viewRow);
        final TargetCandidates.Candidate candidate =
            model.candidateAt(table.convertRowIndexToModel(viewRow));
        if (candidate == null) return;
        JPopupMenu menu = new JPopupMenu();
        JMenuItem showCommand = new JMenuItem("Show full Java command");
        showCommand.addActionListener(action -> showCommand(candidate));
        menu.add(showCommand);
        menu.show(table, event.getX(), event.getY());
    }

    private void showCommand(TargetCandidates.Candidate candidate) {
        JTextArea command = new JTextArea(candidate.command, 12, 76);
        command.setEditable(false);
        command.setLineWrap(true);
        command.setWrapStyleWord(false);
        command.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        command.setCaretPosition(0);
        JScrollPane scroll = new JScrollPane(command);
        scroll.setPreferredSize(new Dimension(700, 280));
        JOptionPane.showMessageDialog(
            frame,
            scroll,
            "Java command — PID " + candidate.pid,
            JOptionPane.PLAIN_MESSAGE);
    }

    private void refreshCandidates() {
        if (busy) return;
        setBusy(true, "Scanning running JVMs…");
        new SwingWorker<List<TargetCandidates.Candidate>, Void>() {
            @Override
            protected List<TargetCandidates.Candidate> doInBackground() {
                return TargetCandidates.list();
            }

            @Override
            protected void done() {
                try {
                    model.setAll(get());
                    applyFilter();
                    int likely = model.likelyCount();
                    status.setText(likely == 0
                        ? "No likely Minecraft JVM found."
                        : likely + " likely Minecraft JVM" + (likely == 1 ? "" : "s") + " found.");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    showFailure("JVM scan interrupted", interrupted);
                } catch (ExecutionException failure) {
                    showFailure("Could not list running JVMs", failure.getCause());
                } finally {
                    setBusy(false, status.getText());
                }
                processPendingIfReady();
            }
        }.execute();
    }

    private void applyFilter() {
        String selectedPid = selectedPid();
        model.applyFilter(showAll.isSelected());
        table.clearSelection();
        restoreSelection(selectedPid);
        if (table.getSelectedRow() < 0 && model.getRowCount() == 1) {
            table.setRowSelectionInterval(0, 0);
        }
        updateButtons();
        processPendingIfReady();
    }

    private void injectSelected() {
        final String pid = selectedPid();
        if (pid == null || busy) return;
        append("Injecting into PID " + pid + "…");
        setBusy(true, "Attaching to PID " + pid + "…");
        new SwingWorker<String, Void>() {
            @Override
            protected String doInBackground() throws Exception {
                return Main.attach(pid, progressListener());
            }

            @Override
            protected void done() {
                try {
                    String info = get();
                    append("Injection complete.\n" + info);
                    status.setText("mcREPL is active in PID " + pid + '.');
                    JOptionPane.showMessageDialog(
                        frame,
                        "mcREPL is now active in JVM " + pid + ".",
                        "Injection complete",
                        JOptionPane.INFORMATION_MESSAGE);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    showFailure("Injection interrupted", interrupted);
                } catch (ExecutionException failure) {
                    showFailure("Injection failed", failure.getCause());
                } finally {
                    setBusy(false, status.getText());
                }
                refreshInstalled();
                refreshCandidates();
            }
        }.execute();
    }

    private void queueArtifacts(List<File> dropped) {
        List<File> accepted = acceptedArtifacts(dropped);
        if (accepted.isEmpty()) {
            showFailure(
                "Unsupported drop",
                new IllegalArgumentException("Drop one or more .mcrepl or .java files."));
            return;
        }
        pendingArtifacts.addAll(accepted);
        append("Queued " + accepted.size() + " artifact"
            + (accepted.size() == 1 ? "" : "s") + ": " + names(accepted));
        processPendingIfReady();
    }

    private void processPendingIfReady() {
        if (busy || pendingArtifacts.isEmpty()) return;
        final String pid = selectedPid();
        if (pid == null) {
            int candidates = model.getRowCount();
            status.setText(candidates == 0
                ? "Dropped REPL queued; waiting for a Minecraft JVM."
                : "Dropped REPL queued; select the target Minecraft JVM.");
            return;
        }
        final List<File> batch = new ArrayList<File>(pendingArtifacts);
        pendingArtifacts.clear();
        setBusy(true, "Running " + batch.size() + " dropped artifact"
            + (batch.size() == 1 ? "" : "s") + " in PID " + pid + "…");
        new SwingWorker<DropBatch, String>() {
            @Override
            protected DropBatch doInBackground() throws Exception {
                if (!Main.ping(pid)) {
                    publish("mcREPL is not active in PID " + pid + "; attaching first…");
                    Main.attach(pid, new Main.ProgressListener() {
                        @Override
                        public void message(String message) {
                            publish(message);
                        }
                    });
                }
                DropBatch result = new DropBatch();
                for (File artifact : batch) {
                    publish("Processing " + artifact.getName() + "…");
                    try {
                        ReplArtifactAction.Result action =
                            ReplArtifactAction.apply(pid, artifact);
                        result.succeeded++;
                        publish(action.action.label + " " + action.identity + '.');
                        publish(action.response);
                    } catch (Throwable failure) {
                        result.failures.add(artifact.getName() + ": " + failure);
                        publish("Failed " + artifact.getName() + ": " + failure);
                    }
                }
                return result;
            }

            @Override
            protected void process(List<String> messages) {
                for (String message : messages) append(message);
            }

            @Override
            protected void done() {
                try {
                    DropBatch result = get();
                    status.setText(result.failures.isEmpty()
                        ? "Finished " + result.succeeded + " artifact"
                            + (result.succeeded == 1 ? "" : "s") + " in PID " + pid + '.'
                        : "Finished with " + result.failures.size() + " failure"
                            + (result.failures.size() == 1 ? "" : "s") + '.');
                    if (!result.failures.isEmpty()) {
                        JOptionPane.showMessageDialog(
                            frame,
                            join(result.failures),
                            "Some dropped artifacts failed",
                            JOptionPane.ERROR_MESSAGE);
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    showFailure("Dropped artifact processing interrupted", interrupted);
                } catch (ExecutionException failure) {
                    showFailure("Could not attach to selected JVM", failure.getCause());
                } finally {
                    setBusy(false, status.getText());
                }
                refreshInstalled();
                processPendingIfReady();
            }
        }.execute();
    }

    private void refreshInstalled() {
        final String pid = selectedPid();
        if (pid == null) {
            showInstalledMessage("Select a Minecraft JVM to inspect its installed REPLs.");
            return;
        }
        if (busy || installedRefreshRunning) return;
        installedRefreshRunning = true;
        new SwingWorker<ReplArtifactAction.Snapshot, Void>() {
            @Override
            protected ReplArtifactAction.Snapshot doInBackground() throws Exception {
                if (!Main.ping(pid)) return null;
                return ReplArtifactAction.installed(pid);
            }

            @Override
            protected void done() {
                installedRefreshRunning = false;
                if (!pid.equals(selectedPid())) return;
                try {
                    ReplArtifactAction.Snapshot snapshot = get();
                    if (snapshot == null) {
                        showInstalledMessage(
                            "mcREPL is not attached. Use Inject or drop a REPL to attach automatically.");
                    } else {
                        showInstalled(snapshot, pid);
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException failure) {
                    showInstalledMessage("Could not read installed REPLs: "
                        + String.valueOf(failure.getCause()));
                }
            }
        }.execute();
    }

    private void showInstalled(ReplArtifactAction.Snapshot snapshot, final String pid) {
        installedRows.removeAll();
        installedButtons.clear();
        if (snapshot.installed.isEmpty()) {
            addInstalledMessage("No resident REPLs.");
        } else {
            for (final ReplArtifactAction.Installed record : snapshot.installed) {
                JPanel row = new JPanel(new BorderLayout(8, 2));
                row.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 0, 1, 0, table.getGridColor()),
                    BorderFactory.createEmptyBorder(7, 8, 7, 8)));
                JLabel identity = new JLabel(record.identity);
                identity.setFont(identity.getFont().deriveFont(Font.BOLD));
                row.add(identity, BorderLayout.NORTH);
                String detail = value(record.state, "unknown")
                    + " · " + value(record.executionMode, "unknown mode")
                    + " · generation " + record.generation;
                row.add(new JLabel(detail), BorderLayout.CENTER);
                JButton uninstall = new JButton("Uninstall");
                uninstall.setEnabled(!busy);
                uninstall.addActionListener(event -> uninstall(pid, record.identity));
                installedButtons.add(uninstall);
                row.add(uninstall, BorderLayout.EAST);
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
                installDropHandler(row, frame.getRootPane().getTransferHandler());
                installedRows.add(row);
            }
            installedRows.add(Box.createVerticalGlue());
        }
        installedRows.revalidate();
        installedRows.repaint();
    }

    private void showInstalledMessage(String message) {
        installedRows.removeAll();
        installedButtons.clear();
        addInstalledMessage(message);
        installedRows.revalidate();
        installedRows.repaint();
    }

    private void addInstalledMessage(String message) {
        JPanel row = new JPanel(new BorderLayout());
        row.setBorder(BorderFactory.createEmptyBorder(12, 10, 12, 10));
        row.add(new JLabel("<html>" + html(message) + "</html>"), BorderLayout.NORTH);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
        installDropHandler(row, frame.getRootPane().getTransferHandler());
        installedRows.add(row);
        installedRows.add(Box.createVerticalGlue());
    }

    private void uninstall(final String pid, final String identity) {
        if (busy) return;
        setBusy(true, "Uninstalling " + identity + "…");
        new SwingWorker<String, Void>() {
            @Override
            protected String doInBackground() throws Exception {
                return Main.lifecycleRequest(
                    pid, "/uninstall?class=" + Main.encode(identity));
            }

            @Override
            protected void done() {
                try {
                    append("Uninstalled " + identity + ".\n" + get());
                    status.setText("Uninstalled " + identity + '.');
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    showFailure("Uninstall interrupted", interrupted);
                } catch (ExecutionException failure) {
                    showFailure("Could not uninstall " + identity, failure.getCause());
                } finally {
                    setBusy(false, status.getText());
                }
                refreshInstalled();
            }
        }.execute();
    }

    private Main.ProgressListener progressListener() {
        return new Main.ProgressListener() {
            @Override
            public void message(final String message) {
                SwingUtilities.invokeLater(new Runnable() {
                    @Override
                    public void run() {
                        append(message);
                    }
                });
            }
        };
    }

    private void setBusy(boolean value, String message) {
        busy = value;
        status.setText(message);
        updateButtons();
    }

    private void updateButtons() {
        refresh.setEnabled(!busy);
        showLog.setEnabled(true);
        showAll.setEnabled(!busy);
        inject.setEnabled(!busy && selectedPid() != null);
        for (JButton button : installedButtons) button.setEnabled(!busy);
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

    private void toggleLog() {
        boolean visible = !logPane.isVisible();
        logPane.setVisible(visible);
        showLog.setText(visible ? "Hide log" : "Show log");
        frame.getContentPane().revalidate();
        frame.getContentPane().repaint();
        if (visible) log.setCaretPosition(log.getDocument().getLength());
    }

    private void showFailure(String title, Throwable failure) {
        Throwable real = failure == null ? new IllegalStateException("unknown failure") : failure;
        append(title + ": " + real);
        status.setText(title + '.');
        JOptionPane.showMessageDialog(frame, String.valueOf(real), title, JOptionPane.ERROR_MESSAGE);
    }

    static List<File> acceptedArtifacts(List<File> files) {
        List<File> accepted = new ArrayList<File>();
        if (files == null) return accepted;
        for (File file : files) {
            if (file == null || !file.isFile()) continue;
            String name = file.getName().toLowerCase(Locale.ROOT);
            if (name.endsWith(".mcrepl") || name.endsWith(".java")) accepted.add(file);
        }
        return accepted;
    }

    private static String names(List<File> files) {
        List<String> names = new ArrayList<String>();
        for (File file : files) names.add(file.getName());
        return join(names);
    }

    private static String join(List<String> values) {
        StringBuilder result = new StringBuilder();
        for (String value : values) {
            if (result.length() > 0) result.append(System.lineSeparator());
            result.append(value);
        }
        return result.toString();
    }

    private static String value(String value, String fallback) {
        return value == null || value.isEmpty() ? fallback : value;
    }

    private static String html(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static void installDropHandler(Component component, TransferHandler handler) {
        if (component instanceof JComponent) {
            ((JComponent) component).setTransferHandler(handler);
        }
        if (component instanceof Container) {
            for (Component child : ((Container) component).getComponents()) {
                installDropHandler(child, handler);
            }
        }
    }

    private final class ArtifactDropHandler extends TransferHandler {
        private static final long serialVersionUID = 1L;

        @Override
        public boolean canImport(TransferSupport support) {
            if (!support.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) return false;
            if (support.isDrop()) support.setDropAction(COPY);
            return true;
        }

        @Override
        public boolean importData(TransferSupport support) {
            if (!canImport(support)) return false;
            try {
                Transferable transferable = support.getTransferable();
                Object value = transferable.getTransferData(DataFlavor.javaFileListFlavor);
                if (!(value instanceof List)) return false;
                List<File> files = new ArrayList<File>();
                for (Object item : (List<?>) value) {
                    if (item instanceof File) files.add((File) item);
                }
                queueArtifacts(files);
                return true;
            } catch (Exception failure) {
                showFailure("Could not read dropped files", failure);
                return false;
            }
        }
    }

    private static final class DropBatch {
        int succeeded;
        final List<String> failures = new ArrayList<String>();
    }

    @SuppressWarnings("serial")
    private static final class CandidateTableModel extends AbstractTableModel {
        private final List<TargetCandidates.Candidate> all =
            new ArrayList<TargetCandidates.Candidate>();
        private final List<TargetCandidates.Candidate> visible =
            new ArrayList<TargetCandidates.Candidate>();

        void setAll(List<TargetCandidates.Candidate> candidates) {
            all.clear();
            all.addAll(candidates);
        }

        void applyFilter(boolean showAll) {
            visible.clear();
            visible.addAll(TargetCandidates.filtered(all, showAll));
            fireTableDataChanged();
        }

        int likelyCount() {
            return TargetCandidates.filtered(all, false).size();
        }

        String pidAt(int row) {
            return row >= 0 && row < visible.size() ? visible.get(row).pid : null;
        }

        TargetCandidates.Candidate candidateAt(int row) {
            return row >= 0 && row < visible.size() ? visible.get(row) : null;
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
            return "Instance";
        }

        @Override
        public Object getValueAt(int row, int column) {
            TargetCandidates.Candidate candidate = visible.get(row);
            if (column == 0) return candidate.pid;
            if (column == 1) return candidate.detection();
            return candidate.summary();
        }
    }
}
