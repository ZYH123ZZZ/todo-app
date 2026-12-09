package todo.ui;

import java.awt.Cursor;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Shape;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Rectangle2D;
import javax.swing.SwingUtilities;
import todo.model.TodoService;

/**
 * 悬浮球：圆形玻璃球，球心显示未完成代办数。
 * 单击 = 展开 / 收束列表；按住拖动 = 挪位置；右键 = 菜单。
 */
class TodoBall extends GlassWindow {

    private static final int DRAG_SLOP = 4;   // 任一方向移动达到 4px 即进入拖动

    private final TodoService service;
    private Point pressScreen;                // 按下时鼠标在屏幕上的位置
    private Point pressWin;                   // 按下时窗口左上角的位置
    private boolean moved;                    // 这次按下算不算拖动
    private boolean hover;                    // 鼠标是否在圆内

    TodoBall(TodoService service, Runnable onPress, Runnable onCancelClick, Runnable onClick, Runnable onMenu) {
        this.service = service;
        place(0, 0, winSize(), winSize());

        MouseAdapter m = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                boolean inside = hit(e);
                if (!inside || !SwingUtilities.isLeftMouseButton(e)) {
                    onCancelClick.run();                      // 也作废上一次松手后仍在等待的点击
                    if (!moved) {
                        pressScreen = null;
                    }
                    if (inside && SwingUtilities.isRightMouseButton(e)) {
                        onMenu.run();
                    }
                    return;
                }
                pressScreen = e.getLocationOnScreen();
                pressWin = frame().getLocation();
                moved = false;
                onPress.run();
                if (GlassKit.DEBUG) {
                    System.out.println("[todo.ui] ball press at=" + pressScreen + " win=" + pressWin);
                }
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                updateDrag(e);
            }

            private void updateDrag(MouseEvent e) {
                if (pressScreen == null) {
                    return;
                }
                Point now = e.getLocationOnScreen();
                int dx = now.x - pressScreen.x;
                int dy = now.y - pressScreen.y;
                if (!moved) {
                    if (Math.abs(dx) < DRAG_SLOP && Math.abs(dy) < DRAG_SLOP) {
                        return;                               // 还没超过阈值：先当单击处理
                    }
                    moved = true;
                    onCancelClick.run();                       // 只在首次达到阈值时作废点击预备
                    beginDrag();                              // 拖动期间不重截背景
                }
                dragTo(pressWin.x + dx, pressWin.y + dy);   // 只记目标位置，合并成一次挪窗 + 一次重画
                if (GlassKit.DEBUG) {
                    System.out.println("[todo.ui] ball drag d=" + dx + "," + dy
                            + " win=" + frame().getLocation());
                }
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                if (!SwingUtilities.isLeftMouseButton(e) || pressScreen == null) {
                    return;
                }
                updateDrag(e);                                // 拖动事件可能合并，松手位置也要过阈值判断
                pressScreen = null;
                if (GlassKit.DEBUG) {
                    System.out.println("[todo.ui] ball release moved=" + moved
                            + " win=" + frame().getLocation());
                }
                if (moved) {
                    flushDrag();                              // 把还欠着的那一次移动落下去，再按最终位置裁底图
                    endDrag();                                // 松手沿用拖动底图，不同步截屏
                    return;
                }
                if (hit(e) && pressWin.equals(frame().getLocation())) {
                    onClick.run();
                } else {
                    onCancelClick.run();                      // 移出球或球窗已被移位，不算点击
                }
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                boolean in = hit(e);
                if (in != hover) {
                    hover = in;
                    repaint();
                }
                setCursor(Cursor.getPredefinedCursor(in ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
            }

            @Override
            public void mouseExited(MouseEvent e) {
                if (hover) {
                    hover = false;
                    repaint();
                }
            }
        };
        addMouseListener(m);
        addMouseMotionListener(m);
    }

    /** 窗口边长 = 球直径 64 + 两侧各 12px 投影边距 = 88（8 的倍数）。 */
    static int winSize() {
        return GlassKit.BALL_D + 2 * GlassKit.SHADOW;
    }

    private boolean hit(MouseEvent e) {
        return bodyShape().contains(e.getX(), e.getY());      // B4：命中区域与绘制区域一致
    }

    @Override
    Shape bodyShape(int w, int h) {
        // B3：正圆（直径 64 逻辑单位；设备像素 = 64 x 系统缩放系数）。
        // B6：圆心与直径按设备像素对齐，125% / 150% 缩放下圆的边缘不出台阶。
        double s = GlassKit.scaleOf(this);
        float d = GlassKit.snap(GlassKit.BALL_D, s);
        float x = GlassKit.snap((w - d) / 2f, s);
        float y = GlassKit.snap((h - d) / 2f, s);
        return new Ellipse2D.Float(x, y, d, d);
    }

    @Override
    protected long contentStamp() {
        return ((long) service.countTodos() << 1) | (hover ? 1 : 0);
    }

    @Override
    protected void paintBody(Graphics2D g2) {
        if (hover) {
            g2.setColor(GlassKit.W8);                         // 悬停：整球再叠白 8%
            g2.fill(bodyShape());
        }
        String text = countText();
        g2.setFont(GlassKit.font(GlassKit.BALL_PX, true));   // A4：22px bold
        FontMetrics fm = g2.getFontMetrics();
        Rectangle2D b = fm.getStringBounds(text, g2);
        // B3：球心数字用 stringBounds 水平垂直居中（x = (w - bounds.width) / 2，y 再加 ascent 修正）
        int x = GlassKit.SHADOW + (int) Math.round((GlassKit.BALL_D - b.getWidth()) / 2);
        int y = GlassKit.SHADOW + (int) Math.round((GlassKit.BALL_D - b.getHeight()) / 2) + fm.getAscent();
        g2.setColor(GlassKit.BODY_TEXT);
        g2.drawString(text, x, y);
    }

    /** D5：显示规则归界面（≥100 显示 99+），数据层仍返回真实值；每次画都现取，界面不缓存计数。 */
    private String countText() {
        int n = service.countTodos();
        return n >= 100 ? "99+" : String.valueOf(n);
    }
}
