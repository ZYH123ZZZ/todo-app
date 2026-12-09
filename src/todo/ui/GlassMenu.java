package todo.ui;

import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.AbstractAction;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;

/**
 * 自绘的右键菜单：一个小的玻璃窗口，不用 JPopupMenu（系统皮肤会穿帮）。
 * 点一项 → 先关菜单再执行；点到别处（窗口失焦）或按 Esc → 关闭。
 */
class GlassMenu extends GlassWindow {

    /** 菜单里的一项：文字 + 点它要执行的动作。 */
    static final class Item {
        final String label;
        final Runnable action;

        Item(String label, Runnable action) {
            this.label = label;
            this.action = action;
        }
    }

    private static final int PAD_X = 16;      // 左右内边距
    private static final int PAD_Y = 8;       // 上下内边距
    private static final int ITEM_H = 32;     // 每项行高

    private final GlassWindow owner;
    private final List<Item> items;
    private long shownAt = System.currentTimeMillis();
    private int hover = -1;                  // 鼠标悬停的那一项
    private boolean closed;

    GlassMenu(GlassWindow owner, List<Item> items, Point at) {
        this.owner = owner;
        this.items = new ArrayList<>(items);
        this.items.add(new Item("取消", null));

        FontMetrics fm = getFontMetrics(GlassKit.font(GlassKit.BODY_PX, false));
        int textW = 0;
        for (Item it : this.items) {
            textW = Math.max(textW, fm.stringWidth(it.label));
        }
        int w = GlassKit.toGrid(textW + 2 * PAD_X);                 // B1：宽高向上取到 8 的倍数
        int h = GlassKit.toGrid(this.items.size() * ITEM_H + 2 * PAD_Y);
        int winW = w + 2 * GlassKit.SHADOW;
        int winH = h + 2 * GlassKit.SHADOW;

        // 菜单开在鼠标点旁边，但不许跑出屏幕
        Rectangle screen = owner.frame().getGraphicsConfiguration().getBounds();
        Point base = owner.frame().getLocationOnScreen();
        int x = Math.max(screen.x, Math.min(screen.x + screen.width - winW, base.x + at.x));
        int y = Math.max(screen.y, Math.min(screen.y + screen.height - winH, base.y + at.y));
        place(x, y, winW, winH);

        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (!SwingUtilities.isLeftMouseButton(e)) {
                    close();
                    return;
                }
                int i = indexAt(e.getY());
                close();                                            // 点哪都先关菜单
                if (i >= 0 && GlassMenu.this.items.get(i).action != null) {
                    GlassMenu.this.items.get(i).action.run();       // 点在一项上：执行它的动作
                }
            }

            @Override
            public void mouseExited(MouseEvent e) {
                if (hover != -1) {
                    hover = -1;
                    repaint();
                }
            }
        });

        addMouseMotionListener(new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                int i = indexAt(e.getY());
                if (i != hover) {
                    hover = i;
                    repaint();
                }
            }
        });

        frame().addWindowListener(new WindowAdapter() {
            @Override
            public void windowLostFocus(WindowEvent e) {
                if (System.currentTimeMillis() - shownAt > 200) {    // 刚显示时的抖动不算
                    close();                                        // 点到别处：菜单关掉
                }
            }
        });

        // Esc 关闭
        getInputMap(WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "close");
        getActionMap().put("close", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                close();
            }
        });
    }

    @Override
    protected int bodyArc() {
        return GlassKit.RADIUS_CTRL;                                // 菜单面板圆角 8
    }

    @Override
    protected Color tint() {
        return GlassKit.W55;                                        // 菜单叠白 55%：字要看得清
    }

    private int indexAt(int y) {
        int i = (y - GlassKit.SHADOW - PAD_Y) / ITEM_H;
        return i >= 0 && i < items.size() ? i : -1;
    }

    @Override
    protected void paintBody(Graphics2D g2) {
        g2.setFont(GlassKit.font(GlassKit.BODY_PX, false));
        FontMetrics fm = g2.getFontMetrics();
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            int y = GlassKit.SHADOW + PAD_Y + i * ITEM_H;
            boolean cancelItem = item.action == null;
            if (cancelItem && i > 0) {
                g2.setColor(GlassKit.SOLID_STROKE);                 // 取消项上方 1px 细分隔线
                g2.fillRect(GlassKit.SHADOW + PAD_X, y, bodyW() - 2 * PAD_X, 1);
            }
            if (i == hover) {
                g2.setColor(GlassKit.W24);                          // 悬停：整行叠白 24%
                g2.fillRect(GlassKit.SHADOW + 8, y, bodyW() - 16, ITEM_H);
            }
            g2.setColor(cancelItem ? GlassKit.SECONDARY : GlassKit.BODY_TEXT);
            g2.drawString(item.label, GlassKit.SHADOW + PAD_X,
                    y + ITEM_H / 2 + (fm.getAscent() - fm.getDescent()) / 2);
        }
    }

    void open() {
        shownAt = System.currentTimeMillis();
        refreshPlate();                    // 还没显示：直接截背景（截不到自己）
        openWindow();
        toFront();
        SwingUtilities.invokeLater(() -> frame().requestFocus());
    }

    private void close() {
        if (closed) {
            return;
        }
        closed = true;
        disposeWindow();
        owner.toFront();
        owner.frame().requestFocus();
    }
}
