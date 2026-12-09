package todo.ui;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.RenderingHints;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.Shape;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.ConvolveOp;
import java.awt.image.Kernel;
import java.awt.AWTException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 玻璃效果的公共零件：栅格常量、色阶、字体、模糊、投影、缓动。
 * 全部只用 JDK 自带类（Robot / ConvolveOp / Kernel / GradientPaint），不引第三方库。
 */
final class GlassKit {
    private GlassKit() {
    }

    // ---------- B1：8px 栅格（所有尺寸都是 4 或 8 的倍数） ----------
    static final int GRID = 8;
    static final int SHADOW = 12;        // A2：投影外扩 12px（窗口四周留出的边距）
    static final int OUTSET = 24;        // A1：截屏区域 = 窗口矩形 + 24px 外扩
    static final int BLUR_RADIUS = 20;   // A1：1/4 底图上的半径为 5，弱化壁纸边缘和背景文字
    static final int RADIUS_LIST = 20;   // A2：列表窗口圆角 20px
    static final int RADIUS_CTRL = 8;    // A2：按钮/方框圆角 6~10px，取 8（同时是 8 的倍数）
    static final int RADIUS_PILL = 16;   // 提示条圆角
    static final int ROW_H = 32;         // B2：行高 32
    static final int INDENT = 24;        // B2：每层缩进 24
    static final int PAD_L = 16;         // B2：行内左内边距 16
    static final int BOX = 16;           // B2：方框 16x16
    static final int GAP = 8;            // B2：方框与文字间距 8
    static final int BALL_D = 64;        // B3：悬浮球直径 64（设备像素 = 64 x 系统缩放系数）
    static final int BODY_PX = 14;       // A4：正文 14px
    static final int BALL_PX = 22;       // A4：球心数字 22px bold

    // ---------- 毛玻璃总开关 ----------
    // 必须放在色阶之前：下面 tone() 在静态初始化时就要读它，声明顺序靠后会读到 false。
    /**
     * 毛玻璃总开关，<b>默认开</b>：
     * <ul>
     *   <li>显示前直接截真背景；拖动时异步准备屏幕底图，遮挡区域不采样。
     *       底图始终按屏幕坐标绘制；松手保留同一采样网格，不重新插值或切换亮度。</li>
     *   <li>如需切回不透明纯色底：{@code -Dtodo.glass=off}。</li>
     *   <li>静止态实时刷新（{@code -Dtodo.glass.live=on}）默认关闭，保证静置 CPU ≈ 0%。</li>
     * </ul>
     */
    static final boolean GLASS = "on".equalsIgnoreCase(System.getProperty("todo.glass", "on"));
    /** 静止态实时刷新（默认关：保证静置 CPU ≈ 0%）。只有 GLASS 打开时才有意义。 */
    static final boolean GLASS_LIVE = GLASS && "on".equalsIgnoreCase(System.getProperty("todo.glass.live", "off"));

    // ---------- A3：只用白/黑两种叠加色阶，不引入彩色 ----------
    // 毛玻璃开着：叠白（把模糊背景提亮，行 hover / 方框 / 分隔线靠它露出来）。
    // 毛玻璃关掉：本体是不透明浅底，叠白等于看不见 —— 2026-12-08 23:11 用户报的「方框去哪里了」
    // 就是这么来的。所以实心模式下同一档改叠黑，强度按「在白底上要看得见」重新给。
    static final Color W8 = tone(20, 20);      // 毛玻璃：白 8%  / 实心：黑 8%
    static final Color W12 = tone(31, 28);     // 毛玻璃：白 12% / 实心：黑 11%
    static final Color W18 = new Color(255, 255, 255, 46);   // 白 18%：只给顶部高光用，实心模式不画（见 GlassWindow.paintHighlight）
    static final Color W24 = tone(61, 38);     // 毛玻璃：白 24% / 实心：黑 15%
    static final Color W35 = tone(89, 56);     // 毛玻璃：白 35% / 实心：黑 22%
    static final Color W55 = tone(140, 102);   // 毛玻璃：白 55% / 实心：黑 40%
    static final Color B20 = new Color(0, 0, 0, 51);         // 黑 20%
    static final Color CLEAR = new Color(255, 255, 255, 0);  // 渐变的透明端
    static final Color BODY_TEXT = new Color(0x1B, 0x1B, 0x1F);       // 正文不透出背景
    static final Color SECONDARY = new Color(0x1B, 0x1B, 0x1F, 205);
    static final Color CONTROL_STROKE = new Color(0x1B, 0x1B, 0x1F, 100); // 浅磨砂底上的控件轮廓

    /** 叠加色：毛玻璃开 → 白；关（不透明浅底）→ 黑。alpha 分开给。 */
    private static Color tone(int whiteAlpha, int blackAlpha) {
        return GLASS ? new Color(255, 255, 255, whiteAlpha) : new Color(0, 0, 0, blackAlpha);
    }

    // ---------- A1：白色玻璃底的 alpha（随背景亮度自适应） ----------
    static final float VEIL_MIN = 0.38f;       // 浅底也压淡背景细节，保留毛玻璃感
    static final float VEIL_MAX = 0.72f;       // 深色壁纸上增加白底，保持文字对比度
    static final float VEIL_FALLBACK = 0.88f;  // 无可靠采样时用浅磨砂，不放大旧图
    static final boolean FIXED_VEIL = Boolean.getBoolean("todo.glass.fixedVeil");   // 调试：强制规格值
    static final boolean DEBUG = Boolean.getBoolean("todo.ui.debug");               // 调试：打印几何与玻璃信息

    /** 不透明本体：上浅、下略深一点点，避免一大块死白（只在 GLASS 关掉时用）。 */
    static final Color SOLID_TOP = new Color(0xFB, 0xFB, 0xFC);
    static final Color SOLID_BOTTOM = new Color(0xF1, 0xF2, 0xF5);
    /** 不透明本体的边界发丝线（黑 10%）：白描边在不透明浅底上看不见，边界靠它和投影收住。 */
    static final Color SOLID_STROKE = new Color(0, 0, 0, 26);

    /**
     * 按模糊背景的平均亮度决定白色底色 alpha：
     * 平均亮度 >= 200 用 VEIL_MIN；<= 60 用 VEIL_MAX；中间线性过渡。
     * 只用白色叠加，不引入彩色；正文始终是 A3 规定的近黑 #1B1B1F。
     */
    static float veilFor(BufferedImage img) {
        if (FIXED_VEIL || img == null) {
            return VEIL_MIN;
        }
        return veilForBox(img, 0, 0, img.getWidth(), img.getHeight());
    }

    /**
     * 按整屏底图里「窗口当前覆盖的那一块」的平均亮度决定白色底色 alpha（拖动期用）：
     * 拖过浅色壁纸与深色窗口时，文字对比度同步自适应。
     */
    static float veilForRegion(BufferedImage img, Rectangle imgArea, Rectangle win) {
        if (FIXED_VEIL || img == null || imgArea == null || win == null
                || imgArea.width <= 0 || imgArea.height <= 0) {
            return VEIL_MIN;
        }
        int iw = img.getWidth();
        int ih = img.getHeight();
        int x0 = Math.max(0, (int) Math.floor((win.x - imgArea.x) * (double) iw / imgArea.width));
        int y0 = Math.max(0, (int) Math.floor((win.y - imgArea.y) * (double) ih / imgArea.height));
        int x1 = Math.min(iw, (int) Math.ceil((win.x + win.width - imgArea.x) * (double) iw / imgArea.width));
        int y1 = Math.min(ih, (int) Math.ceil((win.y + win.height - imgArea.y) * (double) ih / imgArea.height));
        if (x1 <= x0 || y1 <= y0) {
            return veilFor(img);
        }
        return veilForBox(img, x0, y0, x1, y1);
    }

    private static float veilForBox(BufferedImage img, int x0, int y0, int x1, int y1) {
        int step = Math.max(1, Math.min(x1 - x0, y1 - y0) / 24);   // 最多约 24x24 个采样点
        long sum = 0;
        int n = 0;
        for (int y = y0; y < y1; y += step) {
            for (int x = x0; x < x1; x += step) {
                int p = img.getRGB(x, y);
                sum += ((p >> 16) & 255) * 299L / 1000 + ((p >> 8) & 255) * 587L / 1000 + (p & 255) * 114L / 1000;
                n++;
            }
        }
        int luma = n == 0 ? 200 : (int) (sum / n);
        float t = Math.max(0f, Math.min(1f, (200 - luma) / 140f));
        return VEIL_MIN + t * (VEIL_MAX - VEIL_MIN);
    }

    // ---------- A4：字体 ----------
    private static final String[] FONT_NAMES = { "Microsoft YaHei UI", "微软雅黑" };

    /** 1pt == 1 逻辑像素；设备像素 = px x 系统缩放系数（JDK 的 HiDPI 变换自动处理）。 */
    static Font font(int px, boolean bold) {
        int style = bold ? Font.BOLD : Font.PLAIN;
        for (String name : FONT_NAMES) {
            Font f = new Font(name, style, px);
            if (f.getFamily().equalsIgnoreCase(name)) {
                return f;                      // 真的装了这个字体才用
            }
        }
        return new Font(Font.SANS_SERIF, style, px);   // 都找不到：退回无衬线
    }

    // ---------- A2：抗锯齿全开 ----------
    static void hints(Graphics2D g2) {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        // 玻璃底是半透明的，LCD 子像素抗锯齿会出彩边，所以取 DEFAULT（灰度）
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
    }

    // ---------- A1：真模糊（可分离 1D 高斯卷积，边界复制 + 投影用零填充） ----------
    /** 同一半径的 2D 卷积算子缓存（仅投影蒙版零填充路径用）。 */
    private static final Map<Integer, ConvolveOp> CONVOLVE = new HashMap<>();

    /** 同一半径的 1D 归一化高斯核缓存（背景模糊用：非负权重之和恒为 1，绝不溢出变色）。 */
    private static final Map<Integer, float[]> GAUSSIAN_1D = new ConcurrentHashMap<>();

    /** 自测计数：模糊重算次数（-Dtodo.ui.debug 时打印）。 */
    static int blurBuilds;

    /** 自测计数：投影贴图重算次数。 */
    static int shadowBuilds;

    /**
     * 先降到 1/4 分辨率（核半径同步 /4），模糊完由绘制端放大回去：
     * 观感半径不变，耗时约为全分辨率的十六分之一。
     * 背景模糊使用边界复制（clamp）的两趟可分离 1D 高斯核，屏幕边缘不会发黑/半透明，
     * 且输出恒为不透明 RGB（权重非负归一化，数学上不可能出现溢出或彩虹色）。
     */
    static BufferedImage blur(BufferedImage src, int radius) {
        int w = Math.max(1, src.getWidth() / 4);
        int h = Math.max(1, src.getHeight() / 4);
        BufferedImage small = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = small.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        return blurQuarter(small, radius);
    }

    /**
     * 模糊一张已经是 1/4 分辨率的背景图（{@link #blur} 的后半段）。
     * 采用水平 + 垂直两趟可分离 1D 高斯卷积 + 边界复制（clamp）：
     * <ul>
     *   <li>比 2D ConvolveOp 快约 3.5 倍（拖动期整屏 1/4 底图仅 2~4ms）；</li>
     *   <li>边缘向外复制最近像素而非填透明黑，贴近屏幕四边时不会出现发暗暗边；</li>
     *   <li>每个像素都是合法输入像素的凸组合（权值 ≥ 0 且和为 1），绝不产生越界/彩虹伪影。</li>
     * </ul>
     */
    static BufferedImage blurQuarter(BufferedImage small, int radius) {
        int w = small.getWidth();
        int h = small.getHeight();
        int r = Math.max(1, radius / 4);
        blurBuilds++;
        if (DEBUG) {
            System.out.println("[todo.ui] blur #" + blurBuilds + " r=" + r + " " + w + "x" + h);
        }
        float[] k = gaussian1D(r);
        int[] src = new int[w * h];
        small.getRGB(0, 0, w, h, src, 0, w);

        float[] tmpR = new float[w * h];
        float[] tmpG = new float[w * h];
        float[] tmpB = new float[w * h];

        for (int y = 0; y < h; y++) {
            int rowOff = y * w;
            for (int x = 0; x < w; x++) {
                float sr = 0f;
                float sg = 0f;
                float sb = 0f;
                for (int d = -r; d <= r; d++) {
                    int sx = x + d;
                    if (sx < 0) {
                        sx = 0;
                    } else if (sx >= w) {
                        sx = w - 1;
                    }
                    int p = src[rowOff + sx];
                    float wt = k[d + r];
                    sr += ((p >> 16) & 0xFF) * wt;
                    sg += ((p >> 8) & 0xFF) * wt;
                    sb += (p & 0xFF) * wt;
                }
                int idx = rowOff + x;
                tmpR[idx] = sr;
                tmpG[idx] = sg;
                tmpB[idx] = sb;
            }
        }

        int[] dst = new int[w * h];
        for (int y = 0; y < h; y++) {
            int rowOff = y * w;
            for (int x = 0; x < w; x++) {
                float sr = 0f;
                float sg = 0f;
                float sb = 0f;
                for (int d = -r; d <= r; d++) {
                    int sy = y + d;
                    if (sy < 0) {
                        sy = 0;
                    } else if (sy >= h) {
                        sy = h - 1;
                    }
                    int idx = sy * w + x;
                    float wt = k[d + r];
                    sr += tmpR[idx] * wt;
                    sg += tmpG[idx] * wt;
                    sb += tmpB[idx] * wt;
                }
                dst[rowOff + x] = 0xFF000000
                        | (clamp255(Math.round(sr)) << 16)
                        | (clamp255(Math.round(sg)) << 8)
                        | clamp255(Math.round(sb));
            }
        }

        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        out.setRGB(0, 0, w, h, dst, 0, w);
        return out;
    }

    /** 投影蒙版专用模糊：四周按零（全黑）填充再卷积，保证阴影尾巴自然衰减到 0。 */
    private static BufferedImage blurZeroPad(BufferedImage src, int radius) {
        int w = Math.max(1, src.getWidth() / 4);
        int h = Math.max(1, src.getHeight() / 4);
        BufferedImage small = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = small.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        int r = Math.max(1, radius / 4);
        blurBuilds++;
        if (DEBUG) {
            System.out.println("[todo.ui] blur(mask) #" + blurBuilds + " r=" + r + " " + w + "x" + h);
        }
        BufferedImage padded = new BufferedImage(w + 2 * r, h + 2 * r, BufferedImage.TYPE_INT_ARGB);
        Graphics2D pg = padded.createGraphics();
        pg.drawImage(small, r, r, null);
        pg.dispose();
        BufferedImage conv = convolve(r).filter(padded, null);
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D og = out.createGraphics();
        og.drawImage(conv, 0, 0, w, h, r, r, r + w, r + h, null);
        og.dispose();
        return out;
    }

    /** 归一化的 1D 高斯核。 */
    private static float[] gaussian1D(int r) {
        return GAUSSIAN_1D.computeIfAbsent(r, k -> {
            int n = 2 * k + 1;
            float[] data = new float[n];
            double sigma = Math.max(0.5, k / 2.0);
            double sum = 0;
            for (int i = 0; i < n; i++) {
                double d = i - k;
                double v = Math.exp(-(d * d) / (2.0 * sigma * sigma));
                data[i] = (float) v;
                sum += v;
            }
            for (int i = 0; i < n; i++) {
                data[i] /= (float) sum;
            }
            return data;
        });
    }

    /**
     * 把原图（覆盖 srcArea）中对应 dstArea 的子区域按 1/4 逻辑分辨率双线性裁出来。
     * 用于：拖动松手时直接从全屏底图切出窗口底图、展开形变结束时从并集底图切出终点底图，
     * 避免二次截屏、避免闪屏，也避免 1/4 像素对齐跳变。
     */
    static BufferedImage cropSubPlate(BufferedImage src, Rectangle srcArea, Rectangle dstArea) {
        if (src == null || srcArea == null || dstArea == null
                || srcArea.width <= 0 || srcArea.height <= 0
                || dstArea.width < 4 || dstArea.height < 4) {
            return null;
        }
        int sw = src.getWidth();
        int sh = src.getHeight();
        int dw = Math.max(1, dstArea.width / 4);
        int dh = Math.max(1, dstArea.height / 4);
        int[] srcPx = new int[sw * sh];
        src.getRGB(0, 0, sw, sh, srcPx, 0, sw);
        int[] dstPx = new int[dw * dh];
        for (int y = 0; y < dh; y++) {
            double ly = dstArea.y + (y + 0.5) * dstArea.height / (double) dh;
            double sy = (ly - srcArea.y) * sh / (double) srcArea.height - 0.5;
            if (sy < 0) {
                sy = 0;
            } else if (sy > sh - 1) {
                sy = sh - 1;
            }
            int y0 = (int) sy;
            int y1 = Math.min(sh - 1, y0 + 1);
            float ty = (float) (sy - y0);
            int rowOff = y * dw;
            for (int x = 0; x < dw; x++) {
                double lx = dstArea.x + (x + 0.5) * dstArea.width / (double) dw;
                double sx = (lx - srcArea.x) * sw / (double) srcArea.width - 0.5;
                if (sx < 0) {
                    sx = 0;
                } else if (sx > sw - 1) {
                    sx = sw - 1;
                }
                int x0 = (int) sx;
                int x1 = Math.min(sw - 1, x0 + 1);
                float tx = (float) (sx - x0);
                dstPx[rowOff + x] = sampleBilinearRgb(srcPx, sw, x0, y0, x1, y1, tx, ty);
            }
        }
        BufferedImage out = new BufferedImage(dw, dh, BufferedImage.TYPE_INT_RGB);
        out.setRGB(0, 0, dw, dh, dstPx, 0, dw);
        return out;
    }

    /**
     * 把窗口拖动前已有的干净局部底图（patch，覆盖 patchArea）羽化融回全屏模糊底图（backdrop，覆盖 backdropArea）
     * 中窗口原本所在的矩形（winRect）内：这样即使只拖动几像素与原位置重叠，重叠处仍是真实背景而不是洞外推色。
     */
    static void blendPatch(BufferedImage backdrop, Rectangle backdropArea,
                           BufferedImage patch, Rectangle patchArea, Rectangle winRect) {
        if (backdrop == null || backdropArea == null || patch == null || patchArea == null || winRect == null
                || backdropArea.width <= 0 || backdropArea.height <= 0
                || patchArea.width <= 0 || patchArea.height <= 0) {
            return;
        }
        Rectangle r = winRect.intersection(backdropArea).intersection(patchArea);
        if (r.width < 4 || r.height < 4) {
            return;
        }
        int bw = backdrop.getWidth();
        int bh = backdrop.getHeight();
        int pw = patch.getWidth();
        int ph = patch.getHeight();
        int rx0 = Math.max(0, (int) Math.floor((r.x - backdropArea.x) * (double) bw / backdropArea.width));
        int ry0 = Math.max(0, (int) Math.floor((r.y - backdropArea.y) * (double) bh / backdropArea.height));
        int rx1 = Math.min(bw, (int) Math.ceil((r.x + r.width - backdropArea.x) * (double) bw / backdropArea.width));
        int ry1 = Math.min(bh, (int) Math.ceil((r.y + r.height - backdropArea.y) * (double) bh / backdropArea.height));
        if (rx1 <= rx0 || ry1 <= ry0) {
            return;
        }
        int[] patchPx = new int[pw * ph];
        patch.getRGB(0, 0, pw, ph, patchPx, 0, pw);
        int rw = rx1 - rx0;
        int rh = ry1 - ry0;
        int[] bgPx = new int[rw * rh];
        backdrop.getRGB(rx0, ry0, rw, rh, bgPx, 0, rw);
        for (int y = ry0; y < ry1; y++) {
            double ly = backdropArea.y + (y + 0.5) * backdropArea.height / (double) bh;
            double py = (ly - patchArea.y) * ph / (double) patchArea.height - 0.5;
            if (py < 0) {
                py = 0;
            } else if (py > ph - 1) {
                py = ph - 1;
            }
            int py0 = (int) py;
            int py1 = Math.min(ph - 1, py0 + 1);
            float ty = (float) (py - py0);
            int dy = Math.min(y - ry0, ry1 - 1 - y);
            int rowOff = (y - ry0) * rw;
            for (int x = rx0; x < rx1; x++) {
                double lx = backdropArea.x + (x + 0.5) * backdropArea.width / (double) bw;
                double px = (lx - patchArea.x) * pw / (double) patchArea.width - 0.5;
                if (px < 0) {
                    px = 0;
                } else if (px > pw - 1) {
                    px = pw - 1;
                }
                int px0 = (int) px;
                int px1 = Math.min(pw - 1, px0 + 1);
                float tx = (float) (px - px0);
                int pp = sampleBilinearRgb(patchPx, pw, px0, py0, px1, py1, tx, ty);
                int dx = Math.min(x - rx0, rx1 - 1 - x);
                float w = Math.min(1f, (Math.min(dx, dy) + 1f) / 3f);
                int bp = bgPx[rowOff + (x - rx0)];
                int rr = clamp255(Math.round(((bp >> 16) & 0xFF) * (1f - w) + ((pp >> 16) & 0xFF) * w));
                int gg = clamp255(Math.round(((bp >> 8) & 0xFF) * (1f - w) + ((pp >> 8) & 0xFF) * w));
                int bb = clamp255(Math.round((bp & 0xFF) * (1f - w) + (pp & 0xFF) * w));
                bgPx[rowOff + (x - rx0)] = 0xFF000000 | (rr << 16) | (gg << 8) | bb;
            }
        }
        backdrop.setRGB(rx0, ry0, rw, rh, bgPx, 0, rw);
    }

    private static int sampleBilinearRgb(int[] px, int w, int x0, int y0, int x1, int y1, float tx, float ty) {
        int c00 = px[y0 * w + x0];
        int c10 = px[y0 * w + x1];
        int c01 = px[y1 * w + x0];
        int c11 = px[y1 * w + x1];
        float w00 = (1f - tx) * (1f - ty);
        float w10 = tx * (1f - ty);
        float w01 = (1f - tx) * ty;
        float w11 = tx * ty;
        int r = clamp255(Math.round(((c00 >> 16) & 0xFF) * w00 + ((c10 >> 16) & 0xFF) * w10
                + ((c01 >> 16) & 0xFF) * w01 + ((c11 >> 16) & 0xFF) * w11));
        int g = clamp255(Math.round(((c00 >> 8) & 0xFF) * w00 + ((c10 >> 8) & 0xFF) * w10
                + ((c01 >> 8) & 0xFF) * w01 + ((c11 >> 8) & 0xFF) * w11));
        int b = clamp255(Math.round((c00 & 0xFF) * w00 + (c10 & 0xFF) * w10
                + (c01 & 0xFF) * w01 + (c11 & 0xFF) * w11));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** 拖动底图里被窗口遮过的位置不可信：中心透明，边缘羽化；不显示补洞猜出的黑边。 */
    static BufferedImage maskDragBackdrop(BufferedImage blurred, int shotW, int shotH,
                                           List<Rectangle> holes, float veil) {
        int w = blurred.getWidth();
        int h = blurred.getHeight();
        BufferedImage safe = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB_PRE);
        Graphics2D g = safe.createGraphics();
        try {
            g.drawImage(blurred, 0, 0, null);
            g.setColor(new Color(255, 255, 255, Math.round(veil * 255)));
            g.fillRect(0, 0, w, h);
            double sx = (double) w / shotW;
            double sy = (double) h / shotH;
            // 先淡化边界，再挖中心；重叠处透明度只会下降，不会把遮挡像素盖回来。
            for (int band = 3; band >= 0; band--) {
                g.setComposite(AlphaComposite.getInstance(AlphaComposite.DST_OUT, band == 0 ? 1f : .28f));
                for (Rectangle hole : holes) {
                    int left = (int) Math.floor((hole.x - BLUR_RADIUS) * sx) - band;
                    int top = (int) Math.floor((hole.y - BLUR_RADIUS) * sy) - band;
                    int right = (int) Math.ceil((hole.x + hole.width + BLUR_RADIUS) * sx) + band;
                    int bottom = (int) Math.ceil((hole.y + hole.height + BLUR_RADIUS) * sy) + band;
                    g.setColor(Color.WHITE);
                    g.fillRect(left, top, right - left, bottom - top);
                }
            }
        } finally {
            g.dispose();
        }
        return safe;
    }

    // ---------- A1：显示中的重截 —— 把窗口自己挖掉，用窗外一圈的真背景向内填（pull-push） ----------
    /** pull-push 金字塔的一级：w×h 的颜色（r/g/b）与权重 a（这一格有多少真背景）。 */
    private static final class Level {
        final int w;
        final int h;
        final float[] r;
        final float[] g;
        final float[] b;
        final float[] a;

        Level(int w, int h, float[] r, float[] g, float[] b, float[] a) {
            this.w = w;
            this.h = h;
            this.r = r;
            this.g = g;
            this.b = b;
            this.a = a;
        }
    }

    /**
     * 把「洞」用洞外的真背景补平，输出 1/4 分辨率的图（给 {@link #blurQuarter} 用）。
     *
     * <p>洞 = 窗口自己（和球窗）在截屏里的矩形。窗口显示时截屏必然拍到自己：
     * 旧做法把窗口压到 3% 不透明度、靠前后两张截屏反推背景，合成器一慢就反推出窗口自己的像素
     * （面板文字整片重影，用户 2026-12-08 20:34 的录屏）。这里不再动不透明度，而是直接把窗口矩形
     * 挖掉，用窗外那一圈真背景向内插值 —— 洞里是平滑过渡、不是窗口背后精确的内容，
     * 但永远不会是窗口自己，也就没有重影和彩虹。
     *
     * <p>做法是 pull-push：先在 1/4 网格上统计每个格子有多少洞外像素（权重 a），把金字塔往上推
     * （每级 2×2 合并，权重大的说了算），再从最粗一级往回填（洞里的格子用上一级的双线性插值）。
     *
     * @param holes 洞在 src 里的矩形（会裁到 src 范围内）；空 = 不挖
     * @return 1/4 分辨率的已填图；整张图都在洞里（窗外一圈一个像素都没有）时返回 null
     */
    static BufferedImage fillHoleQuarter(BufferedImage src, Rectangle... holes) {
        int sw = src.getWidth();
        int sh = src.getHeight();
        int w = Math.max(1, sw / 4);
        int h = Math.max(1, sh / 4);
        Rectangle bounds = new Rectangle(0, 0, sw, sh);
        Rectangle[] hs = new Rectangle[holes.length];
        int nh = 0;
        for (Rectangle hole : holes) {
            if (hole == null) {
                continue;
            }
            Rectangle c = hole.intersection(bounds);
            if (c.width > 0 && c.height > 0) {
                hs[nh++] = c;
            }
        }
        float[] accR = new float[w * h];
        float[] accG = new float[w * h];
        float[] accB = new float[w * h];
        float[] accN = new float[w * h];
        int[] row = new int[sw];
        long valid = 0;
        Rectangle[] active = new Rectangle[nh];
        for (int y = 0; y < sh; y++) {
            int na = 0;
            for (int i = 0; i < nh; i++) {
                Rectangle r = hs[i];
                if (y >= r.y && y < r.y + r.height) {
                    active[na++] = r;
                }
            }
            src.getRGB(0, y, sw, 1, row, 0, sw);
            int rowBase = Math.min(h - 1, y / 4) * w;
            for (int x = 0; x < sw; x++) {
                int skipTo = -1;
                for (int i = 0; i < na; i++) {
                    Rectangle r = active[i];
                    if (x >= r.x && x < r.x + r.width) {
                        skipTo = Math.max(skipTo, r.x + r.width);
                    }
                }
                if (skipTo >= 0) {
                    x = skipTo - 1;
                    continue;                             // 洞里的像素：不算（不采窗口自己与球窗）
                }
                int p = row[x];
                int i = rowBase + Math.min(w - 1, x / 4);
                accR[i] += (p >> 16) & 255;
                accG[i] += (p >> 8) & 255;
                accB[i] += p & 255;
                accN[i] += 1;
            }
        }
        float[] r0 = new float[w * h];
        float[] g0 = new float[w * h];
        float[] b0 = new float[w * h];
        float[] a0 = new float[w * h];
        for (int i = 0; i < w * h; i++) {
            if (accN[i] > 0) {
                r0[i] = accR[i] / accN[i];
                g0[i] = accG[i] / accN[i];
                b0[i] = accB[i] / accN[i];
                a0[i] = Math.min(1f, accN[i] / 16f);     // 1/4 格子最多 4×4 = 16 个源像素
                valid++;
            }
        }
        if (valid == 0) {
            return null;                                 // 窗外一圈一个像素都没有：这一轮作废
        }

        // push：一路合并到 1×1（权重大的格子说了算，权重累加封顶 1）
        List<Level> levels = new ArrayList<>();
        levels.add(new Level(w, h, r0, g0, b0, a0));
        int cw = w;
        int ch = h;
        float[] cr = r0;
        float[] cg = g0;
        float[] cb = b0;
        float[] ca = a0;
        while (cw > 1 || ch > 1) {
            int nw = Math.max(1, (cw + 1) / 2);
            int nh2 = Math.max(1, (ch + 1) / 2);
            float[] nr = new float[nw * nh2];
            float[] ng = new float[nw * nh2];
            float[] nb = new float[nw * nh2];
            float[] na = new float[nw * nh2];
            for (int y = 0; y < nh2; y++) {
                for (int x = 0; x < nw; x++) {
                    float sa = 0;
                    float sr = 0;
                    float sg = 0;
                    float sb = 0;
                    for (int dy = 0; dy < 2; dy++) {
                        int sy = Math.min(ch - 1, 2 * y + dy);
                        for (int dx = 0; dx < 2; dx++) {
                            int sx = Math.min(cw - 1, 2 * x + dx);
                            int si = sy * cw + sx;
                            float wa = ca[si];
                            sa += wa;
                            sr += wa * cr[si];
                            sg += wa * cg[si];
                            sb += wa * cb[si];
                        }
                    }
                    int ni = y * nw + x;
                    if (sa > 0) {
                        nr[ni] = sr / sa;
                        ng[ni] = sg / sa;
                        nb[ni] = sb / sa;
                        na[ni] = Math.min(1f, sa);
                    }
                }
            }
            cw = nw;
            ch = nh2;
            cr = nr;
            cg = ng;
            cb = nb;
            ca = na;
            levels.add(new Level(cw, ch, cr, cg, cb, ca));
        }

        // pull：从最粗一级往回填，权重不足 1 的格子用上一级的双线性插值补上
        for (int li = levels.size() - 2; li >= 0; li--) {
            Level cur = levels.get(li);
            Level par = levels.get(li + 1);
            for (int y = 0; y < cur.h; y++) {
                float fy = Math.max(0f, Math.min(par.h - 1f, (y + 0.5f) / 2f - 0.5f));
                int y0 = (int) fy;
                int y1 = Math.min(par.h - 1, y0 + 1);
                float ty = fy - y0;
                for (int x = 0; x < cur.w; x++) {
                    int i = y * cur.w + x;
                    float own = cur.a[i];
                    if (own >= 1f) {
                        continue;                       // 这一格全是真背景：不动
                    }
                    float fx = Math.max(0f, Math.min(par.w - 1f, (x + 0.5f) / 2f - 0.5f));
                    int x0 = (int) fx;
                    int x1 = Math.min(par.w - 1, x0 + 1);
                    float tx = fx - x0;
                    float pr = bilinear(par.r, par.w, x0, y0, x1, y1, tx, ty);
                    float pg2 = bilinear(par.g, par.w, x0, y0, x1, y1, tx, ty);
                    float pb = bilinear(par.b, par.w, x0, y0, x1, y1, tx, ty);
                    cur.r[i] = own * cur.r[i] + (1f - own) * pr;
                    cur.g[i] = own * cur.g[i] + (1f - own) * pg2;
                    cur.b[i] = own * cur.b[i] + (1f - own) * pb;
                    cur.a[i] = 1f;
                }
            }
        }

        Level finest = levels.get(0);
        BufferedImage out = new BufferedImage(finest.w, finest.h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < finest.h; y++) {
            for (int x = 0; x < finest.w; x++) {
                int i = y * finest.w + x;
                out.setRGB(x, y, (clamp255(Math.round(finest.r[i])) << 16)
                        | (clamp255(Math.round(finest.g[i])) << 8)
                        | clamp255(Math.round(finest.b[i])));
            }
        }
        return out;
    }

    /** 双线性取样（x0/y0 是取整后的左上格，x1/y1 是右下格，tx/ty 是小数部分）。 */
    private static float bilinear(float[] v, int w, int x0, int y0, int x1, int y1, float tx, float ty) {
        float top = v[y0 * w + x0] * (1f - tx) + v[y0 * w + x1] * tx;
        float bottom = v[y1 * w + x0] * (1f - tx) + v[y1 * w + x1] * tx;
        return top * (1f - ty) + bottom * ty;
    }

    private static int clamp255(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }


    /** 取（没有就建）半径 r 的高斯卷积算子。 */
    private static ConvolveOp convolve(int r) {
        // 注意：ConvolveOp 只有 EDGE_NO_OP / EDGE_ZERO_FILL 两种边界处理，没有「向外复制」。
        // EDGE_NO_OP 的语义是「离边不足 r 像素的那一圈原样拷贝、不做卷积」——
        // 所以 blur() 里必须先给图垫 r 像素再卷积，否则贴图边缘那一圈根本没被模糊。
        return CONVOLVE.computeIfAbsent(r, k -> new ConvolveOp(
                new Kernel(2 * k + 1, 2 * k + 1, gaussian(k)), ConvolveOp.EDGE_NO_OP, null));
    }

    /** 归一化的高斯核：核内权重加起来正好是 1，模糊后整体亮度不变。 */
    private static float[] gaussian(int r) {
        int n = 2 * r + 1;
        float[] data = new float[n * n];
        double sigma = r / 2.0;
        double sum = 0;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                double dx = x - r;
                double dy = y - r;
                double v = Math.exp(-(dx * dx + dy * dy) / (2 * sigma * sigma));
                data[y * n + x] = (float) v;
                sum += v;
            }
        }
        for (int i = 0; i < data.length; i++) {
            data[i] /= (float) sum;
        }
        return data;
    }

    // ---------- A2：投影（预先模糊好的贴图，不是多圈描边） ----------
    /**
     * body 是玻璃本体在窗口里的形状（已含 12px 边距，逻辑像素）。
     * 返回的图按<b>设备像素</b>分辨率生成（winW*scale x winH*scale），绘制端要用 identity 变换 1:1 贴。
     * 为什么按设备像素：窗口的 Graphics 自带 1.25/1.5 倍缩放，逻辑分辨率的贴图会被二次重采样，
     * 本体挖洞的抗锯齿边缘会被糊掉一圈。
     */
    static BufferedImage shadow(Shape body, int winW, int winH, double scale) {
        shadowBuilds++;
        int dw = Math.max(1, (int) Math.ceil(winW * scale));
        int dh = Math.max(1, (int) Math.ceil(winH * scale));
        // ① 不透明灰度蒙版：本体填白，其余保持黑。
        //    用灰度而不是直接画「黑 20%」再模糊：模糊后的灰度就是「阴影强度」，
        //    换算成 alpha 时可以把边缘峰值精确钉在 A3 的黑 20%（见 ③），尾巴自然衰减到 0。
        //    （投影曾经整圈消失，真因是卷积的边界处理用了 EDGE_NO_OP，见 convolve()。）
        BufferedImage mask = new BufferedImage(dw, dh, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = mask.createGraphics();
        g.scale(scale, scale);                  // 之后都用逻辑坐标画
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(Color.WHITE);
        g.fill(body);
        g.dispose();
        // 外扩 12px 是逻辑尺寸：换算成设备像素半径，blurZeroPad() 内部再按 1/4 降采样折算核半径
        int radius = Math.max(4, (int) Math.round(12 * scale / 4.0) * 4);
        BufferedImage out = blurZeroPad(mask, radius);
        // ② 放大回全分辨率（洞要在全分辨率上挖，边缘才是抗锯齿的、和本体圆角严丝合缝）。
        BufferedImage full = new BufferedImage(dw, dh, BufferedImage.TYPE_INT_ARGB);
        Graphics2D f = full.createGraphics();
        f.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        f.drawImage(out, 0, 0, dw, dh, null);
        f.dispose();
        // ③ 灰度 → 「黑 + alpha」。A3：投影只用黑 20%，其余是它衰减出来的尾巴。
        //    蒙版被高斯模糊后，边缘正上方的灰度约 50%，乘 2 让边缘峰值正好落在 B20，
        //    再往外 12px 平滑衰减到 0（alpha=0，完全透明，不占内存画面）。
        int peak = B20.getAlpha();
        int[] row = new int[dw];
        for (int y = 0; y < dh; y++) {
            full.getRGB(0, y, dw, 1, row, 0, dw);
            for (int x = 0; x < dw; x++) {
                int red = (row[x] >> 16) & 0xFF;          // 蒙版是灰度，R=G=B
                int a = Math.min(peak, (red * 2 * peak + 127) / 255);
                row[x] = a << 24;                          // RGB 全 0 = 黑，alpha = 衰减后的强度
            }
            full.setRGB(0, y, dw, 1, row, 0, dw);
        }
        // ④ 本体内部挖空：玻璃里面不需要阴影。
        Graphics2D c = full.createGraphics();
        c.scale(scale, scale);                  // 之后用逻辑坐标挖洞
        c.setComposite(AlphaComposite.Clear);
        c.fill(body);
        c.dispose();
        if (DEBUG) {
            System.out.println("[todo.ui] shadow #" + shadowBuilds + " " + winW + "x" + winH
                    + " device=" + dw + "x" + dh);
        }
        return full;
    }

    // ---------- B5：缓动（全部纯函数，t 一律先夹到 [0,1]） ----------
    static double easeOutCubic(double t) {
        double u = 1 - Math.max(0, Math.min(1, t));
        return 1 - u * u * u;
    }

    /** 夹到 [lo, hi]。 */
    static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** 线性插值：t=0 → a，t=1 → b。 */
    static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    /**
     * 回弹缓动（标准 easeOutBack）：t=0 → 0，t=1 → 1，中途冲过 1 再落回来。
     * 过冲幅度只由 s 决定：s=1.0 → 3.7%，s=1.15 → 4.9%，s=1.3 → 6.2%。
     */
    static double easeOutBack(double t, double s) {
        double u = clamp(t, 0, 1) - 1;
        return 1 + (s + 1) * u * u * u + s * u * u;
    }

    /** 两头慢、中间快：t=0 → 0，t=1 → 1。 */
    static double easeInOutCubic(double t) {
        double u = clamp(t, 0, 1);
        return u < 0.5 ? 4 * u * u * u : 1 - Math.pow(-2 * u + 2, 3) / 2;
    }

    /** 起步慢、越走越快：t=0 → 0，t=1 → 1。 */
    static double easeInQuad(double t) {
        double u = clamp(t, 0, 1);
        return u * u;
    }

    /**
     * 尺寸通道的回弹强度。标准 easeOutBack 在 s=1.3 时过冲 6.2%，超出「轻微过冲 3~5%」的目标，
     * 所以这里取 1.15（过冲 4.9%，落在区间内）。要 1.3 就改这一行。
     */
    static final double OVERSHOOT_S = 1.15;

    /** B1：向上取到 8 的倍数。 */
    static int toGrid(int v) {
        return ((v + GRID - 1) / GRID) * GRID;
    }

    /** B6：系统缩放系数（诊断用；所有布局都用逻辑单位，缩放交给 JDK 的默认变换）。 */
    static double scaleOf(Component c) {
        GraphicsConfiguration gc = c == null ? null : c.getGraphicsConfiguration();
        return gc == null ? 1 : gc.getDefaultTransform().getScaleX();
    }

    // ---------- 截屏与降级 ----------
    /** 自测开关：-Dtodo.glass.noRobot=true 强制走降级分支。 */
    static final boolean NO_ROBOT = Boolean.getBoolean("todo.glass.noRobot");

    private static Robot robot;
    private static Robot workerRobot;
    private static Robot warmRobot;
    private static final Object WORKER_ROBOT_LOCK = new Object();
    private static final Object WARM_ROBOT_LOCK = new Object();
    private static boolean degraded;
    private static String degradedWhy = "";
    private static int slowCount;

    static Robot robot() {
        if (!GLASS) {
            return null;                                  // 毛玻璃关掉：一次屏都不截（见 GLASS）
        }
        if (robot == null && !NO_ROBOT && !degraded) {
            try {
                robot = new Robot();
            } catch (AWTException | RuntimeException e) {
                degrade("Robot 截屏不可用：" + e);
            }
        }
        return robot;
    }

    /** 后台线程复用同一个 Robot 截屏：避免每次点击/拖动新建原生 Robot 带来 ~20ms 冷启动开销。 */
    static BufferedImage captureScreenOffEdt(Rectangle area) throws AWTException {
        synchronized (WORKER_ROBOT_LOCK) {
            if (workerRobot == null) {
                workerRobot = new Robot();
            }
            return workerRobot.createScreenCapture(area);
        }
    }

    // ---------- 全屏无遮挡原始底图缓存（彻底消除拖动后 fillHoleQuarter 向暗背景拖出白影） ----------
    private static final Object DESKTOP_LOCK = new Object();
    private static Rectangle desktopArea;
    private static int desktopW;
    private static int desktopH;
    private static int[] desktopRawRgb;       // 1/4 分辨率无遮挡原始桌面 RGB
    private static boolean[] desktopValid;    // 该 1/4 格是否采到过真实无遮挡像素
    private static BufferedImage desktopBlurred;

    /** 返回最近一次合成好的全屏模糊底图（仅当屏幕区域匹配时）。 */
    static BufferedImage cachedDesktopBlurred(Rectangle area) {
        synchronized (DESKTOP_LOCK) {
            if (desktopBlurred != null && desktopArea != null && desktopArea.equals(area)) {
                return desktopBlurred;
            }
            return null;
        }
    }

    /** 后台在列表隐藏时刷一次无列表遮挡的全屏原始底图（仅挖掉极小的球窗）。 */
    static void warmDesktopBackdropAsync(Rectangle screenArea, Rectangle ballSpot) {
        if (!GLASS || NO_ROBOT || degraded() || screenArea == null
                || screenArea.width < 16 || screenArea.height < 16) {
            return;
        }
        Rectangle area = new Rectangle(screenArea);
        Rectangle spot = ballSpot == null ? null : new Rectangle(ballSpot);
        Thread t = new Thread(() -> {
            try {
                BufferedImage shot;
                synchronized (WARM_ROBOT_LOCK) {
                    if (warmRobot == null) {
                        warmRobot = new Robot();
                    }
                    shot = warmRobot.createScreenCapture(area);
                }
                Rectangle[] holes;
                if (spot != null) {
                    Rectangle h = new Rectangle(spot.x - area.x, spot.y - area.y, spot.width, spot.height);
                    h.grow(6, 6);
                    holes = new Rectangle[] { h };
                } else {
                    holes = new Rectangle[0];
                }
                updateDesktopBackdrop(shot, area, holes);
            } catch (Exception ignored) {
                // 静默忽略：不影响主链路
            }
        }, "todo-desktop-warm");
        t.setDaemon(true);
        t.start();
    }

    /**
     * 把一次无列表遮挡的局部截屏（例如展开前的并集截屏）写进全屏原始底图缓存，
     * 确保展开后立刻拖动时，窗口背后原本的真实桌面像素已经精确就位。
     */
    static void updateDesktopRegion(BufferedImage shot, Rectangle shotArea, Rectangle screenArea, Rectangle... holes) {
        if (shot == null || shotArea == null || screenArea == null
                || screenArea.width < 16 || screenArea.height < 16) {
            return;
        }
        synchronized (DESKTOP_LOCK) {
            ensureDesktopBuffer(screenArea);
            int sw = shot.getWidth();
            int sh = shot.getHeight();
            Rectangle bounds = new Rectangle(0, 0, sw, sh);
            Rectangle[] hs = clipHoles(bounds, holes);
            int[] row = new int[sw];
            // 仅把完整落在该 1/4 格内且完全不在洞里的区域写入 desktopRawRgb
            int qx0 = Math.max(0, (shotArea.x - desktopArea.x + 3) / 4);
            int qy0 = Math.max(0, (shotArea.y - desktopArea.y + 3) / 4);
            int qx1 = Math.min(desktopW, (shotArea.x + shotArea.width - desktopArea.x) / 4);
            int qy1 = Math.min(desktopH, (shotArea.y + shotArea.height - desktopArea.y) / 4);
            if (qx1 <= qx0 || qy1 <= qy0) {
                return;
            }
            float[] accR = new float[(qx1 - qx0) * (qy1 - qy0)];
            float[] accG = new float[accR.length];
            float[] accB = new float[accR.length];
            int[] accN = new int[accR.length];
            int spanW = qx1 - qx0;
            for (int y = 0; y < sh; y++) {
                int qy = (shotArea.y + y - desktopArea.y) / 4;
                if (qy < qy0 || qy >= qy1) {
                    continue;
                }
                shot.getRGB(0, y, sw, 1, row, 0, sw);
                int dstRow = (qy - qy0) * spanW;
                for (int x = 0; x < sw; x++) {
                    if (inAnyHole(x, y, hs)) {
                        continue;
                    }
                    int qx = (shotArea.x + x - desktopArea.x) / 4;
                    if (qx < qx0 || qx >= qx1) {
                        continue;
                    }
                    int p = row[x];
                    int idx = dstRow + (qx - qx0);
                    accR[idx] += (p >> 16) & 0xFF;
                    accG[idx] += (p >> 8) & 0xFF;
                    accB[idx] += p & 0xFF;
                    accN[idx]++;
                }
            }
            for (int qy = qy0; qy < qy1; qy++) {
                int srcRow = (qy - qy0) * spanW;
                int dstRow = qy * desktopW;
                for (int qx = qx0; qx < qx1; qx++) {
                    int n = accN[srcRow + (qx - qx0)];
                    if (n >= 12) {                       // 该 1/4 格大部分像素无遮挡才覆盖，边缘半遮挡格保持旧真值
                        int idx = srcRow + (qx - qx0);
                        int r = clamp255(Math.round(accR[idx] / n));
                        int g = clamp255(Math.round(accG[idx] / n));
                        int b = clamp255(Math.round(accB[idx] / n));
                        desktopRawRgb[dstRow + qx] = 0xFF000000 | (r << 16) | (g << 8) | b;
                        desktopValid[dstRow + qx] = true;
                    }
                }
            }
        }
    }

    /**
     * 用一次全屏截屏更新无遮挡原始桌面缓存并做一次统一高斯模糊：
     * <ul>
     *   <li>洞外像素：全部用本次截屏的真实桌面刷新；</li>
     *   <li>洞内像素：优先保留历史已采集的真实无遮挡像素，绝不用周围白窗往暗背景里外推（彻底消除残影）；</li>
     *   <li>仅对从未采集过的洞内格退回 pull-push 填补。</li>
     * </ul>
     */
    static BufferedImage updateDesktopBackdrop(BufferedImage shot, Rectangle area, Rectangle... holes) {
        if (shot == null || area == null || area.width < 16 || area.height < 16) {
            return null;
        }
        synchronized (DESKTOP_LOCK) {
            ensureDesktopBuffer(area);
            int sw = shot.getWidth();
            int sh = shot.getHeight();
            int w = desktopW;
            int h = desktopH;
            Rectangle bounds = new Rectangle(0, 0, sw, sh);
            Rectangle[] hs = clipHoles(bounds, holes);
            float[] accR = new float[w * h];
            float[] accG = new float[w * h];
            float[] accB = new float[w * h];
            int[] accN = new int[w * h];
            boolean[] touchedHole = new boolean[w * h];
            int[] row = new int[sw];
            for (int y = 0; y < sh; y++) {
                shot.getRGB(0, y, sw, 1, row, 0, sw);
                int rowBase = Math.min(h - 1, y / 4) * w;
                for (int x = 0; x < sw; x++) {
                    int qidx = rowBase + Math.min(w - 1, x / 4);
                    if (inAnyHole(x, y, hs)) {
                        touchedHole[qidx] = true;
                        continue;
                    }
                    int p = row[x];
                    accR[qidx] += (p >> 16) & 0xFF;
                    accG[qidx] += (p >> 8) & 0xFF;
                    accB[qidx] += p & 0xFF;
                    accN[qidx]++;
                }
            }
            boolean hasMissing = false;
            for (int i = 0; i < w * h; i++) {
                if (!touchedHole[i] && accN[i] > 0) {
                    int r = clamp255(Math.round(accR[i] / accN[i]));
                    int g = clamp255(Math.round(accG[i] / accN[i]));
                    int b = clamp255(Math.round(accB[i] / accN[i]));
                    desktopRawRgb[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
                    desktopValid[i] = true;
                } else if (!desktopValid[i]) {
                    if (accN[i] > 0) {
                        int r = clamp255(Math.round(accR[i] / accN[i]));
                        int g = clamp255(Math.round(accG[i] / accN[i]));
                        int b = clamp255(Math.round(accB[i] / accN[i]));
                        desktopRawRgb[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
                        desktopValid[i] = true;
                    } else {
                        hasMissing = true;
                    }
                }
            }
            BufferedImage rawImg = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            if (hasMissing) {
                BufferedImage filled = fillHoleQuarter(shot, hs);
                if (filled != null && filled.getWidth() == w && filled.getHeight() == h) {
                    int[] fillPx = new int[w * h];
                    filled.getRGB(0, 0, w, h, fillPx, 0, w);
                    for (int i = 0; i < w * h; i++) {
                        if (!desktopValid[i]) {
                            desktopRawRgb[i] = fillPx[i];
                        }
                    }
                }
            }
            rawImg.setRGB(0, 0, w, h, desktopRawRgb, 0, w);
            desktopBlurred = blurQuarter(rawImg, BLUR_RADIUS);
            return desktopBlurred;
        }
    }

    private static void ensureDesktopBuffer(Rectangle area) {
        int w = Math.max(1, area.width / 4);
        int h = Math.max(1, area.height / 4);
        if (desktopArea != null && desktopArea.equals(area) && desktopW == w && desktopH == h && desktopRawRgb != null) {
            return;
        }
        desktopArea = new Rectangle(area);
        desktopW = w;
        desktopH = h;
        desktopRawRgb = new int[w * h];
        desktopValid = new boolean[w * h];
        desktopBlurred = null;
    }

    private static Rectangle[] clipHoles(Rectangle bounds, Rectangle[] holes) {
        if (holes == null || holes.length == 0) {
            return new Rectangle[0];
        }
        List<Rectangle> out = new ArrayList<>(holes.length);
        for (Rectangle hole : holes) {
            if (hole == null) {
                continue;
            }
            Rectangle c = hole.intersection(bounds);
            if (c.width > 0 && c.height > 0) {
                out.add(c);
            }
        }
        return out.toArray(Rectangle[]::new);
    }

    private static boolean inAnyHole(int x, int y, Rectangle[] holes) {
        for (Rectangle r : holes) {
            if (x >= r.x && x < r.x + r.width && y >= r.y && y < r.y + r.height) {
                return true;
            }
        }
        return false;
    }

    static boolean degraded() {
        return degraded;
    }

    static String degradedWhy() {
        return degradedWhy;
    }

    /** A1：降级为「半透明纯色 + 上下渐变」，并把原因打印出来（不静默降级）。 */
    static void degrade(String why) {
        if (!degraded) {
            degraded = true;
            degradedWhy = why;
            System.out.println("[todo.ui] 玻璃降级：" + why);
        }
    }

    /** A1：模糊耗时连续两次超过预算就降级。 */
    static void noteBlurCost(long ms) {
        if (ms > 150) {
            if (++slowCount >= 2) {
                degrade("模糊耗时 " + ms + "ms 超过预算");
            }
        } else {
            slowCount = 0;
        }
    }

    // ---------- 圆角矩形小工具 ----------
    /**
     * 圆角矩形：最后一个参数是<b>圆角半径</b>（不是弧的宽高）。
     * RoundRectangle2D 的 arcw/arch 是「弧的宽高」= 圆角圆的直径，直接传半径会只有一半大，
     * 所以这里传 2 倍半径。
     */
    static RoundRectangle2D round(float x, float y, float w, float h, int radius) {
        return round(x, y, w, h, (float) radius);
    }

    /** 同上，半径是 float（按设备像素对齐过的半径走这个）。 */
    static RoundRectangle2D round(float x, float y, float w, float h, float radius) {
        return new RoundRectangle2D.Float(x, y, w, h, 2 * radius, 2 * radius);
    }

    /**
     * B6：把一个逻辑长度对齐到设备像素（Math.round(v * scale) / scale）。
     * 125% / 150% 缩放下，本体边缘和圆角半径都落在整设备像素上，圆角不会出现台阶。
     */
    static float snap(float v, double scale) {
        if (scale <= 0) {
            return v;
        }
        return (float) (Math.round(v * scale) / scale);
    }
}
