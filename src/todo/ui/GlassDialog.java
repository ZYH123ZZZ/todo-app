package todo.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.function.Function;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;

/**
 * 自绘对话框：输入框（改名 / 新建 / 添加）或确认框（删除）。不用 JOptionPane，不吃系统皮肤。
 *
 * 输入模式的用法：把「真正的数据层调用」写在 onText 里，
 *   返回 null  → 成功，对话框关闭；
 *   返回文字   → 失败（数据层给的原文），显示在对话框里，不关。
 */
class GlassDialog extends GlassWindow {

    private static final int BODY_W = 320;   // 玻璃本体宽（8 的倍数）
    private static final int PAD = 16;       // 本体内边距
    private static final int LINE_H = 32;    // 提示行 / 输入框 / 按钮行高
    private static final int ERR_H = 24;     // 错误行高
    private static final int BTN_W = 72;     // 按钮宽
    private static final int GAP = 8;        // 行间距

    private final GlassWindow owner;
    private final String prompt;
    private final JTextField field;                   // 只有输入模式有；边框和背景都自己画
    private final Function<String, String> onText;    // 输入模式：返回 null = 成功
    private final Runnable onOk;                      // 确认模式：点「确定」就执行
    private boolean autoSelectPending;                // 有预填文字（如改名）时首次获焦自动全选
    private String error;                             // 数据层原样给的错误原因

    /** 输入对话框。 */
    GlassDialog(GlassWindow owner, String prompt, String initial, Function<String, String> onText) {
        this(owner, prompt, initial, onText, null);
    }

    /** 确认对话框（没有输入框）。 */
    GlassDialog(GlassWindow owner, String prompt, Runnable onOk) {
        this(owner, prompt, null, null, onOk);
    }

    private GlassDialog(GlassWindow owner, String prompt, String initial,
                        Function<String, String> onText, Runnable onOk) {
        this.owner = owner;
        this.prompt = prompt;
        this.onText = onText;
        this.onOk = onOk;
        this.field = onText == null ? null : new JTextField(initial == null ? "" : initial);

        // 输入框在每像素半透明窗口上会出输入法白板（微软拼音的合成串是原生画进窗口 DC 的，
        // 拿不到 alpha），所以这个对话框走不透明通路：整窗都是磨砂底，没有投影边距。
        makeOpaque();

        int bodyH = PAD + LINE_H + GAP + (field != null ? LINE_H + GAP : 0) + ERR_H + GAP + LINE_H + PAD;
        int winW = BODY_W;
        int winH = bodyH;
        Rectangle screen = owner.frame().getGraphicsConfiguration().getBounds();
        place(screen.x + (screen.width - winW) / 2, screen.y + (screen.height - winH) / 2, winW, winH);

        int y = PAD + LINE_H + GAP;
        if (field != null) {
            autoSelectPending = !field.getText().isEmpty();
            field.setBorder(null);                    // 去掉系统边框
            field.setOpaque(false);                   // 背景自己画
            field.setDoubleBuffered(false);           // 半透明窗口上离屏缓冲会丢绘制
            field.setFont(GlassKit.font(GlassKit.BODY_PX, false));
            field.setForeground(GlassKit.BODY_TEXT);
            field.setCaretColor(GlassKit.BODY_TEXT);
            field.setSelectionColor(GlassKit.B20);    // 浅磨砂底上用黑 20% 选区高亮，确保全选状态清晰可见
            field.setSelectedTextColor(GlassKit.BODY_TEXT);
            field.setBounds(PAD, y, BODY_W - 2 * PAD, LINE_H);
            field.addFocusListener(new FocusAdapter() {
                @Override
                public void focusGained(FocusEvent e) {
                    if (autoSelectPending) {
                        autoSelectPending = false;
                        SwingUtilities.invokeLater(field::selectAll);
                    }
                }
            });
            field.addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    autoSelectPending = false;        // 用户主动点进输入框后不再覆盖光标/选区
                }
            });
            add(field);
            y += LINE_H + GAP;
        }
        y += ERR_H + GAP;                             // 跳过错误行
        int bx = BODY_W - PAD - BTN_W;
        add(new Btn("取消", false, this::cancel, bx - GAP - BTN_W, y));
        add(new Btn("确定", true, this::confirm, bx, y));

        // 回车 = 确定，Esc = 取消
        getInputMap(WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "ok");
        getActionMap().put("ok", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                confirm();
            }
        });
        getInputMap(WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "cancel");
        getActionMap().put("cancel", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                cancel();
            }
        });
    }

    @Override
    protected int inset() {
        return 0;                                     // 不透明窗口：本体就是整个窗口，没有投影边距
    }

    @Override
    protected int bodyArc() {
        return 0;                                     // 整窗都是磨砂底，窗口四角是方的（不透明窗口不能靠透明像素切圆角）
    }

    @Override
    protected Color tint() {
        return GlassKit.W55;                          // 叠白 55%：字要看得清
    }

    @Override
    protected void paintBody(Graphics2D g2) {
        g2.setFont(GlassKit.font(GlassKit.BODY_PX, false));
        FontMetrics fm = g2.getFontMetrics();
        int x = PAD;
        int y = PAD;
        g2.setColor(GlassKit.BODY_TEXT);
        g2.drawString(prompt, x, y + LINE_H / 2 + (fm.getAscent() - fm.getDescent()) / 2);
        y += LINE_H + GAP;
        if (field != null) {                          // 输入框的底和边：自绘
            RoundRectangle2D box = GlassKit.round(x + 0.5f, y + 0.5f,
                    BODY_W - 2f * PAD - 1f, LINE_H - 1f, GlassKit.RADIUS_CTRL);
            g2.setColor(GlassKit.W8);
            g2.fill(box);
            g2.setColor(GlassKit.W35);
            g2.setStroke(new BasicStroke(1f));
            g2.draw(box);
            y += LINE_H + GAP;
        }
        if (error != null) {                          // 数据层给的原因，原样显示（不引入彩色）
            g2.setColor(GlassKit.BODY_TEXT);
            g2.drawString("失败：" + error, x, y + ERR_H / 2 + (fm.getAscent() - fm.getDescent()) / 2);
        }
    }

    void open() {
        refreshPlate();                               // 还没显示：直接截背景（截不到自己）
        openWindow();
        toFront();
        if (field != null) {
            SwingUtilities.invokeLater(() -> {
                frame().requestFocus();
                field.requestFocusInWindow();
                if (!field.getText().isEmpty()) {
                    field.selectAll();
                }
            });
        }
    }

    private void confirm() {
        if (field != null) {
            String err = onText.apply(field.getText());   // 数据层调用在这里发生（事件线程，同步）
            if (err != null) {
                error = err;                              // 被数据层拒绝：显示原因，对话框不关
                repaint();
                return;
            }
        } else {
            onOk.run();
        }
        close();
    }

    private void cancel() {
        close();
    }

    private void close() {
        disposeWindow();
        owner.toFront();
        owner.frame().requestFocus();
    }

    /** 自绘按钮：圆角 8，白色叠层 + 1px 描边，不用 JButton（系统皮肤会穿帮）。 */
    private final class Btn extends JComponent {
        private final String label;
        private final boolean primary;
        private final Runnable action;
        private boolean hover;

        Btn(String label, boolean primary, Runnable action, int x, int y) {
            this.label = label;
            this.primary = primary;
            this.action = action;
            setBounds(x, y, BTN_W, LINE_H);                    // JComponent 的 setBounds（不是窗口的 place）
            setDoubleBuffered(false);                         // 半透明窗口上离屏缓冲会丢绘制
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    action.run();                             // 点一下就执行：确定 / 取消
                }

                @Override
                public void mouseEntered(MouseEvent e) {
                    hover = true;                             // 鼠标移进来：换更亮的一档白叠层
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hover = false;                            // 鼠标移出去：换回原来的叠层
                    repaint();
                }
            });
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            GlassKit.hints(g2);
            RoundRectangle2D box = GlassKit.round(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f,
                    GlassKit.RADIUS_CTRL);                       // A2：按钮圆角 8
            g2.setColor(hover ? GlassKit.W35 : primary ? GlassKit.W24 : GlassKit.W12);
            g2.fill(box);                                       // A3：只用白叠层，hover 提一档
            g2.setColor(GlassKit.W35);
            g2.setStroke(new BasicStroke(1f));
            g2.draw(box);                                       // 1px 描边
            g2.setFont(GlassKit.font(GlassKit.BODY_PX, false));
            FontMetrics fm = g2.getFontMetrics();
            g2.setColor(GlassKit.BODY_TEXT);
            int tx = (getWidth() - fm.stringWidth(label)) / 2;   // 文字水平居中
            int ty = getHeight() / 2 + (fm.getAscent() - fm.getDescent()) / 2;   // 用 FontMetrics 垂直居中
            g2.drawString(label, tx, ty);
            g2.dispose();
        }
    }
}
