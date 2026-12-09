package todo.ui;

import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import javax.swing.Timer;

/**
 * 自绘提示条：一条 32px 高的玻璃胶囊，2.6 秒后自己消失（一次性 Timer，响完就停）。
 * 用来显示「先完成子代办」「读取失败 原因：xxx」这类提示，不静默失败。
 */
class GlassToast extends GlassWindow {

    private static final int H = 32;          // 胶囊高
    private static final int PAD_X = 16;      // 左右内边距
    private static final int LIFE_MS = 2600;  // 存活时间

    static void show(GlassWindow owner, String text) {
        new GlassToast(owner, text).open();
    }

    private final String text;

    private GlassToast(GlassWindow owner, String text) {
        this.text = text;
        FontMetrics fm = getFontMetrics(GlassKit.font(GlassKit.BODY_PX, false));
        int w = GlassKit.toGrid(fm.stringWidth(text) + 2 * PAD_X);     // B1：宽高都是 8 的倍数
        int winW = w + 2 * GlassKit.SHADOW;
        int winH = H + 2 * GlassKit.SHADOW;
        frame().setFocusableWindowState(false);                       // 提示条不抢焦点

        // 默认放在宿主窗口正下方；下面放不下就放到正上方；最后夹回屏幕里
        Rectangle ob = owner.frameBounds();
        Rectangle screen = owner.frame().getGraphicsConfiguration().getBounds();
        int x = ob.x + ob.width / 2 - winW / 2;
        int y = ob.y + ob.height + GlassKit.GAP;
        if (y + winH > screen.y + screen.height) {
            y = ob.y - GlassKit.GAP - winH;
        }
        x = Math.max(screen.x, Math.min(screen.x + screen.width - winW, x));
        y = Math.max(screen.y, Math.min(screen.y + screen.height - winH, y));
        place(x, y, winW, winH);

        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                disposeWindow();                                       // 点一下也关
            }
        });
    }

    @Override
    protected int bodyArc() {
        return GlassKit.RADIUS_PILL;                                  // 胶囊圆角 16
    }

    @Override
    protected Color tint() {
        return GlassKit.W55;                                          // 叠白 55%：字要看得清
    }

    @Override
    protected void paintBody(Graphics2D g2) {
        g2.setFont(GlassKit.font(GlassKit.BODY_PX, false));
        FontMetrics fm = g2.getFontMetrics();
        g2.setColor(GlassKit.BODY_TEXT);
        g2.drawString(text, GlassKit.SHADOW + (bodyW() - fm.stringWidth(text)) / 2,
                GlassKit.SHADOW + H / 2 + (fm.getAscent() - fm.getDescent()) / 2);
    }

    private void open() {
        refreshPlate();                                               // 还没显示：直接截背景（截不到自己）
        openWindow();
        Timer t = new Timer(LIFE_MS, e -> disposeWindow());           // 一次性：响完自动 stop
        t.setRepeats(false);
        t.start();
    }
}
