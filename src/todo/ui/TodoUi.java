package todo.ui;

import java.awt.DisplayMode;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import todo.model.TodoService;

/**
 * 界面入口：启动读盘 → 悬浮球 + 列表窗口；退出存盘。
 *
 * 编译运行见 README「图形界面」一节。存盘路径 Path.of("todos.txt") 与控制台版共用同一份，
 * 落在运行目录（桌面快捷方式的「起始位置」填仓库根目录）。
 */
public class TodoUi {

    /** -Dtodo.ui.debug=true 时打印几何自检信息（量尺寸用）。 */
    private static final boolean DEBUG = Boolean.getBoolean("todo.ui.debug");

    // 展开 / 收束物理弹簧参数：临界阻尼干脆起落，~260ms 展开 / ~230ms 收束，零过冲、零拖尾
    private static final double SPRING_EXPAND_K = 620.0;
    private static final double SPRING_EXPAND_C = 48.5;
    private static final double SPRING_COLLAPSE_K = 720.0;
    private static final double SPRING_COLLAPSE_C = 53.6;
    private static final double SPRING_SUBSTEP = 0.001;   // 1ms 固定微步积分，任何帧率下物理轨迹完全一致
    private static final double MAX_DT_SEC = 0.032;       // 单帧最大积分时间，偶发卡顿不跳帧
    private static final double SETTLE_POS = 0.008;       // 距终点约 2.5px 内且速度衰减即自然落位
    private static final double SETTLE_VEL = 0.06;
    private static final int BACKDROP_MAX_WAIT_MS = 25;   // 超快点击最多等 25ms 底图，绝不让动画卡顿起跳
    private static final int MORPH_WIN_PAD = 8;           // 仅留 8px 安全边；交接由独立叠层窗完成，永不缩放可见分层窗

    private final TodoService service;
    private final Path file;
    private final String bootError;              // 启动读盘失败的原因（null = 读盘成功）
    private final boolean readOnly;              // 读盘失败 → 这一轮绝不存盘（否则空树会把原文件清空）
    private final TodoBall ball;
    private final TodoListWindow list;
    private final MorphOverlay morphOverlay;     // 独立形变叠层窗：展开/收束全程不缩放任何可见分层窗，彻底消除 24px 位移跳变
    private boolean expanded;                    // 列表当前是展开还是收束（目标态）

    /** 独立形变叠层窗：仅负责展开/收束期间的平滑形变与内容缩放，静态列表窗始终保持固定尺寸。 */
    private static final class MorphOverlay extends GlassWindow {
        MorphOverlay() {
            frame().setAutoRequestFocus(false);
        }

        @Override
        protected void paintBody(Graphics2D g2) {
            // 形变期内容全部走预渲染的 contentImg 等比缩放绘制
        }
    }

    private boolean ballClickArmed;
    private ExpandRequest preparing;
    private Timer backdropFallbackTimer;         // 超快点击兜底：最多等 25ms 就先起跳
    private Timer deferredWarmTimer;             // 收束完成后延迟预热，避免阻塞关闭尾帧
    private MorphSession activeMorph;            // 当前进行中的弹簧形变（支持中途点击无缝打断反向）

    // 仅在 EDT 读写；请求对象本身也是标识，旧回调不能消费新按下。
    private static final class ExpandRequest {
        final Rectangle from, to, win;
        boolean clicked, ready;
        long releaseNanos;                 // 仅 DEBUG 记录

        ExpandRequest(Rectangle from, Rectangle to, Rectangle win) {
            this.from = from;
            this.to = to;
            this.win = win;
        }
    }

    private TodoUi(TodoService service, Path file, String bootError, boolean readOnly) {
        this.service = service;
        this.file = file;
        this.bootError = bootError;
        this.readOnly = readOnly;
        this.ball = new TodoBall(service, this::onBallPress, this::cancelBallClick,
                this::onBallClick, this::openBallMenu);
        this.list = new TodoListWindow(service, () -> {
            ball.repaint();
            warm();                                          // 数据变了：下次点开要用的两张图重算
        });
        // 列表的表格/菜单只接收鼠标，输入由独立对话框处理；避免快显时在两个置顶窗之间抢焦点。
        this.list.frame().setAutoRequestFocus(false);
        this.morphOverlay = new MorphOverlay();
        this.list.setBallSpotSupplier(() -> ball.frame().isVisible() ? ball.frameBounds() : null);
        this.ball.setBallSpotSupplier(() -> list.isWindowShown() ? list.frameBounds() : null);
    }

    public static void main(String[] args) {
        TodoService service = new todo.model.TodoTree();   // 界面只依赖接口；实现类全限定名只写这一次
        Path file = dataFile();                            // 与控制台版共用同一份存盘
        String bootError = null;
        try {
            service.load(file);
        } catch (RuntimeException e) {
            bootError = e.getMessage();                    // 读盘失败：不崩，记下原因，从空树开始
        }
        final String err = bootError;
        final boolean readOnly = bootError != null;        // 读盘失败：这一次什么都不许写回盘
        SwingUtilities.invokeLater(() -> new TodoUi(service, file, err, readOnly).start());
    }

    /**
     * 存盘文件放哪：打包成 exe 时由启动参数 {@code -Dtodo.data=...} 指定（数据文件放 exe 旁边）；
     * 否则打成 jar 跑就放在 jar 旁边；再否则按运行目录算（和控制台版一致）。
     *
     * <p>以前这里写死 {@code Path.of("todos.txt")}，双击 jar 时存到「当前工作目录」——
     * 同一个程序换个启动方式就找不到自己上次存的数据。
     */
    private static Path dataFile() {
        String prop = System.getProperty("todo.data");
        if (prop != null && !prop.isBlank()) {
            return Path.of(prop.trim());
        }
        try {
            java.security.CodeSource cs = TodoUi.class.getProtectionDomain().getCodeSource();
            if (cs != null && cs.getLocation() != null) {
                Path p = Path.of(cs.getLocation().toURI());
                if (p.getFileName().toString().endsWith(".jar") && p.getParent() != null) {
                    return p.getParent().resolve("todos.txt");
                }
            }
        } catch (Exception ignored) {
            // 取不到代码位置就退回运行目录
        }
        return Path.of("todos.txt");
    }

    private void start() {
        ball.place(startBounds());
        ball.preparePlateFor(ball.frameBounds());               // 显示前先截好背景（截不到自己）
        ball.openWindow();
        list.reload();
        // 形变期要跑的那几条绘制通路先在独立叠层窗上离屏预热一遍，免得第一次展开替 JIT 买单
        morphOverlay.prewarmMorph(424 + 2 * MORPH_WIN_PAD, GlassKit.ROW_H * 6 + 2 * GlassKit.SHADOW + 2 * MORPH_WIN_PAD);
        morphOverlay.warmWindow();                              // 独立叠层窗与列表窗启动即预建原生窗口
        list.warmWindow();
        warm();                                                 // 第一次点开要用的投影 + 内容图先算好
        GlassKit.warmDesktopBackdropAsync(ball.currentScreenBounds(), ball.frameBounds());  // 后台缓存无遮挡全屏底图
        if (bootError != null) {
            GlassToast.show(ball, "读取失败 原因：" + bootError + "（本次不存盘）");   // 只提示一句，然后照常从空树开始
        }
        debug("scale=" + GlassKit.scaleOf(ball) + " ball=" + ball.frameBounds()
                + " ballDiameter=" + GlassKit.BALL_D + " rowH=" + GlassKit.ROW_H
                + " indent=" + GlassKit.INDENT + " listRadius=" + GlassKit.RADIUS_LIST
                + " degraded=" + GlassKit.degraded());
    }

    /**
     * 空闲时把「下次点开」要用的两张图先算好：终点尺寸的模糊投影（一次高斯）+ 终点尺寸的内容图。
     *
     * <p>为什么：2026-12-08 23:14 用户报「点小球要卡一下然后才响应展开」—— 点开那一刻要同步跑
     * 一次高斯模糊（30~60ms）和一次整张内容重画，再加 setVisible 建原生窗口，全部堆在点击事件里。
     * 现在这三样都在空闲时做完，expand() 里只剩「把预热好的图取出来 + 显示窗口」。
     *
     * <p>不调 reload()：调用点（start / 形变结束 / onChanged）都已经把 rows 铺平了。
     */
    private void warm() {
        if (activeMorph != null || morphOverlay.animating) {
            return;                                             // 形变中不预热：动画自己会建
        }
        Rectangle from = ball.frameBounds();
        Rectangle to = list.targetBounds(from);
        int arc = list.arcOverride;
        list.arcOverride = -1;                                  // 和 expand() 里 prepareShadowFor 用同一个圆角，缓存才对得上
        try {
            list.prepareShadowFor(to);
        } finally {
            list.arcOverride = arc;
        }
        list.warmContentFor(to);
    }

    /** 球的初始位置：屏幕右上角（坐标取到 8px 栅格上）。 */
    private Rectangle startBounds() {
        GraphicsConfiguration gc = ball.frame().getGraphicsConfiguration();
        Rectangle screen = gc == null ? new Rectangle(1024, 768) : gc.getBounds();
        int x = GlassKit.toGrid(screen.x + screen.width - TodoBall.winSize() - 32);
        int y = GlassKit.toGrid(screen.y + 96);
        return new Rectangle(x, y, TodoBall.winSize(), TodoBall.winSize());
    }

    // ---------- 展开 / 收束 ----------

    private void cancelBallClick() {
        ballClickArmed = false;
        stopBackdropFallbackTimer();
        if (preparing != null) {
            preparing = null;                              // 先作废，再通知底图任务取消
            list.cancelMorphBackdrop();
        }
    }

    private void stopBackdropFallbackTimer() {
        if (backdropFallbackTimer != null) {
            backdropFallbackTimer.stop();
            backdropFallbackTimer = null;
        }
    }

    private void cancelDeferredWarm() {
        if (deferredWarmTimer != null) {
            deferredWarmTimer.stop();
            deferredWarmTimer = null;
        }
    }

    private void scheduleDeferredWarm() {
        cancelDeferredWarm();
        deferredWarmTimer = new Timer(250, e -> {
            deferredWarmTimer = null;
            if (!expanded && activeMorph == null) {
                warm();
                GlassKit.warmDesktopBackdropAsync(ball.currentScreenBounds(), ball.frameBounds());
            }
        });
        deferredWarmTimer.setRepeats(false);
        deferredWarmTimer.start();
    }

    private void onBallPress() {
        cancelBallClick();
        cancelDeferredWarm();
        ballClickArmed = true;                             // 形变途中按下也允许打断反向
        if (!expanded && activeMorph == null) {
            prepareExpand();
        }
    }

    private ExpandRequest prepareExpand() {
        Rectangle from = ball.frameBounds();
        Rectangle to = list.targetBounds(from);
        ExpandRequest request = new ExpandRequest(from, to, morphWindow(from, to));
        preparing = request;                               // fast path 可能在调用返回前就 ready
        list.setBallSpot(from);
        list.prepareMorphBackdropAsync(request.win, from, () -> backdropReady(request));
        return request;
    }

    private void backdropReady(ExpandRequest request) {
        // 同步命中和后台捕获完成都由 GlassWindow 在 EDT 通知。
        if (preparing == request) {
            request.ready = true;
            expandIfReady(request, false);
        } else if (activeMorph != null && morphOverlay.animating) {
            // 超快点击先行起跳后，底图晚到几毫秒则同步给正在播放的叠层窗
            morphOverlay.syncPlateFrom(list);
            morphOverlay.repaint();
        }
    }

    private void onBallClick() {
        if (ballClickArmed) {
            ballClickArmed = false;
            toggle();
        }
    }

    private void toggle() {
        cancelDeferredWarm();
        if (activeMorph != null) {
            // 中途点击：保持当前物理位置与速度，立即平滑反向（类手机应用打断手感）
            expanded = !expanded;
            activeMorph.setTarget(expanded ? 1.0 : 0.0);
            return;
        }
        if (expanded) {
            collapse();
            return;
        }
        long release = DEBUG ? System.nanoTime() : 0L;
        ExpandRequest request = preparing != null ? preparing : prepareExpand();
        request.releaseNanos = release;
        request.clicked = true;
        if (!expandIfReady(request, false)) {
            // 极速点击时底图可能还差几毫秒：最多等 25ms，超时立即起跳、底图到了再无缝贴上
            stopBackdropFallbackTimer();
            backdropFallbackTimer = new Timer(BACKDROP_MAX_WAIT_MS, e -> {
                backdropFallbackTimer = null;
                if (preparing == request) {
                    expandIfReady(request, true);
                }
            });
            backdropFallbackTimer.setRepeats(false);
            backdropFallbackTimer.start();
        }
    }

    private boolean expandIfReady(ExpandRequest request, boolean forceStart) {
        if (preparing != request || !request.clicked || (!request.ready && !forceStart)) {
            return false;
        }
        stopBackdropFallbackTimer();
        if (expanded || activeMorph != null || !request.from.equals(ball.frameBounds())
                || !request.to.equals(list.targetBounds(request.from))
                || !request.win.equals(morphWindow(request.from, request.to))) {
            cancelBallClick();
            return false;
        }
        preparing = null;
        expand(request);
        return true;
    }

    private void expand(ExpandRequest request) {
        Rectangle from = request.from;
        Rectangle to = request.to;
        Rectangle win = request.win;
        list.arcOverride = -1;                             // 按终点形状复用预热的投影
        list.prepareShadowFor(to);                         // 终点的模糊阴影先算好：形变期一次高斯都不跑
        list.prepareContentFor(to);                        // 内容先按终点尺寸画成一张图：形变期平滑缩放贴图
        morphOverlay.installMorphAssetsFrom(list);
        morphOverlay.arcOverride = circleArc(from);        // 首帧：正圆（就是球）
        morphOverlay.contentAlpha = 0f;                    // 首帧不画内容
        morphOverlay.setMorphRect(inside(from, win), 0f);  // 改窗和显示前已经有正确的起点帧
        morphOverlay.animating = true;
        morphOverlay.place(win);                           // 叠层窗此时 opacity=0，设尺寸零跳变
        ball.setLiveHold(true);                            // 形变期间球别做实时刷新
        morphOverlay.openWindow();                         // 隐身画好首帧再切 opacity=1
        ball.toFront();                                    // 球压在叠层窗之上
        expanded = true;
        if (DEBUG) {
            debug("list=" + to + " rows=" + list.rowCount() + " morphWindow=" + win
                    + " prebuild shadowBuilds=" + GlassKit.shadowBuilds + " blurBuilds=" + GlassKit.blurBuilds);
        }
        startSpringMorph(from, to, win, 0.0, 1.0, request.releaseNanos);
    }

    private void collapse() {
        Rectangle from = list.frameBounds();
        Rectangle to = ball.frameBounds();
        list.setBallSpot(to);                              // 收束的终点就是球：底图里同样不能有球
        Rectangle win = morphWindow(from, to);             // 并集窗口：起点 ∪ 终点
        if (!list.activateMorphPlate(win)) {
            list.prepareMorphBackdropAsync(win, to, () -> {
                if (activeMorph != null && morphOverlay.animating) {
                    morphOverlay.syncPlateFrom(list);
                    morphOverlay.repaint();
                }
            });
        }
        list.prepareContentFor(from);                      // 内容先画成一张图：形变期等比缩放淡出
        morphOverlay.installMorphAssetsFrom(list);
        morphOverlay.arcOverride = GlassKit.RADIUS_LIST;   // 起点：圆角矩形，与当前列表完全一致
        morphOverlay.contentAlpha = 1f;
        morphOverlay.animating = true;
        morphOverlay.setMorphRect(inside(from, win), 1f);
        morphOverlay.place(win);                           // 叠层窗在 opacity=0 时对齐并集窗口，绝不缩放可见列表窗
        ball.setLiveHold(true);
        morphOverlay.openWindow();                         // 隐身画好与静态列表像素一致的首帧后切 opacity=1 覆盖上来
        ball.toFront();                                    // 球始终在最顶层
        list.closeWindow();                                // 立刻隐藏静态列表窗，全程零位移跳变
        expanded = false;
        startSpringMorph(to, from, win, 1.0, 0.0, 0L);
    }

    private void startSpringMorph(Rectangle ballRect, Rectangle listRect, Rectangle win,
                                  double startPos, double targetPos, long releaseNanos) {
        if (activeMorph != null) {
            activeMorph.stop();
        }
        MorphSession session = new MorphSession(ballRect, listRect, win, startPos, targetPos, releaseNanos);
        activeMorph = session;
        session.start();
    }

    private void completeMorphToExpanded(Rectangle to, Rectangle win) {
        // 1. 先让叠层窗停在精确终点像素上
        morphOverlay.arcOverride = GlassKit.RADIUS_LIST;
        morphOverlay.contentAlpha = 1f;
        morphOverlay.setMorphRect(inside(to, win), 1f);
        morphOverlay.paintImmediately(0, 0, win.width, win.height);
        // 2. 静态列表窗在 opacity=0 状态下就位、接过裁切底图与预热内容、预先画满再切 opacity=1 覆上来
        list.adoptExpandedFrom(morphOverlay, to);
        list.place(to);
        list.openWindow();
        // 3. 叠层窗立刻在底层隐身退出，全程零可见窗口 resize、零 24px 位移跳变
        morphOverlay.closeWindow();
        morphOverlay.animating = false;
        ball.toFront();
        ball.setLiveHold(false);
        measureFinalFrame();
    }

    private void completeMorphToCollapsed(Rectangle ballRect, Rectangle win) {
        // 在并集窗口内画准最后的球形再隐藏叠层窗
        morphOverlay.setMorphRect(inside(ballRect, win), 0f);
        morphOverlay.arcOverride = circleArc(ballRect);
        morphOverlay.contentAlpha = 0f;
        morphOverlay.paintImmediately(0, 0, win.width, win.height);
        morphOverlay.closeWindow();
        morphOverlay.animating = false;
        morphOverlay.setMorphRect(null, 1f);
        morphOverlay.arcOverride = -1;
        morphOverlay.contentAlpha = 1f;
        ball.setLiveHold(false);                           // 球恢复实时刷新
        ball.toFront();                                    // 球一直在：面板收走后再确认一次它压在最上面
        scheduleDeferredWarm();                            // 延迟到空闲时再预热与刷新无遮挡全屏底图，绝不阻塞连点
    }

    /** 屏幕实际刷新率（Hz），用于让动画节拍对齐显示器帧间隔，消除 16ms vs 16.67ms 周期抖动。 */
    private int refreshRateHz() {
        GraphicsConfiguration gc = list.frame().getGraphicsConfiguration();
        if (gc != null && gc.getDevice() != null) {
            DisplayMode mode = gc.getDevice().getDisplayMode();
            if (mode != null && mode.getRefreshRate() >= 30) {
                return Math.min(120, mode.getRefreshRate());
            }
        }
        return 60;
    }

    /**
     * 物理弹簧形变会话：在并集窗口内以固定 1ms 子步积分阻尼弹簧，
     * 对齐显示器刷新率直接提交每帧画面，并支持任意时刻点击打断反向。
     */
    private final class MorphSession {
        private final Rectangle ballRect;
        private final Rectangle listRect;
        private final Rectangle win;
        private final double fromCx, fromCy, toCx, toCy;
        private final int ballArc;
        private final long releaseNanos;
        private final long intervalNanos;
        private final AtomicBoolean finished = new AtomicBoolean();
        private final AtomicBoolean pending = new AtomicBoolean();

        private double pos;
        private double vel;
        private double target;
        private long startNanos;
        private long lastStepNanos;
        private int frames;
        private int shadow0;
        private int blur0;
        private long maxPaint;
        private long maxOne;
        private int paints;
        private final List<Long> gaps = DEBUG ? new ArrayList<>() : null;

        MorphSession(Rectangle ballRect, Rectangle listRect, Rectangle win,
                     double startPos, double targetPos, long releaseNanos) {
            this.ballRect = new Rectangle(ballRect);
            this.listRect = new Rectangle(listRect);
            this.win = new Rectangle(win);
            this.fromCx = ballRect.x + ballRect.width * 0.5;
            this.fromCy = ballRect.y + ballRect.height * 0.5;
            this.toCx = listRect.x + listRect.width * 0.5;
            this.toCy = listRect.y + listRect.height * 0.5;
            this.ballArc = circleArc(ballRect);
            this.pos = startPos;
            this.vel = 0.0;
            this.target = targetPos;
            this.releaseNanos = releaseNanos;
            this.intervalNanos = 1_000_000_000L / refreshRateHz();
        }

        void setTarget(double newTarget) {
            this.target = newTarget;
            this.lastStepNanos = System.nanoTime();
        }

        void stop() {
            finished.set(true);
        }

        void start() {
            startNanos = System.nanoTime();
            lastStepNanos = startNanos;
            if (DEBUG) {
                shadow0 = GlassKit.shadowBuilds;
                blur0 = GlassKit.blurBuilds;
                morphOverlay.takePaintNanos();
                morphOverlay.takePaintCount();
                morphOverlay.takeMaxPaintNanos();
            }
            Thread pacer = new Thread(this::paceLoop, "todo-morph-pacer");
            pacer.setDaemon(true);
            pacer.start();
        }

        private void paceLoop() {
            long next = startNanos + intervalNanos;
            while (!finished.get()) {
                long rem = next - System.nanoTime();
                if (rem > 2_000_000L) {
                    LockSupport.parkNanos(rem - 1_500_000L);
                }
                while (!finished.get() && System.nanoTime() < next) {
                    Thread.onSpinWait();
                }
                if (finished.get()) {
                    break;
                }
                if (pending.compareAndSet(false, true)) {
                    SwingUtilities.invokeLater(() -> {
                        try {
                            stepOnEdt();
                        } finally {
                            pending.set(false);
                        }
                    });
                }
                next += intervalNanos;
                long now = System.nanoTime();
                if (next < now) {
                    next = now + intervalNanos;
                }
            }
        }

        private void stepOnEdt() {
            if (finished.get() || activeMorph != this) {
                return;
            }
            long now = System.nanoTime();
            double dt = Math.min(MAX_DT_SEC, Math.max(0.001, (now - lastStepNanos) / 1_000_000_000.0));
            if (DEBUG) {
                gaps.add(now - lastStepNanos);
            }
            lastStepNanos = now;
            frames++;

            // 固定 1ms 子步半隐式欧拉积分，确保轨迹精确无漂移
            boolean expandingNow = target >= 0.5;
            double k = expandingNow ? SPRING_EXPAND_K : SPRING_COLLAPSE_K;
            double c = expandingNow ? SPRING_EXPAND_C : SPRING_COLLAPSE_C;
            double rem = dt;
            while (rem > 1e-6) {
                double h = Math.min(SPRING_SUBSTEP, rem);
                double acc = k * (target - pos) - c * vel;
                vel += acc * h;
                pos += vel * h;
                if (!expandingNow && pos < 0.0) {
                    pos = 0.0;
                    vel = 0.0;
                    break;
                }
                rem -= h;
            }

            if (DEBUG) {
                long paint = morphOverlay.takePaintNanos();
                paints += morphOverlay.takePaintCount();
                maxOne = Math.max(maxOne, morphOverlay.takeMaxPaintNanos());
                if (frames == 1 && releaseNanos > 0L) {
                    debug(String.format("expand release -> first spring frame: %.2fms (p=%.3f)",
                            (now - releaseNanos) / 1e6, pos));
                } else if (frames > 1) {
                    maxPaint = Math.max(maxPaint, paint);
                }
            }

            if (Math.abs(target - pos) < SETTLE_POS && Math.abs(vel) < SETTLE_VEL) {
                if (!finished.compareAndSet(false, true)) {
                    return;
                }
                activeMorph = null;
                boolean endedExpanded = target >= 0.5;
                expanded = endedExpanded;
                if (endedExpanded) {
                    completeMorphToExpanded(listRect, win);
                } else {
                    completeMorphToCollapsed(ballRect, win);
                }
                if (DEBUG) {
                    String tag = endedExpanded ? "expand" : "collapse";
                    debug(String.format(
                            "morph %s done: frames=%d wall=%.1fms gap p50=%.1f p95=%.1f max=%.1f maxFramePaint=%.2fms paints=%d maxOnePaint=%.2fms shadowBuilds=%d blurBuilds=%d",
                            tag, frames, (now - startNanos) / 1e6,
                            gapMs(gaps, 0.5), gapMs(gaps, 0.95), gapMs(gaps, 1.0),
                            maxPaint / 1e6, paints, maxOne / 1e6,
                            GlassKit.shadowBuilds - shadow0, GlassKit.blurBuilds - blur0));
                }
                return;
            }

            double p = pos;
            double pSize = Math.max(0.0, p);
            double cx = GlassKit.lerp(fromCx, toCx, p);
            double cy = GlassKit.lerp(fromCy, toCy, p);
            int rw = Math.max(ballRect.width, (int) Math.round(GlassKit.lerp(ballRect.width, listRect.width, pSize)));
            int rh = Math.max(ballRect.height, (int) Math.round(GlassKit.lerp(ballRect.height, listRect.height, pSize)));
            int rx = (int) Math.round(cx - rw * 0.5);
            int ry = (int) Math.round(cy - rh * 0.5);
            // 钳制在并集窗口范围内，避免过冲被窗口边缘裁切
            rx = Math.max(win.x, Math.min(win.x + win.width - rw, rx));
            ry = Math.max(win.y, Math.min(win.y + win.height - rh, ry));
            Rectangle r = new Rectangle(rx, ry, rw, rh);

            double pArc = GlassKit.clamp(p, 0.0, 1.0);
            int arc = (int) Math.round(GlassKit.lerp(ballArc, GlassKit.RADIUS_LIST, pArc));
            double ta = GlassKit.clamp((p - 0.14) / 0.62, 0.0, 1.0);
            float alpha = (float) (ta * ta * (3.0 - 2.0 * ta));
            int distance = Math.max(Math.max(Math.abs(rx - ballRect.x), Math.abs(ry - ballRect.y)),
                    Math.max(Math.abs(rw - ballRect.width), Math.abs(rh - ballRect.height)));
            float shadowAlpha = (float) GlassKit.clamp(distance / (2.0 * GlassKit.SHADOW), 0.0, 1.0);

            morphOverlay.arcOverride = arc;
            morphOverlay.contentAlpha = alpha;
            morphOverlay.setMorphRect(inside(r, win), shadowAlpha);
            // 直接同步提交本帧到独立叠层窗，避免 RepaintManager 合并丢帧导致的卡顿感
            morphOverlay.paintImmediately(0, 0, win.width, win.height);
        }
    }

    /**
     * 形变期窗口固定成「起点 ∪ 终点」再外扩一圈，给弹簧微过冲与投影留空间。
     */
    private Rectangle morphWindow(Rectangle from, Rectangle to) {
        Rectangle win = new Rectangle(from).union(to);
        win.grow(MORPH_WIN_PAD, MORPH_WIN_PAD);
        GraphicsConfiguration gc = list.frame().getGraphicsConfiguration();
        Rectangle screen = gc == null ? new Rectangle(Toolkit.getDefaultToolkit().getScreenSize()) : gc.getBounds();
        win.x = Math.max(screen.x, win.x);
        win.y = Math.max(screen.y, win.y);
        win.width = Math.min(win.width, screen.x + screen.width - win.x);
        win.height = Math.min(win.height, screen.y + screen.height - win.y);
        return win;
    }

    /** 屏幕上的矩形 r 换成「并集窗口里的坐标」（A2：本体在窗口里移动）。 */
    private static Rectangle inside(Rectangle r, Rectangle win) {
        return new Rectangle(r.x - win.x, r.y - win.y, r.width, r.height);
    }

    /** 正圆的圆角半径：本体短边的一半（球的本体 64x64 → 32）。 */
    private static int circleArc(Rectangle win) {
        int bw = win.width - 2 * GlassKit.SHADOW;
        int bh = win.height - 2 * GlassKit.SHADOW;
        return Math.max(0, Math.min(bw, bh) / 2);
    }

    /** 自测：帧间隔分位数（纳秒 → 毫秒）；q=1.0 就是最大值。 */
    private static double gapMs(List<Long> gaps, double q) {
        if (gaps.isEmpty()) {
            return 0;
        }
        List<Long> sorted = new ArrayList<>(gaps);
        Collections.sort(sorted);
        int idx = (int) Math.round(q * (sorted.size() - 1));
        return sorted.get(idx) / 1e6;
    }

    /**
     * 自测专用：展开动画的最后一帧要等动画标记放开后把内容整张画出来，
     * 那一次绘制发生在本帧事件返回之后，所以另起一个只跑一次的定时器（DEBUG 才建）去读它。
     * 正式运行不会走到这里，也就不会留下任何定时器。
     */
    private void measureFinalFrame() {
        if (!GlassKit.DEBUG) {
            return;
        }
        Timer t = new Timer(120, new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                ((Timer) e.getSource()).stop();            // 只跑一次，跑完立刻停
                debug(String.format("final frame (content painted): %.2fms", list.takePaintNanos() / 1e6));
            }
        });
        t.setRepeats(false);
        t.start();
    }

    // ---------- 球的右键菜单 ----------

    private void openBallMenu() {
        List<GlassMenu.Item> items = new ArrayList<>();
        items.add(new GlassMenu.Item("新建标题", list::askNewTitle));
        items.add(new GlassMenu.Item("退出", this::quit));
        int c = GlassKit.SHADOW + GlassKit.BALL_D / 2;     // 菜单开在球心
        new GlassMenu(ball, items, new Point(c, c)).open();
    }

    /** 退出：先存盘（事件线程里同步做），存盘失败就把原因摆出来再退。 */
    private void quit() {
        if (activeMorph != null) {
            activeMorph.stop();
            activeMorph = null;
        }
        morphOverlay.closeWindow();
        ball.closeWindow();
        list.closeWindow();
        if (readOnly) {                                    // 读盘失败：这一轮不存盘，原文件保持原样
            debug("读盘失败，本次不存盘");
            System.exit(0);
        }
        try {
            service.save(file);
        } catch (RuntimeException e) {
            GlassToast.show(ball, "存盘失败 " + e.getMessage());
            Timer t = new Timer(2600, ev -> System.exit(0));
            t.setRepeats(false);
            t.start();
            return;
        }
        System.exit(0);
    }

    private static void debug(String s) {
        if (DEBUG) {
            System.out.println("[todo.ui] " + s);
        }
    }
}
