package com.ce2apk.pc;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.Insets;
import java.awt.LayoutManager;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.swing.BorderFactory;
import javax.swing.ButtonModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.basic.BasicScrollBarUI;
import javax.swing.plaf.basic.BasicTextFieldUI;

/**
 * Pure-Swing dark theme tokens and custom-painted components for CE2APK PC Patcher.
 * Palette matches the CE2APK Android Patcher and overlay visual identity.
 */
public final class UiTheme {

    // Palette tokens
    public static final Color BG_WINDOW = new Color(0x0B0F17);
    public static final Color BG_HEADER = new Color(0x131926);
    public static final Color BG_CARD = new Color(0x161D2B);
    public static final Color BG_SURFACE = new Color(0x1E2738);
    public static final Color BG_SURFACE_HOVER = new Color(0x263248);
    public static final Color BG_SURFACE_PRESSED = new Color(0x2E3C56);
    public static final Color BG_CODE = new Color(0x0E131D);

    public static final Color BORDER_SUBTLE = new Color(0x2A3447);
    public static final Color BORDER_ACTIVE = new Color(0x38BDF8);

    public static final Color ACCENT = new Color(0x38BDF8);
    public static final Color ACCENT_HOVER = new Color(0x67CEFA);
    public static final Color ACCENT_PRESSED = new Color(0x0EA5E9);
    public static final Color ACCENT_BG = new Color(0x12324A);
    public static final Color ACCENT_BG_HOVER = new Color(0x173F5D);
    public static final Color ACCENT_BG_PRESSED = new Color(0x1D4F75);

    public static final Color SUCCESS = new Color(0x10B981);
    public static final Color SUCCESS_BG = new Color(0x0E3529);

    public static final Color WARN = new Color(0xF59E0B);
    public static final Color WARN_BG = new Color(0x3B2A0E);

    public static final Color DANGER = new Color(0xEF4444);
    public static final Color DANGER_BG = new Color(0x3D171C);

    public static final Color TEXT_PRIMARY = new Color(0xF1F5F9);
    public static final Color TEXT_SECONDARY = new Color(0x94A3B8);
    public static final Color TEXT_MUTED = new Color(0x64748B);
    public static final Color TEXT_DISABLED = new Color(0x475569);
    public static final Color TEXT_ON_ACCENT = new Color(0x07131E);

    private static final String UI_FONT_FAMILY = resolveFontFamily(
            false, "Microsoft YaHei UI", "Microsoft YaHei", "PingFang SC", "SimHei", Font.SANS_SERIF
    );
    private static final String MONO_ASCII_FONT_FAMILY = resolveFontFamily(
            false, "Consolas", "Cascadia Mono", "JetBrains Mono", "Courier New", Font.MONOSPACED
    );
    private static final String MONO_CJK_FONT_FAMILY = resolveFontFamily(
            true, "Microsoft YaHei Mono", "Sarasa Mono SC", "Sarasa Fixed SC", Font.MONOSPACED
    );

    private UiTheme() {}

    private static String resolveFontFamily(boolean requireCjk, String... candidates) {
        try {
            String[] names = GraphicsEnvironment.getLocalGraphicsEnvironment()
                    .getAvailableFontFamilyNames();
            Set<String> available = new HashSet<>(Arrays.asList(names));
            for (String candidate : candidates) {
                boolean isLogical = Font.MONOSPACED.equals(candidate)
                        || Font.SANS_SERIF.equals(candidate)
                        || Font.DIALOG.equals(candidate);
                if (!isLogical && !available.contains(candidate)) {
                    continue;
                }
                if (!requireCjk || new Font(candidate, Font.PLAIN, 12).canDisplay('中')) {
                    return candidate;
                }
            }
        } catch (Throwable ignored) {
            // Fallback for headless or restricted environments
        }
        return candidates[candidates.length - 1];
    }

    public static Font uiFont(int style, int size) {
        return new Font(UI_FONT_FAMILY, style, size);
    }

    /**
     * Monospace font guaranteed to render both ASCII and Chinese characters without tofu boxes.
     */
    public static Font monoFont(int style, int size) {
        return new Font(MONO_CJK_FONT_FAMILY, style, size);
    }

    /**
     * Consolas-first monospace font for pure-ASCII metrics (e.g., percentages, version codes).
     */
    public static Font monoAsciiFont(int style, int size) {
        return new Font(MONO_ASCII_FONT_FAMILY, style, size);
    }

    public static void installLookAndFeel() {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Throwable ignored) {
            // Keep default LAF if system LAF is unavailable
        }
        Font base = uiFont(Font.PLAIN, 13);
        Font bold = uiFont(Font.BOLD, 13);
        UIManager.put("OptionPane.messageFont", base);
        UIManager.put("OptionPane.buttonFont", bold);
        UIManager.put("ToolTip.font", uiFont(Font.PLAIN, 12));
        UIManager.put("ToolTip.background", BG_SURFACE);
        UIManager.put("ToolTip.foreground", TEXT_PRIMARY);
        UIManager.put("ToolTip.border", BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER_SUBTLE, 1),
                new EmptyBorder(4, 8, 4, 8)
        ));
    }

    public static void enableQualityRendering(Graphics2D g2) {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    }

    public static JLabel makeSectionTitle(String text) {
        JLabel label = new JLabel(text);
        label.setFont(uiFont(Font.BOLD, 14));
        label.setForeground(TEXT_PRIMARY);
        return label;
    }

    public static JLabel makeMutedLabel(String text, int size) {
        JLabel label = new JLabel(text);
        label.setFont(uiFont(Font.PLAIN, size));
        label.setForeground(TEXT_SECONDARY);
        return label;
    }

    public static List<Image> createWindowIcons() {
        int[] sizes = {16, 32, 48, 64};
        List<Image> icons = new ArrayList<>(sizes.length);
        for (int size : sizes) {
            icons.add(renderBrandIcon(size));
        }
        return icons;
    }

    public static BufferedImage renderBrandIcon(int size) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        enableQualityRendering(g2);

        float pad = Math.max(1f, size * 0.06f);
        float w = size - pad * 2f;
        float arc = size * 0.24f;

        // Dark slate squircle base
        GradientPaint bgGrad = new GradientPaint(
                0f, 0f, new Color(0x162235),
                0f, size, new Color(0x0B111C)
        );
        g2.setPaint(bgGrad);
        g2.fill(new RoundRectangle2D.Float(pad, pad, w, w, arc, arc));

        // Subtle outer border
        g2.setColor(new Color(0x2A3B54));
        g2.setStroke(new BasicStroke(Math.max(1f, size * 0.04f)));
        g2.draw(new RoundRectangle2D.Float(pad, pad, w, w, arc, arc));

        // Cyan scan ring
        float cx = size * 0.5f;
        float cy = size * 0.5f;
        float r = size * 0.27f;
        float stroke = Math.max(1.4f, size * 0.085f);
        g2.setStroke(new BasicStroke(stroke, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.setColor(ACCENT);
        g2.drawArc(
                Math.round(cx - r), Math.round(cy - r),
                Math.round(r * 2f), Math.round(r * 2f),
                35, 290
        );

        // Center memory pulse dot
        float dotR = Math.max(1.5f, size * 0.085f);
        g2.setColor(SUCCESS);
        g2.fillOval(
                Math.round(cx - dotR), Math.round(cy - dotR),
                Math.round(dotR * 2f), Math.round(dotR * 2f)
        );

        g2.dispose();
        return img;
    }

    /**
     * Brand emblem component shown in the top header bar.
     */
    public static final class BrandEmblem extends JComponent {
        private static final long serialVersionUID = 1L;
        private final int size;

        public BrandEmblem(int size) {
            this.size = size;
            setOpaque(false);
            Dimension dim = new Dimension(size, size);
            setPreferredSize(dim);
            setMinimumSize(dim);
            setMaximumSize(dim);
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            BufferedImage icon = renderBrandIcon(size);
            g.drawImage(icon, 0, 0, null);
        }
    }

    /**
     * Anti-aliased rounded card panel with subtle border and optional drag-drop highlight state.
     */
    public static final class RoundedCardPanel extends JPanel {
        private static final long serialVersionUID = 1L;
        private final int arc;
        private Color fillColor;
        private Color borderColor;
        private boolean highlighted;

        public RoundedCardPanel(LayoutManager layout) {
            this(layout, BG_CARD, BORDER_SUBTLE, 10);
        }

        public RoundedCardPanel(LayoutManager layout, Color fillColor, Color borderColor, int arc) {
            super(layout);
            this.fillColor = fillColor;
            this.borderColor = borderColor;
            this.arc = arc;
            setOpaque(false);
        }

        public void setFillColor(Color fillColor) {
            this.fillColor = fillColor;
            repaint();
        }

        public void setBorderColor(Color borderColor) {
            this.borderColor = borderColor;
            repaint();
        }

        public void setHighlighted(boolean highlighted) {
            if (this.highlighted != highlighted) {
                this.highlighted = highlighted;
                repaint();
            }
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            enableQualityRendering(g2);

            int w = getWidth();
            int h = getHeight();
            RoundRectangle2D rect = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, arc, arc);

            g2.setColor(fillColor);
            g2.fill(rect);

            if (highlighted) {
                g2.setColor(new Color(0x38, 0xBD, 0xF8, 22));
                g2.fill(rect);
                g2.setColor(BORDER_ACTIVE);
                g2.setStroke(new BasicStroke(1.6f));
                g2.draw(new RoundRectangle2D.Float(1f, 1f, w - 2f, h - 2f, arc, arc));
            } else {
                g2.setColor(borderColor);
                g2.setStroke(new BasicStroke(1f));
                g2.draw(rect);
            }

            g2.dispose();
            super.paintComponent(g);
        }
    }

    /**
     * Pill-shaped status badge with high-contrast tinted background and hairline border.
     */
    public static final class BadgeLabel extends JLabel {
        private static final long serialVersionUID = 1L;
        private Color bgColor = BG_SURFACE;
        private Color borderColor = BORDER_SUBTLE;

        public BadgeLabel(String text) {
            super(text, SwingConstants.CENTER);
            setOpaque(false);
            setFont(uiFont(Font.BOLD, 12));
            setForeground(TEXT_SECONDARY);
            setBorder(new EmptyBorder(3, 11, 3, 11));
        }

        public void setTone(String text, Color fg, Color bg, Color border) {
            setText(text);
            setForeground(fg);
            this.bgColor = bg;
            this.borderColor = border;
            repaint();
        }

        public void setMuted(String text) {
            setTone(text, TEXT_SECONDARY, BG_SURFACE, BORDER_SUBTLE);
        }

        public void setAccent(String text) {
            setTone(text, ACCENT, ACCENT_BG, ACCENT);
        }

        public void setSuccess(String text) {
            setTone(text, SUCCESS, SUCCESS_BG, SUCCESS);
        }

        public void setWarn(String text) {
            setTone(text, WARN, WARN_BG, WARN);
        }

        public void setDanger(String text) {
            setTone(text, DANGER, DANGER_BG, DANGER);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            enableQualityRendering(g2);

            int w = getWidth();
            int h = getHeight();
            float arc = h;
            RoundRectangle2D pill = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, arc, arc);
            g2.setColor(bgColor);
            g2.fill(pill);
            g2.setColor(borderColor);
            g2.setStroke(new BasicStroke(1f));
            g2.draw(pill);

            g2.dispose();
            super.paintComponent(g);
        }
    }

    /**
     * Custom-painted dark button with clear hover, pressed, focus, and disabled states.
     */
    public static final class StyledButton extends JButton {
        private static final long serialVersionUID = 1L;
        public enum Variant {
            PRIMARY,
            ACCENT,
            SECONDARY,
            SUBTLE
        }

        private final Variant variant;
        private boolean hovered;

        public StyledButton(String text, Variant variant) {
            super(text);
            this.variant = variant;
            setOpaque(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

            if (variant == Variant.PRIMARY) {
                setFont(uiFont(Font.BOLD, 14));
                setBorder(new EmptyBorder(8, 22, 8, 22));
            } else if (variant == Variant.SUBTLE) {
                setFont(uiFont(Font.PLAIN, 12));
                setBorder(new EmptyBorder(4, 10, 4, 10));
            } else {
                setFont(uiFont(Font.BOLD, 13));
                setBorder(new EmptyBorder(6, 14, 6, 14));
            }

            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hovered = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hovered = false;
                    repaint();
                }
            });
        }

        @Override
        public void setEnabled(boolean enabled) {
            super.setEnabled(enabled);
            setCursor(Cursor.getPredefinedCursor(enabled ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
            if (!enabled) {
                hovered = false;
            }
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            enableQualityRendering(g2);

            int w = getWidth();
            int h = getHeight();
            ButtonModel m = getModel();
            boolean enabled = isEnabled();
            boolean pressed = enabled && m.isArmed() && m.isPressed();
            boolean over = enabled && (hovered || m.isRollover());

            Color bg;
            Color border;
            Color fg;

            if (!enabled) {
                bg = BG_CODE;
                border = BORDER_SUBTLE;
                fg = TEXT_DISABLED;
            } else {
                switch (variant) {
                    case PRIMARY:
                        bg = pressed ? ACCENT_PRESSED : (over ? ACCENT_HOVER : ACCENT);
                        border = bg;
                        fg = TEXT_ON_ACCENT;
                        break;
                    case ACCENT:
                        bg = pressed ? ACCENT_BG_PRESSED : (over ? ACCENT_BG_HOVER : ACCENT_BG);
                        border = ACCENT;
                        fg = ACCENT;
                        break;
                    case SUBTLE:
                        bg = pressed ? BG_SURFACE_PRESSED : (over ? BG_SURFACE : new Color(0, 0, 0, 0));
                        border = over ? BORDER_SUBTLE : new Color(0, 0, 0, 0);
                        fg = over ? TEXT_PRIMARY : TEXT_SECONDARY;
                        break;
                    case SECONDARY:
                    default:
                        bg = pressed ? BG_SURFACE_PRESSED : (over ? BG_SURFACE_HOVER : BG_SURFACE);
                        border = over ? new Color(0x3B4A63) : BORDER_SUBTLE;
                        fg = TEXT_PRIMARY;
                        break;
                }
            }

            RoundRectangle2D shape = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, 8f, 8f);
            if (bg.getAlpha() > 0) {
                g2.setColor(bg);
                g2.fill(shape);
            }
            if (border.getAlpha() > 0) {
                g2.setColor(border);
                g2.setStroke(new BasicStroke(1f));
                g2.draw(shape);
            }
            if (hasFocus() && enabled) {
                g2.setColor(new Color(0x38, 0xBD, 0xF8, 160));
                g2.setStroke(new BasicStroke(1.2f));
                g2.draw(new RoundRectangle2D.Float(2f, 2f, w - 4f, h - 4f, 6f, 6f));
            }

            // Paint centered text directly for crisp contrast
            g2.setFont(getFont());
            g2.setColor(fg);
            FontMetrics fm = g2.getFontMetrics();
            String text = getText() == null ? "" : getText();
            int tx = (w - fm.stringWidth(text)) / 2;
            int ty = (h - fm.getHeight()) / 2 + fm.getAscent();
            g2.drawString(text, tx, ty);

            g2.dispose();
        }
    }

    /**
     * Dark rounded text field immune to Windows LAF white background overrides.
     */
    public static final class DarkTextField extends JTextField {
        private static final long serialVersionUID = 1L;
        private String placeholder = "";
        private boolean focused = false;

        public DarkTextField() {
            setUI(new BasicTextFieldUI());
            setOpaque(false);
            setFont(uiFont(Font.PLAIN, 12));
            setForeground(TEXT_PRIMARY);
            setDisabledTextColor(TEXT_MUTED);
            setCaretColor(ACCENT);
            setSelectionColor(ACCENT_BG);
            setSelectedTextColor(TEXT_PRIMARY);
            setBorder(new EmptyBorder(6, 10, 6, 10));

            addFocusListener(new FocusAdapter() {
                @Override
                public void focusGained(FocusEvent e) {
                    focused = true;
                    repaint();
                }

                @Override
                public void focusLost(FocusEvent e) {
                    focused = false;
                    repaint();
                }
            });
        }

        public void setPlaceholder(String placeholder) {
            this.placeholder = placeholder == null ? "" : placeholder;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            enableQualityRendering(g2);

            int w = getWidth();
            int h = getHeight();
            RoundRectangle2D shape = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, 8f, 8f);
            g2.setColor(isEnabled() ? BG_CODE : new Color(0x111722));
            g2.fill(shape);
            g2.setColor(focused && isEnabled() ? BORDER_ACTIVE : BORDER_SUBTLE);
            g2.setStroke(new BasicStroke(focused && isEnabled() ? 1.3f : 1f));
            g2.draw(shape);
            g2.dispose();

            super.paintComponent(g);

            if ((getText() == null || getText().isEmpty()) && !placeholder.isEmpty()) {
                Graphics2D pg = (Graphics2D) g.create();
                enableQualityRendering(pg);
                pg.setFont(uiFont(Font.PLAIN, 12));
                pg.setColor(TEXT_MUTED);
                Insets insets = getInsets();
                FontMetrics fm = pg.getFontMetrics();
                int y = (h - fm.getHeight()) / 2 + fm.getAscent();
                pg.drawString(placeholder, insets.left + 1, y);
                pg.dispose();
            }
        }
    }

    /**
     * Slim rounded progress bar with ACCENT / SUCCESS / DANGER tones and indeterminate shimmer.
     */
    public static final class DarkProgressBar extends JComponent {
        private static final long serialVersionUID = 1L;
        public enum Tone {
            ACCENT,
            SUCCESS,
            DANGER
        }

        private int value = 0;
        private boolean indeterminate = false;
        private Tone tone = Tone.ACCENT;
        private float shimmerPos = 0f;
        private final Timer shimmerTimer;

        public DarkProgressBar() {
            setOpaque(false);
            setPreferredSize(new Dimension(200, 10));
            setMinimumSize(new Dimension(80, 10));
            shimmerTimer = new Timer(28, e -> {
                shimmerPos += 0.032f;
                if (shimmerPos > 1.35f) {
                    shimmerPos = -0.35f;
                }
                repaint();
            });
        }

        public void setValue(int percent) {
            int clamped = Math.max(0, Math.min(100, percent));
            if (this.value != clamped || this.indeterminate) {
                this.indeterminate = false;
                stopTimer();
                this.value = clamped;
                repaint();
            }
        }

        public int getValue() {
            return value;
        }

        public void setIndeterminate(boolean indeterminate) {
            if (this.indeterminate == indeterminate) {
                return;
            }
            this.indeterminate = indeterminate;
            if (indeterminate) {
                shimmerPos = -0.35f;
                if (isDisplayable()) {
                    shimmerTimer.start();
                }
            } else {
                stopTimer();
            }
            repaint();
        }

        public void setTone(Tone tone) {
            this.tone = tone == null ? Tone.ACCENT : tone;
            repaint();
        }

        private void stopTimer() {
            if (shimmerTimer.isRunning()) {
                shimmerTimer.stop();
            }
        }

        @Override
        public void addNotify() {
            super.addNotify();
            if (indeterminate && !shimmerTimer.isRunning()) {
                shimmerTimer.start();
            }
        }

        @Override
        public void removeNotify() {
            stopTimer();
            super.removeNotify();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            enableQualityRendering(g2);

            int w = getWidth();
            int h = getHeight();
            float arc = h;

            RoundRectangle2D track = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, arc, arc);
            g2.setColor(BG_CODE);
            g2.fill(track);
            g2.setColor(BORDER_SUBTLE);
            g2.setStroke(new BasicStroke(1f));
            g2.draw(track);

            Color fill;
            switch (tone) {
                case SUCCESS:
                    fill = SUCCESS;
                    break;
                case DANGER:
                    fill = DANGER;
                    break;
                case ACCENT:
                default:
                    fill = ACCENT;
                    break;
            }

            g2.setClip(new RoundRectangle2D.Float(1f, 1f, Math.max(0, w - 2f), Math.max(0, h - 2f), arc, arc));
            if (indeterminate) {
                float segW = Math.max(28f, w * 0.28f);
                float segX = shimmerPos * w;
                g2.setColor(fill);
                g2.fill(new RoundRectangle2D.Float(segX, 1f, segW, h - 2f, arc, arc));
            } else if (value > 0) {
                float fillW = (w - 2f) * (value / 100f);
                if (fillW > 0.5f) {
                    g2.setColor(fill);
                    g2.fill(new RoundRectangle2D.Float(1f, 1f, Math.max(fillW, h - 2f), h - 2f, arc, arc));
                }
            }

            g2.dispose();
        }
    }

    /**
     * Minimal dark scrollbar UI for log panes.
     */
    public static final class DarkScrollBarUI extends BasicScrollBarUI {
        @Override
        protected void configureScrollBarColors() {
            thumbColor = BORDER_SUBTLE;
            thumbHighlightColor = new Color(0x3B4A63);
            trackColor = BG_CODE;
        }

        @Override
        protected JButton createDecreaseButton(int orientation) {
            return zeroButton();
        }

        @Override
        protected JButton createIncreaseButton(int orientation) {
            return zeroButton();
        }

        private JButton zeroButton() {
            JButton btn = new JButton();
            Dimension zero = new Dimension(0, 0);
            btn.setPreferredSize(zero);
            btn.setMinimumSize(zero);
            btn.setMaximumSize(zero);
            return btn;
        }

        @Override
        protected void paintTrack(Graphics g, JComponent c, Rectangle trackBounds) {
            g.setColor(BG_CODE);
            g.fillRect(trackBounds.x, trackBounds.y, trackBounds.width, trackBounds.height);
        }

        @Override
        protected void paintThumb(Graphics g, JComponent c, Rectangle thumbBounds) {
            if (thumbBounds.isEmpty() || !scrollbar.isEnabled()) {
                return;
            }
            Graphics2D g2 = (Graphics2D) g.create();
            enableQualityRendering(g2);
            g2.setColor(isDragging || isThumbRollover() ? new Color(0x475569) : BORDER_SUBTLE);
            int pad = 2;
            int x = thumbBounds.x + pad;
            int y = thumbBounds.y + pad;
            int w = Math.max(4, thumbBounds.width - pad * 2);
            int h = Math.max(16, thumbBounds.height - pad * 2);
            g2.fill(new RoundRectangle2D.Float(x, y, w, h, 6f, 6f));
            g2.dispose();
        }

        @Override
        public Dimension getPreferredSize(JComponent c) {
            if (scrollbar.getOrientation() == JScrollBar.VERTICAL) {
                return new Dimension(10, 48);
            }
            return new Dimension(48, 10);
        }
    }

    public static void styleScrollBar(JScrollBar bar) {
        if (bar != null) {
            bar.setUI(new DarkScrollBarUI());
            bar.setBackground(BG_CODE);
            bar.setUnitIncrement(18);
        }
    }
}
