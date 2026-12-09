package todo.ui;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Composite;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.IllegalComponentStateException;
import java.awt.LinearGradientPaint;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Robot;
import java.awt.Shape;
import java.awt.Toolkit;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * 玻璃窗口基类：一个 undecorated + 置顶 + 每像素半透明的 JFrame。
 *
 * 绘制链固定为：投影 → 模糊背景 → 白色玻璃底 → 顶部高光 → 子类内容 → 1px 内描边。
 * 模糊背景图只缓存当前窗口大小这一张，重算时机：
 * 「窗口打开 / 移动 / 尺寸变化 / 展开收束动画结束」各一次（带节流），
 * 另外静止时每 LIVE_MS 毫秒按当前屏幕重算一次（实时跟随背后的画面）。
 * 显示中的重截用「单次截屏 + 把窗口自己挖掉、用窗外一圈的真背景向内填」的做法，
 * 窗口不隐藏、不动不透明度，所以不会闪、也永远拍不到窗口自己（见 recaptureShowing）。
 *
 * <p><b>毛玻璃默认开</b>（{@link GlassKit#GLASS}）：打开/展开前趁窗口隐藏截取真实背景；
 * 拖动时异步准备屏幕底图，遮挡区不采用补洞后的伪纹理；只按真实的屏幕坐标贴图，松手沿用同一底图。
 * 如需切回不透明纯色底：{@code -Dtodo.glass=off}；静止实时跟随默认关（{@code -Dtodo.glass.live=on} 开启）。
 */
abstract class GlassWindow extends JComponent {

    private static final int THROTTLE_MS = 150;   // 移动/改尺寸后的节流：150ms 内最多重截一次
    // 由内往外每 3px 一层；4 层叠加边缘仍约 B20，外缘衰减柔和，且每帧绘制耗时降 1/3。
    private static final int[] MORPH_SHADOW_ALPHA = {18, 15, 10, 5};
    private static final int MORPH_PREWARM_ROUNDS = 30;   // 启动预热形变绘制路径的遍数（见 prewarmMorph）
    private static final int MORPH_PLATE_MARGIN = 32;  // 形变期底图在「起点∪终点」之外再留的余量（尺寸通道有过冲）
    private static final int LIVE_MS = 33;        // 静止态实时刷新底图的目标间隔（毫秒，约 30 次/秒）
    private static final int LIVE_MS_MAX = 400;   // 机器吃力时退到的最慢间隔（毫秒）
    private static final float LIVE_DUTY = 1.5f;  // 一次刷新的耗时 × 这个数 = 下一次间隔：worker 占空比不超过 1/LIVE_DUTY
    // 窗口矩形在底图里要挖掉的范围：本体之外再留 6px（覆盖抗锯齿、阴影外缘与 DWM 1 帧合成余量，绝不把自身像素混进桌面缓存）。
    private static final int HOLE_GROW = 6;
    /** 快隐时窗口挪到这里（屏幕外）：0 不透明度的窗口照样吃鼠标，摆在球的位置会把球盖住。 */
    private static final int OFFSCREEN = -8000;

    private final JFrame frame = new JFrame();
    private BufferedImage plate;                  // 模糊背景缓存（只存当前窗口大小这一张）
    private BufferedImage morphPlate;             // 展开/收束并集底图缓存：收束时直接复用，不缺边也不重截
    private BufferedImage morphPlateHi;           // 并集底图已烘好的设备分辨率副本：收束零耗时复用
    private Rectangle morphPlateArea;
    private float morphPlateVeil = GlassKit.VEIL_MIN;
    private double morphPlateHiScale;
    private DragBackdrop dragBackdrop;             // 全屏不透明模糊底图（无挖空透明洞，不透出未模糊桌面）
    private volatile long dragToken;              // 换轮次后旧截图尽早退出，结果也不能贴回来
    private DragCapture dragCapture;              // 仅在截屏期间记录真正经过的窗口位置
    private Rectangle dragRequestArea;
    private Rectangle dragEnd;                    // 松手位置：若后台截图仍在途，回来后按此位置提交
    private boolean dragDropPending;              // 等后台底图，禁止旧的定时器抢先同步截屏
    private boolean dragPreCapture;               // 按下表头但尚未超过拖动阈值时的预捕获标志
    private BufferedImage expansionFrame;         // 缩窗前后共用的终点画面（仅在 EDT 交接期间有效）
    private Rectangle expansionBounds;
    private Area cachedOutside;                   // 缓存 body 之外的反向遮罩，避免拖动每帧重做 Area.subtract
    private int outsideW = -1;
    private int outsideH = -1;
    private double outsideScale = -1;
    private int outsideArc = Integer.MIN_VALUE;
    private volatile Supplier<Rectangle> ballSpotSupplier;  // 实时取球窗位置（球移动后仍保持同步）
    private volatile boolean closing;              // 已经 closeWindow()、正在隐藏：排队中的重绘全部作废（worker 线程也读）
    private boolean fastShow;                      // 快显快隐可用：窗口常驻（透明 + 挪出屏），显示/隐藏只改这两样
    private boolean opaqueWindow;                  // 不透明窗口（带输入框的对话框）：输入法合成串只在这种窗口上能正常内联画出来
    private volatile boolean shown;                // 逻辑上窗口正显示着 —— 快隐之后 frame.isVisible() 仍然是 true，别拿它判断
    private BufferedImage frameCache;              // 形变期：这一帧整窗画面的缓存（同一帧被画两遍时，第二遍只贴图）
    private long frameCacheKey = Long.MIN_VALUE;   // frameCache 对应哪一帧（见 morphKey）
    private int cacheW;                            // 这一帧实际用到的缓存矩形（缓冲本身可能比它大：按用得上的大小复用）
    private int cacheH;
    private BufferedImage plateHi;                // plate 放大到设备像素的副本（1:1 贴，省掉每帧 4 倍插值）
    private BufferedImage plateHiSrc;             // plateHi 是从哪一张 plate 放大的（换了就重做）
    private float plateHiVeil = -1f;              // plateHi 里烘的是哪个 veilAlpha（变了就重做）
    private double plateHiScale;
    private Rectangle plateArea;                  // 这张缓存图对应屏幕上的哪一块（逻辑坐标）
    private long morphBackdropEpoch;              // EDT 独占，取消/关闭后旧捕获不能发布或唤醒调用者
    private boolean morphBackdropReserved;        // 从开始准备到打开（含已 ready、仍按住球的间隙）保护底图
    private BufferedImage shadowImg;              // 预先模糊好的投影贴图
    private int shadowW = -1;                     // 投影贴图是按多大的窗口算的
    private int shadowH = -1;
    private int shadowArc = Integer.MIN_VALUE;    // 投影贴图是按哪个圆角算的（bodyShape 还要读 arcOverride）
    private double shadowScale;
    private int contentW = -1;                    // 内容图是按多大的窗口（设备像素）画的
    private int contentH = -1;
    private int contentLogicalW = -1;             // 内容图对应的逻辑窗口宽高（形变缩放内容用）
    private int contentLogicalH = -1;
    private long contentKey = Long.MIN_VALUE;     // 内容图是按哪份数据画的（见 contentStamp()）
    private BufferedImage glassLayer;             // 玻璃层缓存（plate + 白底 + 高光，已用 body 遮罩裁过四角）
    private int layerW = -1;                      // 这张层是按多大的窗口（设备像素）算的
    private int layerH = -1;
    private BufferedImage layerPlate;             // 这张层用的是哪张 plate（换过背景就得重算）
    private int layerOx;                          // 画这张层时 plate 相对窗口的偏移
    private int layerOy;
    private float layerVeil = -1f;                // 画这张层时的白底 alpha
    private double layerScale;
    private boolean layerRebuilt;                 // 自测：这一帧有没有真重算玻璃层
    private float veilAlpha = GlassKit.VEIL_MIN;  // A1：白色玻璃底的 alpha（按背景亮度自适应）
    private Timer refreshTimer;                   // 一次性节流定时器
    private Thread liveWorker;                    // 静止态实时刷新底图：截屏 + 补洞在 worker，贴图与重画在 EDT
    private volatile boolean liveStop;            // worker 的退出标志
    private volatile long liveEpoch;              // 每次暂停/恢复都 +1：跨过一次暂停的刷新结果整份作废
    private volatile int liveDelay = LIVE_MS;     // 当前实时刷新间隔（按上一次耗时自适应，见 nextLiveDelay）
    private int liveCycles;                       // 自测：实时刷新次数
    private long liveCostSumMs;                   // 自测：实时刷新累计耗时
    private long liveCostMaxMs;                   // 自测：单次实时刷新最长耗时
    private volatile boolean liveHold;            // 形变期间暂停实时刷新（另一个窗口正在跑形变：别在形变中途截屏卡一帧）
    private int liveFail;                         // 连续截屏失败次数（偶发一次不算降级）
    private volatile Rectangle ballSpot;           // 球窗在屏幕上的位置（逻辑坐标）；底图里这一块要擦掉（见 eraseBall）
    private long lastPaintNanos;                  // 自测：本窗口累计绘制耗时（DEBUG 才记）
    private int paintCount;                       // 自测：累计绘制次数（DEBUG 才记）
    private long maxPaintNanos;                   // 自测：单次绘制最长耗时（DEBUG 才记）
    private volatile boolean dragging;            // 拖动期间不重截（松手再截，拖动过程不闪）
    volatile boolean animating;                   // 展开/收束形变期间：不重截背景、阴影走解析版、内容按 contentAlpha 淡入
    int arcOverride = -1;                         // 形变期临时指定的本体圆角半径（<0 = 沿用 bodyArc()）
    float contentAlpha = 1f;                      // 形变末段内容的淡入 alpha（1 = 全画，0 = 不画）
    private BufferedImage contentImg;             // 形变期用的内容图：paintBody 预渲染一次，淡入淡出帧只贴图
    private BufferedImage warmImg;                // 预热槽：空闲时按「下次展开的终点尺寸」画好的内容图
    private int warmW = -1;
    private int warmH = -1;
    private int warmLogicalW = -1;
    private int warmLogicalH = -1;
    private long warmKey = Long.MIN_VALUE;
    private Rectangle morphRect;                  // A2：形变期本帧的矩形（窗口坐标）；null = 窗口就是本体
    private float morphShadowAlpha = 1f;          // 与悬浮球重合时只保留球自己的投影

    GlassWindow() {
        setLayout(null);                                 // 子组件用绝对坐标（都落在 8px 栅格上）
        setOpaque(false);
        setDoubleBuffered(false);                        // 见下方 paintChildren 的说明
        frame.setUndecorated(true);                      // 不要系统标题栏
        frame.setAlwaysOnTop(true);                      // 压住全屏应用也要在最上层
        frame.setBackground(new Color(0, 0, 0, 0));      // 每像素半透明：圆角外和四角是透明的
        frame.setContentPane(this);
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);  // 关窗统一走「退出并存盘」

        // A1：窗口打开时重算一次背景（显示前已经截好，这里通常会被去重跳过）
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowOpened(WindowEvent e) {
                if (shown) {
                    refreshPlate();
                }
            }
        });

        // A1：移动 / 尺寸变化时重算背景（150ms 节流，不每帧截）
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentMoved(ComponentEvent e) {
                schedulePlateRefresh();
            }

            @Override
            public void componentResized(ComponentEvent e) {
                schedulePlateRefresh();
            }
        });
    }

    // ---------- 子类要实现 / 可覆盖的 ----------

    /** 玻璃本体的形状（窗口坐标；四周已留出 12px 投影边距）。 */
    protected Shape bodyShape() {
        if (animating && morphRect != null) {
            // A2：窗口固定成起点和终点的并集，本体在窗口里移动 —— 先按本帧矩形算形状，再平移到位
            return AffineTransform.getTranslateInstance(morphRect.x, morphRect.y)
                    .createTransformedShape(bodyShape(morphRect.width, morphRect.height));
        }
        return bodyShape(paintW(), paintH());
    }

    /**
     * 这次重绘该按多宽的窗口画。
     *
     * <p>形变期（A2）窗口固定成「起点 ∪ 终点」，本体在窗口里移动 —— 这里必须返回<b>窗口</b>的尺寸：
     * 整帧缓存、Clear 清屏、贴回窗口都按它算，返回本体的尺寸会让本体永远被画在窗口左上角，
     * 而本体挪走以后旧位置没人清，窗口上会留一串残影（2026-12-08 用户录屏里那块发暗的矩形就是它）。
     * 本体自己的尺寸走 {@link #bodyRectW()} / {@link #bodyRectH()}。
     */
    private int paintW() {
        return animating ? frame.getWidth() : getWidth();
    }

    private int paintH() {
        return animating ? frame.getHeight() : getHeight();
    }

    /** 本体这一帧所在矩形的宽 / 高（窗口坐标，含四周 12px 投影边距）。形变期就是 morphRect。 */
    private int bodyRectW() {
        return animating && morphRect != null ? morphRect.width : paintW();
    }

    private int bodyRectH() {
        return animating && morphRect != null ? morphRect.height : paintH();
    }

    /**
     * A2：形变期本帧的矩形（窗口坐标，含四周 12px 投影边距）。
     *
     * <p>窗口尺寸固定为「起点 ∪ 终点」，每帧只改这个矩形和圆角、本体在窗口里移动；
     * 这样系统不用每帧改窗口尺寸，也就没有「setBounds 里同步重绘一次 + 之后再排队一次」的双份绘制。
     * 代价：窗口比本体大，透明的那一圈照样接收鼠标（只有形变的 0.2 秒），末帧把窗口收成终点矩形后消失。
     */
    void setMorphRect(Rectangle r, float shadowAlpha) {
        morphRect = r;
        morphShadowAlpha = shadowAlpha;
    }

    /**
     * 指定窗口尺寸下的本体形状（窗口还没变成这个尺寸时也能算：展开动画预判投影用）。
     * B6：矩形与圆角半径都按设备像素对齐，125% / 150% 缩放下圆角不出台阶。
     * 形变期圆角走 arcOverride（<0 = 沿用子类自己的 bodyArc()），并夹到本体短边的一半：
     * 遮罩、描边、阴影、玻璃层全都用这同一个 body，所以圆角一变它们自动跟着变。
     */
    Shape bodyShape(int w, int h) {
        double s = GlassKit.scaleOf(this);
        float bw = GlassKit.snap(w - 2f * inset(), s);
        float bh = GlassKit.snap(h - 2f * inset(), s);
        return GlassKit.round(GlassKit.snap(inset(), s), GlassKit.snap(inset(), s), bw, bh, arcOf(w, h));
    }

    /**
     * 本体四周留的投影边距。默认 {@link GlassKit#SHADOW}；
     * 不透明窗口（带输入框的对话框）没有投影可画，本体就是整个窗口，留 0。
     */
    protected int inset() {
        return GlassKit.SHADOW;
    }

    /** 指定窗口尺寸下的圆角半径（bodyShape(int,int) 和形变期解析投影共用同一条算式）。 */
    private float arcOf(int w, int h) {
        double s = GlassKit.scaleOf(this);
        float bw = GlassKit.snap(w - 2f * inset(), s);
        float bh = GlassKit.snap(h - 2f * inset(), s);
        float maxArc = Math.min(bw, bh) / 2f;
        int want = arcOverride >= 0 ? arcOverride : bodyArc();
        return Math.max(0f, Math.min(maxArc, GlassKit.snap(want, s)));
    }

    /**
     * 描边形状：就是本体边界（不再内缩 0.5px）。
     * 2px 的线骑在边界上：内侧那 1px 正好盖住本体自己的抗锯齿边缘，外侧那 1px 由线自己的抗锯齿收尾，
     * 描边外侧就不会再露出一圈锯齿。
     */
    protected Shape strokeShape() {
        return bodyShape();
    }

    /** 本体圆角：列表窗口 20；悬浮球用直径 → 正圆。 */
    protected int bodyArc() {
        return GlassKit.RADIUS_LIST;
    }

    /**
     * 玻璃底色的下限：A1 白色 0.10~0.18；菜单/提示条叠 0.55。
     * 真正的 alpha = max(这里的值, 按背景亮度自适应出来的值)，见 veilColor()。
     */
    protected Color tint() {
        return GlassKit.W12;
    }

    /** A1：白色玻璃底。深色桌面上按背景亮度抬高 alpha，保证 A3 的近黑正文看得清。 */
    private Color veilColor() {
        return veilColor(tint().getAlpha(), veilAlpha);
    }

    private static Color veilColor(int tintAlpha, float veil) {
        return new Color(255, 255, 255, Math.max(tintAlpha, Math.round(veil * 255)));
    }

    /** 在玻璃底之上画自己的内容（此时已经 clip 在本体形状里）。 */
    protected abstract void paintBody(Graphics2D g2);

    /** 本体宽度（本体矩形宽减去两侧投影边距）。 */
    protected int bodyW() {
        return bodyRectW() - 2 * inset();
    }

    protected int bodyH() {
        return bodyRectH() - 2 * inset();
    }

    // ---------- 绘制链 ----------

    @Override
    protected void paintComponent(Graphics g) {
        if (closing) {                                 // 窗口正在收起：排队中的重绘直接跳过
            return;
        }
        if (expansionFrame != null) {
            paintExpansionFrame(g);
            return;
        }
        long t0 = GlassKit.DEBUG ? System.nanoTime() : 0L;
        long tShadow = 0L;                             // 自测：形变期分项计时（DEBUG 才记）
        long tGlass = 0L;
        long tContent = 0L;
        // 形变期：整窗画面先渲染进离屏的 frameCache，再整窗贴到窗口上。
        // 为什么不能直接画在窗口上：实测窗口表面每像素约 26ns（Clear 填 690x450 要 6~9ms，
        // 1:1 贴一张 690x450 的图要 8ms），直接画等于把 plate / 底色 / 高光 / 内容四趟全走一遍慢路径；
        // 离屏渲染同样的四趟只要 1~4ms，贴一次 8ms。
        // 重复重绘可以复用合成后的像素，但每个 Graphics 都必须单独贴图。
        BufferedImage cache = null;
        // 形变帧的判定不能只看 arcOverride：收束的头一帧圆角是「沿用 bodyArc()」（arcOverride = -1），
        // 但它同样是形变帧 —— 走静态链会把底图铺满整个并集窗口，底图里那颗已经藏起来的球就会在
        // 球的位置露出一团模糊的白环（2026-12-08 自测截图里收束第一帧右边那个圈就是它）。
        boolean morphFrame = animating && (arcOverride >= 0 || morphRect != null);
        // 拖动及松手后的终点使用同一整帧路径，避免静态重画再改变文字和背景像素。
        boolean dragFrame = !morphFrame && (dragging || frame.getBounds().equals(dragEnd));
        if (morphFrame || dragFrame) {
            int cw = deviceExtent(paintW(), GlassKit.scaleOf(this));
            int ch = deviceExtent(paintH(), GlassKit.scaleOf(this));
            long key = morphFrame ? morphKey() : dragKey();
            if (frameCache != null && frameCacheKey == key && cacheW == cw && cacheH == ch) {
                blitCache(g, cw, ch);
                notePaint(System.nanoTime() - t0, "缓存命中，1:1 贴回");
                return;
            }
            // 缓冲按「用得上的大小」复用：窗口先长大再回落，每帧新开一张 800KB 的图既费分配又会顶出一次
            // 年轻代回收（实测有一次阴影从 3.6ms 跳到 11.4ms）。够大就接着用，只记下这一帧实际用到的矩形。
            if (frameCache == null || frameCache.getWidth() < cw || frameCache.getHeight() < ch) {
                frameCache = new BufferedImage(cw, ch, BufferedImage.TYPE_INT_ARGB_PRE);
            }
            cache = frameCache;
            cacheW = cw;
            cacheH = ch;
        } else if (frameCache != null) {
            frameCache = null;                         // 形变结束：这张缓存没用了
            frameCacheKey = Long.MIN_VALUE;
            cacheW = cacheH = 0;
        }
        Graphics2D g2 = (Graphics2D) (cache != null ? cache.createGraphics() : g.create());
        try {
            GlassKit.hints(g2);                       // A2：抗锯齿全开
            if (cache != null) {
                // 缓冲可能比这一帧大（复用上一张）：先按设备像素夹住这一帧用到的矩形并清空，
                // 再带上和窗口 Graphics 一样的 1.25/1.5 倍缩放。
                g2.setClip(0, 0, cacheW, cacheH);
                g2.setComposite(AlphaComposite.Clear);
                g2.fillRect(0, 0, cacheW, cacheH);
                g2.setComposite(AlphaComposite.SrcOver);
                g2.scale(GlassKit.scaleOf(this), GlassKit.scaleOf(this));
            } else {
                // 每像素半透明窗口局部重绘时不会自动清屏：先清掉当前 clip 内的旧像素，
                // 避免阴影、hover 叠层、抗锯齿边或拖动重绘叠加变脏。
                g2.setComposite(AlphaComposite.Clear);
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.setComposite(AlphaComposite.SrcOver);
            }
            Shape body = bodyShape();
            paintShadow(g2, body);                    // 投影画在本体外面
            if (GlassKit.DEBUG) {
                tShadow = System.nanoTime();
            }

            // ---- 玻璃本体：平时离屏合成一次，用 body 自己当遮罩做一次抗锯齿裁剪 ----
            // Java2D 的 clip 是像素级二值判定、不做抗锯齿，直接 clip(body) 圆角边缘就是锯齿；
            // 而描边是抗锯齿的，于是描边外侧会露出一圈锯齿。
            // 所以这里把 plate + 底色 + 高光先画满一张离屏图，最后用 DstIn 让 body 一次性裁掉四角，
            // 边缘只剩一条抗锯齿边。
            // 离屏图按<b>设备像素</b>开：窗口的 Graphics 自带 1.25/1.5 倍缩放，逻辑分辨率的图层
            // 贴回去会被二次重采样，圆角边缘又糊掉一圈。
            // 形变期例外：每帧尺寸都在变，开离屏图要多跑两趟全屏，改成直接画（见 paintMorphGlass）。
            if (animating) {
                paintMorphGlass(g2, body);            // 形变期：直接画，不开离屏图（见方法上的说明）
            } else {
                double s = GlassKit.scaleOf(this);
                int dw = Math.max(1, (int) Math.ceil(getWidth() * s));
                int dh = Math.max(1, (int) Math.ceil(getHeight() * s));
                BufferedImage layer = glassLayer(body, dw, dh, s);
                drawDeviceImage(g2, layer, 0, 0, dw, dh, false);
            }
            if (GlassKit.DEBUG) {
                tGlass = System.nanoTime();
            }

            // 子类内容都在本体内部，圆角处不会露出锯齿，这里 clip 到 body 即可。
            // 形变期默认不画内容（每帧只改窗口矩形与圆角），末段 contentAlpha > 0 时才淡入；
            // 淡入那几帧贴的是预渲染好的内容图（见 prepareContentFor），不每帧重画二十来次 drawString。
            // 列表窗口当前没有子组件，内容全在 paintBody 里，所以这样就够；
            // 若以后给列表窗口加了子组件：子组件不走 paintBody，得改成把「内容 + 子组件」整体画进一张
            // 离屏层再按 alpha 贴回来，否则子组件会跟着玻璃层一起不淡入。
            float alpha = animating ? contentAlpha : 1f;
            if (animating) {
                if (alpha > 0f) {
                    paintMorphContent(g2, body, alpha);   // 形变期：贴预渲染好的内容图（见方法上的说明）
                }
            } else if (dragFrame) {
                paintDragContent(g2, body);               // 拖动期：贴预热槽里的内容图，不重画二十来次 drawString
            } else {
                recycleContent();                          // 形变结束：内容图挪进预热槽（下次点开直接用）
                if (alpha > 0f) {
                    Shape old = g2.getClip();
                    g2.clip(body);
                    Composite oldComp = g2.getComposite();
                    if (alpha < 1f) {
                        g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha));
                    }
                    paintBody(g2);
                    g2.setComposite(oldComp);
                    g2.setClip(old);
                }
            }
            if (GlassKit.DEBUG) {
                tContent = System.nanoTime();
            }
            paintStroke(g2);                          // A2：描边（骑在本体边界上）
        } finally {
            g2.dispose();
        }
        if (cache != null) {
            frameCacheKey = dragFrame ? dragKey() : morphKey();  // glassLayer 已更新本帧实际使用的 veilAlpha
            blitCache(g, cacheW, cacheH);
        }
        if (GlassKit.DEBUG) {
            long cost = System.nanoTime() - t0;
            lastPaintNanos += cost;                      // 自测：这一帧真实花了多久
            paintCount++;
            maxPaintNanos = Math.max(maxPaintNanos, cost);
            if (layerRebuilt) {
                System.out.println(String.format("[todo.ui] %s layer rebuilt (%.2fms)",
                        getClass().getSimpleName(), cost / 1e6));
            }
            if (animating) {
                // 形变期每次绘制都报一次分项：投影 / 玻璃本体 / 内容 / 描边各花了多久
                System.out.println(String.format(
                        "[todo.ui] morph paint total=%.2fms shadow=%.2f glass=%.2f content=%.2f stroke=%.2f [morph=%s w=%d h=%d arc=%d alpha=%.2f bodyAt=(%d,%d) win=%dx%d]",
                        cost / 1e6, (tShadow - t0) / 1e6, (tGlass - tShadow) / 1e6,
                        (tContent - tGlass) / 1e6, (System.nanoTime() - tContent) / 1e6,
                        morphFrame, bodyRectW(), bodyRectH(), arcOverride, contentAlpha,
                        morphRect == null ? 0 : morphRect.x, morphRect == null ? 0 : morphRect.y,
                        paintW(), paintH()));
            } else if (dragFrame) {
                System.out.println(String.format(
                        "[todo.ui] drag paint total=%.2fms shadow=%.2f glass=%.2f content=%.2f [win=%dx%d at=(%d,%d) veil=%.3f]",
                        cost / 1e6, (tShadow - t0) / 1e6, (tGlass - tShadow) / 1e6, (tContent - tGlass) / 1e6,
                        getWidth(), getHeight(), frame.getX(), frame.getY(), veilAlpha));
            }
        }
    }

    /** 自测：本窗口自上次读走以来的绘制耗时（纳秒）。动画里每帧读一次。 */
    long takePaintNanos() {
        long n = lastPaintNanos;
        lastPaintNanos = 0;
        return n;
    }

    /**
     * 形变期「这一帧画面的指纹」：本体矩形（位置 + 大小）、圆角、内容和阴影透明度、窗口位置、底图与白底透明度。
     * 两次绘制只要指纹一样，画出来就一模一样 —— 第二遍直接贴第一遍缓存的图（见 paintComponent 开头）。
     * A2 下缓存覆盖整个窗口，所以本体在窗口里的位置也必须进指纹。
     */
    private long morphKey() {
        long k = 31L * bodyRectW() + bodyRectH();
        k = k * 31 + (morphRect == null ? 0 : morphRect.x);
        k = k * 31 + (morphRect == null ? 0 : morphRect.y);
        k = k * 31 + arcOverride;
        k = k * 31 + Math.round(contentAlpha * 1000f);
        k = k * 31 + Float.floatToIntBits(morphShadowAlpha);
        k = k * 31 + frame.getX();
        k = k * 31 + frame.getY();
        k = k * 31 + (plate == null ? 0 : System.identityHashCode(plate));
        k = k * 31 + Math.round(veilAlpha * 1000f);
        return k;
    }

    /**
     * 拖动期「这一帧画面的指纹」：窗口位置 + 底图 + 白底 alpha + 圆角 + 内容戳。
     *
     * <p>同位置、同内容的重复重绘可以直接贴整帧缓存。内容戳和预热槽里的内容图也进指纹：
     * 拖动途中数据变了 / 预热槽换了一张，这一帧就不能再当旧的那一帧用。
     */
    private long dragKey() {
        long k = ((long) frame.getX() << 32) | (frame.getY() & 0xffff_ffffL);
        k = k * 31 + getWidth();
        k = k * 31 + getHeight();
        k = k * 31 + (dragBackdrop == null ? 0 : System.identityHashCode(dragBackdrop));
        k = k * 31 + (plate == null ? 0 : System.identityHashCode(plate));
        k = k * 31 + Double.doubleToLongBits(GlassKit.scaleOf(this));
        k = k * 31 + Math.round(veilAlpha * 1000f);
        k = k * 31 + arcOverride;
        k = k * 31 + contentStamp();
        k = k * 31 + (warmImg == null ? 0 : System.identityHashCode(warmImg));
        return k;
    }

    /** 自测：记一次绘制耗时（没重画、只是把缓存贴回窗口的那一遍走这里）。 */
    private void notePaint(long cost, String how) {
        if (!GlassKit.DEBUG) {
            return;
        }
        lastPaintNanos += cost;
        paintCount++;
        maxPaintNanos = Math.max(maxPaintNanos, cost);
        System.out.println(String.format("[todo.ui] morph paint total=%.2fms (%s)", cost / 1e6, how));
    }
    /** 自测：自上次读走以来画了几次 / 单次最长多久（纳秒）。形变期用来看「一帧被画了几遍」。 */
    int takePaintCount() {
        int n = paintCount;
        paintCount = 0;
        return n;
    }

    long takeMaxPaintNanos() {
        long n = maxPaintNanos;
        maxPaintNanos = 0;
        return n;
    }

    /**
     * 自己按 z 序逐个画子组件，不用 JComponent.paintChildren。
     *
     * <p>为什么不用父类的：父类 paintChildren 里有两条「省事」的捷径——paintingChild
     * （只画 paintingChild 及其后面的兄弟）和 checkSiblings（被更靠前的兄弟挡住就不画）。
     * 实测在本项目里，光标闪烁触发第一次脏区重绘之后，父类会把整窗重绘里的按钮整批跳过，
     * 按钮被面板自己的背景盖掉且不再补画（hover 时才因为自身脏区重绘而现形）。
     * 这里改成「只要子组件可见就画」，clip 交由子组件自己的绘制链处理。
     *
     * <p>为什么全部关掉双缓冲（setDoubleBuffered(false)）：JComponent.paint 在
     * 「双缓冲开着 + RepaintManager 正在画」时会走 RepaintManager.paint 的离屏缓冲路径，
     * 子组件先画进离屏图再贴回窗口；窗口是每像素半透明的，这条路径会把子组件的绘制丢掉。
     * 关掉之后子组件直接画到窗口上。
     */
    @Override
    protected void paintChildren(Graphics g) {
        Shape clip = g.getClip();
        for (int i = 0; i < getComponentCount(); i++) {
            Component c = getComponent(i);
            if (!c.isVisible()) {
                continue;
            }
            Rectangle b = c.getBounds();
            if (clip != null && !clip.intersects(b.x, b.y, b.width, b.height)) {
                continue;                               // 脏区没碰到这个子组件：跳过
            }
            Graphics cg = g.create(b.x, b.y, b.width, b.height);   // 只会与父 clip 求交，不会放大
            try {
                c.paint(cg);
            } finally {
                cg.dispose();
            }
        }
    }

    /** A2：静态投影按尺寸缓存；形变期按本帧轮廓绘制，不拉伸贴图，也不重跑高斯。 */
    private void paintShadow(Graphics2D g2, Shape body) {
        if (opaqueWindow) {
            return;                                   // 不透明窗口：窗外没有透明边距可画投影，画了只会变成一圈脏边
        }
        int w = paintW();
        int h = paintH();
        if (w < 2 * GlassKit.SHADOW || h < 2 * GlassKit.SHADOW) {
            return;
        }
        if (animating) {
            paintMorphShadow(g2, body, arcOf(bodyRectW(), bodyRectH()), morphShadowAlpha);
            return;
        }
        buildShadow(w, h);
        if (shadowImg != null) {
            drawDeviceImage(g2, shadowImg, 0, 0, shadowImg.getWidth(), shadowImg.getHeight(), false);
        }
    }

    /**
     * 形变期按当前圆角填充连续的阴影环。每层使用偶奇规则挖掉本体，
     * 不拼接直边和圆弧，不会断角，也不会让阴影透过玻璃本体。
     * 只填充窄环，不做 Area 布尔运算或每帧高斯模糊。
     */
    static void paintMorphShadow(Graphics2D g2, Shape body, float radius, float opacity) {
        Rectangle2D bounds = body.getBounds2D();
        if (opacity <= 0f || bounds.isEmpty()) {
            return;
        }
        Path2D.Double ring = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        RoundRectangle2D.Double outer = new RoundRectangle2D.Double();
        for (int i = MORPH_SHADOW_ALPHA.length - 1; i >= 0; i--) {
            int alpha = Math.round(MORPH_SHADOW_ALPHA[i] * opacity);
            if (alpha == 0) {
                continue;
            }
            double grow = GlassKit.SHADOW * (i + 1.0) / MORPH_SHADOW_ALPHA.length;
            double diameter = 2 * (radius + grow);
            outer.setRoundRect(bounds.getX() - grow, bounds.getY() - grow,
                    bounds.getWidth() + 2 * grow, bounds.getHeight() + 2 * grow, diameter, diameter);
            ring.reset();
            ring.append(outer, false);
            ring.append(body, false);
            g2.setColor(new Color(0, 0, 0, alpha));
            g2.fill(ring);
        }
    }

    /**
     * 形变期的玻璃本体：plate + 白底 + 高光直接画在窗口上，三步都夹在 clip(body) 里。
     *
     * <p>为什么不开离屏图：形变期每帧尺寸都在变，开离屏图等于每帧「分配一张全窗口缓冲 + 画满 +
     * 用反向 Area 清四角 + 再 1:1 贴回」四趟全屏。实测窗口最大的那几帧，一次绘制 9~16ms；
     * 直接画只剩三趟填充，省掉缓冲分配、遮罩和贴回。
     *
     * <p>代价：clip 的边缘是二值的，离屏遮罩那条抗锯齿边没有了。形变只有 0.2 秒，
     * 而且 2px 描边正好骑在本体边界上，会把这一圈盖住。
     */
    private void paintMorphGlass(Graphics2D g2, Shape body) {
        layerRebuilt = false;
        int ox = plateArea == null ? 0 : plateArea.x - frame.getX();
        int oy = plateArea == null ? 0 : plateArea.y - frame.getY();
        Shape old = g2.getClip();
        g2.clip(body);
        paintPlate(g2, body, ox, oy, plate, plateArea, true);
        paintHighlight(g2, body);                         // A2：顶部高光
        g2.setClip(old);
    }

    /**
     * 形变开始前调用：把 paintBody 按终点尺寸先画进一张离屏图，淡入 / 淡出那几帧只按 alpha 贴。
     *
     * <p>为什么：内容里有二十来次 drawString 加若干圆角矩形，形变末段每帧重画一遍要 3~5ms，
     * 而那几帧恰好是窗口最大、玻璃层也最贵的时候。预渲染一次，后面每帧只剩一次 drawImage。
     *
     * <p>内容布局只跟常量有关（TodoListWindow 的 BODY_W / contentTop() / visibleRows()），
     * 不读窗口当前宽高，所以窗口还摆在起点尺寸时就能按终点尺寸画好。
     *
     * <p>2026-12-08 23:14 用户报「点小球要卡一下然后才响应展开」：这张图改成有预热槽
     * （{@link #warmContentFor}）—— 尺寸和数据戳都对得上就直接拿，不在这里现画。
     */
    void prepareContentFor(Rectangle future) {
        double s = GlassKit.scaleOf(this);
        int dw = Math.max(1, (int) Math.ceil(future.width * s));
        int dh = Math.max(1, (int) Math.ceil(future.height * s));
        long stamp = contentStamp();
        if (warmImg != null && warmW == dw && warmH == dh && warmKey == stamp) {
            contentImg = warmImg;                            // 预热好的那张直接用
            warmImg = null;
            contentW = dw;
            contentH = dh;
            contentLogicalW = warmLogicalW > 0 ? warmLogicalW : future.width;
            contentLogicalH = warmLogicalH > 0 ? warmLogicalH : future.height;
            contentKey = stamp;
            return;
        }
        contentImg = renderContent(dw, dh, s);
        contentW = dw;
        contentH = dh;
        contentLogicalW = future.width;
        contentLogicalH = future.height;
        contentKey = stamp;
    }

    /**
     * 空闲时把形变要用的内容图先画好（尺寸 + 数据戳都对得上才重画，否则白干）。
     * 由 TodoUi 在启动后、每次形变结束后、每次数据变更后调用。
     */
    void warmContentFor(Rectangle future) {
        double s = GlassKit.scaleOf(this);
        int dw = Math.max(1, (int) Math.ceil(future.width * s));
        int dh = Math.max(1, (int) Math.ceil(future.height * s));
        long stamp = contentStamp();
        if (warmImg != null && warmW == dw && warmH == dh && warmKey == stamp) {
            return;
        }
        warmImg = renderContent(dw, dh, s);
        warmW = dw;
        warmH = dh;
        warmLogicalW = future.width;
        warmLogicalH = future.height;
        warmKey = stamp;
    }

    /** 真把 paintBody 按设备像素画进一张离屏图。 */
    private BufferedImage renderContent(int dw, int dh, double s) {
        BufferedImage img = new BufferedImage(dw, dh, BufferedImage.TYPE_INT_ARGB);
        Graphics2D cg = img.createGraphics();
        try {
            GlassKit.hints(cg);
            cg.scale(s, s);
            paintBody(cg);
        } finally {
            cg.dispose();
        }
        return img;
    }

    /** 形变结束：内容图不扔，挪进预热槽（下次点开直接用）；数据变了 contentStamp 会让它作废。 */
    private void recycleContent() {
        if (contentImg != null) {
            warmImg = contentImg;
            warmW = contentW;
            warmH = contentH;
            warmLogicalW = contentLogicalW;
            warmLogicalH = contentLogicalH;
            warmKey = contentKey;
        }
        contentImg = null;
        contentW = -1;
        contentH = -1;
        contentLogicalW = -1;
        contentLogicalH = -1;
        contentKey = Long.MIN_VALUE;
    }

    /** 内容图是按哪份数据画的：子类给一个戳，数据变了戳就变；默认不区分。 */
    protected long contentStamp() {
        return 0L;
    }

    /**
     * 形变期的内容：随当前本体尺寸等比平滑缩放 + alpha 淡入淡出，夹在 clip(body) 里。
     * 当本体接近终点尺寸时退回设备像素 1:1 贴图，落地零跳变。
     */
    private void paintMorphContent(Graphics2D g2, Shape body, float alpha) {
        Shape old = g2.getClip();
        g2.clip(body);
        Composite oldComp = g2.getComposite();
        AffineTransform saved = g2.getTransform();
        g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER,
                Math.max(0f, Math.min(1f, alpha))));
        if (contentImg != null) {
            double s = GlassKit.scaleOf(this);
            int curW = bodyRectW();
            int curH = bodyRectH();
            int ox = morphRect == null ? 0 : morphRect.x;
            int oy = morphRect == null ? 0 : morphRect.y;
            if (morphRect == null || contentLogicalW <= 2 * inset() || contentLogicalH <= 2 * inset()
                    || (Math.abs(curW - contentLogicalW) <= 1 && Math.abs(curH - contentLogicalH) <= 1)) {
                g2.setTransform(new AffineTransform());       // 终点 1:1 设备像素，零重采样
                g2.drawImage(contentImg, (int) Math.round(ox * s), (int) Math.round(oy * s), null);
            } else {
                int pad = inset();
                double bw = Math.max(1.0, curW - 2.0 * pad);
                double bh = Math.max(1.0, curH - 2.0 * pad);
                double tbw = Math.max(1.0, contentLogicalW - 2.0 * pad);
                double tbh = Math.max(1.0, contentLogicalH - 2.0 * pad);
                double sc = Math.max(0.18, Math.min(1.08, Math.min(bw / tbw, bh / tbh)));
                double dstW = tbw * sc;
                double dstH = tbh * sc;
                double dstX = ox + pad + (bw - dstW) * 0.5;
                double dstY = oy + pad + (bh - dstH) * 0.5;
                int sx0 = Math.max(0, (int) Math.round(pad * s));
                int sy0 = Math.max(0, (int) Math.round(pad * s));
                int sx1 = Math.min(contentImg.getWidth(), (int) Math.round((contentLogicalW - pad) * s));
                int sy1 = Math.min(contentImg.getHeight(), (int) Math.round((contentLogicalH - pad) * s));
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g2.drawImage(contentImg,
                        (int) Math.round(dstX), (int) Math.round(dstY),
                        (int) Math.round(dstX + dstW), (int) Math.round(dstY + dstH),
                        sx0, sy0, sx1, sy1, null);
            }
        } else {
            paintBody(g2);                                // 兜底：没预渲染就现画（慢，但不会缺内容）
        }
        g2.setTransform(saved);
        g2.setComposite(oldComp);
        g2.setClip(old);
    }

    /**
     * 拖动期的内容：贴预热槽里那张预渲染好的内容图（设备像素 1:1），不重画二十来次 drawString。
     *
     * <p>内容图就是上一帧 {@link #recycleContent()} 挪进预热槽的那张（窗口尺寸没变、数据戳没变时直接能用）；
     * 尺寸或数据对不上就退回现画 —— 慢，但内容不会缺。
     */
    private void paintDragContent(Graphics2D g2, Shape body) {
        double s = GlassKit.scaleOf(this);
        int dw = Math.max(1, (int) Math.ceil(getWidth() * s));
        int dh = Math.max(1, (int) Math.ceil(getHeight() * s));
        BufferedImage img = (warmImg != null && warmW == dw && warmH == dh && warmKey == contentStamp())
                ? warmImg : null;
        Shape old = g2.getClip();
        g2.clip(body);
        AffineTransform saved = g2.getTransform();
        if (img != null) {
            g2.setTransform(new AffineTransform());       // 设备像素 1:1，不二次重采样（内容图按整窗开，落在 0,0）
            g2.drawImage(img, 0, 0, null);
        } else {
            paintBody(g2);                                // 兜底：没预渲染就现画
        }
        g2.setTransform(saved);
        g2.setClip(old);
    }

    private static int deviceExtent(int size, double scale) {
        return Math.max(1, (int) Math.ceil(size * scale));
    }

    /** 按设备像素 1:1 贴图，只移除缩放，保留目标组件的设备原点与实际脏区。 */
    static void drawDeviceImage(Graphics g, BufferedImage image, int x, int y, int w, int h, boolean replace) {
        Graphics2D bg = (Graphics2D) g.create();
        try {
            AffineTransform tx = bg.getTransform();
            bg.setTransform(AffineTransform.getTranslateInstance(
                    Math.round(tx.getTranslateX()), Math.round(tx.getTranslateY())));
            if (replace) {
                bg.setComposite(AlphaComposite.Src);
            }
            bg.drawImage(image, x, y, x + w, y + h, 0, 0, w, h, null);
        } finally {
            bg.dispose();
        }
    }

    private void blitCache(Graphics g, int w, int h) {
        drawDeviceImage(g, frameCache, 0, 0, w, h, true);
    }

    /**
     * 启动时把形变期要跑的那几条绘制通路离屏预热一遍（只画进一张离屏图，不碰窗口）。
     *
     * <p>为什么：形变期每帧的「Clear 填充 + 解析投影 + plate 贴图 + 内容图贴图 + 描边 + 整窗贴回」
     * 在第一次展开之前一次都没跑过，全是解释执行。实测头几帧的分项耗时是稳定后的 2~3 倍
     * （投影 10.5ms vs 3.6ms）。预热 30 遍只要几十毫秒，展开那 0.24 秒就不用替 JIT 买单。
     *
     * <p>做法和真帧完全一样（同一个方法、同一批形状、同一张缓冲类型），只是把窗口 Graphics
     * 换成离屏 Graphics；跑完把临时改动的字段（animating / arcOverride / contentAlpha / morphRect /
     * plateHi / plateArea / contentImg）全部还原。
     */
    void prewarmMorph(int w, int h) {
        double s = GlassKit.scaleOf(this);
        int cw = Math.max(1, (int) Math.round(w * s));
        int ch = Math.max(1, (int) Math.round(h * s));
        BufferedImage scratch = new BufferedImage(cw, ch, BufferedImage.TYPE_INT_ARGB_PRE);
        BufferedImage target = new BufferedImage(cw, ch, BufferedImage.TYPE_INT_ARGB);
        BufferedImage fakePlate = new BufferedImage(cw, ch, BufferedImage.TYPE_INT_ARGB);
        BufferedImage fakeContent = new BufferedImage(
                Math.max(1, cw / 2), Math.max(1, ch / 2), BufferedImage.TYPE_INT_ARGB);
        boolean a = animating;
        boolean c = closing;
        int arc = arcOverride;
        float alpha = contentAlpha;
        Rectangle m = morphRect;
        BufferedImage hi = plateHi;
        BufferedImage src = plateHiSrc;
        double hiScale = plateHiScale;
        float hiVeil = plateHiVeil;
        BufferedImage previousPlate = plate;
        Rectangle area = plateArea;
        BufferedImage content = contentImg;
        int prevContentLW = contentLogicalW;
        int prevContentLH = contentLogicalH;
        try {
            animating = true;
            closing = false;
            plate = fakePlate;
            plateHi = fakePlate;
            plateHiSrc = fakePlate;
            plateHiVeil = veilAlpha;
            plateHiScale = s;
            plateArea = new Rectangle(0, 0, w, h);
            contentImg = fakeContent;
            contentLogicalW = w;
            contentLogicalH = h;
            for (int i = 0; i < MORPH_PREWARM_ROUNDS; i++) {
                // 尺寸和圆角按「圆 → 圆角矩形」扫一遍，和真实展开走的是同一段形状
                int bw = Math.max(40, w * (16 + i) / MORPH_PREWARM_ROUNDS);
                int bh = Math.max(40, h * (16 + i) / MORPH_PREWARM_ROUNDS);
                morphRect = new Rectangle(8, 8, bw, bh);
                arcOverride = Math.max(GlassKit.RADIUS_LIST,
                        Math.min(bw, bh) / 2 - i * 2);
                contentAlpha = (i % 5) / 4f;
                Graphics2D g2 = scratch.createGraphics();
                try {
                    GlassKit.hints(g2);
                    g2.setComposite(AlphaComposite.Clear);
                    g2.fillRect(0, 0, cw, ch);
                    g2.setComposite(AlphaComposite.SrcOver);
                    g2.scale(s, s);
                    Shape body = bodyShape();
                    paintMorphShadow(g2, body, arcOf(bw, bh), 1f);
                    paintMorphGlass(g2, body);
                    paintMorphContent(g2, body, contentAlpha);
                    paintStroke(g2);
                } finally {
                    g2.dispose();
                }
                Graphics2D bg = target.createGraphics();       // 整窗贴回那一趟也预热
                try {
                    bg.setComposite(AlphaComposite.Src);
                    bg.drawImage(scratch, 0, 0, cw, ch, 0, 0, cw, ch, null);
                } finally {
                    bg.dispose();
                }
            }
        } finally {
            animating = a;
            closing = c;
            arcOverride = arc;
            contentAlpha = alpha;
            morphRect = m;
            plate = previousPlate;
            plateHi = hi;
            plateHiSrc = src;
            plateHiVeil = hiVeil;
            plateHiScale = hiScale;
            plateArea = area;
            contentImg = content;
            contentLogicalW = prevContentLW;
            contentLogicalH = prevContentLH;
        }
    }

    /** 按指定窗口尺寸算一张投影贴图。缓存已经对上（尺寸 + 圆角）就直接复用，不重跑高斯。 */
    private void buildShadow(int w, int h) {
        double scale = GlassKit.scaleOf(this);
        if (shadowImg != null && shadowW == w && shadowH == h && shadowArc == arcOverride && shadowScale == scale) {
            return;                                        // 点开那一刻省掉 30~60ms 的高斯（2026-12-08 23:14 用户报「点小球要卡一下」）
        }
        if (GlassKit.DEBUG) {
            System.out.println("[todo.ui] buildShadow asked=" + w + "x" + h
                    + " actual=" + getWidth() + "x" + getHeight() + " cached=" + shadowW + "x" + shadowH);
        }
        shadowImg = GlassKit.shadow(bodyShape(w, h), w, h, scale);
        shadowW = w;
        shadowH = h;
        shadowArc = arcOverride;
        shadowScale = scale;
    }

    /**
     * 展开形变开始前调用：按最终窗口尺寸先把投影贴图算好。
     * 形变期投影走解析版、玻璃本体直接画（都不跑高斯），最后一帧直接用这张模糊投影，
     * 所以整个形变只在这里跑一次高斯。调用前 arcOverride 必须是终点形状（-1 = 沿用 bodyArc()）。
     */
    void prepareShadowFor(Rectangle future) {
        int w = future.width;
        int h = future.height;
        if (w >= 2 * GlassKit.SHADOW && h >= 2 * GlassKit.SHADOW) {
            buildShadow(w, h);
        }
    }

    /**
     * 玻璃层：plate + 白色底 + 顶部高光，最后用 body 自己当遮罩裁掉四角（C1：只缓存当前窗口大小这一张）。
     *
     * <p>缓存键 = 设备宽高 + 用的是哪张 plate + plate 相对窗口的偏移 + 白底 alpha。
     * 键没变就整张复用——鼠标悬停、勾选这些小重绘只换内容，玻璃本体一像素都不用重算。
     * 形变期每帧的尺寸、偏移、圆角都在变，所以每帧都会重算一次这张层；
     * 但底图（plate）不重抓，只是按 layerOx/layerOy 偏移贴同一张，所以形变期一次高斯模糊都不跑。
     */
    private BufferedImage glassLayer(Shape body, int dw, int dh, double s) {
        DragBackdrop drag = dragging || frame.getBounds().equals(dragEnd) ? dragBackdrop : null;
        BufferedImage activePlate = drag == null ? plate : drag.image();
        Rectangle activeArea = drag == null ? plateArea : drag.area();
        if (drag != null) {
            veilAlpha = GlassKit.veilForRegion(activePlate, activeArea, frame.getBounds());
        }
        int ox = activeArea == null ? 0 : activeArea.x - frame.getX();
        int oy = activeArea == null ? 0 : activeArea.y - frame.getY();
        boolean hit = glassLayer != null && layerW == dw && layerH == dh && layerPlate == activePlate
                && layerOx == ox && layerOy == oy && layerVeil == veilAlpha && layerScale == s;
        if (hit) {
            layerRebuilt = false;
            return glassLayer;
        }
        layerRebuilt = true;
        glassLayer = renderLayer(body, dw, dh, s, ox, oy, activePlate, activeArea, drag == null);
        layerW = dw;
        layerH = dh;
        layerPlate = activePlate;
        layerOx = ox;
        layerOy = oy;
        layerVeil = veilAlpha;
        layerScale = s;
        return glassLayer;
    }

    /** 真算一张玻璃层并写进缓存（尺寸不变时原地复用缓冲，减少拖动期 GC）。 */
    private BufferedImage renderLayer(Shape body, int dw, int dh, double s, int ox, int oy,
                                      BufferedImage activePlate, Rectangle activeArea, boolean useHi) {
        BufferedImage layer = (glassLayer != null && glassLayer.getWidth() == dw && glassLayer.getHeight() == dh)
                ? glassLayer
                : new BufferedImage(dw, dh, BufferedImage.TYPE_INT_ARGB);
        Graphics2D lg = layer.createGraphics();
        try {
            if (opaqueWindow) {
                // 不透明窗口：整窗先铺一层不透明底（plate 会盖在上面），不留任何透明像素
                lg.setColor(GlassKit.SOLID_BOTTOM);
                lg.fillRect(0, 0, dw, dh);
            } else {
                lg.setComposite(AlphaComposite.Clear);
                lg.fillRect(0, 0, dw, dh);
                lg.setComposite(AlphaComposite.SrcOver);
            }
            GlassKit.hints(lg);
            lg.scale(s, s);                          // 之后都用逻辑坐标画
            paintPlate(lg, body, ox, oy, activePlate, activeArea, useHi);
            paintHighlight(lg, body);                // A2：顶部高光（画的是上半矩形，必须在遮罩之前被裁掉）
            // 遮罩：把 body 之外的像素清成全透明（Clear + 缓存好的反向区域）。
            // 反向 Area 按 (dw, dh, scale, arc) 缓存：拖动时窗口尺寸不变，每帧 0ms 复用，不再做 20ms 布尔运算。
            // 不透明窗口反过来：body 就是整个窗口，窗外没有透明像素可清。
            if (!opaqueWindow) {
                lg.setComposite(AlphaComposite.Clear);
                lg.fill(outsideArea(body, dw, dh, s));
            }
        } finally {
            lg.dispose();
        }
        return layer;
    }

    /** 缓存「body 之外的反向区域」，仅在窗口设备尺寸/缩放/圆角变化时重算。 */
    private Area outsideArea(Shape body, int dw, int dh, double s) {
        int arc = arcOverride >= 0 ? arcOverride : bodyArc();
        if (cachedOutside != null && outsideW == dw && outsideH == dh
                && outsideScale == s && outsideArc == arc) {
            return cachedOutside;
        }
        Rectangle b = body.getBounds();
        Area outside = new Area(new Rectangle2D.Float(b.x - 64f, b.y - 64f, b.width + 128f, b.height + 128f));
        outside.subtract(new Area(body));
        cachedOutside = outside;
        outsideW = dw;
        outsideH = dh;
        outsideScale = s;
        outsideArc = arc;
        return outside;
    }

    /** 底图只在它实际覆盖的屏幕坐标绘制；拖动期使用无空洞的全屏不透明模糊底图 + 动态白底。 */
    private void paintPlate(Graphics2D g2, Shape body, int ox, int oy,
                            BufferedImage image, Rectangle area, boolean useHi) {
        Rectangle bounds = body.getBounds();
        if (!GlassKit.GLASS) {
            paintSolid(g2, body);
            return;
        }
        if (image == null || area == null) {
            paintFallback(g2, bounds);
            return;
        }
        Rectangle texture = new Rectangle(ox, oy, area.width, area.height);
        if (!texture.contains(bounds)) {
            paintFallback(g2, bounds);
            if (!texture.intersects(bounds)) {
                return;
            }
        }
        if (useHi) {
            BufferedImage hi = plateHi();
            if (hi != null) {
                double s = GlassKit.scaleOf(this);
                drawDeviceImage(g2, hi, (int) Math.round(ox * s), (int) Math.round(oy * s),
                        hi.getWidth(), hi.getHeight(), false);
                return;
            }
        }
        g2.drawImage(image, ox, oy, ox + texture.width, oy + texture.height,
                0, 0, image.getWidth(), image.getHeight(), null);
        Rectangle covered = texture.intersection(bounds);
        g2.setColor(veilColor());
        g2.fillRect(covered.x, covered.y, covered.width, covered.height);
    }

    /**
     * plate 放大到设备像素的副本：plate 本身是 1/4 分辨率的模糊图，
     * 直接 drawImage 等于每帧对整块底图做一次 4 倍双线性插值（形变期窗口最大那几帧 5~10ms）。
     * 放大只做一次，之后每次绘制都是 1:1 拷贝（同一段代码静态绘制链也受益）。
     *
     * <p>偏移按设备像素取整：窗口逻辑坐标乘 1.25 常常带 .25/.5/.75，
     * 取整后底图与真实屏幕最多差半个设备像素 —— 底图本来就是模糊过的，看不出来。
     *
     * <p>白色玻璃底（veil）一并烘进去：它是一整块常量 alpha 的白，烘进来和「贴完底图再 fill 一次」
     * 像素完全一样（底图本身不透明，veil 只在本体范围内生效，而本体范围外的像素两条路都会被遮罩清掉），
     * 但形变期每帧少跑一趟整窗的半透明填充。复用时同时核对原图和烘入的 veilAlpha。
     */
    private BufferedImage plateHi() {
        if (plate == null || plateArea == null) {
            return null;
        }
        double scale = GlassKit.scaleOf(this);
        if (plateHi != null && plateHiSrc == plate && plateHiVeil == veilAlpha && plateHiScale == scale) {
            return plateHi;
        }
        long t0 = GlassKit.DEBUG ? System.nanoTime() : 0L;
        plateHi = bakePlateHi(plate, plateArea, scale, tint().getAlpha(), veilAlpha);
        plateHiSrc = plate;
        plateHiVeil = veilAlpha;
        plateHiScale = scale;
        if (GlassKit.DEBUG) {
            System.out.println(String.format("[todo.ui] plateHi built %dx%d in %.2fms",
                    plateHi.getWidth(), plateHi.getHeight(), (System.nanoTime() - t0) / 1e6));
        }
        return plateHi;
    }

    private static BufferedImage bakePlateHi(BufferedImage src, Rectangle area, double scale, int tintAlpha, float veil) {
        int dw = Math.max(1, (int) Math.round(area.width * scale));
        int dh = Math.max(1, (int) Math.round(area.height * scale));
        BufferedImage hi = new BufferedImage(dw, dh, BufferedImage.TYPE_INT_ARGB);
        Graphics2D hg = hi.createGraphics();
        try {
            hg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            hg.drawImage(src, 0, 0, dw, dh, null);
            hg.setColor(veilColor(tintAlpha, veil));
            hg.fillRect(0, 0, dw, dh);
        } finally {
            hg.dispose();
        }
        return hi;
    }

    private void paintFallback(Graphics2D g2, Rectangle b) {
        g2.setColor(new Color(255, 255, 255, Math.round(GlassKit.VEIL_FALLBACK * 255)));   // 半透明纯色
        g2.fill(b);
        g2.setPaint(new GradientPaint(0, b.y, GlassKit.W24, 0, b.y + b.height, GlassKit.CLEAR));  // 上下渐变
        g2.fill(b);
    }

    /**
     * 毛玻璃关掉时的本体：不透明竖向渐变（{@link GlassKit#SOLID_TOP} → {@link GlassKit#SOLID_BOTTOM}）。
     *
     * <p>用 body 形状填而不是它的外接矩形：圆角外那四个角必须留成透明，否则窗口四角会露出方块。
     * 上面那层顶部高光（白 18% → 0）在浅底上几乎看不见，留着不动。
     */
    private void paintSolid(Graphics2D g2, Shape body) {
        Rectangle b = body.getBounds();
        g2.setPaint(new GradientPaint(0, b.y, GlassKit.SOLID_TOP, 0, b.y + b.height, GlassKit.SOLID_BOTTOM));
        g2.fill(body);
    }

    private void paintHighlight(Graphics2D g2, Shape body) {
        if (!GlassKit.GLASS) {
            return;
        }
        Rectangle b = body.getBounds();
        // A2：左上 → 右下 贯穿整个本体的柔和白色渐变（alpha 0.18 → 0），不在半高处截断，消除中线明暗断层
        g2.setPaint(new GradientPaint(b.x, b.y, GlassKit.W18,
                b.x + b.width, b.y + b.height, GlassKit.CLEAR));
        if (animating) {
            // 形变期这块是纯轴对齐矩形、且四边都贴着本体边界，抗锯齿没有任何可见作用，
            // 关掉它省掉一趟按覆盖率的逐像素光栅化（窗口最大的那几帧约 1~2ms）。
            Object oldAA = g2.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
            try {
                g2.fill(new Rectangle2D.Float(b.x, b.y, b.width, b.height));
            } finally {
                if (oldAA != null) {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, oldAA);
                }
            }
            return;
        }
        g2.fill(new Rectangle2D.Float(b.x, b.y, b.width, b.height));
    }

    private void paintStroke(Graphics2D g2) {
        paintStroke(g2, strokeShape(), animating);
    }

    private static void paintStroke(Graphics2D g2, Shape s, boolean morphing) {
        Rectangle b = s.getBounds();
        if (!GlassKit.GLASS) {
            // 不透明浅底上那圈白描边看不见：换成 1px 黑 10% 的发丝线，边界靠它和投影收住。
            g2.setColor(GlassKit.SOLID_STROKE);
            g2.setStroke(new BasicStroke(1f));
            g2.draw(s);
            return;
        }
        if (morphing) {
            // 形变期用纯色描边，但保持抗锯齿开启：避免圆角锯齿和末帧切回抗锯齿时的跳变。
            g2.setColor(new Color(255, 255, 255, Math.round((GlassKit.W55.getAlpha() + GlassKit.W12.getAlpha()) / 2f)));
            g2.setStroke(new BasicStroke(2f));
            g2.draw(s);
            return;
        }
        // A2：描边，上沿白 55% → 下沿白 12%。
        // 线宽 2px、画在本体边界上：内侧那 1px 正好盖住本体自己的抗锯齿边缘，
        // 外侧那 1px 由线自己的抗锯齿收尾 —— 描边外侧不会再露出一圈锯齿。
        g2.setPaint(new LinearGradientPaint(new Point2D.Float(0, b.y), new Point2D.Float(0, b.y + b.height),
                new float[] { 0f, 1f }, new Color[] { GlassKit.W55, GlassKit.W12 }));
        g2.setStroke(new BasicStroke(2f));
        g2.draw(s);
    }

    // ---------- A1：模糊背景的缓存与刷新 ----------

    /** 主动刷新：显示前可直接截，显示后挖掉自己；展开预备期间不抢占底图。 */
    void refreshPlate() {
        refreshPlate(false);
    }

    /** 强制刷新：跳过相同区域的去重，但仍遵守动画和展开预备保护。 */
    void refreshPlateNow() {
        refreshPlate(true);
    }

    private void refreshPlate(boolean force) {
        if (morphBackdropReserved || closing || animating || dragging || dragDropPending
                || (!force && frame.getBounds().equals(dragEnd))) {
            return;
        }
        if (!GlassKit.GLASS) {
            plate = null;                                  // 毛玻璃关掉：不截屏（见 GlassKit.GLASS）
            plateArea = null;
            repaint();
            return;
        }
        if (GlassKit.NO_ROBOT || GlassKit.degraded() || GlassKit.robot() == null) {
            plate = null;
            plateArea = null;
            repaint();
            return;
        }
        Rectangle win = frame.getBounds();
        Rectangle wantArea = outset(win).intersection(screenBounds());
        if (!force && plateArea != null && plateArea.equals(wantArea)) {
            repaint();                                // 已经是最新的：不重截，也就不会闪
            return;
        }
        if (!shown) {
            capture(win);                             // 还没显示：直接截，截不到自己
            repaint();
            return;
        }
        recaptureShowing();
        repaint();
    }

    /**
     * 显示中重截：窗口全程可见、不动不透明度，只截一张屏，再把窗口自己（和球窗）在底图里挖掉，
     * 用窗外那一圈真背景向内填平 —— 所以不会闪，底图里也永远不会有窗口自己。
     *
     * <p>为什么不用「压到 3% 不透明度连截两张反推背景」：合成器慢一拍时第二张和第一张逐像素相同，
     * 反推出来的「背景」就是窗口自己，底图里会带上窗口自己的文字，画出来是一层重影
     * （用户 2026-12-08 20:34 的录屏）；而且 1−k 只有约 3%，8 位取整误差会被放大 32 倍，
     * 背后的画面一动就钳出一整片彩虹（同一天的录屏）。挖洞填平没有这两类问题：
     * 洞里的像素根本不参与，洞外是屏幕上原样的真背景。
     *
     * <p>代价：玻璃反映的是窗口周围一圈的背景，洞里是平滑插值而不是窗口背后精确的内容。
     */
    private void recaptureShowing() {
        if (!GlassKit.GLASS) {
            return;                                   // 毛玻璃关掉：不截屏（见 GlassKit.GLASS）
        }
        if (liveHold) {
            return;
        }
        Rectangle win = frame.getBounds();
        Rectangle screen = screenBounds();
        Rectangle area = outset(win).intersection(screen);
        if (GlassKit.DEBUG && Boolean.getBoolean("todo.ui.liveTrace")) {
            System.out.println("[todo.ui] recapture " + getClass().getSimpleName()
                    + " frame=" + frame.getBounds() + " area=" + area + " showing=" + frame.isShowing());
        }
        // 优先从无遮挡全屏底图裁切：绝不在窗口尺寸变化时对大窗口挖洞外推造成白影
        BufferedImage desktop = GlassKit.cachedDesktopBlurred(screen);
        if (desktop != null && area.width >= 8 && area.height >= 8) {
            BufferedImage sub = GlassKit.cropSubPlate(desktop, screen, area);
            if (sub != null) {
                plate = sub;
                plateArea = area;
                veilAlpha = GlassKit.veilFor(plate);
                plateHi = null;
                plateHiSrc = null;
                return;
            }
        }
        Robot robot = GlassKit.robot();
        if (area.width < 8 || area.height < 8 || robot == null) {
            plate = null;
            plateArea = null;
            return;
        }
        BufferedImage small;
        try {
            small = captureBackground(robot, area, win, currentBallSpot());
        } catch (RuntimeException e) {
            noteCaptureFailure(e);
            return;
        }
        liveFail = 0;
        if (small == null) {
            return;                                   // 这一轮作废：保留上一张底图
        }
        applySmall(small, area);
    }

    /**
     * 截一张屏，把窗口自己和球窗挖掉，用窗外一圈的真背景向内填平（见 recaptureShowing）。
     *
     * <p>可以在 worker 线程里跑：截屏 + 填洞都在 worker 上做（机器吃力时 10~25ms），不碰 EDT。
     * 返回的是 1/4 分辨率的已填图（{@link GlassKit#fillHoleQuarter}），交给 {@link #applySmall}。
     * 返回 null = 中途被暂停或无可用背景像素，调用方保留上一张底图。
     */
    private BufferedImage captureBackground(Robot robot, Rectangle area, Rectangle win, Rectangle spot) {
        BufferedImage shot = robot.createScreenCapture(area);
        if (liveHold || animating || dragging || closing) {
            return null;
        }
        Rectangle[] holes = holesIn(shot, area, win, spot);
        if (holes == null) {
            return null;                                   // 窗口把截屏区域整个盖住了：没得填
        }
        return GlassKit.fillHoleQuarter(shot, holes);
    }

    /**
     * 底图里要挖掉哪些矩形（截屏坐标系）：窗口自己 + 球窗。
     * 窗口外再留 HOLE_GROW 像素，把圆角抗锯齿和 1px 内描边都算进去。
     * 窗口这一块和截屏没有交集（窗口整个在屏幕外）时返回 null。
     */
    private static Rectangle[] holesIn(BufferedImage shot, Rectangle area, Rectangle win, Rectangle spot) {
        Rectangle bounds = new Rectangle(0, 0, shot.getWidth(), shot.getHeight());
        Rectangle self = new Rectangle(win.x - area.x, win.y - area.y, win.width, win.height);
        self.grow(HOLE_GROW, HOLE_GROW);
        self = self.intersection(bounds);
        if (self.width < 4 || self.height < 4) {
            return null;
        }
        if (spot == null) {
            return new Rectangle[] { self };
        }
        Rectangle ball = new Rectangle(spot.x - area.x, spot.y - area.y, spot.width, spot.height);
        ball.grow(HOLE_GROW, HOLE_GROW);
        ball = ball.intersection(bounds);
        if (ball.width < 4 || ball.height < 4) {
            return new Rectangle[] { self };
        }
        return new Rectangle[] { self, ball };
    }





    /**
     * 静止态实时刷新：按当前屏幕重算一次底图（不闪，见 recaptureShowing）。
     *
     * <p>截屏 + 补洞放在 worker 线程（机器吃力时 10~25ms），EDT 只做模糊、贴图和重画，
     * 这样高频刷新不会把界面线程占住。间隔按「上一次耗时 × LIVE_DUTY」自适应：快机器跑满 30 次/秒，
     * 吃力机器自动降速，最慢退到 LIVE_MS_MAX。
     *
     * <p>形变期 / 拖动期 / 窗口没显示时跳过；关闭时停掉（见 closeWindow / disposeWindow）。
     * 跨过一次暂停的结果整份作废（liveEpoch）：暂停期间截到的画面不能贴回去。
     */
    private void startLiveRefresh() {
        stopLiveRefresh();
        if (!GlassKit.GLASS_LIVE) {
            return;                                   // 毛玻璃 / 实时刷新关掉：不截屏，也不起 worker
        }
        liveStop = false;
        liveDelay = LIVE_MS;
        liveWorker = new Thread(() -> {
            Robot robot;
            try {
                robot = new Robot();                              // worker 专用，不和 EDT 上的 GlassKit.robot() 抢
            } catch (Exception e) {
                return;
            }
            int delay = LIVE_MS;
            while (!liveStop) {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException e) {
                    return;
                }
                if (liveStop) {
                    return;
                }
                if (animating || dragging || closing || liveHold || !shown || GlassKit.NO_ROBOT) {
                    delay = LIVE_MS;
                    continue;
                }
                long epoch = liveEpoch;
                FutureTask<LiveRegion> snapshot = new FutureTask<>(() -> {
                    if (liveEpoch != epoch || !canRefreshLive()) {
                        return null;
                    }
                    Rectangle win = frame.getBounds();
                    Rectangle spot = currentBallSpot();
                    return new LiveRegion(win, outset(win).intersection(screenBounds()),
                            spot == null ? null : new Rectangle(spot));
                });
                SwingUtilities.invokeLater(snapshot);
                LiveRegion region;
                try {
                    region = snapshot.get();
                } catch (InterruptedException | ExecutionException e) {
                    return;
                }
                if (region == null || region.area().width < 8 || region.area().height < 8) {
                    delay = LIVE_MS;
                    continue;
                }
                long t0 = System.nanoTime();
                BufferedImage bg;
                try {
                    bg = captureBackground(robot, region.area(), region.win(), region.ball());
                } catch (RuntimeException e) {
                    SwingUtilities.invokeLater(() -> {
                        if (epoch == liveEpoch && canRefreshLive()) {
                            noteCaptureFailure(e);
                        }
                    });
                    delay = LIVE_MS;
                    continue;
                }
                long cost = (System.nanoTime() - t0) / 1_000_000L;
                if (bg == null) {
                    delay = LIVE_MS;
                    continue;
                }
                final BufferedImage small = bg;                    // 已经是 1/4 分辨率的已填图
                final Rectangle shotArea = region.area();
                final long costMs = cost;
                final long shotEpoch = epoch;
                final int nextDelay = nextLiveDelay(cost);
                SwingUtilities.invokeLater(() -> {
                    if (shotEpoch != liveEpoch || !canRefreshLive() || !region.win().equals(frame.getBounds())
                            || !Objects.equals(region.ball(), currentBallSpot())) {
                        return;                                   // 跨过暂停 / 窗口已关：这一张作废
                    }
                    liveFail = 0;
                    applySmall(small, shotArea);
                    repaint();
                    liveCycles++;
                    liveCostSumMs += costMs;
                    liveCostMaxMs = Math.max(liveCostMaxMs, costMs);
                    if (nextDelay != liveDelay && GlassKit.DEBUG) {
                        System.out.println("[todo.ui] live " + getClass().getSimpleName()
                                + " 间隔 " + liveDelay + "ms → " + nextDelay + "ms（上次耗时 " + costMs + "ms）");
                    }
                    liveDelay = nextDelay;
                });
                delay = nextDelay;
            }
        }, "todo-live-" + getClass().getSimpleName());
        liveWorker.setDaemon(true);
        liveWorker.start();
    }

    private void noteCaptureFailure(RuntimeException e) {
        if (++liveFail >= 3) {
            GlassKit.degrade("截屏失败：" + e);
        }
    }

    private record LiveRegion(Rectangle win, Rectangle area, Rectangle ball) {}

    /** 仅在 EDT 采样和提交时判断；快隐的原生窗口仍可见，只认逻辑显示状态。 */
    private boolean canRefreshLive() {
        return shown && !liveStop && !closing && !animating && !dragging && !liveHold && !dragDropPending
                && !morphBackdropReserved && !GlassKit.degraded() && frame.isDisplayable();
    }

    /** 下一次实时刷新的间隔：占空比不超过 1/LIVE_DUTY，最快 LIVE_MS，最慢 LIVE_MS_MAX。 */
    private static int nextLiveDelay(long costMs) {
        long d = Math.max(LIVE_MS, (long) (costMs * LIVE_DUTY));
        return (int) Math.min(LIVE_MS_MAX, d);
    }

    private void stopLiveRefresh() {
        liveStop = true;
        liveEpoch++;                                 // 旧 worker 在途的那一轮整份作废
        Thread w = liveWorker;
        liveWorker = null;
        if (w != null) {
            w.interrupt();
        }
    }

    /** 告诉本窗口：球窗在屏幕上的位置（逻辑坐标）。底图里这一块会被擦掉（见 eraseBall）。 */
    void setBallSpot(Rectangle spot) {
        ballSpot = spot == null ? null : new Rectangle(spot);
    }

    /** 提供实时读取球窗位置的回调，避免球被拖动后列表窗口仍使用旧坐标。 */
    void setBallSpotSupplier(Supplier<Rectangle> supplier) {
        ballSpotSupplier = supplier;
    }

    private Rectangle currentBallSpot() {
        Supplier<Rectangle> sup = ballSpotSupplier;
        if (sup != null) {
            Rectangle r = sup.get();
            if (r != null) {
                return r;
            }
        }
        return ballSpot;
    }

    /** 展开末帧与缩窗首帧复用相同的像素，原生窗口重排时不画过渡尺寸；同时保留并集底图供收束零延迟复用。 */
    void finishExpansion(Rectangle target) {
        if (plate != null && plateArea != null) {
            morphPlate = plate;
            morphPlateArea = new Rectangle(plateArea);
            morphPlateVeil = veilAlpha;
            double s = GlassKit.scaleOf(this);
            if (plateHi != null && plateHiSrc == plate && plateHiVeil == veilAlpha && plateHiScale == s) {
                morphPlateHi = plateHi;
                morphPlateHiScale = s;
            } else {
                morphPlateHi = null;
            }
        }
        cropPlateTo(target);
        double scale = GlassKit.scaleOf(this);
        int dw = deviceExtent(target.width, scale);
        int dh = deviceExtent(target.height, scale);
        arcOverride = -1;
        contentAlpha = 1f;
        Shape body = bodyShape(target.width, target.height);
        BufferedImage next = new BufferedImage(dw, dh, BufferedImage.TYPE_INT_ARGB_PRE);
        Graphics2D g2 = next.createGraphics();
        try {
            GlassKit.hints(g2);
            g2.scale(scale, scale);
            buildShadow(target.width, target.height);
            drawDeviceImage(g2, shadowImg, 0, 0, dw, dh, false);
            int ox = plateArea == null ? 0 : plateArea.x - target.x;
            int oy = plateArea == null ? 0 : plateArea.y - target.y;
            glassLayer = renderLayer(body, dw, dh, scale, ox, oy, plate, plateArea, true);
            layerW = dw;
            layerH = dh;
            layerPlate = plate;
            layerOx = ox;
            layerOy = oy;
            layerVeil = veilAlpha;
            layerScale = scale;
            drawDeviceImage(g2, glassLayer, 0, 0, dw, dh, false);
            Shape clip = g2.getClip();
            g2.clip(body);
            if (contentImg != null && contentW == dw && contentH == dh && contentKey == contentStamp()) {
                drawDeviceImage(g2, contentImg, 0, 0, dw, dh, false);
            } else {
                paintBody(g2);
            }
            g2.setClip(clip);
            paintStroke(g2, body, false);
        } finally {
            g2.dispose();
        }
        expansionBounds = new Rectangle(target);
        expansionFrame = next;
        try {
            paintImmediately(0, 0, getWidth(), getHeight());
            place(target);
            frame.validate();
            paintImmediately(0, 0, getWidth(), getHeight());
        } finally {
            setMorphRect(null, 1f);
            animating = false;
            expansionFrame = null;
            expansionBounds = null;
            frameCache = null;
            frameCacheKey = Long.MIN_VALUE;
            recycleContent();
        }
        if (plate == null) {
            schedulePlateRefresh();
        }
    }

    private void paintExpansionFrame(Graphics g) {
        Graphics2D target = (Graphics2D) g.create();
        try {
            target.setComposite(AlphaComposite.Clear);
            target.fillRect(0, 0, getWidth(), getHeight());
            double scale = GlassKit.scaleOf(this);
            drawDeviceImage(target, expansionFrame,
                    (int) Math.round((expansionBounds.x - frame.getX()) * scale),
                    (int) Math.round((expansionBounds.y - frame.getY()) * scale),
                    expansionFrame.getWidth(), expansionFrame.getHeight(), true);
        } finally {
            target.dispose();
        }
    }

    /** 裁切在缩窗前完成，不在交接时截屏或再绘制一套底图。 */
    private void cropPlateTo(Rectangle win) {
        if (!GlassKit.GLASS) {
            return;
        }
        Rectangle want = outset(win).intersection(screenBounds());
        if (plate != null && plateArea != null && plateArea.contains(want)
                && want.width >= 8 && want.height >= 8) {
            BufferedImage hi = null;
            double s = GlassKit.scaleOf(this);
            if (plateHi != null && plateHiSrc == plate && plateHiVeil == veilAlpha && plateHiScale == s) {
                // 与 paintPlate 的设备坐标取整一致：换图前后同一个屏幕像素保持原样。
                hi = slicePlate(plateHi, plateArea, want, win, s, s);
            }
            plate = slicePlate(plate, plateArea, want, win,
                    (double) plate.getWidth() / plateArea.width, (double) plate.getHeight() / plateArea.height);
            plateArea = want;
            plateHi = hi;
            plateHiSrc = hi == null ? null : plate;
        }
    }

    private static BufferedImage slicePlate(BufferedImage src, Rectangle area, Rectangle want, Rectangle win,
                                            double sx, double sy) {
        int x = (int) (Math.round((want.x - win.x) * sx) - Math.round((area.x - win.x) * sx));
        int y = (int) (Math.round((want.y - win.y) * sy) - Math.round((area.y - win.y) * sy));
        x = Math.min(src.getWidth() - 1, Math.max(0, x));
        y = Math.min(src.getHeight() - 1, Math.max(0, y));
        int w = Math.min(src.getWidth() - x, Math.max(1, (int) Math.round(want.width * sx)));
        int h = Math.min(src.getHeight() - y, Math.max(1, (int) Math.round(want.height * sy)));
        return src.getSubimage(x, y, w, h);
    }

    /** 若已缓存覆盖并集窗口 win 的模糊底图，立刻切回使用（收束零延迟、球附近不白块）。 */
    boolean activateMorphPlate(Rectangle win) {
        if (!GlassKit.GLASS || win == null) {
            return false;
        }
        if (morphPlate != null && morphPlateArea != null && morphPlateArea.contains(win)) {
            plate = morphPlate;
            plateArea = new Rectangle(morphPlateArea);
            veilAlpha = morphPlateVeil;
            double s = GlassKit.scaleOf(this);
            if (morphPlateHi != null && morphPlateHiScale == s) {
                plateHi = morphPlateHi;
                plateHiSrc = plate;
                plateHiVeil = veilAlpha;
                plateHiScale = s;
            } else {
                plateHi = null;
                plateHiSrc = null;
                plateHi();
            }
            return true;
        }
        // 兜底：若用户展开后拖走了球，直接从全屏无遮挡模糊底图裁切并集区域，同样零截屏延迟
        Rectangle screen = screenBounds();
        BufferedImage desktop = GlassKit.cachedDesktopBlurred(screen);
        if (desktop != null) {
            Rectangle want = outset(win).intersection(screen);
            BufferedImage sub = GlassKit.cropSubPlate(desktop, screen, want);
            if (sub != null) {
                plate = sub;
                plateArea = want;
                veilAlpha = GlassKit.veilFor(sub);
                plateHi = null;
                plateHiSrc = null;
                plateHi();
                return true;
            }
        }
        return false;
    }

    /** 后台底图晚到时，同步底图引用给正在播动画的独立叠层窗。 */
    void syncPlateFrom(GlassWindow src) {
        plate = src.plate;
        plateArea = src.plateArea == null ? null : new Rectangle(src.plateArea);
        veilAlpha = src.veilAlpha;
        plateHi = src.plateHi;
        plateHiSrc = src.plateHiSrc;
        plateHiVeil = src.plateHiVeil;
        plateHiScale = src.plateHiScale;
        frameCacheKey = Long.MIN_VALUE;
    }

    /** 暂停 / 恢复实时刷新。形变期间调用：那个窗口正在按 16ms 一帧播形变，
     * 这次刷新要连截两张屏（约 20ms）落在 EDT 上，会在形变中途卡掉一帧。
     */
    void setLiveHold(boolean hold) {
        liveHold = hold;
        liveEpoch++;                                 // 在途的那一轮刷新整份作废（见 startLiveRefresh）
    }

    private void schedulePlateRefresh() {
        if (!shown || closing || morphBackdropReserved || animating || dragging || dragDropPending
                || frame.getBounds().equals(dragEnd)) {
            return;
        }
        if (refreshTimer != null && refreshTimer.isRunning()) {
            return;                                   // 150ms 节流
        }
        refreshTimer = new Timer(THROTTLE_MS, e -> {
            if (shown) {
                refreshPlate();
            }
        });
        refreshTimer.setRepeats(false);
        refreshTimer.start();
    }

    private void capture(Rectangle win) {
        captureArea(outset(win));
    }

    private void captureArea(Rectangle area) {
        if (!GlassKit.GLASS) {
            plate = null;                                  // 毛玻璃关掉：不截屏（见 GlassKit.GLASS）
            plateArea = null;
            return;
        }
        area = area.intersection(screenBounds());
        if (area.width < 8 || area.height < 8) {
            plate = null;
            plateArea = null;
            return;
        }
        Robot robot = GlassKit.robot();
        if (robot == null) {
            plate = null;
            plateArea = null;
            return;
        }
        try {
            applyShot(robot.createScreenCapture(area), area);
        } catch (RuntimeException e) {                  // JDK 21 的 createScreenCapture 不再声明 AWTException
            plate = null;
            plateArea = null;
            GlassKit.degrade("截屏失败：" + e);
        }
    }

    /**
     * 把一张整幅截屏变成模糊底图 + 白底 alpha（窗口没显示时走这条：截屏里没有自己，球窗要单独擦掉）。
     */
    private void applyShot(BufferedImage shot, Rectangle area) {
        try {
            long t0 = System.nanoTime();
            eraseBall(shot, area, currentBallSpot());                        // 球全程可见：先把球擦掉再模糊
            applyPlate(GlassKit.blur(shot, GlassKit.BLUR_RADIUS), area, t0);
        } catch (RuntimeException e) {
            failPlate("模糊失败：" + e);
        }
    }

    /**
     * 显示中重截用：已经是 1/4 分辨率、洞也补过的图（见 captureBackground），这里只做模糊和记账。
     * 球窗在 captureBackground 里已经挖掉了，不用再擦。
     */
    private void applySmall(BufferedImage small, Rectangle area) {
        try {
            long t0 = System.nanoTime();
            applyPlate(GlassKit.blurQuarter(small, GlassKit.BLUR_RADIUS), area, t0);
        } catch (RuntimeException e) {
            failPlate("模糊失败：" + e);
        }
    }

    /** 模糊好的底图 → 记下白底 alpha、耗时和它对应屏幕上的哪一块。t0 是调用方开始模糊的时刻。 */
    private void applyPlate(BufferedImage blurred, Rectangle area, long t0) {
        if (!dragging && !dragDropPending) {
            dragBackdrop = null;                                          // 更新后的底图优先于旧拖动采样
            dragEnd = null;
        }
        plate = blurred;
        veilAlpha = GlassKit.veilFor(plate);                               // A1：深色桌面抬高白底
        if (GlassKit.DEBUG) {
            System.out.println("[todo.ui] glass area=" + area + " plate=" + plate.getWidth() + "x"
                    + plate.getHeight() + " veil=" + String.format("%.2f", veilAlpha));
        }
        GlassKit.noteBlurCost((System.nanoTime() - t0) / 1_000_000);
        plateArea = area;
        if (GlassKit.degraded()) {
            plate = null;
            plateArea = null;
        }
    }

    private void failPlate(String why) {
        plate = null;
        plateArea = null;
        GlassKit.degrade(why);
    }

    /**
     * 底图里不能有球：球是另一个窗口，展开 / 收束全程压在面板上面（见 TodoUi.expand），
     * 而截屏是把「屏幕上看到的」整块截下来。这里按球窗矩形把它填成「窗外一圈的中位数颜色」。
     *
     * <p>为什么用中位数而不是 veilColor()：球窗落在面板右上角，窗外那一圈是面板自己的玻璃
     * （半透明白），填白底色会留下一块比周围亮的方斑；用窗外一圈的中位数填，模糊之后看不出边界。
     */
    private static boolean eraseBall(BufferedImage shot, Rectangle area, Rectangle spot) {
        if (spot == null) {
            return true;
        }
        Rectangle r = new Rectangle(spot.x - area.x, spot.y - area.y, spot.width, spot.height);
        r = r.intersection(new Rectangle(0, 0, shot.getWidth(), shot.getHeight()));
        if (r.isEmpty()) {
            return true;
        }
        int band = 6;
        int[] histR = new int[256];
        int[] histG = new int[256];
        int[] histB = new int[256];
        int n = 0;
        for (int y = r.y - band; y < r.y + r.height + band; y++) {
            for (int x = r.x - band; x < r.x + r.width + band; x++) {
                if (x < 0 || y < 0 || x >= shot.getWidth() || y >= shot.getHeight() || r.contains(x, y)) {
                    continue;
                }
                int p = shot.getRGB(x, y);
                // getRGB() 返回 0xAARRGGBB：R 在 bit 16..23，G 在 bit 8..15，B 在 bit 0..7
                histR[(p >> 16) & 0xFF]++;
                histG[(p >> 8) & 0xFF]++;
                histB[p & 0xFF]++;
                n++;
            }
        }
        if (n == 0) {
            return false;                                // 球遮住了全部可采样区域
        }
        Color fill = new Color(median(histR, n), median(histG, n), median(histB, n));
        Graphics2D g2 = shot.createGraphics();
        g2.setColor(fill);
        g2.fillRect(r.x, r.y, r.width, r.height);
        g2.dispose();
        return true;
    }

    /** 直方图里的中位数（total 为直方图总计数）。 */
    private static int median(int[] hist, int total) {
        int acc = 0;
        for (int v = 0; v < hist.length; v++) {
            acc += hist[v];
            if (acc * 2 >= total) {
                return v;
            }
        }
        return 255;
    }

    /** A1：截屏区域 = 窗口矩形 + 24px 外扩。 */
    private static Rectangle outset(Rectangle win) {
        return new Rectangle(win.x - GlassKit.OUTSET, win.y - GlassKit.OUTSET,
                win.width + 2 * GlassKit.OUTSET, win.height + 2 * GlassKit.OUTSET);
    }

    private Rectangle screenBounds() {
        GraphicsConfiguration gc = frame.getGraphicsConfiguration();
        return gc == null ? new Rectangle(Toolkit.getDefaultToolkit().getScreenSize()) : gc.getBounds();
    }

    /** 窗口还没显示时，先把某个位置（比如动画终点）的背景截好。 */
    void preparePlateFor(Rectangle future) {
        if (!GlassKit.GLASS) {
            return;                                   // 毛玻璃关掉：不截屏（见 GlassKit.GLASS）
        }
        capture(future);
    }

    /**
     * 形变用：按「起点 ∪ 终点」再外扩一圈截一张底图。
     * 形变全程窗口都在这两者之间，底图够大就能靠 layerOx/layerOy 偏移对上，不用拉伸。
     * 只按终点截的话，形变前几帧窗口还在球的位置，底图盖不住，只能整张拉伸进小圆里。
     */
    void preparePlateFor(Rectangle from, Rectangle to) {
        if (!GlassKit.GLASS) {
            return;                                   // 毛玻璃关掉：不截屏（见 GlassKit.GLASS）
        }
        Rectangle area = outset(from).union(outset(to));
        area.grow(MORPH_PLATE_MARGIN, MORPH_PLATE_MARGIN);   // 尺寸通道有 3~5% 过冲，留一圈余量
        captureArea(area);
        plateHi();                                            // 放大 + 烘 veil 挪到形变开始前，别占第一帧
    }

    /**
     * A2 用：窗口固定成「起点 ∪ 终点」，底图按这个窗口再外扩一圈截。
     * 形变全程窗口不动、本体在窗口里移动，底图偏移（layerOx/layerOy）整段都是常量。
     */
    void preparePlateForWindow(Rectangle win) {
        if (!GlassKit.GLASS) {
            return;                                   // 毛玻璃关掉：不截屏（见 GlassKit.GLASS）
        }
        Rectangle area = outset(win);
        area.grow(MORPH_PLATE_MARGIN, MORPH_PLATE_MARGIN);   // 尺寸通道有 3~5% 过冲，本体会冲出去一点
        captureArea(area);
        plateHi();                                            // 放大 + 烘 veil 挪到形变开始前，别占第一帧
    }

    private record MorphBackdrop(BufferedImage plate, float veil, BufferedImage hi, double scale) {}

    /** EDT：按下球时准备并集底图；本轮成功或降级后均在 EDT 调用 ready。 */
    void prepareMorphBackdropAsync(Rectangle win, Rectangle ball, Runnable ready) {
        if (!SwingUtilities.isEventDispatchThread()) {
            Rectangle target = new Rectangle(win);
            Rectangle spot = ball == null ? null : new Rectangle(ball);
            SwingUtilities.invokeLater(() -> prepareMorphBackdropAsync(target, spot, ready));
            return;
        }
        long epoch = ++morphBackdropEpoch;
        morphBackdropReserved = true;
        if (refreshTimer != null) {
            refreshTimer.stop();
        }
        Rectangle area = outset(win).intersection(screenBounds());
        if (!GlassKit.GLASS || GlassKit.NO_ROBOT || GlassKit.degraded() || area.width < 8 || area.height < 8) {
            finishMorphBackdrop(epoch, area, null, ready);
            return;
        }
        double scale = GlassKit.scaleOf(this);
        int tintAlpha = tint().getAlpha();
        Rectangle screen = screenBounds();
        Rectangle spot = ball == null ? null : new Rectangle(ball);
        Thread worker = new Thread(() -> {
            MorphBackdrop result = null;
            try {
                BufferedImage shot = GlassKit.captureScreenOffEdt(area);
                // 列表隐藏时截到的区域除了极小球窗外 100% 是真实无遮挡桌面，同步写进全屏底图缓存
                Rectangle ballHole = spot == null ? null
                        : new Rectangle(spot.x - area.x - HOLE_GROW, spot.y - area.y - HOLE_GROW,
                                spot.width + 2 * HOLE_GROW, spot.height + 2 * HOLE_GROW);
                GlassKit.updateDesktopRegion(shot, area, screen, ballHole);
                if (eraseBall(shot, area, spot)) {
                    BufferedImage src = GlassKit.blur(shot, GlassKit.BLUR_RADIUS);
                    float veil = GlassKit.veilFor(src);
                    result = new MorphBackdrop(src, veil, bakePlateHi(src, area, scale, tintAlpha, veil), scale);
                }
            } catch (Exception ignored) {
                // 截屏或烘图失败：本轮走既有绘制降级，不阻塞点击展开。
            }
            MorphBackdrop captured = result;
            SwingUtilities.invokeLater(() -> finishMorphBackdrop(epoch, area, captured, ready));
        }, "todo-morph-backdrop");
        worker.setDaemon(true);
        worker.start();
    }

    private void finishMorphBackdrop(long epoch, Rectangle area, MorphBackdrop result, Runnable ready) {
        if (epoch != morphBackdropEpoch) {
            return;
        }
        // 快隐后的 closing 仍为 true；隐藏本身不取消准备，真正的关闭由 epoch 区分。
        if (GlassKit.degraded()) {
            result = null;
        }
        plate = result == null ? null : result.plate();
        plateArea = result == null ? null : area;
        veilAlpha = result == null ? GlassKit.VEIL_MIN : result.veil();
        plateHi = result == null ? null : result.hi();
        plateHiSrc = plate;
        plateHiVeil = veilAlpha;
        plateHiScale = result == null ? 0 : result.scale();
        if (plate != null && plateArea != null) {
            morphPlate = plate;
            morphPlateArea = new Rectangle(plateArea);
            morphPlateVeil = veilAlpha;
            morphPlateHi = plateHi;
            morphPlateHiScale = plateHiScale;
        }
        if (animating && shown && !closing) {
            repaint();                                // 若动画已先行启动，底图一到立即无缝贴上
        }
        if (ready != null) {
            ready.run();
        }
    }

    /** EDT：取消在途捕获或丢弃已备好、尚未开窗的并集底图。 */
    void cancelMorphBackdrop() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::cancelMorphBackdrop);
            return;
        }
        morphBackdropEpoch++;
        if (morphBackdropReserved) {
            morphBackdropReserved = false;
            plate = plateHi = plateHiSrc = null;
            plateArea = null;
        }
    }

    // ---------- 窗口小工具（子类用） ----------

    JFrame frame() {
        return frame;
    }

    void place(int x, int y, int w, int h) {
        frame.setBounds(x, y, w, h);
    }

    void place(Rectangle r) {
        frame.setBounds(r);
    }

    Rectangle frameBounds() {
        return frame.getBounds();
    }

    boolean isWindowShown() {
        return shown && !closing;
    }

    /**
     * 把这个窗口改成<b>不透明</b>窗口（不再每像素半透明）：底色固定成不透明浅灰。
     *
     * <p>为什么：Windows 上输入法（微软拼音）的合成串是原生画进窗口 DC 的，在每像素半透明
     * （WS_EX_LAYERED）的窗口上它拿不到正确的 alpha，会画成一块白板 + 乱块
     * （2026-12-09 07:39 用户截图「我一打字就变成这样」）。不透明窗口上合成串正常内联显示（探针实测）。
     *
     * <p>必须在窗口 displayable 之前调用（GlassWindow 构造里已经把 frame 背景设成全透明，这里再改回来）。
     * 不透明窗口没有投影边距：本体就是整个窗口（见 inset()），窗外一圈不存在。
     */
    protected void makeOpaque() {
        opaqueWindow = true;
        frame.setBackground(GlassKit.SOLID_BOTTOM);
    }

    void openWindow() {
        morphBackdropReserved = false;                // 准备好的底图交给显示链路
        closing = false;
        if (fastShow) {
            // 快显复用原生窗口：无论静态还是形变，都在 opacity=0 时先把当前尺寸/画面画满，
            // 再切 opacity=1，杜绝 Windows 分层窗口闪出一帧旧画面或旧位置。
            frame.validate();
            paintImmediately(0, 0, getWidth(), getHeight());
            frame.setOpacity(1f);                      // 实测 6ms（setVisible(true) 要 50~70ms）
            frame.toFront();                           // 窗口一直都在显示列表里：不抬一下就会被别的窗口压住
        } else {
            frame.setVisible(true);
        }
        shown = true;
        startLiveRefresh();                             // 静止态实时刷新底图（不闪，见 startLiveRefresh）
    }

    /** 把另一个窗口的底图与预渲染内容装配到本窗口（供独立形变叠层窗与静态列表窗零缩放交接）。 */
    void installMorphAssetsFrom(GlassWindow src) {
        plate = src.plate;
        plateArea = src.plateArea == null ? null : new Rectangle(src.plateArea);
        veilAlpha = src.veilAlpha;
        plateHi = src.plateHi;
        plateHiSrc = src.plateHiSrc;
        plateHiVeil = src.plateHiVeil;
        plateHiScale = src.plateHiScale;
        morphPlate = src.morphPlate;
        morphPlateHi = src.morphPlateHi;
        morphPlateArea = src.morphPlateArea == null ? null : new Rectangle(src.morphPlateArea);
        morphPlateVeil = src.morphPlateVeil;
        morphPlateHiScale = src.morphPlateHiScale;
        contentImg = src.contentImg;
        contentW = src.contentW;
        contentH = src.contentH;
        contentLogicalW = src.contentLogicalW;
        contentLogicalH = src.contentLogicalH;
        contentKey = src.contentKey;
        frameCacheKey = Long.MIN_VALUE;
        layerPlate = null;
    }

    /** 展开结束时，静态列表窗从独立形变叠层窗接过裁切好的底图、并集缓存与预热内容，零重截、零缩放窗口。 */
    void adoptExpandedFrom(GlassWindow overlay, Rectangle target) {
        if (overlay.plate != null && overlay.plateArea != null) {
            morphPlate = overlay.plate;
            morphPlateArea = new Rectangle(overlay.plateArea);
            morphPlateVeil = overlay.veilAlpha;
            double s = GlassKit.scaleOf(this);
            if (overlay.plateHi != null && overlay.plateHiSrc == overlay.plate
                    && overlay.plateHiVeil == overlay.veilAlpha && overlay.plateHiScale == s) {
                morphPlateHi = overlay.plateHi;
                morphPlateHiScale = s;
            } else {
                morphPlateHi = null;
            }
            plate = overlay.plate;
            plateArea = new Rectangle(overlay.plateArea);
            veilAlpha = overlay.veilAlpha;
            plateHi = overlay.plateHi;
            plateHiSrc = overlay.plateHi == null ? null : plate;
            plateHiVeil = overlay.plateHiVeil;
            plateHiScale = overlay.plateHiScale;
            cropPlateTo(target);
        }
        if (overlay.contentImg != null) {
            warmImg = overlay.contentImg;
            warmW = overlay.contentW;
            warmH = overlay.contentH;
            warmLogicalW = overlay.contentLogicalW;
            warmLogicalH = overlay.contentLogicalH;
            warmKey = overlay.contentKey;
        }
        arcOverride = -1;
        contentAlpha = 1f;
        morphRect = null;
        animating = false;
        layerPlate = null;
    }

    /** 暴露当前屏幕区域（供后台无遮挡桌面缓存刷新用）。 */
    Rectangle currentScreenBounds() {
        return screenBounds();
    }

    /**
     * 启动时把「第一次显示」的钱先付掉：建原生窗口 + 第一次 setVisible(true) 实测要 50~70ms，
     * 而 2026-12-08 23:14 用户报「点小球要卡一下然后才响应展开」——那 50ms 全堆在点击事件里。
     *
     * <p>做法：启动时就把窗口显示出来，但 {@code setOpacity(0)} + 挪到屏幕外 —— 用户看不到、也点不到它。
     * 之后 {@link #openWindow()} / {@link #closeWindow()} 只改不透明度和位置（各 2~6ms）。
     *
     * <p>为什么要挪到屏幕外：Windows 上「0 不透明度」的窗口照样吃鼠标事件，透明地摆在球的位置会把球盖住。
     *
     * <p>实测（2026-12-08，ShowAltProbe / OpacityProbe）：
     * setVisible(true) 50~70ms；setOpacity 0↔1 各 5~12ms；挪出屏/挪回屏 各 2~5ms；
     * 走完一遍 opacity 0→1 之后截屏与基线逐字节相同（圆角、软阴影、逐像素半透明都没坏）。
     */
    void warmWindow() {
        if (frame.isDisplayable()) {
            return;
        }
        frame.addNotify();                               // 先建原生资源：setOpacity 要求窗口已经 displayable
        try {
            frame.setOpacity(0f);                        // 先透明再显示：不会闪出第一帧
            frame.setLocation(OFFSCREEN, OFFSCREEN);
            frame.setVisible(true);                      // 第一次显示的 50ms 挪到启动时付
            fastShow = true;
        } catch (UnsupportedOperationException | IllegalComponentStateException e) {
            fastShow = false;                            // 这台机器不支持：退回 setVisible 老路
            frame.setVisible(false);
        }
    }

    void closeWindow() {
        closing = true;                               // 之后排队中的重绘一律跳过（见 paintComponent 开头）
        cancelMorphBackdrop();
        dragToken++;
        dragCapture = null;
        dragEnd = null;
        dragDropPending = false;
        dragPreCapture = false;
        dragPending = false;
        dragging = false;
        stopLiveRefresh();                              // 窗口不显示时不做实时刷新
        if (fastShow) {
            frame.setOpacity(0f);
            frame.setLocation(OFFSCREEN, OFFSCREEN);    // 透明还不够：0 不透明度的窗口照样吃鼠标
        } else {
            frame.setVisible(false);
        }
        shown = false;
        glassLayer = null;                             // C1：窗口收起后不留着大尺寸的层
        layerW = -1;
        layerH = -1;
        cachedOutside = null;
        outsideW = -1;
        outsideH = -1;
        dragBackdrop = null;
        morphPlate = null;
        morphPlateHi = null;
        morphPlateArea = null;
        contentImg = null;
        plateHi = null;                                // C1：放大副本同理
        plateHiSrc = null;
        frameCache = null;                             // C1：形变期的整帧缓存同理
        frameCacheKey = Long.MIN_VALUE;
        cacheW = cacheH = 0;
        morphRect = null;                              // A2：本体回到「窗口就是本体」
    }

    void toFront() {
        frame.toFront();
    }

    private record DragBackdrop(BufferedImage image, Rectangle area) {}

    /** 只记录截图期间可能露在屏幕上的窗框，不能把斜着扫过的区域合成一个大矩形。 */
    private static final class DragCapture {
        private final List<Rectangle> windows = new ArrayList<>();
        private boolean done;

        synchronized void add(Rectangle window) {
            if (!done && !windows.contains(window)) {
                windows.add(window);
            }
        }

        synchronized List<Rectangle> finish() {
            done = true;
            return List.copyOf(windows);
        }
    }

    /** 按下表头时提前异步抓一次全屏底图，让用户刚拖出 4px 时无空洞毛玻璃就已就绪。 */
    void prepareDragBackdrop() {
        if (dragging || animating || closing || !shown || dragPreCapture) {
            return;
        }
        dragPreCapture = true;
        requestDragBackdrop(screenBounds());
    }

    /** 按下表头但没拖动就松手：取消预抓，不占内存。 */
    void cancelDragPreCapture() {
        if (!dragPreCapture || dragging) {
            return;
        }
        dragPreCapture = false;
        dragToken++;
        dragCapture = null;
        dragDropPending = false;
        dragBackdrop = null;
    }

    void beginDrag() {
        dragging = true;
        liveEpoch++;                                  // 拖动前在途的刷新不能再贴回来
        dragEnd = null;
        if (refreshTimer != null) {
            refreshTimer.stop();
        }
        Rectangle screen = screenBounds();
        boolean preReady = dragPreCapture && dragRequestArea != null && dragRequestArea.equals(screen)
                && (dragBackdrop != null || dragDropPending);
        dragPreCapture = false;
        if (!preReady) {
            dragBackdrop = null;
            dragDropPending = false;
            requestDragBackdrop(screen);
        }
    }

    private void requestDragBackdrop(Rectangle area) {
        dragRequestArea = area;
        long token = ++dragToken;
        dragCapture = null;
        dragDropPending = false;
        if (!GlassKit.GLASS || GlassKit.NO_ROBOT || GlassKit.degraded()
                || area.width < 16 || area.height < 16) {
            return;
        }
        // 若已有全屏无遮挡桌面模糊缓存，先立刻挂上，拖动首像素即顺滑不闪白，同时后台刷新洞外最新画面
        BufferedImage cached = GlassKit.cachedDesktopBlurred(area);
        if (cached != null && dragBackdrop == null) {
            dragBackdrop = new DragBackdrop(cached, area);
        }
        Rectangle startWin = frame.getBounds();
        DragCapture capture = new DragCapture();
        capture.add(startWin);
        Rectangle other = currentBallSpot();
        if (other != null) {
            capture.add(new Rectangle(other));
        }
        dragCapture = capture;
        dragDropPending = true;
        Thread worker = new Thread(() -> {
            DragBackdrop result = null;
            try {
                BufferedImage shot = GlassKit.captureScreenOffEdt(area);
                List<Rectangle> windows = capture.finish();
                if (token == dragToken) {
                    List<Rectangle> holes = new ArrayList<>();
                    for (Rectangle window : windows) {
                        Rectangle hole = new Rectangle(window);
                        hole.translate(-area.x, -area.y);
                        hole.grow(HOLE_GROW, HOLE_GROW);
                        hole = hole.intersection(new Rectangle(0, 0, shot.getWidth(), shot.getHeight()));
                        if (!hole.isEmpty()) {
                            holes.add(hole);
                        }
                    }
                    // 洞外全部用实时截屏刷新，洞内严格保留无遮挡历史真像素，绝不从旁边的白窗往暗壁纸拖出白影
                    BufferedImage soft = GlassKit.updateDesktopBackdrop(shot, area, holes.toArray(Rectangle[]::new));
                    if (soft != null && token == dragToken) {
                        result = new DragBackdrop(soft, area);
                    }
                }
            } catch (Exception ignored) {
                // 截屏失败保留已有底图；没有可靠采样的区域由磨砂色接管。
            }
            DragBackdrop captured = result;
            SwingUtilities.invokeLater(() -> publishDragBackdrop(token, captured));
        }, "todo-drag-backdrop-" + getClass().getSimpleName());
        worker.setDaemon(true);
        worker.start();
    }

    private void publishDragBackdrop(long token, DragBackdrop captured) {
        if (token != dragToken) {
            return;
        }
        dragCapture = null;
        dragDropPending = false;
        if (captured == null || closing || !shown || animating) {
            return;
        }
        if (dragging || dragPreCapture) {
            dragBackdrop = captured;
            if (dragging) {
                repaint();
            }
            return;
        }
        if (frame.getBounds().equals(dragEnd)) {
            commitDragBackdrop(captured);
            repaint();
        }
    }

    /** 松手后从全屏无空洞模糊底图裁出当前窗口与收束并集的干净底图，再释放全屏图。 */
    private void commitDragBackdrop(DragBackdrop bd) {
        if (bd == null || bd.image() == null || bd.area() == null) {
            dragBackdrop = null;
            dragEnd = null;
            return;
        }
        Rectangle win = frame.getBounds();
        Rectangle screen = screenBounds();
        Rectangle want = outset(win).intersection(screen);
        BufferedImage sub = GlassKit.cropSubPlate(bd.image(), bd.area(), want);
        if (sub != null) {
            plate = sub;
            plateArea = want;
            veilAlpha = GlassKit.veilFor(plate);
            plateHi = null;
            plateHiSrc = null;
        }
        Rectangle spot = currentBallSpot();
        if (spot != null) {
            Rectangle union = outset(new Rectangle(win).union(spot));
            union.grow(MORPH_PLATE_MARGIN, MORPH_PLATE_MARGIN);
            union = union.intersection(bd.area());
            BufferedImage unionSub = GlassKit.cropSubPlate(bd.image(), bd.area(), union);
            if (unionSub != null) {
                float uVeil = GlassKit.veilFor(unionSub);
                morphPlate = unionSub;
                morphPlateArea = union;
                morphPlateVeil = uVeil;
                morphPlateHi = null;
                // 后台提前烘好并集设备图，让拖动后点收束同样 0ms 零卡顿
                double scale = GlassKit.scaleOf(this);
                int tintAlpha = tint().getAlpha();
                Rectangle uArea = new Rectangle(union);
                Thread preBake = new Thread(() -> {
                    BufferedImage baked = bakePlateHi(unionSub, uArea, scale, tintAlpha, uVeil);
                    SwingUtilities.invokeLater(() -> {
                        if (morphPlate == unionSub && !closing) {
                            morphPlateHi = baked;
                            morphPlateHiScale = scale;
                        }
                    });
                }, "todo-morph-prebake");
                preBake.setDaemon(true);
                preBake.start();
            }
        }
        dragBackdrop = null;
        dragEnd = null;
        dragDropPending = false;
        layerPlate = null;
    }

    /** 拖动中位置已更新：让毛玻璃实时跟随背后桌面平滑滚动。 */
    void onDragged() {
        if (GlassKit.GLASS) {
            repaint();                                   // 底图还没抓回来时也要重画：旧 plate 按新偏移贴，背景才不跟着窗口跑
        }
    }

    // ---------- 拖动位置合并 ----------
    private int dragX;                                    // 还欠着没落下去的目标位置
    private int dragY;
    private boolean dragPending;

    /**
     * 拖动中：只记目标位置，一个 EDT 排空周期内最多挪一次窗、画一次。
     *
     * <p>鼠标事件按硬件回报率来（125~1000Hz），每个事件都 setLocation + repaint 会把 EDT 灌满：
     * 位置消息堆在重绘前面，窗口先挪了十几下才画一帧，看起来就是「顿一下然后闪现」（用户 2026-12-09 录屏）。
     * 这里只记最新的目标位置，用一个 invokeLater 合并 —— 等这一批事件排完再挪一次、画一次，
     * 窗口位置和画面永远是同一拍的。
     */
    protected void dragTo(int x, int y) {
        dragX = x;
        dragY = y;
        if (dragPending) {
            return;
        }
        dragPending = true;
        long token = dragToken;
        SwingUtilities.invokeLater(() -> {
            if (token != dragToken || !dragPending) {
                return;
            }
            dragPending = false;
            if (!dragging) {
                return;                                   // 已经松手：最后那一次由 flushDrag 落过了
            }
            moveDragWindow();
        });
    }

    /** 松手前把还欠着的那一次移动落下去（否则 endDrag 按旧位置裁底图，玻璃会偏一格）。 */
    protected void flushDrag() {
        if (!dragPending) {
            return;
        }
        dragPending = false;
        moveDragWindow();
    }

    private void moveDragWindow() {
        if (frame.getX() == dragX && frame.getY() == dragY) {
            return;
        }
        if (dragCapture != null) {
            dragCapture.add(new Rectangle(dragX, dragY, frame.getWidth(), frame.getHeight()));
        }
        frame.setLocation(dragX, dragY);
        onDragged();
    }

    /** 松手后立即把新位置底图裁切提交为正式 plate，跨屏则后台补抓目标屏。 */
    void endDrag() {
        dragging = false;
        dragPreCapture = false;
        Rectangle screen = screenBounds();
        if (dragBackdrop != null && dragBackdrop.area().equals(screen)) {
            commitDragBackdrop(dragBackdrop);
            repaint();
            return;
        }
        dragEnd = frame.getBounds();
        if (dragRequestArea != null && !dragRequestArea.equals(screen)) {
            dragBackdrop = null;
            requestDragBackdrop(screen);
        }
        repaint();
    }

    void disposeWindow() {
        closing = true;
        shown = false;
        cancelMorphBackdrop();
        dragToken++;
        dragCapture = null;
        dragEnd = null;
        dragDropPending = false;
        dragPreCapture = false;
        dragPending = false;
        dragging = false;
        dragBackdrop = null;
        if (refreshTimer != null) {
            refreshTimer.stop();
        }
        stopLiveRefresh();
        frame.dispose();
    }
}
