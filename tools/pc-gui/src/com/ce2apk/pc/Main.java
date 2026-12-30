package com.ce2apk.pc;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.dnd.DnDConstants;
import java.awt.dnd.DropTarget;
import java.awt.dnd.DropTargetAdapter;
import java.awt.dnd.DropTargetDragEvent;
import java.awt.dnd.DropTargetDropEvent;
import java.awt.dnd.DropTargetEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.WindowConstants;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.plaf.basic.BasicTextAreaUI;

/**
 * CE2APK PC 桌面打包器主界面（纯 Swing，零外部依赖）。
 * 流程：选择/拖入 APK -> 后台自动体检 -> 设置导出路径 -> 一键打包（去 final / 动态 Boot / 注入 / 对齐 / 签名 / 自检）-> 导出 APK。
 */
public final class Main {

    private static final String WINDOW_TITLE = "CE2APK PC 打包器";
    private static final String VERSION_RESOURCE = "/pcres/version.txt";

    private final JFrame frame;
    private final String appVersion;

    // Area 1: APK Selection
    private UiTheme.RoundedCardPanel apkCard;
    private UiTheme.StyledButton btnChooseApk;
    private UiTheme.StyledButton btnReinspect;
    private JLabel lblApkPath;
    private JLabel lblApkMeta;

    // Area 2: Inspect Result
    private UiTheme.BadgeLabel badgeInspectStatus;
    private JLabel lblPkgVal;
    private JLabel lblAppVal;
    private JLabel lblMinSdkVal;
    private JLabel lblAbiVal;
    private JLabel lblInjectModeVal;
    private JLabel lblFinalVal;
    private UiTheme.RoundedCardPanel boxInspectError;
    private JTextArea txtInspectError;

    // Area 3: Export & Patch
    private UiTheme.DarkTextField txtOutputPath;
    private UiTheme.StyledButton btnBrowseOutput;
    private UiTheme.StyledButton btnStartPatch;
    private UiTheme.DarkProgressBar progressBar;
    private JLabel lblProgressStep;
    private JLabel lblProgressPct;

    // Area 4: Log Console
    private JTextArea txtLog;
    private UiTheme.StyledButton btnCopyLog;
    private UiTheme.StyledButton btnClearLog;

    // Footer
    private UiTheme.StyledButton btnOpenOutputDir;

    // Runtime state (accessed on EDT)
    private boolean busy = false;
    private File selectedApk;
    private PatcherEngine.Inspect lastInspect;
    private File lastOutputApk;
    private File lastBrowseDir;

    public static void main(String[] args) {
        UiTheme.installLookAndFeel();
        final File initialApk = (args != null && args.length > 0 && args[0] != null && !args[0].trim().isEmpty())
                ? new File(args[0].trim())
                : null;
        SwingUtilities.invokeLater(() -> {
            Main app = new Main();
            app.show();
            if (initialApk != null) {
                app.handleSelectedApk(initialApk);
            }
        });
    }

    public Main() {
        this.appVersion = loadVersion();
        this.frame = new JFrame(WINDOW_TITLE);
        configureFrame();
        buildContent();
        installFileDropTargets();
        appendLog("CE2APK PC 打包器就绪（版本 " + formatVersionTag(appVersion) + "）。请选择或直接拖入 .apk 文件。");
    }

    public void show() {
        frame.setVisible(true);
        SwingUtilities.invokeLater(() -> btnChooseApk.requestFocusInWindow());
    }

    private void configureFrame() {
        frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.setSize(880, 680);
        frame.setMinimumSize(new Dimension(760, 600));
        frame.setLocationRelativeTo(null);
        frame.setIconImages(UiTheme.createWindowIcons());
        frame.getContentPane().setBackground(UiTheme.BG_WINDOW);

        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (busy) {
                    int choice = JOptionPane.showConfirmDialog(
                            frame,
                            "当前正在执行处理任务，确定要强制退出吗？",
                            "确认退出",
                            JOptionPane.YES_NO_OPTION,
                            JOptionPane.WARNING_MESSAGE
                    );
                    if (choice != JOptionPane.YES_OPTION) {
                        return;
                    }
                }
                frame.dispose();
                System.exit(0);
            }
        });
    }

    private void buildContent() {
        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(UiTheme.BG_WINDOW);

        root.add(buildHeaderBar(), BorderLayout.NORTH);

        JPanel body = new JPanel(new BorderLayout(0, 8));
        body.setOpaque(false);
        body.setBorder(new EmptyBorder(10, 16, 8, 16));

        JPanel topStack = new JPanel();
        topStack.setOpaque(false);
        topStack.setLayout(new BoxLayout(topStack, BoxLayout.Y_AXIS));
        topStack.add(buildApkSelectionCard());
        topStack.add(Box.createVerticalStrut(8));
        topStack.add(buildInspectCard());
        topStack.add(Box.createVerticalStrut(8));
        topStack.add(buildExportCard());

        body.add(topStack, BorderLayout.NORTH);
        body.add(buildLogCard(), BorderLayout.CENTER);

        root.add(body, BorderLayout.CENTER);
        root.add(buildFooterBar(), BorderLayout.SOUTH);

        frame.setContentPane(root);
    }

    private JPanel buildHeaderBar() {
        JPanel header = new JPanel(new BorderLayout(12, 0));
        header.setBackground(UiTheme.BG_HEADER);
        header.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, UiTheme.BORDER_SUBTLE),
                new EmptyBorder(9, 18, 9, 18)
        ));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        left.setOpaque(false);
        left.add(new UiTheme.BrandEmblem(32));

        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));

        JLabel title = new JLabel(WINDOW_TITLE);
        title.setFont(UiTheme.uiFont(Font.BOLD, 16));
        title.setForeground(UiTheme.TEXT_PRIMARY);

        JLabel subtitle = new JLabel("导入 APK · 自动体检 · 去 final / 动态全量 Boot 注入导出");
        subtitle.setFont(UiTheme.uiFont(Font.PLAIN, 12));
        subtitle.setForeground(UiTheme.TEXT_SECONDARY);
        subtitle.setBorder(new EmptyBorder(0, 0, 0, 10));

        titles.add(title);
        titles.add(Box.createVerticalStrut(1));
        titles.add(subtitle);
        left.add(titles);

        UiTheme.BadgeLabel versionBadge = new UiTheme.BadgeLabel(formatVersionTag(appVersion));
        versionBadge.setAccent(formatVersionTag(appVersion));
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 4));
        right.setOpaque(false);
        right.add(versionBadge);

        header.add(left, BorderLayout.WEST);
        header.add(right, BorderLayout.EAST);
        return header;
    }

    private JPanel buildApkSelectionCard() {
        apkCard = new UiTheme.RoundedCardPanel(new BorderLayout(0, 6));
        apkCard.setBorder(new EmptyBorder(9, 14, 10, 14));

        JPanel titleRow = new JPanel(new BorderLayout());
        titleRow.setOpaque(false);
        titleRow.add(UiTheme.makeSectionTitle("1. 选择 APK"), BorderLayout.WEST);

        JLabel dropHint = UiTheme.makeMutedLabel("支持直接将 .apk 文件拖入窗口", 12);
        dropHint.setForeground(UiTheme.TEXT_MUTED);
        dropHint.setBorder(new EmptyBorder(0, 0, 0, 8));
        titleRow.add(dropHint, BorderLayout.EAST);

        JPanel row = new JPanel(new GridBagLayout());
        row.setOpaque(false);
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.gridy = 0;
        gbc.fill = GridBagConstraints.HORIZONTAL;

        btnChooseApk = new UiTheme.StyledButton("选择 APK…", UiTheme.StyledButton.Variant.ACCENT);
        btnChooseApk.addActionListener(e -> chooseInputApk());
        gbc.gridx = 0;
        gbc.weightx = 0;
        gbc.insets = new Insets(0, 0, 0, 10);
        row.add(btnChooseApk, gbc);

        JPanel pathBox = new UiTheme.RoundedCardPanel(new BorderLayout(8, 0), UiTheme.BG_CODE, UiTheme.BORDER_SUBTLE, 8);
        pathBox.setBorder(new EmptyBorder(6, 10, 6, 10));

        lblApkPath = new JLabel("尚未选择 APK 文件");
        lblApkPath.setFont(UiTheme.uiFont(Font.PLAIN, 12));
        lblApkPath.setForeground(UiTheme.TEXT_MUTED);

        lblApkMeta = new JLabel("");
        lblApkMeta.setFont(UiTheme.monoAsciiFont(Font.PLAIN, 12));
        lblApkMeta.setForeground(UiTheme.TEXT_SECONDARY);
        lblApkMeta.setBorder(new EmptyBorder(0, 4, 0, 6));

        pathBox.add(lblApkPath, BorderLayout.CENTER);
        pathBox.add(lblApkMeta, BorderLayout.EAST);

        gbc.gridx = 1;
        gbc.weightx = 1.0;
        gbc.insets = new Insets(0, 0, 0, 8);
        row.add(pathBox, gbc);

        btnReinspect = new UiTheme.StyledButton("重新体检", UiTheme.StyledButton.Variant.SECONDARY);
        btnReinspect.setEnabled(false);
        btnReinspect.addActionListener(e -> {
            if (selectedApk != null) {
                startInspect(selectedApk);
            }
        });
        gbc.gridx = 2;
        gbc.weightx = 0;
        gbc.insets = new Insets(0, 0, 0, 0);
        row.add(btnReinspect, gbc);

        apkCard.add(titleRow, BorderLayout.NORTH);
        apkCard.add(row, BorderLayout.CENTER);
        return apkCard;
    }

    private JPanel buildInspectCard() {
        UiTheme.RoundedCardPanel card = new UiTheme.RoundedCardPanel(new BorderLayout(0, 6));
        card.setBorder(new EmptyBorder(9, 14, 10, 14));

        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        header.add(UiTheme.makeSectionTitle("2. 体检结果"), BorderLayout.WEST);

        badgeInspectStatus = new UiTheme.BadgeLabel("未体检");
        badgeInspectStatus.setMuted("未体检");
        header.add(badgeInspectStatus, BorderLayout.EAST);

        JPanel grid = new JPanel(new GridBagLayout());
        grid.setOpaque(false);

        lblPkgVal = makeValueLabel("—");
        lblAppVal = makeValueLabel("—");
        lblMinSdkVal = makeValueLabel("—");
        lblAbiVal = makeValueLabel("—");
        lblInjectModeVal = makeValueLabel("—");
        lblFinalVal = makeValueLabel("—");

        addInspectCell(grid, 0, 0, "包名", lblPkgVal);
        addInspectCell(grid, 1, 0, "Application", lblAppVal);
        addInspectCell(grid, 0, 1, "minSdk", lblMinSdkVal);
        addInspectCell(grid, 1, 1, "ABIs", lblAbiVal);
        addInspectCell(grid, 0, 2, "注入方式", lblInjectModeVal);
        addInspectCell(grid, 1, 2, "final 检测", lblFinalVal);

        boxInspectError = new UiTheme.RoundedCardPanel(new BorderLayout(), UiTheme.DANGER_BG, UiTheme.DANGER, 8);
        boxInspectError.setBorder(new EmptyBorder(6, 10, 6, 10));
        txtInspectError = new JTextArea();
        txtInspectError.setUI(new BasicTextAreaUI());
        txtInspectError.setEditable(false);
        txtInspectError.setOpaque(false);
        txtInspectError.setLineWrap(true);
        txtInspectError.setWrapStyleWord(true);
        txtInspectError.setFont(UiTheme.uiFont(Font.PLAIN, 12));
        txtInspectError.setForeground(new Color(0xFCA5A5));
        boxInspectError.add(txtInspectError, BorderLayout.CENTER);
        boxInspectError.setVisible(false);

        JPanel center = new JPanel();
        center.setOpaque(false);
        center.setLayout(new BoxLayout(center, BoxLayout.Y_AXIS));
        center.add(grid);
        center.add(Box.createVerticalStrut(5));
        center.add(boxInspectError);

        card.add(header, BorderLayout.NORTH);
        card.add(center, BorderLayout.CENTER);
        return card;
    }

    private void addInspectCell(JPanel grid, int col, int row, String key, JLabel valueLabel) {
        JPanel cell = new JPanel(new BorderLayout(8, 0));
        cell.setOpaque(false);
        cell.setBorder(new EmptyBorder(1, 0, 1, col == 0 ? 18 : 0));

        JLabel k = new JLabel(key);
        k.setFont(UiTheme.uiFont(Font.PLAIN, 12));
        k.setForeground(UiTheme.TEXT_SECONDARY);
        k.setPreferredSize(new Dimension(74, 20));

        cell.add(k, BorderLayout.WEST);
        cell.add(valueLabel, BorderLayout.CENTER);

        GridBagConstraints gbc = new GridBagConstraints();
        gbc.gridx = col;
        gbc.gridy = row;
        gbc.weightx = 0.5;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.anchor = GridBagConstraints.WEST;
        grid.add(cell, gbc);
    }

    private JLabel makeValueLabel(String initial) {
        JLabel lbl = new JLabel(initial);
        lbl.setFont(UiTheme.uiFont(Font.PLAIN, 12));
        lbl.setForeground(UiTheme.TEXT_MUTED);
        return lbl;
    }

    private JPanel buildExportCard() {
        UiTheme.RoundedCardPanel card = new UiTheme.RoundedCardPanel(new BorderLayout(0, 7));
        card.setBorder(new EmptyBorder(9, 14, 10, 14));

        card.add(UiTheme.makeSectionTitle("3. 导出与打包"), BorderLayout.NORTH);

        JPanel content = new JPanel();
        content.setOpaque(false);
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));

        // Row 1: output path input + Save As
        JPanel pathRow = new JPanel(new GridBagLayout());
        pathRow.setOpaque(false);
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.gridy = 0;
        gbc.fill = GridBagConstraints.HORIZONTAL;

        JLabel lblOut = new JLabel("输出路径");
        lblOut.setFont(UiTheme.uiFont(Font.PLAIN, 12));
        lblOut.setForeground(UiTheme.TEXT_SECONDARY);
        gbc.gridx = 0;
        gbc.weightx = 0;
        gbc.insets = new Insets(0, 0, 0, 10);
        pathRow.add(lblOut, gbc);

        txtOutputPath = new UiTheme.DarkTextField();
        txtOutputPath.setPlaceholder("选择 APK 后自动生成：<输入目录>\\<原名>-patched.apk");
        gbc.gridx = 1;
        gbc.weightx = 1.0;
        gbc.insets = new Insets(0, 0, 0, 8);
        pathRow.add(txtOutputPath, gbc);

        btnBrowseOutput = new UiTheme.StyledButton("另存为…", UiTheme.StyledButton.Variant.SECONDARY);
        btnBrowseOutput.addActionListener(e -> chooseOutputApk());
        gbc.gridx = 2;
        gbc.weightx = 0;
        gbc.insets = new Insets(0, 0, 0, 0);
        pathRow.add(btnBrowseOutput, gbc);

        // Row 2: Big Start Patch button + Progress bar & status
        JPanel actionRow = new JPanel(new GridBagLayout());
        actionRow.setOpaque(false);

        btnStartPatch = new UiTheme.StyledButton("开始打包", UiTheme.StyledButton.Variant.PRIMARY);
        btnStartPatch.setPreferredSize(new Dimension(148, 36));
        btnStartPatch.addActionListener(e -> onClickStartPatch());

        GridBagConstraints agbc = new GridBagConstraints();
        agbc.gridx = 0;
        agbc.gridy = 0;
        agbc.weightx = 0;
        agbc.insets = new Insets(0, 0, 0, 14);
        agbc.fill = GridBagConstraints.NONE;
        actionRow.add(btnStartPatch, agbc);

        JPanel progressBox = new JPanel(new BorderLayout(0, 5));
        progressBox.setOpaque(false);

        JPanel statusLine = new JPanel(new BorderLayout(8, 0));
        statusLine.setOpaque(false);
        lblProgressStep = new JLabel("等待选择 APK");
        lblProgressStep.setFont(UiTheme.uiFont(Font.PLAIN, 12));
        lblProgressStep.setForeground(UiTheme.TEXT_SECONDARY);

        lblProgressPct = new JLabel("0%");
        lblProgressPct.setFont(UiTheme.monoAsciiFont(Font.BOLD, 12));
        lblProgressPct.setForeground(UiTheme.TEXT_MUTED);
        lblProgressPct.setHorizontalAlignment(SwingConstants.RIGHT);

        statusLine.add(lblProgressStep, BorderLayout.CENTER);
        statusLine.add(lblProgressPct, BorderLayout.EAST);

        progressBar = new UiTheme.DarkProgressBar();
        progressBox.add(statusLine, BorderLayout.NORTH);
        progressBox.add(progressBar, BorderLayout.CENTER);

        agbc.gridx = 1;
        agbc.weightx = 1.0;
        agbc.insets = new Insets(0, 0, 0, 0);
        agbc.fill = GridBagConstraints.HORIZONTAL;
        actionRow.add(progressBox, agbc);

        content.add(pathRow);
        content.add(Box.createVerticalStrut(8));
        content.add(actionRow);

        card.add(content, BorderLayout.CENTER);
        return card;
    }

    private JPanel buildLogCard() {
        UiTheme.RoundedCardPanel card = new UiTheme.RoundedCardPanel(new BorderLayout(0, 6));
        card.setBorder(new EmptyBorder(9, 14, 10, 14));

        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        header.add(UiTheme.makeSectionTitle("4. 日志"), BorderLayout.WEST);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        actions.setOpaque(false);

        btnCopyLog = new UiTheme.StyledButton("复制日志", UiTheme.StyledButton.Variant.SUBTLE);
        btnCopyLog.addActionListener(e -> copyLogToClipboard());

        btnClearLog = new UiTheme.StyledButton("清空", UiTheme.StyledButton.Variant.SUBTLE);
        btnClearLog.addActionListener(e -> txtLog.setText(""));

        actions.add(btnCopyLog);
        actions.add(btnClearLog);
        header.add(actions, BorderLayout.EAST);

        txtLog = new JTextArea();
        txtLog.setUI(new BasicTextAreaUI());
        txtLog.setEditable(false);
        txtLog.setLineWrap(true);
        txtLog.setWrapStyleWord(false);
        txtLog.setFont(UiTheme.monoFont(Font.PLAIN, 12));
        txtLog.setBackground(UiTheme.BG_CODE);
        txtLog.setForeground(new Color(0xCBD5E1));
        txtLog.setCaretColor(UiTheme.ACCENT);
        txtLog.setSelectionColor(UiTheme.ACCENT_BG);
        txtLog.setSelectedTextColor(UiTheme.TEXT_PRIMARY);
        txtLog.setBorder(new EmptyBorder(7, 10, 7, 10));

        JScrollPane scroll = new JScrollPane(txtLog);
        scroll.setBackground(UiTheme.BG_CODE);
        scroll.getViewport().setBackground(UiTheme.BG_CODE);
        scroll.setBorder(BorderFactory.createLineBorder(UiTheme.BORDER_SUBTLE, 1));
        UiTheme.styleScrollBar(scroll.getVerticalScrollBar());
        UiTheme.styleScrollBar(scroll.getHorizontalScrollBar());

        card.add(header, BorderLayout.NORTH);
        card.add(scroll, BorderLayout.CENTER);
        return card;
    }

    private JPanel buildFooterBar() {
        JPanel footer = new JPanel(new BorderLayout(12, 0));
        footer.setBackground(UiTheme.BG_HEADER);
        footer.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, UiTheme.BORDER_SUBTLE),
                new EmptyBorder(8, 16, 8, 16)
        ));

        JLabel tip = new JLabel("提示：打包产物自动完成去 final / 注入 / 对齐 / 签名，可直接安装到真机或模拟器。");
        tip.setFont(UiTheme.uiFont(Font.PLAIN, 12));
        tip.setForeground(UiTheme.TEXT_MUTED);

        btnOpenOutputDir = new UiTheme.StyledButton("打开输出目录", UiTheme.StyledButton.Variant.SECONDARY);
        btnOpenOutputDir.addActionListener(e -> openOutputDirectory(null));

        footer.add(tip, BorderLayout.WEST);
        footer.add(btnOpenOutputDir, BorderLayout.EAST);
        return footer;
    }

    private void installFileDropTargets() {
        DropTargetAdapter listener = new DropTargetAdapter() {
            @Override
            public void dragEnter(DropTargetDragEvent dtde) {
                if (!busy && dtde.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                    dtde.acceptDrag(DnDConstants.ACTION_COPY);
                    apkCard.setHighlighted(true);
                } else {
                    dtde.rejectDrag();
                }
            }

            @Override
            public void dragExit(DropTargetEvent dte) {
                apkCard.setHighlighted(false);
            }

            @Override
            public void drop(DropTargetDropEvent dtde) {
                apkCard.setHighlighted(false);
                if (busy) {
                    dtde.rejectDrop();
                    return;
                }
                if (!dtde.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                    dtde.rejectDrop();
                    return;
                }
                try {
                    dtde.acceptDrop(DnDConstants.ACTION_COPY);
                    Object data = dtde.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                    if (data instanceof List<?>) {
                        List<?> files = (List<?>) data;
                        if (!files.isEmpty() && files.get(0) instanceof File) {
                            File dropped = (File) files.get(0);
                            dtde.dropComplete(true);
                            SwingUtilities.invokeLater(() -> handleSelectedApk(dropped));
                            return;
                        }
                    }
                    dtde.dropComplete(false);
                } catch (Throwable ex) {
                    dtde.dropComplete(false);
                    showError("拖拽读取失败", "无法读取拖入的文件：\n" + safeMessage(ex));
                }
            }
        };

        new DropTarget(frame.getContentPane(), DnDConstants.ACTION_COPY, listener, true);
        new DropTarget(txtLog, DnDConstants.ACTION_COPY, listener, true);
        new DropTarget(txtOutputPath, DnDConstants.ACTION_COPY, listener, true);
    }

    private void chooseInputApk() {
        if (busy) {
            return;
        }
        JFileChooser chooser = new JFileChooser(resolveInitialBrowseDir());
        chooser.setDialogTitle("选择要打包的 APK 文件");
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        chooser.setAcceptAllFileFilterUsed(true);
        FileNameExtensionFilter apkFilter = new FileNameExtensionFilter("Android 安装包 (*.apk)", "apk");
        chooser.addChoosableFileFilter(apkFilter);
        chooser.setFileFilter(apkFilter);

        if (chooser.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION) {
            File file = chooser.getSelectedFile();
            if (file != null) {
                lastBrowseDir = file.getParentFile();
                handleSelectedApk(file);
            }
        }
    }

    private void chooseOutputApk() {
        if (busy) {
            return;
        }
        JFileChooser chooser = new JFileChooser(resolveInitialOutputDir());
        chooser.setDialogTitle("选择导出 APK 保存位置");
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        FileNameExtensionFilter apkFilter = new FileNameExtensionFilter("Android 安装包 (*.apk)", "apk");
        chooser.addChoosableFileFilter(apkFilter);
        chooser.setFileFilter(apkFilter);

        String currentText = txtOutputPath.getText().trim();
        if (!currentText.isEmpty()) {
            chooser.setSelectedFile(new File(currentText));
        } else if (selectedApk != null) {
            chooser.setSelectedFile(defaultOutputFile(selectedApk));
        }

        if (chooser.showSaveDialog(frame) == JFileChooser.APPROVE_OPTION) {
            File chosen = chooser.getSelectedFile();
            if (chosen != null) {
                if (!chosen.getName().toLowerCase(Locale.ROOT).endsWith(".apk")) {
                    chosen = new File(chosen.getParentFile(), chosen.getName() + ".apk");
                }
                lastBrowseDir = chosen.getParentFile();
                txtOutputPath.setText(chosen.getAbsolutePath());
            }
        }
    }

    private void handleSelectedApk(File file) {
        if (busy) {
            return;
        }
        if (file == null || !file.exists()) {
            showError("文件不存在", "所选文件不存在，请重新选择 APK 文件。");
            return;
        }
        if (!file.isFile()) {
            showError("无效文件", "请选择一个 .apk 文件，而不是文件夹：\n" + file.getAbsolutePath());
            return;
        }
        if (!file.getName().toLowerCase(Locale.ROOT).endsWith(".apk")) {
            showError("文件格式不支持", "仅支持 .apk 安装包文件：\n" + file.getName());
            return;
        }
        if (!file.canRead() || file.length() <= 0L) {
            showError("APK 文件不可读或已损坏", "文件为空或无读取权限：\n" + file.getAbsolutePath());
            return;
        }

        selectedApk = file;
        lastBrowseDir = file.getParentFile();
        lastInspect = null;

        lblApkPath.setText(file.getAbsolutePath());
        lblApkPath.setToolTipText(file.getAbsolutePath());
        lblApkPath.setForeground(UiTheme.TEXT_PRIMARY);
        lblApkMeta.setText(formatFileSize(file.length()));

        File defaultOut = defaultOutputFile(file);
        txtOutputPath.setText(defaultOut.getAbsolutePath());

        appendLog("已选择 APK：" + file.getAbsolutePath() + "（" + formatFileSize(file.length()) + "）");
        startInspect(file);
    }

    private void startInspect(File apkFile) {
        setBusy(true);
        resetInspectViewForLoading();
        progressBar.setTone(UiTheme.DarkProgressBar.Tone.ACCENT);
        progressBar.setIndeterminate(true);
        lblProgressStep.setText("正在体检 APK…");
        lblProgressStep.setForeground(UiTheme.ACCENT);
        lblProgressPct.setText("…");
        lblProgressPct.setForeground(UiTheme.ACCENT);

        appendLog("[体检] 开始分析 " + apkFile.getName() + " …");

        PatcherEngine.Listener listener = createUiListener(false);

        SwingWorker<PatcherEngine.Inspect, Void> worker = new SwingWorker<PatcherEngine.Inspect, Void>() {
            @Override
            protected PatcherEngine.Inspect doInBackground() {
                return PatcherEngine.inspect(apkFile, listener);
            }

            @Override
            protected void done() {
                setBusy(false);
                progressBar.setIndeterminate(false);
                try {
                    PatcherEngine.Inspect inspect = get();
                    applyInspectResult(inspect);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    applyInspectException(ex);
                } catch (ExecutionException ex) {
                    applyInspectException(ex.getCause() != null ? ex.getCause() : ex);
                } catch (Throwable ex) {
                    applyInspectException(ex);
                }
            }
        };
        worker.execute();
    }

    private void resetInspectViewForLoading() {
        badgeInspectStatus.setAccent("体检中…");
        setValueLabel(lblPkgVal, "解析中…", UiTheme.TEXT_MUTED);
        setValueLabel(lblAppVal, "解析中…", UiTheme.TEXT_MUTED);
        setValueLabel(lblMinSdkVal, "—", UiTheme.TEXT_MUTED);
        setValueLabel(lblAbiVal, "—", UiTheme.TEXT_MUTED);
        setValueLabel(lblInjectModeVal, "—", UiTheme.TEXT_MUTED);
        setValueLabel(lblFinalVal, "—", UiTheme.TEXT_MUTED);
        boxInspectError.setVisible(false);
        txtInspectError.setText("");
    }

    private void applyInspectResult(PatcherEngine.Inspect inspect) {
        if (inspect == null) {
            lastInspect = null;
            badgeInspectStatus.setDanger("体检失败");
            showInspectError("ERR_NULL_INSPECT", "引擎未返回体检结果。");
            progressBar.setTone(UiTheme.DarkProgressBar.Tone.DANGER);
            progressBar.setValue(0);
            lblProgressStep.setText("体检失败：引擎未返回结果");
            lblProgressStep.setForeground(UiTheme.DANGER);
            lblProgressPct.setText("—");
            lblProgressPct.setForeground(UiTheme.DANGER);
            appendLog("[体检失败] 引擎返回 null。");
            return;
        }

        lastInspect = inspect;

        String pkg = isBlank(inspect.packageName) ? "未知" : inspect.packageName.trim();
        setValueLabel(lblPkgVal, pkg, isBlank(inspect.packageName) ? UiTheme.TEXT_MUTED : UiTheme.TEXT_PRIMARY);

        String appDisplay = isBlank(inspect.appName)
                ? "默认（无 android:name）"
                : inspect.appName.trim();
        setValueLabel(lblAppVal, appDisplay, isBlank(inspect.appName) ? UiTheme.TEXT_SECONDARY : UiTheme.TEXT_PRIMARY);

        String minSdkDisplay = inspect.minSdk > 0 ? ("API " + inspect.minSdk) : "未知";
        setValueLabel(lblMinSdkVal, minSdkDisplay, inspect.minSdk > 0 ? UiTheme.TEXT_PRIMARY : UiTheme.TEXT_MUTED);

        String abiDisplay;
        Color abiColor;
        if (inspect.abis == null || inspect.abis.length == 0) {
            abiDisplay = "无原生库（纯 Java/DEX）";
            abiColor = UiTheme.TEXT_SECONDARY;
        } else {
            abiDisplay = String.join(", ", inspect.abis);
            abiColor = UiTheme.TEXT_PRIMARY;
        }
        setValueLabel(lblAbiVal, abiDisplay, abiColor);

        String injectMode;
        Color injectColor;
        if (inspect.needsDynamicBoot) {
            injectMode = inspect.finalApplication
                    ? "动态 Boot（自动去 final）"
                    : "动态 Boot（自定义 Application）";
            injectColor = UiTheme.ACCENT;
        } else {
            injectMode = inspect.finalApplication
                    ? "静态 Bootstrap（自动去 final）"
                    : "静态 Bootstrap";
            injectColor = UiTheme.SUCCESS;
        }
        setValueLabel(lblInjectModeVal, injectMode, injectColor);

        if (inspect.finalApplication) {
            setValueLabel(lblFinalVal, "final Application（自动去 final）", UiTheme.WARN);
        } else {
            setValueLabel(lblFinalVal, "非 final（常规）", UiTheme.TEXT_SECONDARY);
        }

        if (inspect.ok) {
            badgeInspectStatus.setSuccess("可打包");
            boxInspectError.setVisible(false);
            txtInspectError.setText("");

            progressBar.setTone(UiTheme.DarkProgressBar.Tone.ACCENT);
            progressBar.setValue(0);
            lblProgressStep.setText("体检通过，点击「开始打包」即可生成补丁 APK");
            lblProgressStep.setForeground(UiTheme.SUCCESS);
            lblProgressPct.setText("0%");
            lblProgressPct.setForeground(UiTheme.TEXT_SECONDARY);

            appendLog("[体检通过] 包名=" + pkg
                    + " | minSdk=" + minSdkDisplay
                    + " | ABIs=" + abiDisplay
                    + " | 方式=" + injectMode);
        } else {
            badgeInspectStatus.setDanger("不可打包");
            showInspectError(inspect.code, inspect.message);

            progressBar.setTone(UiTheme.DarkProgressBar.Tone.DANGER);
            progressBar.setValue(0);
            lblProgressStep.setText("体检未通过：" + formatCodeMessage(inspect.code, inspect.message));
            lblProgressStep.setForeground(UiTheme.DANGER);
            lblProgressPct.setText("—");
            lblProgressPct.setForeground(UiTheme.DANGER);

            appendLog("[不可打包] " + formatCodeMessage(inspect.code, inspect.message));
        }

        frame.revalidate();
    }

    private void applyInspectException(Throwable ex) {
        lastInspect = null;
        String detail = safeMessage(ex);
        badgeInspectStatus.setDanger("体检异常");
        setValueLabel(lblPkgVal, "—", UiTheme.TEXT_MUTED);
        setValueLabel(lblAppVal, "—", UiTheme.TEXT_MUTED);
        setValueLabel(lblMinSdkVal, "—", UiTheme.TEXT_MUTED);
        setValueLabel(lblAbiVal, "—", UiTheme.TEXT_MUTED);
        setValueLabel(lblInjectModeVal, "—", UiTheme.TEXT_MUTED);
        setValueLabel(lblFinalVal, "—", UiTheme.TEXT_MUTED);
        showInspectError("EXCEPTION", detail);

        progressBar.setTone(UiTheme.DarkProgressBar.Tone.DANGER);
        progressBar.setValue(0);
        lblProgressStep.setText("体检发生异常");
        lblProgressStep.setForeground(UiTheme.DANGER);
        lblProgressPct.setText("—");
        lblProgressPct.setForeground(UiTheme.DANGER);

        appendLog("[体检异常] " + ex.getClass().getSimpleName() + ": " + detail);
        showError("体检异常", "体检 APK 时发生异常：\n" + detail);
        frame.revalidate();
    }

    private void showInspectError(String code, String message) {
        txtInspectError.setText("不可打包 — " + formatCodeMessage(code, message));
        boxInspectError.setVisible(true);
    }

    private void setValueLabel(JLabel label, String text, Color color) {
        label.setText(text);
        label.setToolTipText(text);
        label.setForeground(color);
    }

    private void onClickStartPatch() {
        if (busy) {
            return;
        }
        if (selectedApk == null || !selectedApk.isFile()) {
            showWarn("未选择 APK", "请先点击「选择 APK…」或将 .apk 文件拖入窗口。");
            return;
        }
        if (lastInspect == null) {
            showWarn("尚未完成体检", "请等待 APK 体检完成，或点击「重新体检」。");
            return;
        }
        if (!lastInspect.ok) {
            showError("无法打包", "当前 APK 体检未通过，无法继续打包：\n"
                    + formatCodeMessage(lastInspect.code, lastInspect.message));
            return;
        }

        String outPathRaw = txtOutputPath.getText().trim();
        if (outPathRaw.isEmpty()) {
            showWarn("输出路径为空", "请填写输出路径，或点击「另存为…」选择保存位置。");
            txtOutputPath.requestFocusInWindow();
            return;
        }

        File outFile = new File(outPathRaw);
        if (outFile.isDirectory()) {
            showWarn("输出路径无效", "输出路径不能是文件夹，请指定完整的 .apk 文件路径。");
            txtOutputPath.requestFocusInWindow();
            return;
        }
        if (!outFile.getName().toLowerCase(Locale.ROOT).endsWith(".apk")) {
            int appendChoice = JOptionPane.showConfirmDialog(
                    frame,
                    "输出文件名未以 .apk 结尾：\n" + outFile.getName() + "\n\n是否自动补全为 .apk 后继续？",
                    "确认文件名",
                    JOptionPane.YES_NO_CANCEL_OPTION,
                    JOptionPane.QUESTION_MESSAGE
            );
            if (appendChoice == JOptionPane.CANCEL_OPTION || appendChoice == JOptionPane.CLOSED_OPTION) {
                return;
            }
            if (appendChoice == JOptionPane.YES_OPTION) {
                outFile = new File(outFile.getParentFile(), outFile.getName() + ".apk");
                txtOutputPath.setText(outFile.getAbsolutePath());
            }
        }

        try {
            if (selectedApk.getCanonicalFile().equals(outFile.getCanonicalFile())) {
                showWarn("输出路径冲突", "输出文件不能与源 APK 相同，请更换输出路径。");
                return;
            }
        } catch (IOException ignored) {
            if (selectedApk.getAbsolutePath().equalsIgnoreCase(outFile.getAbsolutePath())) {
                showWarn("输出路径冲突", "输出文件不能与源 APK 相同，请更换输出路径。");
                return;
            }
        }

        File parent = outFile.getParentFile();
        if (parent != null && parent.exists() && !parent.isDirectory()) {
            showError("输出目录无效", "输出路径的父级不是文件夹：\n" + parent.getAbsolutePath());
            return;
        }

        if (outFile.exists()) {
            int overwrite = JOptionPane.showConfirmDialog(
                    frame,
                    "输出文件已存在：\n" + outFile.getAbsolutePath() + "\n\n是否覆盖该文件？",
                    "确认覆盖",
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.WARNING_MESSAGE
            );
            if (overwrite != JOptionPane.YES_OPTION) {
                return;
            }
        }

        startPatch(selectedApk, outFile);
    }

    private void startPatch(File inApk, File outApk) {
        setBusy(true);
        progressBar.setTone(UiTheme.DarkProgressBar.Tone.ACCENT);
        progressBar.setValue(0);
        progressBar.setIndeterminate(true);
        lblProgressStep.setText("正在打补丁…");
        lblProgressStep.setForeground(UiTheme.ACCENT);
        lblProgressPct.setText("0%");
        lblProgressPct.setForeground(UiTheme.ACCENT);

        appendLog("========================================");
        appendLog("[打包] 输入：" + inApk.getAbsolutePath());
        appendLog("[打包] 输出：" + outApk.getAbsolutePath());

        PatcherEngine.Listener listener = createUiListener(true);

        SwingWorker<PatcherEngine.Result, Void> worker = new SwingWorker<PatcherEngine.Result, Void>() {
            @Override
            protected PatcherEngine.Result doInBackground() {
                File parentDir = outApk.getParentFile();
                if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
                    PatcherEngine.Result err = new PatcherEngine.Result();
                    err.ok = false;
                    err.code = "ERR_OUTPUT_DIR";
                    err.message = "无法创建输出目录：" + parentDir.getAbsolutePath();
                    return err;
                }
                return PatcherEngine.patch(inApk, outApk, listener);
            }

            @Override
            protected void done() {
                setBusy(false);
                progressBar.setIndeterminate(false);
                try {
                    PatcherEngine.Result result = get();
                    handlePatchResult(result, outApk);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    handlePatchException(ex);
                } catch (ExecutionException ex) {
                    handlePatchException(ex.getCause() != null ? ex.getCause() : ex);
                } catch (Throwable ex) {
                    handlePatchException(ex);
                }
            }
        };
        worker.execute();
    }

    private void handlePatchResult(PatcherEngine.Result result, File requestedOutApk) {
        if (result == null) {
            progressBar.setTone(UiTheme.DarkProgressBar.Tone.DANGER);
            lblProgressStep.setText("打包失败：引擎未返回结果");
            lblProgressStep.setForeground(UiTheme.DANGER);
            appendLog("[失败] 引擎返回 null。");
            showError("打包失败", "引擎未返回结果，请检查日志。");
            return;
        }

        if (result.ok) {
            File finalOut = result.outApk != null ? result.outApk : requestedOutApk;
            lastOutputApk = finalOut;

            progressBar.setTone(UiTheme.DarkProgressBar.Tone.SUCCESS);
            progressBar.setValue(100);
            lblProgressStep.setText("打包完成：" + finalOut.getName());
            lblProgressStep.setForeground(UiTheme.SUCCESS);
            lblProgressPct.setText("100%");
            lblProgressPct.setForeground(UiTheme.SUCCESS);

            String sizeInfo = finalOut.isFile() ? ("（" + formatFileSize(finalOut.length()) + "）") : "";
            appendLog("[成功] 导出 APK：" + finalOut.getAbsolutePath() + sizeInfo);

            Object[] options = {"打开输出目录", "关闭"};
            int choice = JOptionPane.showOptionDialog(
                    frame,
                    "打包成功！\n\n输出文件：\n" + finalOut.getAbsolutePath()
                            + (sizeInfo.isEmpty() ? "" : "\n文件大小：" + formatFileSize(finalOut.length()))
                            + "\n\n是否立即打开输出目录？",
                    "打包完成",
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.INFORMATION_MESSAGE,
                    null,
                    options,
                    options[0]
            );
            if (choice == JOptionPane.YES_OPTION) {
                openOutputDirectory(finalOut);
            }
        } else {
            progressBar.setTone(UiTheme.DarkProgressBar.Tone.DANGER);
            lblProgressStep.setText("打包失败：" + formatCodeMessage(result.code, result.message));
            lblProgressStep.setForeground(UiTheme.DANGER);
            lblProgressPct.setForeground(UiTheme.DANGER);

            String errText = formatCodeMessage(result.code, result.message);
            appendLog("[打包失败] " + errText);
            showError("打包失败", "打包未能完成：\n\n" + errText);
        }
    }

    private void handlePatchException(Throwable ex) {
        String detail = safeMessage(ex);
        progressBar.setTone(UiTheme.DarkProgressBar.Tone.DANGER);
        lblProgressStep.setText("打包异常");
        lblProgressStep.setForeground(UiTheme.DANGER);
        lblProgressPct.setForeground(UiTheme.DANGER);

        appendLog("[打包异常] " + ex.getClass().getSimpleName() + ": " + detail);
        showError("打包异常", "打包过程中发生未预期异常：\n\n" + detail);
    }

    private PatcherEngine.Listener createUiListener(boolean updatePatchProgress) {
        return new PatcherEngine.Listener() {
            @Override
            public void log(String line) {
                if (line == null) {
                    return;
                }
                SwingUtilities.invokeLater(() -> appendLog(line));
            }

            @Override
            public void progress(int percent, String step) {
                SwingUtilities.invokeLater(() -> {
                    int clamped = Math.max(0, Math.min(100, percent));
                    if (updatePatchProgress) {
                        progressBar.setIndeterminate(false);
                        progressBar.setValue(clamped);
                        lblProgressPct.setText(clamped + "%");
                        lblProgressPct.setForeground(UiTheme.ACCENT);
                    }
                    String text = isBlank(step)
                            ? (updatePatchProgress ? "正在打补丁…" : "正在体检 APK…")
                            : step.trim();
                    lblProgressStep.setText(text);
                    lblProgressStep.setForeground(UiTheme.ACCENT);
                });
            }
        };
    }

    private void setBusy(boolean busy) {
        this.busy = busy;
        btnChooseApk.setEnabled(!busy);
        btnReinspect.setEnabled(!busy && selectedApk != null);
        btnBrowseOutput.setEnabled(!busy);
        txtOutputPath.setEnabled(!busy);
        btnStartPatch.setEnabled(!busy);
    }

    private void openOutputDirectory(File preferredFile) {
        File dir = resolveOutputDirToOpen(preferredFile);
        if (dir == null) {
            showWarn("未找到输出目录", "尚未确定输出路径，请先选择 APK 或填写输出路径。");
            return;
        }
        if (!dir.exists() || !dir.isDirectory()) {
            showWarn("目录不存在", "输出目录尚不存在：\n" + dir.getAbsolutePath());
            return;
        }
        if (!Desktop.isDesktopSupported()) {
            showError("无法打开目录", "当前运行环境不支持调用系统文件管理器。\n目录位置：" + dir.getAbsolutePath());
            return;
        }
        Desktop desktop = Desktop.getDesktop();
        if (!desktop.isSupported(Desktop.Action.OPEN)) {
            showError("无法打开目录", "当前系统不支持打开目录操作。\n目录位置：" + dir.getAbsolutePath());
            return;
        }
        try {
            desktop.open(dir);
            appendLog("[系统] 已打开输出目录：" + dir.getAbsolutePath());
        } catch (Throwable ex) {
            appendLog("[系统] 打开输出目录失败：" + safeMessage(ex));
            showError("无法打开目录", "打开输出目录失败：\n" + dir.getAbsolutePath() + "\n\n原因：" + safeMessage(ex));
        }
    }

    private File resolveOutputDirToOpen(File preferredFile) {
        if (preferredFile != null) {
            return preferredFile.isDirectory() ? preferredFile : preferredFile.getParentFile();
        }
        if (lastOutputApk != null && lastOutputApk.getParentFile() != null) {
            return lastOutputApk.getParentFile();
        }
        String text = txtOutputPath.getText().trim();
        if (!text.isEmpty()) {
            File f = new File(text);
            return f.isDirectory() ? f : f.getParentFile();
        }
        if (selectedApk != null) {
            return selectedApk.getParentFile();
        }
        return null;
    }

    private File resolveInitialBrowseDir() {
        if (lastBrowseDir != null && lastBrowseDir.isDirectory()) {
            return lastBrowseDir;
        }
        if (selectedApk != null && selectedApk.getParentFile() != null && selectedApk.getParentFile().isDirectory()) {
            return selectedApk.getParentFile();
        }
        return new File(System.getProperty("user.home", "."));
    }

    private File resolveInitialOutputDir() {
        String text = txtOutputPath.getText().trim();
        if (!text.isEmpty()) {
            File f = new File(text);
            File parent = f.isDirectory() ? f : f.getParentFile();
            if (parent != null && parent.isDirectory()) {
                return parent;
            }
        }
        return resolveInitialBrowseDir();
    }

    private void appendLog(String line) {
        String timestamp = new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date());
        String formatted = "[" + timestamp + "] " + line + "\n";
        txtLog.append(formatted);
        txtLog.setCaretPosition(txtLog.getDocument().getLength());
    }

    private void copyLogToClipboard() {
        String content = txtLog.getText();
        if (isBlank(content)) {
            return;
        }
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(content), null);
            appendLog("[日志] 已复制全部日志到剪贴板。");
        } catch (Throwable ex) {
            showWarn("复制失败", "无法访问系统剪贴板：\n" + safeMessage(ex));
        }
    }

    private void showWarn(String title, String message) {
        JOptionPane.showMessageDialog(frame, message, title, JOptionPane.WARNING_MESSAGE);
    }

    private void showError(String title, String message) {
        JOptionPane.showMessageDialog(frame, message, title, JOptionPane.ERROR_MESSAGE);
    }

    private static File defaultOutputFile(File inApk) {
        String name = inApk.getName();
        String base = name.toLowerCase(Locale.ROOT).endsWith(".apk")
                ? name.substring(0, name.length() - 4)
                : name;
        return new File(inApk.getParentFile(), base + "-patched.apk");
    }

    private static String loadVersion() {
        try (InputStream in = Main.class.getResourceAsStream(VERSION_RESOURCE)) {
            if (in == null) {
                return "dev";
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line = reader.readLine();
                if (line != null && !line.trim().isEmpty()) {
                    return line.trim();
                }
            }
        } catch (IOException ignored) {
            // Fall back to dev when resource cannot be read
        }
        return "dev";
    }

    private static String formatVersionTag(String rawVersion) {
        if (isBlank(rawVersion) || "dev".equalsIgnoreCase(rawVersion.trim())) {
            return "dev";
        }
        String trimmed = rawVersion.trim();
        return (trimmed.startsWith("v") || trimmed.startsWith("V")) ? trimmed : ("v" + trimmed);
    }

    private static String formatCodeMessage(String code, String message) {
        boolean hasCode = !isBlank(code);
        boolean hasMsg = !isBlank(message);
        if (hasCode && hasMsg) {
            return "[" + code.trim() + "] " + message.trim();
        }
        if (hasCode) {
            return "[" + code.trim() + "]";
        }
        if (hasMsg) {
            return message.trim();
        }
        return "未知错误";
    }

    private static String formatFileSize(long bytes) {
        if (bytes < 1024L) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024.0) {
            return String.format(Locale.ROOT, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024.0) {
            return String.format(Locale.ROOT, "%.2f MB", mb);
        }
        return String.format(Locale.ROOT, "%.2f GB", mb / 1024.0);
    }

    private static String safeMessage(Throwable ex) {
        if (ex == null) {
            return "未知异常";
        }
        String msg = ex.getMessage();
        return isBlank(msg) ? ex.getClass().getName() : msg;
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
