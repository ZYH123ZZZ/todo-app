package todo.ui;

import java.awt.BasicStroke;
import java.awt.Cursor;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.event.MouseWheelListener;
import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;
import todo.model.Node;
import todo.model.TodoService;

/**
 * 长方形列表窗口：按 getRoots() 递归渲染整棵树，每一行都自绘（不用 JList / JScrollPane / JPopupMenu）。
 *
 * 交互：
 *   - 点 TODO 行尾的方框 = completeTodo
 *   - 点 NOTE 行 = toggleCollapsed
 *   - 右键 = 菜单（改名 / 删除 / 加代办 / 加批注 / 加附属 / 新建标题）
 *   - 按住表头拖动 = 挪窗口；滚轮 = 翻行
 */
class TodoListWindow extends GlassWindow {

    private static final int BODY_W = 400;     // 玻璃本体宽（8 的倍数）
    private static final int HEADER_H = 32;    // 表头高
    private static final int PAD_V = 8;        // 内容区上下内边距
    private static final int ROW_INSET = 8;    // 行左右离本体边缘 8px（圆角处不贴边）
    private static final int MAX_ROWS = 12;    // 最多同时显示 12 行，超出用滚轮翻
    private static final int DRAG_SLOP = 4;    // 按下后移动超过 4px 才算拖动

    /** 一行：节点本身 + 它在树里的深度（缩进用）。 */
    private static final class Row {
        final Node node;
        final int depth;

        Row(Node node, int depth) {
            this.node = node;
            this.depth = depth;
        }
    }

    /** 函数式接口：把「往哪个父节点下加一个什么种类的节点」当成参数传给对话框。 */
    interface Add {
        int add(int parentId, String name);
    }

    private final TodoService service;
    private final Runnable onChanged;          // 数据变了：通知外面（球要重画计数）
    private final List<Row> rows = new ArrayList<>();
    private int scrollY;                       // 已滚动的距离（32 的倍数）
    private int hoverRow = -1;                 // 鼠标悬停的那一行
    private int selectedId = -1;               // 选中的节点 id（-1 = 没选中）
    private Point pressScreen;                 // 按下时鼠标在屏幕上的位置
    private Point pressWin;                    // 按下时窗口左上角的位置
    private boolean moved;                     // 这次按下算不算拖动
    private boolean dragHeader;                // 这次按下是不是按在表头上

    TodoListWindow(TodoService service, Runnable onChanged) {
        this.service = service;
        this.onChanged = onChanged;
        place(0, 0, windowW(), windowH());

        MouseAdapter m = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (animating) {
                    return;                                   // 动画期间不接收点击
                }
                if (SwingUtilities.isRightMouseButton(e)) {
                    openMenu(e.getPoint());                  // 右键：菜单
                    return;
                }
                if (!SwingUtilities.isLeftMouseButton(e)) {
                    return;
                }
                pressScreen = e.getLocationOnScreen();
                pressWin = frame().getLocation();
                moved = false;
                dragHeader = e.getY() < contentTop();         // 按在表头上 = 准备拖窗口
                if (dragHeader) {
                    prepareDragBackdrop();                    // 按下表头立刻在后台预抓全屏底图，拖出首帧即无白边
                }
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                updateDrag(e);
            }

            private void updateDrag(MouseEvent e) {
                if (pressScreen == null || !dragHeader) {
                    return;
                }
                Point now = e.getLocationOnScreen();
                int dx = now.x - pressScreen.x;
                int dy = now.y - pressScreen.y;
                if (!moved) {
                    if (Math.abs(dx) < DRAG_SLOP && Math.abs(dy) < DRAG_SLOP) {
                        return;
                    }
                    moved = true;
                    beginDrag();                              // 超过拖动阈值才抓一次全屏底图
                }
                dragTo(pressWin.x + dx, pressWin.y + dy);   // 只记目标位置，合并成一次挪窗 + 一次重画
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                if (pressScreen == null || !SwingUtilities.isLeftMouseButton(e)) {
                    return;
                }
                updateDrag(e);                                // 最后一段拖动事件可能被合并，松手坐标也要提交
                pressScreen = null;
                if (dragHeader) {
                    dragHeader = false;
                    if (moved) {
                        flushDrag();                          // 把还欠着的那一次移动落下去，再按最终位置裁底图
                        endDrag();                            // 松手提交无空洞模糊底图
                        return;
                    }
                    cancelDragPreCapture();
                }
                if (!moved) {
                    click(e.getPoint());
                }
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                int i = rowIndexAt(e.getPoint());
                if (i != hoverRow) {
                    hoverRow = i;
                    repaint();                               // A3：hover 整行叠白 8%
                }
                boolean header = e.getY() < contentTop();
                setCursor(Cursor.getPredefinedCursor(header ? Cursor.MOVE_CURSOR : Cursor.DEFAULT_CURSOR));
            }

            @Override
            public void mouseExited(MouseEvent e) {
                if (hoverRow != -1) {
                    hoverRow = -1;
                    repaint();
                }
            }
        };
        addMouseListener(m);
        addMouseMotionListener(m);

        addMouseWheelListener(new MouseWheelListener() {
            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                int max = maxScroll();
                if (max <= 0) {
                    return;
                }
                int dir = e.getUnitsToScroll();
                if (dir == 0) {
                    dir = Double.compare(e.getPreciseWheelRotation(), 0.0);
                }
                if (dir == 0) {
                    return;
                }
                int step = dir > 0 ? GlassKit.ROW_H : -GlassKit.ROW_H;   // 一格滚一行（32px）
                int next = Math.max(0, Math.min(max, scrollY + step));
                if (next != scrollY) {
                    scrollY = next;
                    hoverRow = rowIndexAt(e.getPoint());
                    repaint();
                }
            }
        });
    }

    // ---------- 几何（全部落在 8px 栅格上） ----------

    private int visibleRows() {
        return Math.max(1, Math.min(rows.size(), MAX_ROWS));
    }

    /** 整棵树铺平后的总行数（诊断用）。 */
    int rowCount() {
        return rows.size();
    }

    private int windowW() {
        return BODY_W + 2 * GlassKit.SHADOW;                                      // 424
    }

    private int windowH() {
        return HEADER_H + 2 * PAD_V + visibleRows() * GlassKit.ROW_H + 2 * GlassKit.SHADOW;   // 72 + 32n
    }

    private int contentTop() {
        return GlassKit.SHADOW + HEADER_H + PAD_V;
    }

    private int maxScroll() {
        return Math.max(0, rows.size() - MAX_ROWS) * GlassKit.ROW_H;
    }

    /** 第 i 行（可见区域里的第 i 行）在窗口里的矩形。 */
    private Rectangle rowRect(int i) {
        return new Rectangle(GlassKit.SHADOW + ROW_INSET,
                contentTop() + i * GlassKit.ROW_H - scrollY,
                BODY_W - 2 * ROW_INSET, GlassKit.ROW_H);
    }

    /** 鼠标点落在第几行；表头、上下内边距、空行都返回 -1。 */
    private int rowIndexAt(Point p) {
        int top = contentTop();
        if (p.y < top || p.y >= top + visibleRows() * GlassKit.ROW_H) {
            return -1;
        }
        int i = (p.y - top + scrollY) / GlassKit.ROW_H;
        return i < rows.size() ? i : -1;
    }

    private FontMetrics bodyFm() {
        return getFontMetrics(GlassKit.font(GlassKit.BODY_PX, false));
    }

    /** B2：文字基线 = 行中线 + (ascent - descent) / 2，用 FontMetrics 算，不写死数字。 */
    private int baselineOf(Rectangle r, FontMetrics fm) {
        return r.y + GlassKit.ROW_H / 2 + (fm.getAscent() - fm.getDescent()) / 2;
    }

    /** B2：行内左内边距 16 + 每层缩进 24。 */
    private int textXOf(Rectangle r, Row row) {
        return r.x + GlassKit.PAD_L + row.depth * GlassKit.INDENT;
    }

    /** B2：方框 16x16，紧跟文字右侧 8px，垂直方向与文字中线对齐。 */
    private Rectangle boxRectOf(Rectangle r, Row row, FontMetrics fm) {
        int x = textXOf(r, row) + fm.stringWidth(row.node.getName()) + GlassKit.GAP;
        return new Rectangle(x, r.y + (GlassKit.ROW_H - GlassKit.BOX) / 2, GlassKit.BOX, GlassKit.BOX);
    }

    // ---------- 绘制 ----------

    @Override
    protected void paintBody(Graphics2D g2) {
        paintHeader(g2);
        Shape old = g2.getClip();
        g2.clip(new Rectangle(GlassKit.SHADOW, contentTop(), BODY_W, visibleRows() * GlassKit.ROW_H));
        g2.setFont(GlassKit.font(GlassKit.BODY_PX, false));
        FontMetrics fm = g2.getFontMetrics();
        if (rows.isEmpty()) {
            paintEmptyHint(g2, fm);
        }
        int first = Math.max(0, scrollY / GlassKit.ROW_H);
        int end = Math.min(rows.size(),
                (scrollY + visibleRows() * GlassKit.ROW_H + GlassKit.ROW_H - 1) / GlassKit.ROW_H);
        for (int i = first; i < end; i++) {
            Row row = rows.get(i);
            paintRow(g2, row, rowRect(i), fm, i == hoverRow, row.node.getId() == selectedId);
        }
        g2.setClip(old);
        paintScrollbar(g2);
    }

    private void paintHeader(Graphics2D g2) {
        g2.setFont(GlassKit.font(GlassKit.BODY_PX, false));
        FontMetrics fm = g2.getFontMetrics();
        int y = GlassKit.SHADOW;
        int baseline = y + GlassKit.ROW_H / 2 + (fm.getAscent() - fm.getDescent()) / 2;
        g2.setColor(GlassKit.BODY_TEXT);
        g2.drawString("待办事项", GlassKit.SHADOW + GlassKit.PAD_L, baseline);
        String count = service.countTodos() + " 项未完成";      // 每次画都现取，界面不缓存计数
        g2.setColor(GlassKit.SECONDARY);
        g2.drawString(count, GlassKit.SHADOW + BODY_W - GlassKit.PAD_L - fm.stringWidth(count), baseline);
        g2.setColor(GlassKit.W12);                              // 表头下一条 1px 细线
        g2.fillRect(GlassKit.SHADOW + GlassKit.PAD_L, y + HEADER_H - 1, BODY_W - 2 * GlassKit.PAD_L, 1);
    }

    private void paintRow(Graphics2D g2, Row row, Rectangle r, FontMetrics fm, boolean hover, boolean selected) {
        if (hover) {
            g2.setColor(GlassKit.W8);                           // A3：hover 整行再叠白 8%
            g2.fillRect(r.x, r.y, r.width, r.height);
        }
        if (selected) {
            g2.setColor(GlassKit.W35);                          // A3：选中一圈 1px 白 35%
            g2.setStroke(new BasicStroke(1f));
            g2.draw(GlassKit.round(r.x + 0.5f, r.y + 0.5f, r.width - 1f, r.height - 1f, GlassKit.RADIUS_CTRL));
        }
        int x = textXOf(r, row);
        int baseline = baselineOf(r, fm);
        Node n = row.node;

        if (n.getKind() == Node.NOTE && n.isCollapsed()) {
            // 与控制台壳一致：折叠的批注，这一行只显示占位
            g2.setColor(GlassKit.SECONDARY);
            g2.drawString("批注已折叠", x, baseline);
            return;
        }
        String tag = n.getKind() == Node.NOTE ? "批注" : n.getKind() == Node.ATTACH ? "附属" : null;
        if (tag != null) {                                      // 次级灰的种类标签 + 8px 间距 + 正文
            g2.setColor(GlassKit.SECONDARY);
            g2.drawString(tag, x, baseline);
            x += fm.stringWidth(tag) + GlassKit.GAP;
        }
        g2.setColor(GlassKit.BODY_TEXT);
        g2.drawString(n.getName(), x, baseline);
        if (n.getKind() == Node.TODO) {
            paintBox(g2, boxRectOf(r, row, fm));                // 行尾方框：点击 = 完成
        }
    }

    private void paintBox(Graphics2D g2, Rectangle b) {
        g2.setColor(GlassKit.W12);
        g2.fill(GlassKit.round(b.x, b.y, b.width, b.height, GlassKit.RADIUS_CTRL));
        g2.setColor(GlassKit.CONTROL_STROKE);
        g2.setStroke(new BasicStroke(1f));
        g2.draw(GlassKit.round(b.x + 0.5f, b.y + 0.5f, b.width - 1f, b.height - 1f, GlassKit.RADIUS_CTRL));
    }

    private void paintEmptyHint(Graphics2D g2, FontMetrics fm) {
        Rectangle r = rowRect(0);
        g2.setColor(GlassKit.SECONDARY);
        g2.drawString("右键空白处新建标题", r.x + GlassKit.PAD_L, baselineOf(r, fm));
    }

    private void paintScrollbar(Graphics2D g2) {
        int max = maxScroll();
        if (max <= 0) {
            return;
        }
        int trackX = GlassKit.SHADOW + BODY_W - GlassKit.GAP - 4;      // 贴右内边距 8，宽 4
        int trackY = contentTop();
        int trackH = visibleRows() * GlassKit.ROW_H;
        int thumbH = Math.max(24, trackH * visibleRows() / rows.size());
        int thumbY = trackY + (trackH - thumbH) * scrollY / max;
        g2.setColor(GlassKit.W35);
        g2.fill(GlassKit.round(trackX, thumbY, 4, thumbH, 4));
    }

    // ---------- 数据 ----------

    /**
     * 形变内容图的数据戳：paintBody 画出来的每一个字、每一个方框都算进去。
     * 戳没变就说明预热好的那张离屏图和现画的一模一样，可以直接拿去贴（GlassWindow.prepareContentFor）。
     */
    @Override
    protected long contentStamp() {
        long k = 1;
        k = k * 31 + rows.size();
        k = k * 31 + scrollY;
        k = k * 31 + hoverRow;
        k = k * 31 + selectedId;
        k = k * 31 + service.countTodos();                       // 表头右边的「N 项未完成」
        for (Row row : rows) {
            Node n = row.node;
            k = k * 31 + n.getId();
            k = k * 31 + n.getKind();
            k = k * 31 + row.depth;
            k = k * 31 + (n.isCollapsed() ? 1 : 0);
            k = k * 31 + n.getName().hashCode();
        }
        return k;
    }

    /** 按 getRoots() 递归铺平整棵树（与控制台壳 printTree 一致：折叠只影响本行文字，不影响子节点）。 */
    void reload() {
        reload(-1);
    }

    private void reload(int revealId) {
        rows.clear();
        for (Node root : service.getRoots()) {
            collect(root, 0);
        }
        scrollY = Math.min(scrollY, maxScroll());
        if (revealId != -1) {
            reveal(revealId);
        }
        if (selectedId != -1 && service.find(selectedId) == null) {
            selectedId = -1;                                      // 选中的节点已经没了
        }
        Rectangle b = frame().getBounds();
        if (!animating && (b.width != windowW() || b.height != windowH())) {
            frame().setSize(windowW(), windowH());                // 宽高都是 8 的倍数
        }
        onChanged.run();                                          // 计数可能变了：让球重画
        if (!animating) {
            repaint();                                            // 动画期间不重画内容：最后一帧由动画补
        }
    }

    /** 新增节点落在当前可见窗口之外时，滚动到刚好把它露出来。 */
    private void reveal(int nodeId) {
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).node.getId() == nodeId) {
                int rowTop = i * GlassKit.ROW_H;
                int viewH = visibleRows() * GlassKit.ROW_H;
                if (rowTop < scrollY) {
                    scrollY = rowTop;
                } else if (rowTop + GlassKit.ROW_H > scrollY + viewH) {
                    scrollY = rowTop + GlassKit.ROW_H - viewH;
                }
                scrollY = Math.max(0, Math.min(scrollY, maxScroll()));
                return;
            }
        }
    }

    private void collect(Node n, int depth) {
        rows.add(new Row(n, depth));
        for (Node child : n.getChildren()) {
            collect(child, depth + 1);
        }
    }

    /** 展开动画的终点：默认贴在球的左边（右上角对齐，间距 8），左边放不下就放到球的下方。 */
    Rectangle targetBounds(Rectangle ball) {
        int w = windowW();
        int h = windowH();
        Rectangle screen = frame().getGraphicsConfiguration().getBounds();
        int x = ball.x - GlassKit.GAP - w;
        int y = ball.y;
        if (x < screen.x) {
            x = ball.x + ball.width / 2 - w / 2;
            y = ball.y + ball.height + GlassKit.GAP;
        }
        x = Math.max(screen.x, Math.min(screen.x + screen.width - w, GlassKit.toGrid(x)));
        y = Math.max(screen.y, Math.min(screen.y + screen.height - h, GlassKit.toGrid(y)));
        return new Rectangle(x, y, w, h);
    }

    // ---------- 交互 ----------

    private void click(Point p) {
        int i = rowIndexAt(p);
        if (i < 0) {
            selectedId = -1;                                      // 点在空白：取消选中
            repaint();
            return;
        }
        Row row = rows.get(i);
        Node n = row.node;
        if (n.getKind() == Node.TODO && boxRectOf(rowRect(i), row, bodyFm()).contains(p)) {
            complete(n.getId());                                  // 点方框：完成这个代办
            return;
        }
        selectedId = n.getId();
        if (n.getKind() == Node.NOTE) {
            toggle(n.getId());                                    // 点批注：折叠 / 展开
        } else {
            repaint();
        }
    }

    private void complete(int id) {
        if (!service.completeTodo(id)) {                          // 契约：有未完成子代办时返回 false 且不动树
            GlassToast.show(this, "先完成子代办");                 // 提示，不静默失败
            return;
        }
        reload();
    }

    private void toggle(int id) {
        try {
            service.toggleCollapsed(id);
        } catch (RuntimeException ex) {
            GlassToast.show(this, ex.getMessage());               // 数据层给的原文照抄
            return;
        }
        reload();
    }

    private void openMenu(Point at) {
        int i = rowIndexAt(at);
        List<GlassMenu.Item> items = new ArrayList<>();
        if (i < 0) {
            items.add(new GlassMenu.Item("新建标题", this::askNewTitle));       // 空白处：只能建标题
        } else {
            Row row = rows.get(i);
            int id = row.node.getId();
            String name = row.node.getName();
            items.add(new GlassMenu.Item("改名", () -> askRename(id, name)));
            items.add(new GlassMenu.Item("删除", () -> askDelete(id, name)));
            items.add(new GlassMenu.Item("加代办", () -> askAdd(id, "加代办", service::addTodo)));
            items.add(new GlassMenu.Item("加批注", () -> askAdd(id, "加批注", service::addNote)));
            items.add(new GlassMenu.Item("加附属", () -> askAdd(id, "加附属", service::addAttachment)));
            items.add(new GlassMenu.Item("新建标题", this::askNewTitle));
        }
        new GlassMenu(this, items, at).open();
    }

    // ---------- 对话框（数据层调用都发生在事件线程里，同步完成） ----------

    void askNewTitle() {
        new GlassDialog(this, "新建标题", "", text -> {
            try {
                int id = service.createTitle(text);
                reload(id);
                return null;                                      // null = 成功，对话框关闭
            } catch (RuntimeException ex) {
                return ex.getMessage();                           // 失败：把数据层的原文显示在对话框里
            }
        }).open();
    }

    private void askAdd(int parentId, String what, Add add) {
        new GlassDialog(this, what, "", text -> {
            try {
                int id = add.add(parentId, text);
                reload(id);
                return null;
            } catch (RuntimeException ex) {
                return ex.getMessage();
            }
        }).open();
    }

    private void askRename(int id, String old) {
        new GlassDialog(this, "改名", old, text -> {
            try {
                service.rename(id, text);
                reload();
                return null;
            } catch (RuntimeException ex) {
                return ex.getMessage();
            }
        }).open();
    }

    private void askDelete(int id, String name) {
        String shown = name.length() > 12 ? name.substring(0, 12) + "…" : name;
        new GlassDialog(this, "删除「" + shown + "」及其全部子节点？", () -> {
            try {
                service.delete(id);
                reload();
            } catch (RuntimeException ex) {
                GlassToast.show(this, ex.getMessage());
            }
        }).open();
    }
}
