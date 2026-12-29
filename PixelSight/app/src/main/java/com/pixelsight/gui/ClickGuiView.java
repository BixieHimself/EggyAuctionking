package com.pixelsight.gui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.SpannableString;
import android.text.method.TransformationMethod;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.EditText;
import android.widget.Toast;

import com.pixelsight.ai.AIChatStore;
import com.pixelsight.ai.AIConfig;
import com.pixelsight.ai.AiPrompt;
import com.pixelsight.ai.AiPermissions;
import com.pixelsight.ai.AiTools;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import com.pixelsight.gui.theme.Accents;
import com.pixelsight.gui.theme.Appearance;
import com.pixelsight.gui.live.LiveLooks;
import com.pixelsight.gui.live.LiveScheduler;
import com.pixelsight.gui.theme.Argb;
import com.pixelsight.gui.theme.Effects;
import com.pixelsight.gui.composer.ComposerChrome;
import com.pixelsight.gui.composer.InkReveal;
import com.pixelsight.gui.tool.AdaptiveGrid;
import com.pixelsight.gui.theme.FlutterKit;
import com.pixelsight.gui.theme.Packs;
import com.pixelsight.gui.theme.Roles;
import com.pixelsight.gui.theme.TypeRoles;
import com.pixelsight.gui.theme.StyleResolver;
import com.pixelsight.gui.tool.KitIcons;
import com.pixelsight.gui.tool.KitStepLightLap;
import com.pixelsight.gui.tool.KitStepRules;
import com.pixelsight.gui.tool.KitStepTile;
import com.pixelsight.gui.tool.KitToolGlyph;
import com.pixelsight.gui.tool.StepLightRail;
import com.pixelsight.gui.tool.StepListRules;
import com.pixelsight.gui.tool.StepTree;
import com.pixelsight.gui.tool.ToolScale;
import com.pixelsight.gui.tool.KitToolNode;
import com.pixelsight.gui.tool.KitToolView;
import com.pixelsight.hud.DynamicIslandView;
import com.pixelsight.hud.NotificationView;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class ClickGuiView extends View {

    public static ClickGuiView instance; 

    private Paint paint, iconPaint, glassHighlightPaint, spinnerPaint;
    private ScaledTextPaint textPaint;   // 锁定字号需要具体类型
    // 登录头像缓存：异步下载后供左下角绘制。
    private Paint avatarPaint;
    private static volatile Bitmap loginAvatarBitmap;
    private static volatile String loginAvatarUrl = "";
    private static volatile boolean loginAvatarFetching = false;
    private RectF panelRect, sidebarRect, searchRect, langRect, fullScreenHitbox, gearHitbox, miniHitbox;
    public boolean isVisible = false;

    public static boolean isEnglish = false; // 默认中文
    public static boolean isLightTheme = false; 
    public static int triggerMode = 0; 
    public static int shortcutSize = 1; 
    public static int guiMode = 0; 
    public static Runnable onTriggerChanged; 
    public static Runnable onGuiModeSwitched; 
    public static Runnable onGuiVisibilityChanged;

    private boolean isFullscreen = false;
    private float fullscreenAnim = 0f; 

    private float layoutAnim = 1f; 
    private boolean isLiquidGlass = true; 
    private boolean isOutlineSurface = false;

    private int colorBgPanel, colorBgSidebar, colorCardBg, colorControlBg, colorAccent, colorTextMain, colorTextSub, colorStroke, colorSwitchBg;
    private static float appTextScale = 1f;

    /** 文字大小外观真正生效：所有 textPaint 的字号统一按 appTextScale 缩放。 */
    private static class ScaledTextPaint extends Paint {
        ScaledTextPaint(int flags) { super(flags); }
        @Override public void setTextSize(float textSize) { super.setTextSize(textSize * appTextScale); }
        /** 锁定字号：不受"舒适 → 文字大小"档位影响（"外观"两字这个锚点不能漂）。 */
        void setLockedTextSize(float textSize) { super.setTextSize(textSize); }
    }

    /** 设置页里「外观」两字（卡片标题）的字号：所有二级菜单/弹窗标题以它为基准，锁死不随文字档位漂。 */
    private static final float LOCKED_APPEARANCE_TITLE_PX = 32f;



    private Module activePanelModule = null;
    private float rightPanelAnim = 0f;
    private RectF rightPanelRect = new RectF();
    private float rightPanelScrollY = 0f, maxRightPanelScrollY = 0f;

    private String searchText = "";
    private boolean searchFocused = false;
    private Runnable onSearchRequest;
    private final String[] CAT_EN = {"AI", "Render", "Settings"};
    private final String[] CAT_ZH = {"AI", "渲染", "设置"};
    private int currentCategoryIndex = 0; 
    private RectF[] categoryRects = new RectF[CAT_EN.length];

    private float listAlpha = 1f, listOffsetY = 0f; 
    private float scrollY = 0f, maxScrollY = 0f;
    
    private float initialTouchX = 0f, initialTouchY = 0f, lastTouchY = 0f;
    private boolean isScrolling = false;
    private boolean hasLongPressed = false;
    private Setting draggingSetting = null; 
    private int touchSlop;


    // ===== AI 会话面板 =====
    private boolean aiInSession = false;
    private AIChatStore.Session activeAiSession = null;
    private final RectF aiBackRect = new RectF(), aiNewChatRect = new RectF(), aiListAreaRect = new RectF();
    private final RectF aiChatAreaRect = new RectF(), aiInputRect = new RectF(), aiSendRect = new RectF();
    /** KitComposerGlow / KitComposerStatusStrip / "Jump to latest" pill state. */
    private final RectF aiJumpRect = new RectF(), aiComposerPill = new RectF(), aiStopRect = new RectF();
    /** 运行态 composer 里「发送」右边的独立「停止」按钮（ChatGPUI StopEvent / OnyxAgent stopGeneration）。 */
    private final RectF aiStopButtonRect = new RectF();
    /** 刚强制结束一轮：输入框提示切到「向 AI 提问...」，下一次发送时清除。 */
    private boolean aiStoppedHint = false;
    private static final long GLOW_EPOCH_MS = System.currentTimeMillis();
    private volatile boolean aiTurnStopped = false;
    /** 全局急停熔断位（电源键/熄屏熔断，X1/K1）：与实例级的 {@link #aiTurnStopped} 严格区分——
     *  aiTurnStopped 是「单轮停止」语义，runAiTurn 入口消费一次即自清（:4122-4126）；
     *  本位是进程级「所有会话熔断」，不因某一拍续轮被消费而失效，只在用户下次主动发消息
     *  （sendAiMessage）时清位。runAiTurn 最开头只读不清。 */
    private static volatile boolean aiEmergencyStop = false;
    /** Steering (docs/design/steering-contract.md): a draft joins the RUNNING turn at its next
     *  step boundary; it is not a hint, not a queue choice and never starts another turn. */
    private String pendingSteer = null;
    private ComposerChrome.SteerPhase steerPhase = ComposerChrome.SteerPhase.Idle;
    private int aiTurnRound = 0;
    /** 灵动岛 AI 操作态：整轮 turn 起点（毫秒）。runAiTurn 在 round==0 且 busy 置位后打点，仅用于岛的用时显示。 */
    private static volatile long aiTurnStartAt = 0L;
    private long composerNoteStart = 0L;
    private String composerNoteLast = "";
    private final List<RectF> aiSessionRows = new ArrayList<>();
    private final Map<String, Boolean> aiToolExpanded = new HashMap<>();
    /** 自适应网格展开的起始时刻（每项 reveal 的 stagger 从这里算）。 */
    private final Map<String, Long> aiGridStart = new HashMap<>();

    /** 每条消息的排版缓存：换行结果按（内容、宽度、字号）命中复用，
     *  流式与 rail 动画的每一帧只重排真正变化的那一条消息。 */
    private static final class MsgLayout {
        String content; float width = -1f, textSize = -1f, textW;
        List<String> lines;
        String detailArgs, detailRes; float detailW = -1f; int detailArgsLen = -1, detailResLen = -1;
        List<String> detailLines;
    }
    private final java.util.IdentityHashMap<AIChatStore.Msg, MsgLayout> aiLayoutCache =
            new java.util.IdentityHashMap<>();
    private boolean aiStepFoldOpen = false;   // KitStepFoldLine: show / hide earlier steps
    private float aiFoldAnim = 0f;            // 折叠插值：0=收起 1=展开（双向动画）
    /** AI 小窗模式：面板收缩为右下角小窗，仅 AI 会话；取景框按钮进出。 */
    private boolean isMini = false;
    private float miniAnim = 0f;
    /** 小窗拖动条：按住变深、跟手拖动（offset 在渲染时按屏幕钳制）。 */
    private boolean miniDragging = false;
    private float miniDragDx = 0f, miniDragDy = 0f;
    private float miniOffX = 0f, miniOffY = 0f;
    private final RectF miniDragHandle = new RectF();
    /** 小窗右下角缩放握区（size grip）：左缩右放、下拖变高，min/max 每帧钳制。 */
    private boolean miniResizing = false;
    private float miniResDx = 0f, miniResDy = 0f;
    private float miniStartW = 0f, miniStartH = 0f;
    private float miniW = -1f, miniH = -1f;   // -1 = 用默认尺寸
    private static final float MINI_MIN_W = 320f, MINI_MIN_H = 280f;
    private final RectF miniResizeZone = new RectF();
    public static View floatingBall;
    public static void registerFloatingBall(View v) { if (v != null) floatingBall = v; }
    /** 应用内球最近一次可见性（setBallVisible 写入），供外部（系统悬浮球）同步状态。 */
    public static volatile boolean ballVisibleState = true;
    /** setBallVisible 生效后的回调（主线程），用于把同样的可见性同步到系统悬浮球。 */
    public static Runnable onBallVisibleChanged;
    /** AI 小窗矩形变化回调（主线程，绘制帧内触发）；null 表示退出小窗。供悬浮窗输入层定位。 */
    public static MiniRectListener onMiniRectChanged;
    public interface MiniRectListener { void onMiniRect(RectF rect); }
    /** 小窗拖动增量回调（主线程）。由悬浮窗直接移动窗口参数，不动绘制矩形。 */
    public static MiniDragListener onMiniDrag;
    public interface MiniDragListener { void onDrag(float dx, float dy); }
    /** 小窗缩放回调（主线程）。同步把稳定矩形喂给悬浮窗，与拖动同一个窗口参数路径。 */
    public static MiniResizeListener onMiniResize;
    public interface MiniResizeListener { void onResize(RectF rect); }
    private final RectF lastMiniRectForOverlay = new RectF();
    private final List<RectF> aiToolHitRects = new ArrayList<>();
    private final List<String> aiToolHitKeys = new ArrayList<>();
    private final List<RectF> aiSessionMoreRects = new ArrayList<>();
    private int aiDragMode = 0; // 1 = 会话列表滚动, 2 = 聊天消息滚动
    private float aiDragLastY = 0f;
    private float aiSessionScrollY = 0f, aiSessionMaxScrollY = 0f;
    private float aiChatScrollY = 0f, aiChatMaxScrollY = 0f;
    private AiInputBridge aiInputBridge;
    private AIChatStore.Session aiMenuSession = null;
    private float aiMenuAnim = 0f;
    private boolean aiMenuTouching = false;
    private final RectF aiMenuAnchor = new RectF(), aiMenuRect = new RectF();
    private final List<RectF> aiMenuItemRects = new ArrayList<>();
    private final List<Integer> aiSessionRowIdx = new ArrayList<>();
    // 会话/聊天页动画状态
    private float aiPageAnim = 0f;            // 0 = 列表, 1 = 聊天
    private long aiListEnterStart = 0L;       // 行渐入起点时间戳
    private long moduleListEnterStart = 0L;   // 模块卡片逐项渐入起点（渲染/设置等列表页，与 AI 会话列表同款）
    private int aiPressedRow = -1;            // 当前按下的行（aiSessionRows 下标）
    private boolean aiFabPressed = false;
    private float aiFabPressAnim = 0f;        // 0..1 加号球按压
    private long aiFabRippleStart = 0L;
    private boolean aiBackPressed = false;
    private boolean aiSendPressed = false;
    private String aiSeenSessionId = null;
    private int aiSeenMsgCount = -1;
    private long aiMsgAnimStart = 0L;
    /** 思考占位行的状态：本轮是否出现过 busy、何时结束（收尾动画从结束时刻起算）。 */
    private boolean aiBusyWas = false;
    private long aiBusyEndedAt = 0L;
    private final java.util.Map<String, String> aiMonitorOwners = new java.util.HashMap<>();
    private boolean aiPendMonitor = false;
    /** 被动输入（情报卡事件等）队列：只在主线程访问，桥接轮询线程经 handler.post 投递。
     *  与 pendingSteer 完全独立：不占用运行时引导语义，不被 checkSteerRace 还原成草稿。 */
    private final List<String> pendingPassive = new ArrayList<>();
    private static final int AI_MAX_TOOL_ROUNDS = 16;

    // ===== 外观设置页 =====
    private boolean appearanceOpen = false;
    private float appearanceAnim = 0f;
    private int appearanceTab = 0; // 0 配色 1 风格 2 背景 3 舒适
    private float appearanceScrollY = 0f, appearanceMaxScrollY = 0f;
    // 参考 effects/Appearance.kt 的 KitAppearance 语义，逐字段对应外观设置页的四个标签
    private Appearance.AppearanceMode appMode = Appearance.AppearanceMode.Dark;
    private Packs.PackId appPack = Packs.PackId.Opencode;
    private String appAccentId = null;          // null = Match theme
    private Appearance.Style appStyle = Appearance.Style.Solid;
    private Appearance.FineTuneChoice appFineTune = Appearance.FineTuneChoice.None;
    private Appearance.Corners appCorners = Appearance.Corners.Round;
    private Appearance.Density appDensity = Appearance.Density.Comfortable;
    private Appearance.GlassLookId appGlassLook = Appearance.GlassLookId.Glossy;
    private String appLiveStyle = null;         // null = Off
    private int appLiveStrength = 1;            // LiveStrength: 0 Subtle, 1 Normal, 2 Bold
    private Appearance.AppTextSize appTextSize = Appearance.AppTextSize.Normal;
    private Appearance.MotionLevel appMotion = Appearance.MotionLevel.Full;
    private boolean appWaitColour = false;      // 等待标记 Ink / Colour，默认 Ink
    private boolean appPrefsLoaded = false;
    private boolean appSeeAllThemes = false, appSeeAllLooks = false;
    /** 当前派生 Roles（ThemeResolver.roles + StyleResolver.adjust + Roles.saver）。
     *  colorBgPanel 等旧字段只是它的投影：所有取色统一从 Roles 读取。 */
    private static Roles currentRoles = FlutterKit.GRAPHITEDARK;
    private Appearance.KitAppearance appAppearance = Appearance.KitAppearance.defaultAppearance();
    private StyleResolver.Knobs appKnobs = new StyleResolver.Knobs();
    private Appearance.Tokens appTokens = Appearance.Tokens.of(Appearance.Density.Comfortable);
    private final RectF appAreaRect = new RectF(), appBackRect = new RectF(), appStrengthTrack = new RectF();
    private final RectF[] appTabRects = {new RectF(), new RectF(), new RectF(), new RectF()};
    private final List<RectF> appHitRects = new ArrayList<>();
    private final List<Integer> appHitIds = new ArrayList<>();
    private int appPendingHit = -1, appDragMode = 0;
    private float appDragLastY = 0f;
    private boolean appDraggingStrength = false, appBackPressed = false;

    // ===== 自绘弹窗（替代系统 AlertDialog / Toast） =====
    private int modalType = 0; // 0 无, 1 文本输入, 2 列表选择
    private float modalAnim = 0f;
    private String modalTitle = "";
    private String modalText = "";
    private String modalHint = "";
    private boolean modalMasked = false;
    private boolean modalNumeric = false;
    private ModalTextCallback modalTextCallback;
    private ModalListCallback modalListCallback;
    private final List<String> modalItems = new ArrayList<>();
    private int modalSelected = -1;
    private float modalListScrollY = 0f, modalListMaxScrollY = 0f;
    private final RectF modalRect = new RectF(), modalListRect = new RectF();
    private final RectF modalOkRect = new RectF(), modalCancelRect = new RectF();
    private final List<RectF> modalItemRects = new ArrayList<>();
    /** 与 modalItemRects 平行：可见行对应的真实 model index（滚动后不能拿可见行序号当列表下标）。 */
    private final List<Integer> modalItemIdx = new ArrayList<>();
    private int modalDragMode = 0; // 3 = 列表滚动
    private float modalDragLastY = 0f;
    private boolean modalTouching = false;
    private ModalInputBridge modalInputBridge;
    private String modalMessage = "";
    private String modalConfirmLabel = "";
    private boolean modalDanger = false;
    private Runnable modalConfirmAction = null;

    private String panelToastText = "";
    private float panelToastAnim = 0f;
    private Runnable panelToastHide = null;

    public interface ModalTextCallback { void onOk(String value); }
    public interface ModalListCallback { void onPick(String item); }
    public interface ModalInputBridge {
        void beginModalText(String initial, boolean numeric);
        void endModalText();
    }

    public void setModalInputBridge(ModalInputBridge bridge) { this.modalInputBridge = bridge; }

    private void openTextModal(String title, String initial, boolean masked, boolean numeric, String hint, ModalTextCallback cb) {
        modalType = 1;
        modalTitle = title == null ? "" : title;
        modalText = initial == null ? "" : initial;
        modalHint = hint == null ? "" : hint;
        modalMasked = masked;
        modalNumeric = numeric;
        modalTextCallback = cb;
        modalListCallback = null;
        modalListScrollY = 0f;
        animateModalIn();
        if (modalInputBridge != null) modalInputBridge.beginModalText(modalText, numeric);
        invalidate();
    }

    private void openListModal(String title, List<String> items, String selected, ModalListCallback cb) {
        modalType = 2;
        modalTitle = title == null ? "" : title;
        modalItems.clear();
        if (items != null) modalItems.addAll(items);
        modalSelected = -1;
        if (selected != null) {
            for (int i = 0; i < modalItems.size(); i++) {
                if (selected.equals(modalItems.get(i))) { modalSelected = i; break; }
            }
        }
        modalTextCallback = null;
        modalListCallback = cb;
        modalListScrollY = 0f;
        animateModalIn();
        if (modalInputBridge != null) modalInputBridge.endModalText();
        invalidate();
    }

    private void openConfirmModal(String title, String message, String confirmLabel, boolean danger, Runnable onConfirm) {
        modalType = 3;
        modalTitle = title == null ? "" : title;
        modalMessage = message == null ? "" : message;
        modalConfirmLabel = confirmLabel == null ? "" : confirmLabel;
        modalDanger = danger;
        modalConfirmAction = onConfirm;
        modalTextCallback = null;
        modalListCallback = null;
        animateModalIn();
        if (modalInputBridge != null) modalInputBridge.endModalText();
        invalidate();
    }

    private void animateModalIn() {
        ValueAnimator va = ValueAnimator.ofFloat(modalAnim, 1f);
        va.setDuration(animDuration(220));
        va.setInterpolator(new OvershootInterpolator(1.05f));
        va.addUpdateListener(a -> { modalAnim = (float) a.getAnimatedValue(); invalidate(); });
        va.start();
    }

    private void closeModal() {
        if (modalType == 0 && modalAnim == 0f) return;
        if (modalInputBridge != null) modalInputBridge.endModalText();
        ValueAnimator va = ValueAnimator.ofFloat(modalAnim, 0f);
        va.setDuration(animDuration(170));
        va.addUpdateListener(a -> { modalAnim = (float) a.getAnimatedValue(); invalidate(); });
        va.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                modalType = 0; modalAnim = 0f; modalTouching = false; modalDragMode = 0;
                modalTextCallback = null; modalListCallback = null; modalConfirmAction = null;
                invalidate();
            }
        });
        va.start();
    }

    public void setModalText(String text) {
        if (modalType != 1) return;
        String v = text == null ? "" : text;
        if (modalNumeric) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < v.length(); i++) {
                char c = v.charAt(i);
                if (c >= '0' && c <= '9') sb.append(c);
            }
            v = sb.toString();
        }
        modalText = v;
        invalidate();
    }

    public void confirmModalText() {
        if (modalType != 1) return;
        String v = modalText == null ? "" : modalText.trim();
        if (modalNumeric) {
            int n = 0;
            try { n = Integer.parseInt(v.isEmpty() ? "0" : v); } catch (Throwable ignored) {}
            v = String.valueOf(Math.max(0, Math.min(100000, n)));
        }
        ModalTextCallback cb = modalTextCallback;
        closeModal();
        if (cb != null) cb.onOk(v);
    }

    private void showPanelToast(String msg) {
        panelToastText = msg == null ? "" : msg;
        if (panelToastHide != null) handler.removeCallbacks(panelToastHide);
        ValueAnimator va = ValueAnimator.ofFloat(panelToastAnim, 1f);
        va.setDuration(animDuration(180));
        va.addUpdateListener(a -> { panelToastAnim = (float) a.getAnimatedValue(); invalidate(); });
        va.start();
        panelToastHide = () -> {
            ValueAnimator out = ValueAnimator.ofFloat(panelToastAnim, 0f);
            out.setDuration(animDuration(220));
            out.addUpdateListener(a -> { panelToastAnim = (float) a.getAnimatedValue(); invalidate(); });
            out.start();
        };
        handler.postDelayed(panelToastHide, 2600);
    }

    private void drawModalOverlay(Canvas canvas) {
        if (modalType == 0 && modalAnim == 0f) return;
        if (modalAnim <= 0f) return;
        float sc = 0.94f + 0.06f * modalAnim;
        int alpha = (int) (255f * modalAnim);

        // GlassSpec.kt:382 roles.copy(scrim = styleShade(roles).withAlpha(if (roles.dark) .24f else .10f))
        // 半透明遮罩：先 setColor 再乘动画 alpha。旧代码先 setAlpha(120) 再 setColor(Color.BLACK)，
        // setColor 会把 alpha 重置为 255 —— 于是二级菜单以外的整个悬浮窗被刷成纯黑。
        int scrim = new Argb(0xFF000000).withAlpha(isLightTheme ? .10f : .24f);
        paint.setColor(scrim);
        paint.setAlpha((int) (Argb.alpha(scrim) * modalAnim));
        canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
        paint.setAlpha(255);

        float cardW = Math.min(560f, getWidth() * 0.82f);
        float cardH;
        if (modalType == 1) {
            cardH = 300f;
        } else if (modalType == 3) {
            textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Button)); textPaint.setTypeface(Typeface.DEFAULT);
            List<String> ml = wrapText(modalMessage, textPaint, cardW - 60f);
            cardH = Math.min(getHeight() * 0.7f, 216f + Math.max(1, ml.size()) * TypeRoles.hostLineHeight(TypeRoles.Role.Button));
        } else {
            cardH = Math.min(480f, getHeight() * 0.7f);
        }
        float left = panelRect.centerX() - cardW / 2f;
        float top = panelRect.centerY() - cardH / 2f;
        if (left < panelRect.left + 30f) left = panelRect.left + 30f;
        if (top < panelRect.top + 30f) top = panelRect.top + 30f;
        if (left + cardW > panelRect.right - 30f) left = panelRect.right - 30f - cardW;
        if (top + cardH > panelRect.bottom - 30f) top = panelRect.bottom - 30f - cardH;
        modalRect.set(left, top, left + cardW, top + cardH);

        canvas.save();
        canvas.scale(sc, sc, modalRect.centerX(), modalRect.centerY());
        paint.setAlpha(alpha);
        paint.setColor(withAlpha(isLightTheme ? colorBgPanel : colorCardBg, 0xF2));
        if (isLightTheme && !isLiquidGlass) paint.setShadowLayer(24f, 0, 12f, Color.parseColor("#38000000"));
        canvas.drawRoundRect(modalRect, 26f, 26f, paint); paint.clearShadowLayer();
        drawGlassHighlight(canvas, modalRect, 26f);

        textPaint.setAlpha(alpha);
        textPaint.setColor(colorTextMain);
        // "选择模型"等二级菜单标题按设置里"外观"两字的大小设置（锁定，不随文字档位漂）。
        textPaint.setLockedTextSize(LOCKED_APPEARANCE_TITLE_PX);
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        canvas.drawText(ellipsizeText(modalTitle, textPaint, cardW - 60f), left + 30f, top + 58f, textPaint);
        textPaint.setTypeface(Typeface.DEFAULT);

        if (modalType == 1) {
            float boxL = left + 30f, boxR = left + cardW - 30f;
            float boxT = top + 92f, boxB = boxT + 64f;
            paint.setAlpha(alpha);
            paint.setColor(inputBgColor());
            canvas.drawRoundRect(new RectF(boxL, boxT, boxR, boxB), 14f, 14f, paint);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.4f); paint.setColor(colorStroke);
            canvas.drawRoundRect(new RectF(boxL, boxT, boxR, boxB), 14f, 14f, paint); paint.setStyle(Paint.Style.FILL);

            // 输入阶段明文显示，确定上屏后设置项里才显示星号
            String shown = modalText == null ? "" : modalText;
            boolean empty = shown.isEmpty();
            if (empty) shown = modalHint;
            textPaint.setAlpha(alpha);
            textPaint.setColor(empty ? colorTextSub : colorTextMain);
            textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Button)); textPaint.setTypeface(Typeface.DEFAULT);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float textY = boxT + 32f - (fm.descent + fm.ascent) / 2f;
            String fit = ellipsizeText(shown, textPaint, boxR - boxL - 36f);
            canvas.drawText(fit, boxL + 18f, textY, textPaint);
            {
                float w = empty ? 0f : textPaint.measureText(fit);
                if ((System.currentTimeMillis() % 1060L) < 580L) {
                    paint.setAlpha(alpha);
                    paint.setColor(colorAccent);
                    canvas.drawRoundRect(new RectF(boxL + 18f + w + 3f, textY - 17f, boxL + 18f + w + 5.5f, textY + 6f), 1.5f, 1.5f, paint);
                }
                postInvalidateOnAnimation();
            }

            float btnW = 120f, btnH = 48f, gap = 14f;
            float okR = left + cardW - 30f, okT = top + cardH - 30f - btnH;
            modalOkRect.set(okR - btnW, okT, okR, okT + btnH);
            modalCancelRect.set(okR - btnW * 2f - gap, okT, okR - btnW - gap, okT + btnH);
            paint.setAlpha(alpha);
            paint.setColor(colorAccent);
            canvas.drawRoundRect(modalOkRect, 14f, 14f, paint);
            paint.setColor(colorControlBg);
            canvas.drawRoundRect(modalCancelRect, 14f, 14f, paint);
            textPaint.setAlpha(alpha);
            textPaint.setColor(Color.WHITE); textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Button)); textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            Paint.FontMetrics bfm = textPaint.getFontMetrics();
            canvas.drawText(t("OK", "确定"), modalOkRect.centerX() - textPaint.measureText(t("OK", "确定")) / 2f,
                    modalOkRect.centerY() - (bfm.descent + bfm.ascent) / 2f, textPaint);
            textPaint.setColor(colorTextSub); textPaint.setTypeface(Typeface.DEFAULT);
            canvas.drawText(t("Cancel", "取消"), modalCancelRect.centerX() - textPaint.measureText(t("Cancel", "取消")) / 2f,
                    modalCancelRect.centerY() - (bfm.descent + bfm.ascent) / 2f, textPaint);
            textPaint.setTypeface(Typeface.DEFAULT);
        } else if (modalType == 3) {
            textPaint.setAlpha(alpha);
            textPaint.setColor(colorTextSub);
            textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Button)); textPaint.setTypeface(Typeface.DEFAULT);
            List<String> ml = wrapText(modalMessage, textPaint, cardW - 60f);
            float my = top + 108f;
            for (String line : ml) {
                canvas.drawText(line, left + 30f, my, textPaint);
                my += TypeRoles.hostLineHeight(TypeRoles.Role.Button);
            }
            float btnW = 128f, btnH = 48f, gap = 14f;
            float okR = left + cardW - 30f, okT = top + cardH - 30f - btnH;
            modalOkRect.set(okR - btnW, okT, okR, okT + btnH);
            modalCancelRect.set(okR - btnW * 2f - gap, okT, okR - btnW - gap, okT + btnH);
            paint.setAlpha(alpha);
            paint.setColor(modalDanger ? Color.parseColor("#EF4444") : colorAccent);
            canvas.drawRoundRect(modalOkRect, 14f, 14f, paint);
            paint.setColor(colorControlBg);
            canvas.drawRoundRect(modalCancelRect, 14f, 14f, paint);
            textPaint.setAlpha(alpha);
            textPaint.setColor(Color.WHITE); textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Button)); textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            Paint.FontMetrics bfm = textPaint.getFontMetrics();
            String okLabel = modalConfirmLabel == null || modalConfirmLabel.isEmpty() ? t("Confirm", "确定") : modalConfirmLabel;
            canvas.drawText(okLabel, modalOkRect.centerX() - textPaint.measureText(okLabel) / 2f,
                    modalOkRect.centerY() - (bfm.descent + bfm.ascent) / 2f, textPaint);
            textPaint.setColor(colorTextSub); textPaint.setTypeface(Typeface.DEFAULT);
            String cancelLabel = t("Cancel", "取消");
            canvas.drawText(cancelLabel, modalCancelRect.centerX() - textPaint.measureText(cancelLabel) / 2f,
                    modalCancelRect.centerY() - (bfm.descent + bfm.ascent) / 2f, textPaint);
        } else {
            float listL = left + 20f, listR = left + cardW - 20f;
            float listT = top + 78f, listB = top + cardH - 20f;
            modalListRect.set(listL, listT, listR, listB);
            float rowH = 58f, gap = 12f;
            float contentH = modalItems.size() * (rowH + gap);
            modalListMaxScrollY = contentH > (listB - listT) ? contentH - (listB - listT) : 0f;
            if (modalListScrollY > modalListMaxScrollY) modalListScrollY = modalListMaxScrollY;
            if (modalListScrollY < 0f) modalListScrollY = 0f;

            modalItemRects.clear(); modalItemIdx.clear();
            canvas.save();
            canvas.clipRect(modalListRect);
            for (int i = 0; i < modalItems.size(); i++) {
                float iy = listT + i * (rowH + gap) - modalListScrollY;
                if (iy + rowH < listT || iy > listB) continue;
                RectF row = new RectF(listL, iy, listR, iy + rowH);
                modalItemRects.add(row); modalItemIdx.add(i);
                paint.setAlpha(alpha);
                paint.setColor(i == modalSelected ? colorAccent : colorControlBg);
                canvas.drawRoundRect(row, 14f, 14f, paint);
                textPaint.setAlpha(alpha);
                textPaint.setColor(i == modalSelected ? Color.WHITE : colorTextMain);
                textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Button)); textPaint.setTypeface(Typeface.DEFAULT);
                Paint.FontMetrics fm = textPaint.getFontMetrics();
                String item = ellipsizeText(modalItems.get(i), textPaint, row.width() - 40f);
                float baseY = row.centerY() - (fm.descent + fm.ascent) / 2f;
                // 权限类条目的状态符：未授权是小圆点（○，随正文色），已授权变成绿色的勾（✓）。
                if (item.startsWith("✓") || item.startsWith("○")) {
                    boolean done = item.charAt(0) == '✓';
                    textPaint.setColor(done ? Color.parseColor("#10B981") : colorTextSub);
                    canvas.drawText(item.substring(0, 1), row.left + 20f, baseY, textPaint);
                    float markW = textPaint.measureText(item.substring(0, 1));
                    textPaint.setColor(i == modalSelected ? Color.WHITE : colorTextMain);
                    canvas.drawText(item.substring(1), row.left + 20f + markW, baseY, textPaint);
                } else {
                    canvas.drawText(item, row.left + 20f, baseY, textPaint);
                }
            }
            canvas.restore();
        }
        canvas.restore();
        paint.setAlpha(255); textPaint.setAlpha(255);
    }

    private void drawPanelToast(Canvas canvas) {
        if (panelToastAnim <= 0f || panelToastText.isEmpty()) return;
        textPaint.setTextSize(22f); textPaint.setTypeface(Typeface.DEFAULT);
        float tw = textPaint.measureText(panelToastText);
        float pillW = tw + 60f;
        float pillH = 56f;
        float left = panelRect.centerX() - pillW / 2f;
        float top = panelRect.bottom - pillH - 80f;
        RectF r = new RectF(left, top, left + pillW, top + pillH);
        int alpha = (int) (255f * panelToastAnim);
        paint.setAlpha(alpha);
        paint.setColor(withAlpha(isLightTheme ? colorBgPanel : colorCardBg, 0xF2));
        if (isLightTheme && !isLiquidGlass) paint.setShadowLayer(18f, 0, 8f, Color.parseColor("#30000000"));
        canvas.drawRoundRect(r, 28f, 28f, paint); paint.clearShadowLayer();
        textPaint.setAlpha(alpha);
        textPaint.setColor(colorTextMain);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        canvas.drawText(panelToastText, r.centerX() - tw / 2f, r.centerY() - (fm.descent + fm.ascent) / 2f, textPaint);
        paint.setAlpha(255); textPaint.setAlpha(255);
    }

    public interface AiInputBridge {
        void showAiInput(RectF rect, String hint, boolean visible);
        String getAiInputText();
        void clearAiInputText();
        void setAiInputText(String text);
    }

    public void setAiInputBridge(AiInputBridge bridge) { this.aiInputBridge = bridge; invalidate(); }
    
    public static List<Module> allModules = new ArrayList<>();
    public static Runnable onModuleToggled;
    public static Runnable onAccentChanged;
    public static Runnable onThemeChanged;

    /** 所有组件（含 HUD、悬浮球、通知条、预览壳输入框）统一读取当前派生 Roles。 */
    public static Roles themeRoles() { return currentRoles; }
    public static float panelCornerPx() {
        return instance != null ? instance.appPanelCorner() : 30f;
    }
    public static int accentColor() { return currentRoles.accent; }
    public static float textScale() { return appTextScale; }
    public static float scaledTextSize(float base) { return base * appTextScale; }
    public static int themeTextMain() { return currentRoles.text1; }
    public static int themeTextSub() { return currentRoles.text2; }
    public static int themeCardBg() { return currentRoles.surface2; }
    public static int themePanelBg() { return currentRoles.ground; }
    public static int themeControlBg() { return currentRoles.surface3; }
    public static int themeStroke() { return currentRoles.hairline; }
    /** 半透明角色色：浅色/深色与强调色都跟随当前主题，不用纯黑/固定色。 */
    public static int inputBgColorValue() {
        return Argb.over(new Argb(currentRoles.surface2).withAlpha(0.82f), currentRoles.ground);
    }
    public int inputBgColor() { return inputBgColorValue(); }

    /** 根据外观的动效设置缩短/关闭动画时长。 */
    private int animDuration(int base) {
        if (appMotion == Appearance.MotionLevel.Off || appMode == Appearance.AppearanceMode.Saver) return 1;
        if (appMotion == Appearance.MotionLevel.Calm) return Math.max(60, base / 2);
        return base;
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Module longPressedModule = null;
    private final Runnable longPressRunnable = new Runnable() {
        @Override
        public void run() {
            if (longPressedModule != null && longPressedModule.hasSettings && !isScrolling && draggingSetting == null) {
                hasLongPressed = true; 
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                {
                    longPressedModule.isDrawerExpanded = !longPressedModule.isDrawerExpanded;
                    animateDrawer(longPressedModule, longPressedModule.isDrawerExpanded);
                }
            }
        }
    };

    public ClickGuiView(Context context) {
        super(context);
        instance = this; 
        AIChatStore.ensureLoaded(context);
        init();
        if (allModules.isEmpty()) initModules(); 
        ensureAppearancePrefs();
        applyAppearance();
        AiTools.ensureLoaded(context);
        AiTools.setMonitorListener((taskId, result) -> handler.post(() -> onAiMonitorDone(taskId, result)));
        registerAiPassiveListener();
    }

    public static Module getModule(String nameEn) {
        for (Module m : allModules) if (m.nameEn.equals(nameEn)) return m; return null;
    }

    public static void toggleModule(Module m) {
        if (m == null) return;
        m.enabled = !m.enabled;
        
        if (instance != null) {
            instance.animateSwitch(m);
            instance.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        }
        
        if (onModuleToggled != null) onModuleToggled.run();
        DynamicIslandView.push(m.nameEn, m.enabled);
        NotificationView.show(m.nameEn, m.nameZh, m.enabled);
    }

    public void animateSwitch(Module m) { 
        ValueAnimator va = ValueAnimator.ofFloat(m.animProgress, m.enabled ? 1f : 0f); 
        va.setDuration(animDuration(200)); 
        va.addUpdateListener(a -> { 
            m.animProgress = (float) a.getAnimatedValue(); 
            invalidate(); 
            if (SolsticeGuiView.instance != null) SolsticeGuiView.instance.invalidate();
        }); 
        va.start(); 
    }

    /** 参考 color/ThemeResolver.roles、style/StyleResolver.adjust/effectiveStyle/knobsFor、
     *  color/Roles.saver 与 tokens/Tokens.kt 的 1:1 投影；旧字段名保留为当前派生 Roles 的投影。 */
    private void applyTheme() {
        Appearance.KitAppearance a = appAppearance == null
                ? Appearance.KitAppearance.defaultAppearance() : appAppearance;
        boolean saver = a.saver();
        boolean dark;
        if (saver || a.mode == Appearance.AppearanceMode.Dark) dark = true;
        else if (a.mode == Appearance.AppearanceMode.Light) dark = false;
        else {
            try {
                int ui = getContext().getResources().getConfiguration().uiMode
                        & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
                dark = ui != android.content.res.Configuration.UI_MODE_NIGHT_NO;
            } catch (Throwable ignored) { dark = true; }
        }
        isLightTheme = !dark;
        Roles roles = Packs.roles(a.pack, a.accent, dark, saver);
        Appearance.Style effective = StyleResolver.effectiveStyle(a.style, false, saver);
        roles = StyleResolver.adjust(roles, effective);
        // Graphite's Indigo/Sky/Sage (Accents.graphite) act on the accent role, via Roles.withAccent.
        for (Accents.AccentSwatch g : Accents.GRAPHITE) {
            if (g.id.equals(a.accent)) { roles = roles.withAccent(g.of(dark)); break; }
        }
        currentRoles = roles;
        colorBgPanel = roles.ground;
        colorBgSidebar = roles.surface1;
        colorCardBg = roles.surface2;
        colorControlBg = roles.surface3;
        colorTextMain = roles.text1;
        colorTextSub = roles.text2;
        colorAccent = roles.accent;
        colorStroke = roles.hairline;
        colorSwitchBg = Argb.over(roles.hairline, roles.surface3);
        appKnobs = StyleResolver.knobsFor(a.style, a.fineTune, false, saver);
        appTokens = Appearance.Tokens.of(a.density);
        isLiquidGlass = effective == Appearance.Style.Glass;
        isOutlineSurface = appKnobs.edges != Appearance.Edges.None
                || effective == Appearance.Style.Brutal || effective == Appearance.Style.Paper
                || effective == Appearance.Style.Signal;
        // text/TextScalePolicy.kt：Smallest/Small/Normal/Large = 0.85/0.92/1.0/1.15
        appTextScale = Appearance.TextScalePolicy.frameScale(1f, a.textSize);
    }

    private void init() {
        touchSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        paint = new Paint(Paint.ANTI_ALIAS_FLAG); textPaint = new ScaledTextPaint(Paint.ANTI_ALIAS_FLAG);
        iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG); iconPaint.setStyle(Paint.Style.STROKE); iconPaint.setStrokeWidth(u(3.5f)); iconPaint.setStrokeCap(Paint.Cap.ROUND); iconPaint.setStrokeJoin(Paint.Join.ROUND);
        glassHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG); glassHighlightPaint.setStyle(Paint.Style.STROKE); glassHighlightPaint.setStrokeWidth(1.5f);
        spinnerPaint = new Paint(Paint.ANTI_ALIAS_FLAG); spinnerPaint.setStyle(Paint.Style.STROKE); spinnerPaint.setStrokeWidth(4f); spinnerPaint.setStrokeCap(Paint.Cap.ROUND);

        panelRect = new RectF(); sidebarRect = new RectF(); searchRect = new RectF(); langRect = new RectF(); fullScreenHitbox = new RectF(); gearHitbox = new RectF(); miniHitbox = new RectF();
        aiSessionRows.clear(); aiSessionMoreRects.clear(); aiMenuItemRects.clear();
        for (int i = 0; i < categoryRects.length; i++) categoryRects[i] = new RectF();

        setAlpha(0f); setScaleX(0f); setScaleY(0f); setVisibility(View.GONE);
    }

    private void initModules() {
        // 大列表：除「渲染」分类外全部清空；渲染里只删 透视光环/夜视模式/玩家追踪，
        // 保留 灵动岛/模块提示/功能列表（这三个是 HUD 渲染的开关）。
        allModules.clear();
        AIConfig.ensureLoaded(getContext());
        AIChatStore.ensureLoaded(getContext());

        Module island = new Module("DynamicIsland", "灵动岛", "Show animated top pill.", "屏幕顶端显示灵动岛。", 1, true);
        island.settings.add(new Mode("Mode", "模式", new String[]{"Classic", "HUD"}, new String[]{"经典", "状态栏"}, 1));
        island.settings.add(new Mode("Alerts", "功能提示", new String[]{"Off", "On"}, new String[]{"关闭", "开启"}, 1));
        allModules.add(island);

        Module notif = new Module("Notifications", "模块提示", "Show HUD toggle alerts.", "屏幕右下角显示模块开关提示。", 1, true);
        notif.settings.add(new Mode("Style", "风格", new String[]{"Classic", "Vape", "Outline"}, new String[]{"经典", "Vape", "描边"}, 0));
        notif.settings.add(new Slider("Scale", "缩放大小", 50, 150, 100));
        notif.settings.add(new Slider("Max", "并存数", 1, 8, 4));
        allModules.add(notif);

        Module arrayList = new Module("ArrayList", "功能列表", "Display enabled modules.", "在屏幕右上角显示已开启功能。", 1, true);
        // 语言放在最前（风格的上方）：中文排第一，英文排第二，默认英文
        arrayList.settings.add(new Mode("Lang", "语言", new String[]{"Chinese", "English"}, new String[]{"中文", "英文"}, 1));
        arrayList.settings.add(new Mode("Style", "风格", new String[]{"Classic", "Glow", "Neon", "Vape"}, new String[]{"经典", "辉光", "霓虹", "Vape"}, 1));
        arrayList.settings.add(new Mode("Color", "颜色", new String[]{"Rainbow", "Blue", "Custom"}, new String[]{"彩虹", "原版蓝", "自定义"}, 0));
        arrayList.settings.add(new ColorPicker("Hue", "色相(自定义)", 200));
        arrayList.settings.add(new Slider("Pos X", "X轴", 0, 100, 100));
        arrayList.settings.add(new Slider("Pos Y", "Y轴", 0, 100, 0));
        arrayList.settings.add(new Slider("Scale", "缩放比例", 50, 150, 100));
        arrayList.settings.add(new Slider("Glow", "辉光强度", 0, 100, 60));
        arrayList.settings.add(new Mode("Font", "字体", new String[]{"Normal", "Serif", "Mono", "Pixel"}, new String[]{"默认", "衬线", "等宽", "像素"}, 0));
        arrayList.settings.add(new Mode("Tags", "详细后缀", new String[]{"None", "Simple"}, new String[]{"隐藏", "简略"}, 0));
        allModules.add(arrayList);

        Module appearance = new Module("Appearance", "外观", "Theme, colours, background and text.", "主题、配色、背景与文字等外观设置。", 2, true);
        appearance.switchHidden = true;
        allModules.add(appearance);

        Module aiAccess = new Module("AIAccess", "AI接入", "Configure AI provider.", "设置 AI 提供商", 2, false);
        aiAccess.switchHidden = true;
        aiAccess.settings.add(new TextField("URL", "接口 URL", AIConfig.apiUrl + (AIConfig.apiAutoV1Disabled ? "#" : ""), false, "域名或 IP，自动补 /v1；末尾加 # 不补全", "域名或 IP，自动补 /v1；末尾加 # 不补全"));
        aiAccess.settings.add(new TextField("Key", "密钥", AIConfig.apiKey, true, "Enter API key", "输入 API 密钥"));
        aiAccess.settings.add(new ModelSelector("Model", "选择模型"));
        aiAccess.settings.add(new TextField("Rate", "一分钟并发数限制", String.valueOf(AIConfig.rpm), false, true, "0 = unlimited", "0 = 不限制"));
        allModules.add(aiAccess);

        Module aiPerm = new Module("AIPermissions", "AI 权限", "Overlay, accessibility and screen capture.", "悬浮窗、无障碍与屏幕录制权限", 2, true);
        aiPerm.switchHidden = true;
        allModules.add(aiPerm);

        for (Module m : allModules) m.calcHeights();
    }

    private void initModulesOld() {
        allModules.clear();
        addMod("KillAura", "杀戮光环", "Attack automatically.", "自动攻击范围内实体。", 0, true);
        getModule("KillAura").settings.add(new Mode("Mode", "模式", new String[]{"Single", "Switch", "Multi"}, new String[]{"单体", "切换", "多目标"}, 0));
        getModule("KillAura").settings.add(new Slider("Range", "攻击范围", 10, 60, 30));

        addMod("CPS", "点击速度", "Limit clicks per second.", "限制每秒自动点击上限。", 0, true);
        getModule("CPS").settings.add(new Slider("Speed", "速度", 1, 20, 12));

        addMod("Velocity", "防击退", "Modify knockback taken.", "修改受到攻击时的击退距离。", 0, false);
        getModule("Velocity").settings.add(new Slider("Horizontal", "水平击退", 0, 100, 0));
        getModule("Velocity").settings.add(new Slider("Vertical", "垂直击退", 0, 100, 0));

        addMod("Criticals", "刀刀暴击", "Always do critical hits.", "每次攻击强制触发暴击伤害。", 0, false);
        getModule("Criticals").settings.add(new Mode("Mode", "模式", new String[]{"Packet", "Jump", "Mini"}, new String[]{"发包", "跳跃", "微跳"}, 0));

        addMod("Reach", "极限距离", "Increase attack reach.", "增加合法攻击判定距离。", 0, false);
        getModule("Reach").settings.add(new Slider("Distance", "距离", 30, 60, 42));

        addMod("HitBox", "扩大体积", "Expand entity hitboxes.", "扩大实体受击体积箱。", 0, false);
        getModule("HitBox").settings.add(new Slider("Expand", "扩大倍数", 1, 10, 2));

        addMod("AimAssist", "辅助瞄准", "Helps you aim.", "自动瞄准实体。", 0, true);
        addMod("TargetStrafe", "环绕攻击", "Strafe around targets.", "攻击时自动环绕目标走位。", 0, false);
        
        addMod("Sprint", "自动疾跑", "Automatically sprint.", "无需双击自动疾跑。", 1, true);
        getModule("Sprint").settings.add(new Mode("Dir", "方向", new String[]{"All", "Forward"}, new String[]{"全向", "仅向前"}, 0));

        addMod("Fly", "飞行模式", "Fly like creative.", "像创造模式一样飞行。", 1, false);
        getModule("Fly").settings.add(new Slider("Speed", "飞行速度", 1, 50, 10));

        addMod("Timer", "变速齿轮", "Change game tick speed.", "改变游戏全局运行速度。", 1, false);
        getModule("Timer").settings.add(new Slider("Multiplier", "倍率", 1, 50, 20));

        addMod("Speed", "连跳加速", "Move faster.", "自动连跳并增加移动速度。", 1, false);
        getModule("Speed").settings.add(new Mode("Mode", "模式", new String[]{"Bhop", "Strafe"}, new String[]{"连跳", "空移"}, 0));

        addMod("HighJump", "极高跳跃", "Jump higher than normal.", "突破原版跳跃高度限制。", 1, false);
        addMod("Step", "自动跃上", "Step up blocks.", "遇到方块时自动跃上。", 1, false);

        addMod("Scaffold", "自动搭桥", "Place blocks under you.", "在脚下虚空自动放置方块。", 2, false);
        getModule("Scaffold").settings.add(new Slider("Delay", "延迟", 0, 20, 10));

        addMod("FastPlace", "快速放置", "Remove place delay.", "移除右键延迟。", 2, true);
        addMod("Nuke", "核弹挖矿", "Break all blocks around.", "瞬间摧毁周围所有特定方块。", 2, false);

        addMod("NoFall", "无掉落伤", "Prevent fall damage.", "防止从高处掉落受到伤害。", 3, true);
        addMod("InvManager", "背包管理", "Manage inventory.", "自动清理无用物品并整理背包。", 3, false);
        addMod("AutoArmor", "自动穿甲", "Equips best armor.", "自动穿戴最好的装备。", 3, true);
        addMod("AutoPot", "自动丢药", "Throws potions.", "血量低时自动丢治疗药水。", 3, false);
        addMod("ChestStealer", "自动偷箱", "Steal items from chests.", "一键拿走箱子里的所有物品。", 3, false);
        addMod("Blink", "瞬移卡顿", "Hold packets to blink.", "拦截发包，在别人眼里像瞬移。", 3, false);

        addMod("AutoRespawn", "自动重生", "Respawn instantly.", "死亡后瞬间复活。", 4, true);
        addMod("Freecam", "灵魂出窍", "Move camera freely.", "本体留在原地，视角自由飞行。", 4, false);
        addMod("Spammer", "自动喊话", "Spam chat.", "自动喊话刷屏。", 4, false);

        Module island = new Module("DynamicIsland", "灵动岛", "Show animated top pill.", "屏幕顶端显示灵动岛。", 5, true);
        island.settings.add(new Mode("Mode", "模式", new String[]{"Classic", "HUD"}, new String[]{"经典", "状态栏"}, 1));
        island.settings.add(new Mode("Alerts", "功能提示", new String[]{"Off", "On"}, new String[]{"关闭", "开启"}, 1));
        allModules.add(island);

        Module notif = new Module("Notifications", "模块提示", "Show HUD toggle alerts.", "屏幕右下角显示模块开关提示。", 5, true);
        notif.settings.add(new Mode("Style", "风格", new String[]{"Classic", "Vape", "Outline"}, new String[]{"经典", "Vape", "描边"}, 0));
        notif.settings.add(new Slider("Scale", "缩放大小", 50, 150, 100));
        notif.settings.add(new Slider("Max", "并存数", 1, 8, 4));
        allModules.add(notif);

        Module arrayList = new Module("ArrayList", "功能列表", "Display enabled modules.", "在屏幕右上角显示已开启功能。", 5, true);
        arrayList.settings.add(new Mode("Style", "风格", new String[]{"Classic", "Glow", "Neon", "Vape"}, new String[]{"经典", "辉光", "霓虹", "Vape"}, 1));
        arrayList.settings.add(new Mode("Color", "颜色", new String[]{"Rainbow", "Blue", "Custom"}, new String[]{"彩虹", "原版蓝", "自定义"}, 0));
        arrayList.settings.add(new ColorPicker("Hue", "色相(自定义)", 200)); 
        arrayList.settings.add(new Slider("Pos X", "X轴", 0, 100, 100));
        arrayList.settings.add(new Slider("Pos Y", "Y轴", 0, 100, 0));
        arrayList.settings.add(new Slider("Scale", "缩放比例", 50, 150, 100));
        arrayList.settings.add(new Slider("Glow", "辉光强度", 0, 100, 60));
        arrayList.settings.add(new Mode("Font", "字体", new String[]{"Normal", "Serif", "Mono", "Pixel"}, new String[]{"默认", "衬线", "等宽", "像素"}, 0));
        arrayList.settings.add(new Mode("Tags", "详细后缀", new String[]{"None", "Simple"}, new String[]{"隐藏", "简略"}, 1));
        arrayList.settings.add(new Mode("Lang", "语言", new String[]{"English", "Chinese"}, new String[]{"英文", "中文"}, 1));
        allModules.add(arrayList);

        addMod("ESP", "透视光环", "See entities through walls.", "隔墙高亮显示实体位置。", 5, true);
        getModule("ESP").settings.add(new Mode("Mode", "样式", new String[]{"Box", "Outline", "Chams"}, new String[]{"方框", "描边", "着色"}, 0));

        addMod("Fullbright", "夜视模式", "See in the dark.", "修改亮度以在黑暗中视物。", 5, true);
        addMod("Tracers", "玩家追踪", "Draw lines to players.", "绘制连接玩家的线条。", 5, false);

        for(Module m : allModules) m.calcHeights();
    }

    private void addMod(String nEn, String nZh, String dEn, String dZh, int cat, boolean e) { allModules.add(new Module(nEn, nZh, dEn, dZh, cat, e)); }
    private static String t(String en, String zh) { return isEnglish ? en : zh; }
    public static String tr(String zh, String en) { return isEnglish ? en : zh; }
    public static boolean isGuiVisible() { return instance != null && instance.isVisible; }
    public static boolean isMiniMode() { return instance != null && instance.isMini; }

    /** 已同步补算过首帧的实时背景 key（防白屏首开闪烁；有界防泄漏）。 */
    private static final java.util.HashSet<String> SYNC_LIVE_KEYS = new java.util.HashSet<>();

    public void setSearchText(String text) { this.searchText = text.toLowerCase(java.util.Locale.ROOT); scrollY = 0f; switchCategory(currentCategoryIndex); }
    public void setSearchFocused(boolean focused) { if (searchFocused != focused) { searchFocused = focused; invalidate(); } }
    public void setOnSearchRequestListener(Runnable listener) { this.onSearchRequest = listener; }
    
    public void toggle(float x, float y) { if (isVisible) closeGui(); else openGui(x, y); }
    public void toggle() { toggle(0, 0); } 

    public void openGui(float x, float y) {
        draggingSetting = null; isScrolling = false; hasLongPressed = false;
        appearanceOpen = false; appearanceAnim = 0f; appBackPressed = false;
        
        isVisible = true; setVisibility(View.VISIBLE);
        liveScheduler.setHeld(false);
        liveScheduler.touch();
        if (onGuiVisibilityChanged != null) onGuiVisibilityChanged.run();
        if (x != 0 && y != 0) { setPivotX(x); setPivotY(y); } 
        else { setPivotX(getWidth()/2f); setPivotY(getHeight()/2f); }
        
        animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(animDuration(350)).setInterpolator(new OvershootInterpolator(1.1f)).start();
        switchCategory(currentCategoryIndex);
    }

    public void closeGui() {
        isVisible = false; draggingSetting = null; isScrolling = false; aiDragMode = 0;
        liveScheduler.setHeld(true);
        closeAiSessionMenu();
        appearanceOpen = false; appearanceAnim = 0f; appBackPressed = false;
        syncAiInput();
        if (onGuiVisibilityChanged != null) onGuiVisibilityChanged.run();
        animate().alpha(0f).scaleX(0f).scaleY(0f).setDuration(animDuration(250)).setInterpolator(new DecelerateInterpolator()).withEndAction(() -> setVisibility(View.GONE)).start();
    }

    private void switchCategory(int index) {
        if (isMini && index != 0) return;   // 小窗锁定：只允许 AI 页，侧栏/快捷入口不得切到渲染/设置
        currentCategoryIndex = index; scrollY = 0f;
        if (appearanceOpen || appearanceAnim > 0f) { appearanceOpen = false; appearanceAnim = 0f; appBackPressed = false; }
        if (index == 0) {
            aiStepFoldOpen = false; aiFoldAnim = 0f;   // KitStepFoldLine: a new session starts unfolded
            aiInSession = false; activeAiSession = null; aiChatScrollY = 0f; aiPageAnim = 0f;
            aiSeenSessionId = null; aiSeenMsgCount = -1; aiMsgAnimStart = 0L;
            aiPressedRow = -1; aiBackPressed = false; aiSendPressed = false;
            if (aiFabPressed) animateFabPress(false);
            if (!isVisible || getContext() != null) aiListEnterStart = System.currentTimeMillis();
            moduleListEnterStart = System.currentTimeMillis();
        }
        closeAiSessionMenu();
        syncAiInput();
        ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(animDuration(250)); va.setInterpolator(new DecelerateInterpolator());
        va.addUpdateListener(a -> { listAlpha = (float) a.getAnimatedValue(); listOffsetY = 30f * (1f - listAlpha); invalidate(); }); va.start();
    }

    private void toggleTheme() {
        appMode = isLightTheme ? Appearance.AppearanceMode.Dark : Appearance.AppearanceMode.Light;
        saveAppearancePrefs(); applyAppearance();
    }
    private void toggleGlass() {
        appStyle = isLiquidGlass ? Appearance.Style.Solid : Appearance.Style.Glass;
        appFineTune = Appearance.FineTuneChoice.None;
        appCorners = StyleResolver.spec(appStyle).defaults.corners;   // KitStyles.choose
        appDensity = Appearance.Density.Comfortable;
        saveAppearancePrefs(); applyAppearance();
    }
    /** 折叠/展开的双向动画：行数逐个收合或展开（240ms，跟随全局动效时长）。 */
    private void animateFold() {
        try {
            ValueAnimator va = ValueAnimator.ofFloat(aiFoldAnim, aiStepFoldOpen ? 1f : 0f);
            va.setDuration(animDuration(240));
            va.addUpdateListener(a -> { aiFoldAnim = (float) a.getAnimatedValue(); invalidate(); });
            va.start();
        } catch (Throwable ignored) {
            aiFoldAnim = aiStepFoldOpen ? 1f : 0f;
            invalidate();
        }
    }

    /**
     * 由独立小窗状态算出最终小窗矩形（绝对像素），与 onDraw 里 miniAnim=1 的公式一致。
     * 只依赖恒定的画布尺寸与 miniW/miniH/miniOffX/miniOffY，不受窗口尺寸反向影响。
     */
    private RectF computeMiniRect() {
        float viewW = getWidth(), viewH = getHeight();
        float tw = miniW > 0 ? miniW : viewW * 0.46f;
        float th = miniH > 0 ? miniH : viewH * 0.62f;
        tw = Math.max(MINI_MIN_W, Math.min(viewW - 60f, tw));
        th = Math.max(MINI_MIN_H, Math.min(viewH - 60f, th));
        float tl = viewW - tw - 40f + miniOffX;
        float tt = viewH - th - 60f + miniOffY;
        // 钳制边界不依赖 tw/th：缩放时 miniOffX 已按 Δ宽 反向补偿把左缘钉死，
        // 若上界随宽度收缩就会吃掉补偿，左缘跟着尺寸跑，出现左右同时增长与抖动。
        // 固定用最小尺寸作基准，窗口越界由 OverlayWindow 按 Operit 口径钳制 lp.x/y。
        tl = Math.max(8f, Math.min(viewW - MINI_MIN_W - 8f, tl));
        tt = Math.max(8f, Math.min(viewH - MINI_MIN_H - 8f, tt));
        // 左上锚点钳制刻意用最小尺寸作基准（避免缩放时左缘随宽度跑、左右同时增长抖动），
        // 但 tw/th 可以远大于 MINI_MIN_W/H，于是 tl+tw / tt+th 会超出画布：
        // 特定比例下窗口右边一整条、下边一整条被屏幕裁掉（右上到右下、左下到右下）。
        // 这里把宽高按左上锚点之后的剩余空间收窄（不回头改 left/top），
        // 返回的矩形天然完整落在画布内，缩放补偿逻辑完全不动。
        tw = Math.min(tw, Math.max(MINI_MIN_W, viewW - 8f - tl));
        th = Math.min(th, Math.max(MINI_MIN_H, viewH - 8f - tt));
        RectF r = new RectF(tl, tt, tl + tw, tt + th);
        r.left = Math.max(8f, r.left);
        r.top = Math.max(8f, r.top);
        r.right = Math.min(r.right, viewW - 8f);
        r.bottom = Math.min(r.bottom, viewH - 8f);
        return r;
    }

    /** 把小窗矩形/退出状态主动推给悬浮窗，不依赖 onDraw 时序。 */
    private void notifyMiniRect(RectF r) {
        try {
            if (r == null) lastMiniRectForOverlay.setEmpty();
            else lastMiniRectForOverlay.set(r);
            if (onMiniRectChanged != null) onMiniRectChanged.onMiniRect(r);
        } catch (Throwable ignored) {}
    }

    /** 进入 AI 小窗：面板收缩为右下角小窗、悬浮球隐藏；无会话时自动接最近会话。 */
    public static void enterMiniMode() {
        try {
            ClickGuiView self = instance;
            if (self == null || self.isMini) return;
            if (self.activeAiSession == null) {
                AIChatStore.ensureLoaded(self.getContext());
                AIChatStore.Session best = null;
                for (int i = 0; i < AIChatStore.sessions.size(); i++) {
                    AIChatStore.Session s = AIChatStore.sessions.get(i);
                    if (s != null && (best == null || s.updatedAt > best.updatedAt)) best = s;
                }
                if (best == null) return;
                self.activeAiSession = best;
                self.aiInSession = true;
                self.aiPageAnim = 1f;
            }
            self.currentCategoryIndex = 0;
            self.isMini = true;
            // 窗口立刻缩到小窗尺寸：别处从这一刻起就没有可交互悬浮窗，点击正常
            self.notifyMiniRect(self.computeMiniRect());
            self.animateMini(1f);
            setBallVisible(false);
            self.syncAiInput();
        } catch (Throwable ignored) {}
    }

    /** 退出 AI 小窗：恢复大窗与悬浮球。 */
    public static void exitMiniMode() {
        try {
            ClickGuiView self = instance;
            if (self == null || !self.isMini) return;
            self.isMini = false;
            // 立刻恢复全屏窗口，画布尺寸随之按当前屏幕自适应
            self.notifyMiniRect(null);
            self.animateMini(0f);
            setBallVisible(true);
            self.syncAiInput();
        } catch (Throwable ignored) {}
    }

    private void animateMini(float target) {
        try {
            ValueAnimator va = ValueAnimator.ofFloat(miniAnim, target);
            va.setDuration(animDuration(320)); va.setInterpolator(new DecelerateInterpolator());
            va.addUpdateListener(a -> {
                miniAnim = (float) a.getAnimatedValue();
                syncAiInput();   // 面板矩形随动画变化，输入框位置逐帧跟随
                invalidate();
            });
            va.start();
        } catch (Throwable ignored) {
            miniAnim = target;
            syncAiInput();
            invalidate();
        }
    }

    private static void setBallVisible(final boolean visible) {
        try {
            ballVisibleState = visible;
            Runnable r = new Runnable() { @Override public void run() {
                try { floatingBall.setVisibility(visible ? View.VISIBLE : View.INVISIBLE); } catch (Throwable ignored) {}
                try { if (onBallVisibleChanged != null) onBallVisibleChanged.run(); } catch (Throwable ignored) {}
            } };
            if (Looper.myLooper() == Looper.getMainLooper()) r.run();
            else new Handler(Looper.getMainLooper()).post(r);
        } catch (Throwable ignored) {}
    }

    private void toggleFullscreen() {
        isFullscreen = !isFullscreen;
        ValueAnimator va = ValueAnimator.ofFloat(fullscreenAnim, isFullscreen ? 1f : 0f);
        va.setDuration(animDuration(350)); va.setInterpolator(new DecelerateInterpolator());
        va.addUpdateListener(a -> { fullscreenAnim = (float) a.getAnimatedValue(); scrollY = Math.max(maxScrollY, Math.min(0f, scrollY)); invalidate(); }); va.start();
    }

    private void openRightPanel(Module m) {
        if (activePanelModule == m) { closeRightPanel(); return; }
        activePanelModule = m; rightPanelScrollY = 0f; 
        if (rightPanelAnim == 1f) { invalidate(); return; } 
        ValueAnimator va = ValueAnimator.ofFloat(rightPanelAnim, 1f);
        va.setDuration(animDuration(300)); va.setInterpolator(new DecelerateInterpolator());
        va.addUpdateListener(a -> { rightPanelAnim = (float) a.getAnimatedValue(); invalidate(); }); va.start();
    }

    private void closeRightPanel() {
        if (activePanelModule == null) return;
        ValueAnimator va = ValueAnimator.ofFloat(rightPanelAnim, 0f);
        va.setDuration(animDuration(250)); va.setInterpolator(new DecelerateInterpolator());
        va.addUpdateListener(a -> { rightPanelAnim = (float) a.getAnimatedValue(); if (rightPanelAnim == 0f) activePanelModule = null; invalidate(); }); va.start();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        // This host Canvas has its OWN fixed-pixel coordinate system (panel, fonts, composer
        // were all authored in px). Kit dp values must NOT be multiplied by the screen density:
        // that scales the whole page ~3x on a high-density display. U stays at the host's 1:1.
        U = 1f;
        ToolScale.U = U;

        float viewW = getWidth(), viewH = getHeight();
        float normW = viewW * 0.78f, normH = viewH * 0.90f;
        float fullW = viewW - 50f, fullH = viewH - 50f;
        
        float curW = normW + (fullW - normW) * fullscreenAnim;
        float curH = normH + (fullH - normH) * fullscreenAnim;
        float left = (viewW - curW) / 2f, top = (viewH - curH) / 2f;
        // AI 小窗形态：在普通/全屏插值结果之上再向右下角小矩形过渡（内容元素尺寸不变，
        // 输入框随面板变短，发送键保持原大小）
        if (miniAnim > 0f) {
            float tw = miniW > 0 ? miniW : viewW * 0.46f;
            float th = miniH > 0 ? miniH : viewH * 0.62f;
            tw = Math.max(MINI_MIN_W, Math.min(viewW - 60f, tw));
            th = Math.max(MINI_MIN_H, Math.min(viewH - 60f, th));
            float tl = viewW - tw - 40f + miniOffX, tt = viewH - th - 60f + miniOffY;
            // 与 computeMiniRect 完全一致：边界固定，不随 tw/th 收缩，
            // 保证缩放时左上角锚定不被钳制吃掉（左右抖动根因）
            tl = Math.max(8f, Math.min(viewW - MINI_MIN_W - 8f, tl));
            tt = Math.max(8f, Math.min(viewH - MINI_MIN_H - 8f, tt));
            curW = curW + (tw - curW) * miniAnim;
            curH = curH + (th - curH) * miniAnim;
            left = left + (tl - left) * miniAnim;
            top = top + (tt - top) * miniAnim;
        }
        
        panelRect.set(left, top, left + curW, top + curH);
        // 面板窗口尺寸 = 小窗稳定矩形。动画期间不推插值矩形（否则窗口会被重新拉回
        // 接近全屏，出现"画了个小窗但整屏可交互窗口还在"的中间态）；进入/退出小窗由
        // enterMiniMode/exitMiniMode 主动通知，缩放手势由 onMiniResize 同步推窗口参数，
        // 这里再逐帧 post 会滞后一帧并叠加一条异步回路（缩放乱飘的根因）。
        if (onMiniRectChanged != null && isMini && !miniResizing && miniAnim > 0.99f) {
            if (!panelRect.equals(lastMiniRectForOverlay)) {
                lastMiniRectForOverlay.set(panelRect);
                onMiniRectChanged.onMiniRect(new RectF(panelRect));
            }
        }
        sidebarRect.set(left, top, left + (curW * 0.20f), top + curH);
        // 小窗模式：侧栏收起（零宽），AI 会话内容占满小窗
        if (isMini) sidebarRect.set(left, top, left, top + curH);
        float cornerRadius = appPanelCorner() - (appPanelCorner() * 0.5f * fullscreenAnim);

        paint.setColor(colorBgPanel);
        if(isLightTheme) paint.setShadowLayer(30f, 0, 15f, Color.parseColor("#25000000"));
        canvas.drawRoundRect(panelRect, cornerRadius, cornerRadius, paint); paint.clearShadowLayer();
        drawGlassHighlight(canvas, panelRect, cornerRadius);
        drawStyleSurface(canvas, panelRect, cornerRadius);

        if (!isMini) {
            canvas.save(); canvas.clipRect(sidebarRect);
            paint.setColor(colorBgSidebar);
            canvas.drawRoundRect(new RectF(sidebarRect.left, sidebarRect.top, sidebarRect.right + cornerRadius, sidebarRect.bottom), cornerRadius, cornerRadius, paint);
            canvas.restore();
            drawGlassHighlight(canvas, new RectF(sidebarRect.left, sidebarRect.top, sidebarRect.right, sidebarRect.bottom), cornerRadius);

            paint.setColor(colorStroke); paint.setStrokeWidth(2f);
            canvas.drawLine(sidebarRect.right, sidebarRect.top + 30f, sidebarRect.right, sidebarRect.bottom - 30f, paint);

            drawSidebar(canvas);
        }

        float listTop = panelRect.top + 130f;
        float listBottom = panelRect.bottom - 20f;
        
        Path mainClip = new Path();
        mainClip.addRoundRect(panelRect, cornerRadius, cornerRadius, Path.Direction.CW);
        canvas.save(); canvas.clipPath(mainClip); 

        // 实时背景铺满整个主内容区（含顶部返回/标题栏）；顶栏随后绘制在其上，
        // 返回按钮与标题不再被一块没有背景的顶部矩形隔开。
        if (appLiveStyle != null) drawLiveBackground(canvas, sidebarRect.right, panelRect.top, panelRect.right, panelRect.bottom);
        drawTopBar(canvas);

        if (appearanceOpen || appearanceAnim > 0f) {
            drawAppearancePage(canvas, listTop, listBottom);
        } else if (!searchText.isEmpty()) {
            canvas.save(); canvas.clipRect(sidebarRect.right, listTop, panelRect.right, listBottom);
            canvas.translate(0, scrollY + listOffsetY);
            textPaint.setAlpha((int)(255 * listAlpha)); paint.setAlpha((int)(255 * listAlpha));
            drawModules(canvas);
            canvas.restore();
        } else if (currentCategoryIndex == 0) {
            drawAiPanel(canvas, listTop, listBottom);
        } else {
            canvas.save(); canvas.clipRect(sidebarRect.right, listTop, panelRect.right, listBottom);
            canvas.translate(0, scrollY + listOffsetY);
            textPaint.setAlpha((int)(255 * listAlpha)); paint.setAlpha((int)(255 * listAlpha));
            drawModules(canvas);
            canvas.restore();
        }

        if (rightPanelAnim > 0f) drawRightPanel(canvas, cornerRadius, listTop, listBottom);
        if (aiMenuAnim > 0f) drawAiSessionMenu(canvas);
        drawModalOverlay(canvas);
        drawPanelToast(canvas);
        
        if (isMini) {
            // 右下角缩放握把：一根顺圆角拐弯的线（沿底边进入 → 圆角上折 → 沿右缘上行）
            Paint.Style prevStyle = paint.getStyle();
            float prevW = paint.getStrokeWidth();
            Paint.Cap prevCap = paint.getStrokeCap();
            int prevColor = paint.getColor();
            int prevAlpha = paint.getAlpha();
            // 行业三段式（四角边界标准画法）：底边直线 + 角部圆弧 + 右缘直线。
            // 规格与顶部拖动条对齐：粗细 = 条高(7)，近边距 = 顶条贴边距离(20)；
            // 弯角半径取自面板圆角数据，钳制在 12–20，保证肉眼可见的圆（内缩太深会变直角）。
            float sw = 7f;
            float in = 20f + sw / 2f;
            float len = 24f;
            float rb = Math.max(12f, Math.min(20f, appPanelCorner() - in));
            float rr = panelRect.right, bb = panelRect.bottom;
            float ox = rr - in, oy = bb - in;   // 两条内缩线的交点
            miniResizeZone.set(ox - rb - len - 10f, oy - rb - len - 10f, rr, bb);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(sw);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(miniResizing ? colorTextMain : colorTextSub);
            paint.setAlpha(miniResizing ? 255 : 200);
            // 整根线一条 Path 一次描完：内部接缝只画一遍，杜绝圆头端帽叠加出的深色点
            Path grip = new Path();
            grip.moveTo(ox - rb - len, oy);
            grip.lineTo(ox - rb, oy);
            grip.arcTo(new RectF(ox - 2f * rb, oy - 2f * rb, ox, oy), 90f, -90f);
            grip.lineTo(ox, oy - rb - len);
            canvas.drawPath(grip, paint);
            paint.setStyle(prevStyle);
            paint.setStrokeWidth(prevW);
            if (prevCap != null) paint.setStrokeCap(prevCap);
            paint.setColor(prevColor);
            paint.setAlpha(prevAlpha);
        }

        canvas.restore();
        if (!isMini) drawBottomStatus(canvas);   // 小窗不画左下角的账户/芯片（大面板专属）
    }
    
    /** {@code StyleResolver.spec} / the six *Spec.kt schools: each style's own visible surface. */
    private void drawStyleSurface(Canvas canvas, RectF r, float radius) {
        Appearance.Style style = StyleResolver.effectiveStyle(
                appStyle, false, appMode == Appearance.AppearanceMode.Saver);
        StyleResolver.StyleTokens tokens = StyleResolver.spec(style);
        Paint.Style oldStyle = paint.getStyle();
        float oldWidth = paint.getStrokeWidth();
        int oldColor = paint.getColor();
        switch (style) {
            case Brutal: {
                // BrutalSpec: flattensNested + soft corners + a hard double hairline; no glass lift.
                float rr = Math.min(radius, Math.max(4f, tokens.sharpRadius));
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(4f);
                paint.setColor(currentRoles.hairline);
                canvas.drawRoundRect(new RectF(r.left + 5f, r.top + 5f, r.right + 4f, r.bottom + 4f), rr, rr, paint);
                paint.setStrokeWidth(2f); paint.setColor(currentRoles.text3);
                canvas.drawRoundRect(new RectF(r.left + 12f, r.top + 12f, r.right - 12f, r.bottom - 12f), rr, rr, paint);
                break;
            }
            case Paper: {
                // PaperSpec: sharp corners + rules at STYLE_PAPER_RULE_ALPHA, ruled like a sheet.
                int rule = new com.pixelsight.gui.theme.Argb(currentRoles.hairline)
                        .withAlpha(com.pixelsight.gui.theme.FlutterKit.STYLE_PAPER_RULE_ALPHA);
                paint.setColor(rule);
                for (float y = r.top + 132f; y < r.bottom - 24f; y += 56f)
                    canvas.drawRect(r.left + 24f, y, r.right - 24f, y + 1.8f, paint);
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2f);
                canvas.drawRoundRect(new RectF(r.left + 8f, r.top + 8f, r.right - 8f, r.bottom - 8f),
                        tokens.sharpRadius, tokens.sharpRadius, paint);
                break;
            }
            case Signal: {
                // SignalPalette: head bar + the alert lamp along the panel's edge.
                int[] pal = StyleResolver.signalPalette(currentRoles.dark);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(pal[6]);
                canvas.drawRoundRect(new RectF(r.left + 10f, r.top + 8f, r.right - 10f, r.top + 13f), 2f, 2f, paint);
                for (int i = 0; i < 3; i++) {
                    paint.setColor(i == 2 ? pal[7] : pal[5]);
                    canvas.drawCircle(r.right - 26f - i * 18f, r.top + 26f, 6f, paint);
                }
                break;
            }
            case Soft: {
                // SoftSpec: dependsOnDepth + raised face; a lifted band on top, never a glass lens.
                paint.setColor(new com.pixelsight.gui.theme.Argb(currentRoles.surface2).withAlpha(.85f));
                canvas.drawRoundRect(new RectF(r.left + 12f, r.top + 12f, r.right - 12f, r.top + 104f),
                        Math.min(radius, 24f), Math.min(radius, 24f), paint);
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2f);
                paint.setColor(currentRoles.hairline);
                canvas.drawRoundRect(new RectF(r.left + 12f, r.top + 12f, r.right - 12f, r.top + 104f),
                        Math.min(radius, 24f), Math.min(radius, 24f), paint);
                break;
            }
            case Glass: {
                // GlassSpec.kt: PANE_INSET=6, PANE_CORNER_BOOST=4, SHEEN=.08,
                // CHOSEN_TINT_DARK=.20 / CHOSEN_TINT_LIGHT=.12, CHOSEN_RIM=1.5.
                // 一整层可见的玻璃 tint + 斜向 sheen；Solid 分支是 default 的空基线。
                paint.setStyle(Paint.Style.FILL);
                float tintA = isLightTheme ? .12f : .20f;   // CHOSEN_TINT_LIGHT / CHOSEN_TINT_DARK
                int tintColor = isLightTheme ? 0xFFFFFFFF : 0xFFBFD4EA;
                paint.setColor(new com.pixelsight.gui.theme.Argb(tintColor).withAlpha(tintA));
                canvas.drawRoundRect(r, radius, radius, paint);
                int sheenA = (int) (255f * .08f);          // GlassSpec.SHEEN
                paint.setShader(new android.graphics.LinearGradient(
                        r.left, r.top, r.right, r.top + r.height() * .55f,
                        Color.argb(sheenA, 255, 255, 255), Color.argb(0, 255, 255, 255),
                        android.graphics.Shader.TileMode.CLAMP));
                canvas.drawRoundRect(r, radius, radius, paint);
                paint.setShader(null);
                if (tokens.blursBehind) {
                    paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.5f);   // CHOSEN_RIM
                    paint.setColor(new com.pixelsight.gui.theme.Argb(0xFFFFFFFF).withAlpha(
                            isLightTheme ? .30f : .14f));
                    canvas.drawRoundRect(new RectF(r.left + 8f, r.top + 8f, r.right - 8f, r.bottom - 8f),
                            radius + tokens.paneCornerBoostDp, radius + tokens.paneCornerBoostDp, paint);
                }
                break;
            }
            default: break;   // Solid: flatLists, the plain baseline.
        }
        paint.setStyle(oldStyle); paint.setStrokeWidth(oldWidth); paint.setColor(oldColor);
    }

    /**
     * StyleTokens.dressesOwnLooks（style/Style.kt）：Brutal 和 Paper 会把自己的边缘画到
     * 「本来保留自身外观」的部分（气泡、代码、菜单、toast）上，让一屏读成同一流派；
     * Solid / Soft / Glass / Signal 保持气泡自己的 look，只通过 corner() 影响形状。
     * 参考 docs 里 "audit 2026-11-14: Brutal outlined the box but left ... the bubble soft"。
     */
    private void drawBubbleStyleSurface(Canvas canvas, RectF r, float radius) {
        Appearance.Style style = StyleResolver.effectiveStyle(
                appStyle, false, appMode == Appearance.AppearanceMode.Saver);
        if (style != Appearance.Style.Brutal && style != Appearance.Style.Paper) return;
        StyleResolver.StyleTokens tokens = StyleResolver.spec(style);
        Paint.Style oldStyle = paint.getStyle();
        float oldWidth = paint.getStrokeWidth();
        int oldColor = paint.getColor();
        float rr = Math.min(radius, Math.max(3f, tokens.sharpRadius));
        if (style == Appearance.Style.Brutal) {
            // BrutalSpec：硬双 hairline（面板版 4f/2f，气泡按自身尺寸收细）。
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.5f); paint.setColor(currentRoles.hairline);
            canvas.drawRoundRect(new RectF(r.left + 2f, r.top + 2f, r.right + 1f, r.bottom + 1f), rr, rr, paint);
            paint.setStrokeWidth(1.2f); paint.setColor(currentRoles.text3);
            canvas.drawRoundRect(new RectF(r.left + 6f, r.top + 6f, r.right - 6f, r.bottom - 6f), rr, rr, paint);
        } else {
            // PaperSpec：sharp corners + rules at STYLE_PAPER_RULE_ALPHA，像一张格纸。
            int rule = new com.pixelsight.gui.theme.Argb(currentRoles.hairline)
                    .withAlpha(com.pixelsight.gui.theme.FlutterKit.STYLE_PAPER_RULE_ALPHA);
            paint.setStyle(Paint.Style.FILL); paint.setColor(rule);
            if (r.height() > 40f) canvas.drawRect(r.left + 8f, r.bottom - 8f, r.right - 8f, r.bottom - 6.2f, paint);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.4f);
            canvas.drawRoundRect(new RectF(r.left + 3f, r.top + 3f, r.right - 3f, r.bottom - 3f), rr, rr, paint);
        }
        paint.setStyle(oldStyle); paint.setStrokeWidth(oldWidth); paint.setColor(oldColor);
    }

    private void drawGlassHighlight(Canvas canvas, RectF rect, float radius) {
        if (isOutlineSurface) {
            glassHighlightPaint.setColor(colorStroke);
            glassHighlightPaint.setStrokeWidth(2f);
            canvas.drawRoundRect(rect.left + 1f, rect.top + 1f, rect.right - 1f, rect.bottom - 1f, radius, radius, glassHighlightPaint);
            glassHighlightPaint.setStrokeWidth(1.5f);
            return;
        }
        if (!isLiquidGlass) return;
        // style/GlassLooks.kt + effects/FrostPolicy.kt + effects/RimLight.kt:
        // the lens share/specular/tint decide the highlight, the frost spec the tint, and the
        // directional rim reads RimLight.lit(cosine) along each edge (FALLOFF 1.6, FLOOR .35).
        boolean lens = Appearance.GlassLooks.lens(appGlassLook);
        Effects.FrostConditions cond = new Effects.FrostConditions(
                appMode == Appearance.AppearanceMode.Saver, false, false,
                appStyle == Appearance.Style.Glass, true);
        Effects.FrostSpec frost = Effects.FrostPolicy.spec(
                Effects.FrostRole.Composer, Effects.FrostStrength.Balanced, !isLightTheme, cond);
        float share = lens ? 1f : 0.55f;
        float spec = Appearance.GlassLooks.specularShare(appGlassLook);
        float tint = Appearance.GlassLooks.tintFactor(appGlassLook);
        float frostTint = frost == null ? 1f : Math.max(0f, Math.min(1f, frost.tintAlpha));
        int hiAlpha = (int) ((isLightTheme ? 0x60 : 0x25) * share * spec * tint * frostTint);
        if (hiAlpha > 255) hiAlpha = 255;
        glassHighlightPaint.setColor(Color.argb(hiAlpha, 255, 255, 255));
        canvas.drawRoundRect(rect.left + 1, rect.top + 1, rect.right - 1, rect.bottom - 1, radius, radius, glassHighlightPaint);
        // FrostPolicy.HIGHLIGHT_ALPHA=.20f：一块可见的斜向镜面高光（lens 才有）。
        // 旧实现只有一圈 1.5px 白描边，浅色主题下几乎看不见 -> 纯色和毛玻璃没区别。
        if (lens) {
            Paint.Style sh = glassHighlightPaint.getStyle();
            android.graphics.Shader oldShader = glassHighlightPaint.getShader();
            int sheen = (int) (255f * Effects.FrostPolicy.HIGHLIGHT_ALPHA * share * spec * tint);
            glassHighlightPaint.setStyle(Paint.Style.FILL);
            glassHighlightPaint.setShader(new android.graphics.LinearGradient(
                    rect.left, rect.top, rect.right, rect.top + rect.height() * .5f,
                    Color.argb(Math.min(255, sheen), 255, 255, 255), Color.argb(0, 255, 255, 255),
                    android.graphics.Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect.left + 1, rect.top + 1, rect.right - 1, rect.bottom - 1,
                    radius, radius, glassHighlightPaint);
            glassHighlightPaint.setShader(oldShader);
            glassHighlightPaint.setStyle(sh);
            glassHighlightPaint.setColor(Color.argb(hiAlpha, 255, 255, 255));
        }
        // RimLight: 8 segments per edge, cosine of the outward normal against the diagonal light.
        if (lens) {
            Paint.Style oldStyle = glassHighlightPaint.getStyle();
            float oldWidth = glassHighlightPaint.getStrokeWidth();
            int oldColor = glassHighlightPaint.getColor();
            float w = rect.width() - 2f, h = rect.height() - 2f;
            float[][] edges = {{rect.left+1, rect.top+1, rect.right-1, rect.top+1},
                               {rect.right-1, rect.top+1, rect.right-1, rect.bottom-1},
                               {rect.right-1, rect.bottom-1, rect.left+1, rect.bottom-1},
                               {rect.left+1, rect.bottom-1, rect.left+1, rect.top+1}};
            float[] light = {0.7071f, -0.7071f};
            for (float[] e : edges) {
                float nx = e[1] == e[3] ? 0f : (e[2] > e[0] ? 0f : 1f) * (e[3] > e[1] ? 1f : -1f);
                float ny = e[0] == e[2] ? (e[3] > e[1] ? 1f : -1f) : 0f;
                if (e[1] == e[3]) nx = 0f;
                float cosine = nx * light[0] + ny * light[1];
                float lit = Effects.RimLight.lit(cosine);
                glassHighlightPaint.setStyle(Paint.Style.STROKE);
                glassHighlightPaint.setStrokeWidth(1.5f);
                glassHighlightPaint.setColor(new Argb(0xFFFFFFFF).withAlpha(
                        (isLightTheme ? .30f : .72f) * lit * frostTint));
                canvas.drawLine(e[0], e[1], e[2], e[3], glassHighlightPaint);
            }
            glassHighlightPaint.setStyle(oldStyle);
            glassHighlightPaint.setStrokeWidth(oldWidth);
            glassHighlightPaint.setColor(oldColor);
        }
    }

    private void drawTopBar(Canvas canvas) {
        float startX = sidebarRect.right + 35f; float startY = panelRect.top + 70f;
        boolean aiMode = currentCategoryIndex == 0 && searchText.isEmpty();

        // 小窗模式顶栏：会话标题 + 顶部中央拖动条（按住变深、跟手拖整窗）+ 右上角取景框退出键
        if (isMini) {
            searchRect.setEmpty(); langRect.setEmpty(); fullScreenHitbox.setEmpty(); aiBackRect.setEmpty(); miniHitbox.setEmpty();
            float cxm = panelRect.centerX();
            // 拖动条：正中偏上；按住（拖动中）颜色加深
            miniDragHandle.set(cxm - 100f, panelRect.top + 4f, cxm + 100f, panelRect.top + 58f);
            float barW = 92f, barH = 7f;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(miniDragging ? colorTextMain : colorTextSub);
            if (!miniDragging) paint.setAlpha(150);
            canvas.drawRoundRect(new RectF(cxm - barW / 2f, panelRect.top + 20f, cxm + barW / 2f, panelRect.top + 20f + barH), barH / 2f, barH / 2f, paint);
            paint.setAlpha(255);
            if (aiInSession && activeAiSession != null) {
                String title = activeAiSession.title == null || activeAiSession.title.trim().isEmpty()
                        ? t("New Chat", "新对话") : activeAiSession.title;
                textPaint.setColor(colorTextMain); textPaint.setTextSize(30f); textPaint.setTypeface(Typeface.DEFAULT_BOLD);
                float titleMax = Math.max(60f, miniDragHandle.left - panelRect.left - 120f);
                canvas.drawText(ellipsizeText(title, textPaint, titleMax), panelRect.left + 40f, panelRect.top + 62f, textPaint);
            }
            miniHitbox.set(panelRect.right - 80f, panelRect.top + 24f, panelRect.right - 30f, panelRect.top + 74f);
            drawCornerBrackets(canvas, miniHitbox.centerX(), miniHitbox.centerY(), 24f, colorTextMain);
            return;
        }

        // 取景框按钮的预留位：仅进入 AI 会话后留空位；会话列表/渲染/设置等页面收紧不留空
        boolean miniAvail = currentCategoryIndex == 0 && aiInSession && activeAiSession != null;
        float rx = panelRect.right - 55f;
        float langRight = miniAvail ? rx - 95f : rx - 65f;
        
        langRect.set(langRight - 95f, startY - 35f, langRight, startY + 10f);
        paint.setColor(colorControlBg);
        paint.setAlpha(255); 
        if(isLightTheme && !isLiquidGlass) paint.setShadowLayer(5f,0,2f,Color.parseColor("#15000000"));
        canvas.drawRoundRect(langRect, 12f, 12f, paint); paint.clearShadowLayer();
        
        textPaint.setColor(colorTextMain); textPaint.setTextSize(24f); textPaint.setTextAlign(Paint.Align.CENTER);
        Paint.FontMetrics ffm = textPaint.getFontMetrics();
        canvas.drawText(isEnglish ? "EN | 中" : "中 | EN", langRect.centerX(), langRect.centerY() - (ffm.descent + ffm.ascent)/2f, textPaint); textPaint.setTextAlign(Paint.Align.LEFT);

        if (appearanceOpen || appearanceAnim > 0f) {
            searchRect.setEmpty();
            appBackRect.set(startX - 6f, startY - 44f, startX + 42f, startY + 18f);
            float cx = startX + 17f, cy = startY - 13f;
            if (appBackPressed) { canvas.save(); canvas.scale(0.82f, 0.82f, cx, cy); }
            // KitIcons.back (Phosphor arrowLeft), autoMirror in the reference.
            KitToolGlyph.draw(canvas, iconPaint, "back", cx, cy, 28f, colorTextMain);
            if (appBackPressed) canvas.restore();
            // 锁定锚点："外观"两字不随文字大小档位变化。
            textPaint.setColor(colorTextMain); textPaint.setLockedTextSize(LOCKED_APPEARANCE_TITLE_PX);
            textPaint.setTypeface(Typeface.DEFAULT_BOLD); textPaint.setAlpha(255);
            canvas.drawText(t("Appearance", "外观"), startX + 56f, startY, textPaint);
        } else if (!aiMode) {
            textPaint.setColor(colorTextMain); textPaint.setTextSize(42f); textPaint.setTypeface(Typeface.DEFAULT_BOLD); textPaint.setAlpha(255);
            canvas.drawText(searchText.isEmpty() ? t(CAT_EN[currentCategoryIndex], CAT_ZH[currentCategoryIndex]) : t("Search Results", "搜索结果"), startX, startY, textPaint);

            searchRect.set(startX + 220f, startY - 35f, langRect.left - 20f, startY + 12f);
            paint.setColor(inputBgColor());
            canvas.drawRoundRect(searchRect, 15f, 15f, paint); paint.clearShadowLayer();
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.4f); paint.setColor(colorStroke);
            canvas.drawRoundRect(searchRect, 15f, 15f, paint); paint.setStyle(Paint.Style.FILL);

            float sCx = searchRect.left + 25f; float sCy = searchRect.centerY();
            KitToolGlyph.draw(canvas, iconPaint, "search", sCx, sCy, 20f, colorTextSub);

            boolean showHint = searchText.isEmpty() && !searchFocused;
            textPaint.setColor(showHint ? colorTextSub : colorTextMain); textPaint.setTextSize(24f); textPaint.setTypeface(Typeface.DEFAULT);
            Paint.FontMetrics fm = textPaint.getFontMetrics(); float textY = sCy - (fm.descent + fm.ascent) / 2f;

            canvas.save(); canvas.clipRect(searchRect.left + 45f, searchRect.top, searchRect.right - 10f, searchRect.bottom);
            String shownSearch = showHint ? t("Search...", "搜索...") : searchText;
            canvas.drawText(shownSearch, searchRect.left + 45f, textY, textPaint);
            if (!showHint || searchFocused) {
                float caretX = searchRect.left + 45f + textPaint.measureText(shownSearch) + 3f;
                if ((System.currentTimeMillis() % 1060L) < 580L && caretX < searchRect.right - 14f) {
                    paint.setColor(colorAccent);
                    canvas.drawRoundRect(new RectF(caretX, textY - 21f, caretX + 2.5f, textY + 5f), 1.5f, 1.5f, paint);
                }
                postInvalidateOnAnimation();
            }
            canvas.restore();
        } else {
            searchRect.setEmpty();
            if (aiInSession && activeAiSession != null && aiPageAnim >= 0.5f) {
                aiBackRect.set(startX - 6f, startY - 44f, startX + 42f, startY + 18f);
                float cx = startX + 17f, cy = startY - 13f;
                if (aiBackPressed) { canvas.save(); canvas.scale(0.82f, 0.82f, cx, cy); }
                KitToolGlyph.draw(canvas, iconPaint, "back", cx, cy, 28f, colorTextMain);
                if (aiBackPressed) canvas.restore();

                String title = activeAiSession.title == null || activeAiSession.title.trim().isEmpty()
                        ? t("New Chat", "新对话") : activeAiSession.title;
                textPaint.setColor(colorTextMain); textPaint.setTextSize(34f); textPaint.setTypeface(Typeface.DEFAULT_BOLD);
                canvas.drawText(ellipsizeText(title, textPaint, langRect.left - 20f - (startX + 56f)), startX + 56f, startY, textPaint);
            } else {
                aiBackRect.setEmpty();
                textPaint.setColor(colorTextMain); textPaint.setTextSize(38f); textPaint.setTypeface(Typeface.DEFAULT_BOLD);
                canvas.drawText(t("AI Chats", "会话列表"), startX, startY, textPaint);
            }
        }

        // KitIcons.expand (arrowsOutSimple), Phosphor regular. 齿轮及其设置页已删除。
        fullScreenHitbox.set(rx - 25f, startY - 35f, rx + 25f, startY + 15f);
        float iconS = 26f + 4f * fullscreenAnim;
        KitToolGlyph.draw(canvas, iconPaint, "expand", rx, startY - 12f, iconS, colorTextMain);

        // ⌜⌝⌞⌟ 取景框按钮（仅 AI 会话内）：点击进入 AI 小窗
        if (miniAvail) {
            miniHitbox.set(rx - 85f, startY - 35f, rx - 35f, startY + 15f);
            drawCornerBrackets(canvas, rx - 60f, startY - 12f, 24f, colorTextMain);
        } else {
            miniHitbox.setEmpty();
        }
    }

    /** ⌜⌝ 上排 + ⌞⌟ 下排合成一枚方形取景框图标（纯路径绘制，不用文本——文本两行必然变竖长方形）。
     *  共享 paint 用完必须恢复原状态，否则排在后面的填充绘制全变描边（底色"消失"）。 */
    private void drawCornerBrackets(Canvas canvas, float cx, float cy, float size, int color) {
        Paint.Style prevStyle = paint.getStyle();
        float prevW = paint.getStrokeWidth();
        Paint.Cap prevCap = paint.getStrokeCap();
        int prevColor = paint.getColor();
        float half = size / 2f;
        float len = size * 0.38f;
        Path b = new Path();
        b.moveTo(cx - half, cy - half + len); b.lineTo(cx - half, cy - half); b.lineTo(cx - half + len, cy - half);
        b.moveTo(cx + half - len, cy - half); b.lineTo(cx + half, cy - half); b.lineTo(cx + half, cy - half + len);
        b.moveTo(cx - half, cy + half - len); b.lineTo(cx - half, cy + half); b.lineTo(cx - half + len, cy + half);
        b.moveTo(cx + half - len, cy + half); b.lineTo(cx + half, cy + half); b.lineTo(cx + half, cy + half - len);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(2f, size * 0.11f));
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(color);
        canvas.drawPath(b, paint);
        paint.setStyle(prevStyle);
        paint.setStrokeWidth(prevW);
        if (prevCap != null) paint.setStrokeCap(prevCap);
        paint.setColor(prevColor);
    }

    private void drawSidebar(Canvas canvas) {
        float x = sidebarRect.left + 25f; float y = sidebarRect.top + 80f;
        // 横屏侧栏宽、竖屏侧栏窄：品牌名与副标题按侧栏实际宽度收字号，
        // 否则 34f 的 "EggyAuctionking" 在竖屏会溢出侧栏、压到顶栏的"外观"标题上（AGENTS.md: nothing is cut）。
        float maxW = Math.max(40f, sidebarRect.width() - 50f);
        textPaint.setColor(colorTextMain); textPaint.setTextSize(34f); textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        float bw = textPaint.measureText("EggyAuctionking");
        if (bw > maxW) textPaint.setTextSize(34f * maxW / bw);
        canvas.drawText("EggyAuctionking", x, y, textPaint);
        textPaint.setColor(colorTextSub); textPaint.setTextSize(16f); textPaint.setTypeface(Typeface.DEFAULT);
        String sub = t("EggyAuctionking Assistant", "蛋仔拍卖王辅助");
        float sw = textPaint.measureText(sub);
        if (sw > maxW) textPaint.setTextSize(16f * maxW / sw);
        canvas.drawText(sub, x, y + 30f, textPaint);

        y += 100f; 
        for (int i = 0; i < CAT_EN.length; i++) {
            boolean isSelected = (i == currentCategoryIndex) && searchText.isEmpty();
            categoryRects[i].set(x, y - 35f, sidebarRect.right - 15f, y + 30f);
            if (isSelected) { 
                paint.setColor(tintKeepAlpha(colorControlBg, colorAccent, 0.18f));
                canvas.drawRoundRect(categoryRects[i], 16f, 16f, paint); paint.clearShadowLayer();
            }
            
            textPaint.setColor(isSelected ? colorTextMain : colorTextSub); textPaint.setTextSize(24f); textPaint.setTypeface(isSelected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            canvas.drawText(t(CAT_EN[i], CAT_ZH[i]), x + 60f, y + 8f, textPaint);

            // KitIcons.kt: chat (chatCircle) / visible (eye) / settingsGear (gear), Phosphor regular.
            KitToolGlyph.draw(canvas, iconPaint, CATEGORY_ICONS[i], x + 25f, y - 2f, 24f,
                    isSelected ? colorTextMain : colorTextSub);
            y += 80f;
        }
    }

    /** {@code KitIcons} names for AI / Render / Settings (Phosphor chatCircle, eye, gear). */
    private static final String[] CATEGORY_ICONS = {"chat", "visible", "settingsGear"};

    private void drawBottomStatus(Canvas canvas) {
        float bY = panelRect.bottom - 45f;
        // 左下角显示登录用户：头像（无网络图时回退首字圆底）+ 用户名。
        String uname = PanelAuthView.loginUname;
        String face = PanelAuthView.loginFace;
        if (uname == null || uname.trim().isEmpty()) uname = "EggyAuctionking";
        if (face == null) face = "";
        float ax = sidebarRect.left + 50f, ay = bY, ar = 24f;
        if (!face.isEmpty() && !face.equals(loginAvatarUrl)) fetchLoginAvatar(face);
        Bitmap bmp = loginAvatarBitmap;
        if (avatarPaint == null) avatarPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        if (bmp != null && !bmp.isRecycled()) {
            BitmapShader bs = new BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix mx = new Matrix();
            mx.setScale(2f * ar / bmp.getWidth(), 2f * ar / bmp.getHeight());
            mx.postTranslate(ax - ar, ay - ar);
            bs.setLocalMatrix(mx);
            avatarPaint.setShader(bs);
            canvas.drawCircle(ax, ay, ar, avatarPaint);
            avatarPaint.setShader(null);
        } else {
            avatarPaint.setColor(accentColor());
            canvas.drawCircle(ax, ay, ar, avatarPaint);
            String initial = uname.substring(0, 1).toUpperCase();
            textPaint.setColor(Color.WHITE); textPaint.setTextSize(26f); textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            Paint.FontMetrics ifm = textPaint.getFontMetrics();
            canvas.drawText(initial, ax - textPaint.measureText(initial) / 2f, ay - (ifm.descent + ifm.ascent) / 2f, textPaint);
            textPaint.setTypeface(Typeface.DEFAULT);
        }

        textPaint.setColor(colorTextMain); textPaint.setTextSize(22f);
        float userMax = Math.max(40f, sidebarRect.right - (sidebarRect.left + 92f) - 8f);
        float uw = textPaint.measureText(uname);
        if (uw > userMax) textPaint.setTextSize(22f * userMax / uw);
        Paint.FontMetrics tfm = textPaint.getFontMetrics();
        canvas.drawText(uname, sidebarRect.left + 92f, bY - (tfm.descent + tfm.ascent) / 2f, textPaint);
    }

    /** 头像异步下载：成功后缓存 bitmap 并刷新画布；同一 URL 只取一次。 */
    private static void fetchLoginAvatar(String url) {
        if (loginAvatarFetching) return;
        loginAvatarFetching = true;
        final String fUrl = url;
        new Thread(() -> {
            Bitmap bmp = null;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(fUrl).openConnection();
                c.setConnectTimeout(5000); c.setReadTimeout(10000);
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12)");
                c.setRequestProperty("Referer", "https://www.bilibili.com/");
                InputStream in = c.getInputStream();
                bmp = BitmapFactory.decodeStream(in);
                in.close();
            } catch (Throwable ignored) {}
            loginAvatarBitmap = bmp;
            loginAvatarUrl = fUrl;
            loginAvatarFetching = false;
            if (bmp != null && instance != null) instance.postInvalidate();
        }, "login-avatar").start();
    }

    private void drawModules(Canvas canvas) {
        float startX = sidebarRect.right + 30f; float currentY = panelRect.top + 130f; 
        float availableW = panelRect.right - startX - 30f;
        float pW = availableW * 0.60f; 
        float listTargetW = availableW * 0.40f - 20f; 
        float listWidth = availableW - (availableW - listTargetW) * rightPanelAnim; 
        
        float baseCardHeight = 125f; 
        int cols = 1;
        float spacing = appDensity == Appearance.Density.Compact ? 20f : 30f + appTokens.sectionGapV() / 4f;
        float gridCardWidth = (listWidth - spacing * (cols - 1)) / cols;
        int visibleIndex = 0;

        // 逐项渐入（与 AI 会话列表同款：每项错峰 45ms，240ms easeOutCubic）
        long stagNow = System.currentTimeMillis();
        boolean stagEntering = moduleListEnterStart > 0L && stagNow - moduleListEnterStart < 1600L;
        if (!stagEntering) moduleListEnterStart = 0L;

        for (Module m : allModules) {
            boolean matchSearch = !searchText.isEmpty() && (m.nameEn.toLowerCase(java.util.Locale.ROOT).contains(searchText) || m.nameZh.toLowerCase(java.util.Locale.ROOT).contains(searchText));
            boolean matchCat = searchText.isEmpty() && m.categoryIndex == currentCategoryIndex;
            
            if (matchSearch || matchCat) {
                float x, y, w, h;
                x = startX; y = currentY; w = listWidth;
                h = baseCardHeight + m.currentDrawerAnim;
                
                m.cardHitbox.set(x, y + scrollY, x + w, y + scrollY + h);

                float enterP = 1f;
                if (stagEntering) {
                    float e2 = (stagNow - moduleListEnterStart - visibleIndex * 45f) / 240f;
                    enterP = Math.max(0f, Math.min(1f, e2));
                    enterP = 1f - (1f - enterP) * (1f - enterP) * (1f - enterP);
                    if (enterP < 1f) postInvalidateOnAnimation();
                }
                if (enterP < 0.999f) {
                    canvas.saveLayerAlpha(x - 30f, y - 8f, x + w + 30f, y + h + 24f, (int) (255f * enterP));
                    canvas.translate((1f - enterP) * 46f, 0f);
                }
                paint.setColor(colorCardBg);
                if(isLightTheme && !isLiquidGlass) paint.setShadowLayer(10f, 0, 5f, Color.parseColor("#15000000"));
                canvas.drawRoundRect(new RectF(x, y, x + w, y + h), appCardRadius(), appCardRadius(), paint); paint.clearShadowLayer();
                drawGlassHighlight(canvas, new RectF(x, y, x + w, y + h), appCardRadius());

                canvas.save(); canvas.clipRect(x, y, x + w, y + h);

                float scaleRatio = 1f;

                // 截图里设置页的「外观」两字就是字号锚点：卡片标题锁定在它，二级菜单标题按它设置。
                textPaint.setColor(colorTextMain); textPaint.setLockedTextSize(LOCKED_APPEARANCE_TITLE_PX * scaleRatio); textPaint.setTypeface(Typeface.DEFAULT_BOLD);
                canvas.drawText(t(m.nameEn, m.nameZh), x + 30f, y + 55f * scaleRatio, textPaint);

                textPaint.setColor(colorTextSub); textPaint.setTextSize(22f * scaleRatio); textPaint.setTypeface(Typeface.DEFAULT); 
                String desc = t(m.descEn, m.descZh);
                canvas.drawText(desc, x + 30f, y + 95f * scaleRatio, textPaint);

                float sW = 96f, sH = 50f;
                float sRight = x + w - 25f, sTop = y + (baseCardHeight - sH) / 2f; 
                if (m.switchHidden) {
                    m.switchHitbox.set(0, 0, 0, 0);
                } else {
                    m.switchHitbox.set(sRight - sW, sTop + scrollY, sRight, sTop + sH + scrollY);
                }
                
                if (!m.switchHidden) {
                paint.setColor(blendColors(colorSwitchBg, colorAccent, m.animProgress)); 
                if(isLightTheme && m.animProgress < 0.5f) paint.setShadowLayer(5f,0,2f,Color.parseColor("#15000000"));
                canvas.drawRoundRect(new RectF(sRight - sW, sTop, sRight, sTop + sH), sH/2, sH/2, paint); paint.clearShadowLayer();
                
                float circleX = (sRight - sW) + sH/2 + (sW - sH) * m.animProgress;
                float circleY = sTop + sH/2;
                paint.setColor(Color.WHITE); paint.setShadowLayer(4f, 0, 2f, Color.parseColor("#40000000"));
                canvas.drawCircle(circleX, circleY, sH/2 - 6f, paint); paint.clearShadowLayer();
                }

                if (m.currentDrawerAnim > 10f) {
                    drawModuleSettings(canvas, m, x, y + baseCardHeight, w, false);
                }
                canvas.restore();
                if (enterP < 0.999f) canvas.restore();

                visibleIndex++;
                currentY += h + appModuleGap();
            }
        }

        float contentHeight = currentY - (panelRect.top + 130f);
        float visibleHeight = panelRect.bottom - 40f - (panelRect.top + 130f);
        maxScrollY = contentHeight > visibleHeight ? -(contentHeight - visibleHeight) : 0;
    }

    // ================= 外观设置 =================
    private void ensureAppearancePrefs() {
        if (appPrefsLoaded) return;
        Context ctx = getContext();
        if (ctx == null) return;
        SharedPreferences sp = ctx.getSharedPreferences("pixelsight_ai", Context.MODE_PRIVATE);
        // 参考语义键 oc.*（PersonalPrefs.kt / KitAppearance），旧 app_* 键仅作迁移回退
        String mode = sp.getString("oc.appearanceMode", null);
        if (mode == null) {
            if (sp.contains("app_mode")) {
                int old = sp.getInt("app_mode", 0);
                mode = old == 0 ? "system" : old == 1 ? "light" : old == 3 ? "saver" : "dark";
            } else {
                // 初始默认跟随系统；旧代码默认 dark 会在系统浅色下显示深色。
                mode = "system";
            }
        }
        appMode = "system".equals(mode) ? Appearance.AppearanceMode.System
                : "light".equals(mode) ? Appearance.AppearanceMode.Light
                : "saver".equals(mode) ? Appearance.AppearanceMode.Saver
                : Appearance.AppearanceMode.Dark;
        appPack = Packs.PackId.fromStorage(sp.getString("oc.appearancePack", "opencode"));
        String accent = sp.getString("oc.appearanceAccent", null);
        if (accent == null) {
            int old = sp.getInt("app_accent", 0);
            accent = old <= 0 ? null : swatchIdAt(old - 1);
        }
        appAccentId = (accent == null || "match".equals(accent)) ? null : accent;
        appStyle = styleFromStorage(sp.getString("oc.style", null), sp.getInt("app_surface", 0));
        // 参考 PersonalPrefs.kt: corners: Corners? = null（null = 风格自己的 defaults），
        // 默认风格 Solid 的 Knobs() 是 Corners.Round。旧宿主键 app_corners=0 曾让
        // 全新安装默认成 Sharp，圆角全丢、六种风格被压成同一个尖角观感。
        // 只有在 oc.corners 没存过才回退：有旧键时按旧映射，否则用风格 defaults。
        appCorners = cornersFromStorage(sp.getString("oc.corners", null),
                sp.contains("app_corners") ? sp.getInt("app_corners", 0) : -1, appStyle);
        String dens = sp.getString("oc.density", null);
        appDensity = "compact".equals(dens) || (dens == null && sp.getInt("app_spacing", 1) == 0)
                ? Appearance.Density.Compact : Appearance.Density.Comfortable;
        appGlassLook = Appearance.GlassLookId.fromStorage(sp.getString("oc.glassLook", "glossy"));
        // saveAppearancePrefs 在 Off 时写 ""；读回必须归一为 null，否则 "" 会作为
        // 一个"未知 look"混进背景网格，KitLookOptionGrid 里 idx=0 触发 [-1] 越界崩溃。
        String live = sp.getString("oc.liveLook", null);
        appLiveStyle = (live == null || live.isEmpty()) ? null : live;
        if (appLiveStyle != null && !com.pixelsight.gui.live.LiveLooks.draws(appLiveStyle)) appLiveStyle = null;
        if (StyleResolver.offWhenChosen(appStyle)) appLiveStyle = null;   // Paper / Signal 按规范关闭实时背景
        appLiveStrength = sp.getInt("oc.liveStrength", 1);
        appTextSize = textSizeFromStorage(sp.getString("oc.textSize", null), sp.getInt("app_text_size", 2));
        appMotion = motionFromStorage(sp.getString("oc.motion", null), sp.getInt("app_motion", 0));
        appWaitColour = sp.getBoolean("oc.waitMarks", sp.getBoolean("app_wait_colour", false));
        appFineTune = sp.getBoolean("oc.fineTune", false)
                ? Appearance.FineTuneChoice.Custom : Appearance.FineTuneChoice.None;
        appPrefsLoaded = true;
    }

    private void saveAppearancePrefs() {
        Context ctx = getContext();
        if (ctx == null) return;
        SharedPreferences sp = ctx.getSharedPreferences("pixelsight_ai", Context.MODE_PRIVATE);
        sp.edit()
                .putString("oc.appearanceMode", modeStorage())
                .putString("oc.appearancePack", appPack.storageName)
                .putString("oc.appearanceAccent", appAccentId == null ? "match" : appAccentId)
                .putString("oc.style", appStyle.name().toLowerCase(java.util.Locale.ROOT))
                .putString("oc.corners", appCorners.name().toLowerCase(java.util.Locale.ROOT))
                .putString("oc.density", appDensity.name().toLowerCase(java.util.Locale.ROOT))
                .putString("oc.glassLook", appGlassLook.storageName)
                .putString("oc.liveLook", appLiveStyle == null ? "" : appLiveStyle)
                .putInt("oc.liveStrength", appLiveStrength)
                .putString("oc.textSize", appTextSize.storageName)
                .putString("oc.motion", appMotion.name().toLowerCase(java.util.Locale.ROOT))
                .putBoolean("oc.waitMarks", appWaitColour)
                .putBoolean("oc.fineTune", appFineTune == Appearance.FineTuneChoice.Custom)
                .apply();
    }

    private static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    private static int tintKeepAlpha(int base, int tint, float ratio) {
        int r = (int) (Color.red(base) + (Color.red(tint) - Color.red(base)) * ratio);
        int g = (int) (Color.green(base) + (Color.green(tint) - Color.green(base)) * ratio);
        int b = (int) (Color.blue(base) + (Color.blue(tint) - Color.blue(base)) * ratio);
        return Color.argb(Color.alpha(base), Math.max(0, Math.min(255, r)), Math.max(0, Math.min(255, g)), Math.max(0, Math.min(255, b)));
    }

    private void applyAppearance() {
        ensureAppearancePrefs();
        syncAppearanceState();
        applyTheme();
        if (onAccentChanged != null) { try { onAccentChanged.run(); } catch (Throwable ignored) {} }
        if (onThemeChanged != null) { try { onThemeChanged.run(); } catch (Throwable ignored) {} }
        invalidate();
        if (SolsticeGuiView.instance != null) SolsticeGuiView.instance.invalidate();
    }

    /** 外观偏好变化或系统深浅切换后重新读取并立即应用。 */
    public static void reloadAppearanceFromPrefs() {
        ClickGuiView v = instance;
        if (v == null) return;
        v.appPrefsLoaded = false;
        v.ensureAppearancePrefs();
        v.applyAppearance();
        NewImagePanelView.invalidateInstance();
    }

    /** 外观页的四标签选项 → KitAppearance（AppearancePage 的 onSelect 语义、underSaver 覆盖）。 */
    private void syncAppearanceState() {
        if (appAppearance == null) appAppearance = Appearance.KitAppearance.defaultAppearance();
        Appearance.KitAppearance a = appAppearance;
        a.mode = appMode;
        a.pack = appPack;
        a.accent = appAccentId;
        a.style = appStyle;
        a.fineTune = appFineTune;
        a.textSize = appTextSize;
        a.motion = appMotion;
        a.density = appDensity;
        a.glassLook = appGlassLook;
        a.liveStyle = appLiveStyle == null ? "aurora" : appLiveStyle;
        a.liveBackground = appLiveStyle != null;
        a.liveStrength = liveStrengthValue(appLiveStrength);
        a.colourWaitMarks = appWaitColour;
        // effects/Appearance.kt underSaver：强制黑色 / 关闭动画与庆祝 / 强制 Solid
        if (a.saver()) {
            a.motion = Appearance.MotionLevel.Off;
            a.celebrations = false;
            a.liveBackground = false;
            a.style = Appearance.Style.Solid;
            a.fineTune = Appearance.FineTuneChoice.None;
        }
    }

    /** AppearancePage.kt 的 LOOK_PICKS / LiveLooks.offered（7 种实时背景）。 */
    private static final String[] LIVE_LOOKS =
            {"aurora", "glowSpill", "mesh", "silk", "topo", "lightRays", "dotRipple"};
    private static final String[] LIVE_LOOK_WORDS_ZH =
            {"极光", "流光", "网格", "丝绸", "等高线", "光束", "点阵涟漪"};
    private static final String[] LIVE_LOOK_WORDS_EN =
            {"Aurora", "Glow spill", "Mesh", "Silk", "Topo", "Light rays", "Dot ripple"};

    private int liveLookIndex() {
        if (appLiveStyle == null) return 0;
        for (int i = 0; i < LIVE_LOOKS.length; i++) if (LIVE_LOOKS[i].equals(appLiveStyle)) return i + 1;
        return 0;
    }
    private static String liveLookAt(int idx) { return idx <= 0 ? null : LIVE_LOOKS[idx - 1]; }
    /** LiveStrength Subtle/Normal/Bold = .7 / 1 / 1.6（Appearance.kt 的 oc.effectsLiveIntensity 说明）。 */
    private float liveStrengthValue(int step) {
        float base = step == 0 ? 0.7f : step == 2 ? 1.6f : 1f;
        StyleResolver.StyleTokens tokens = StyleResolver.spec(StyleResolver.effectiveStyle(
                appStyle, false, appMode == Appearance.AppearanceMode.Saver));
        return Math.min(base, tokens.maxLiveStrength);
    }
    /** themeColumns(guided, chosenScale) 的移植：一行 2 或 3 张，超大字体 1 张。 */
    private static int themeColumns(boolean guided, float chosenScale) {
        int base = guided ? 2 : 3;
        if (chosenScale >= 2.0f) return 1;
        if (Appearance.TextScalePolicy.isLargeText(chosenScale)) return Math.min(base, 2);
        return base;
    }
    private static String swatchIdAt(int i) {
        return i >= 0 && i < Accents.SWATCHES.length ? Accents.SWATCHES[i].id : null;
    }
    private static Appearance.Style styleFromStorage(String s, int oldSurface) {
        if (s != null) for (Appearance.Style v : Appearance.Style.values())
            if (v.name().equalsIgnoreCase(s)) return v;
        return oldSurface == 1 ? Appearance.Style.Glass : Appearance.Style.Solid;
    }
    /** 参考 StyleResolver.kt knobsFor + PersonalPrefs.kt: 未做过选择时 corners 取当前风格
     *  tokens.defaults.corners（Solid = Round）；只有真实存在的旧宿主键才做兼容映射。 */
    private static Appearance.Corners cornersFromStorage(String s, int old, Appearance.Style style) {
        if (s != null) for (Appearance.Corners v : Appearance.Corners.values())
            if (v.name().equalsIgnoreCase(s)) return v;
        if (old >= 0) return old == 0 ? Appearance.Corners.Sharp
                : old == 2 ? Appearance.Corners.Round : Appearance.Corners.Soft;
        return StyleResolver.spec(style).defaults.corners;
    }
    private static Appearance.AppTextSize textSizeFromStorage(String s, int old) {
        if (s != null) for (Appearance.AppTextSize v : Appearance.AppTextSize.values())
            if (v.storageName.equals(s)) return v;
        Appearance.AppTextSize[] all = Appearance.AppTextSize.values();
        return all[Math.max(0, Math.min(all.length - 1, old))];
    }
    private static Appearance.MotionLevel motionFromStorage(String s, int old) {
        if (s != null) for (Appearance.MotionLevel v : Appearance.MotionLevel.values())
            if (v.name().equalsIgnoreCase(s)) return v;
        return old == 2 ? Appearance.MotionLevel.Off
                : old == 1 ? Appearance.MotionLevel.Calm : Appearance.MotionLevel.Full;
    }
    private String modeStorage() {
        switch (appMode) {
            case System: return "system";
            case Light: return "light";
            case Saver: return "saver";
            default: return "dark";
        }
    }

    /** style/StyleResolver.kt corner()/paneCorner()：Corners 与风格 tokens 一起改变圆角。 */
    private float appPanelCorner() {
        StyleResolver.StyleTokens tokens = StyleResolver.spec(
                StyleResolver.effectiveStyle(appStyle, false, appMode == Appearance.AppearanceMode.Saver));
        return StyleResolver.paneCorner(30f, appCorners, tokens);
    }

    private float appCardRadius() {
        StyleResolver.StyleTokens tokens = StyleResolver.spec(
                StyleResolver.effectiveStyle(appStyle, false, appMode == Appearance.AppearanceMode.Saver));
        return StyleResolver.corner(22f, appCorners, tokens.sharpRadius);
    }

    /** tokens/Tokens.kt：Density 实际改变布局尺寸。 */
    private float appModuleGap() {
        return appDensity == Appearance.Density.Compact ? appTokens.sectionGapV() - 8f : appTokens.sectionGapV();
    }

    private void openAppearance() {
        appearanceOpen = true;
        appBackPressed = false; appPendingHit = -1;
        appearanceScrollY = 0f;
        closeRightPanel(); closeAiSessionMenu();
        syncAiInput();
        ValueAnimator va = ValueAnimator.ofFloat(appearanceAnim, 1f);
        va.setDuration(animDuration(240)); va.setInterpolator(new DecelerateInterpolator());
        va.addUpdateListener(a -> { appearanceAnim = (float) a.getAnimatedValue(); invalidate(); });
        va.start();
        invalidate();
    }

    private void closeAppearance() {
        if (!appearanceOpen) return;
        appPendingHit = -1; appDraggingStrength = false; appDragMode = 0;
        ValueAnimator va = ValueAnimator.ofFloat(appearanceAnim, 0f);
        va.setDuration(animDuration(190)); va.setInterpolator(new DecelerateInterpolator());
        va.addUpdateListener(a -> { appearanceAnim = (float) a.getAnimatedValue(); invalidate(); });
        va.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                appearanceOpen = false; appearanceAnim = 0f; appBackPressed = false; invalidate();
            }
        });
        va.start();
    }

    /** 当前派生 Roles 的 accent（AI 输入框 / 发送按钮 / 外观页选中态都跟随它）。 */
    private int appAccentColor() { return currentRoles.accent; }

    private int findAppHit(float x, float y) {
        for (int i = appHitRects.size() - 1; i >= 0; i--) {
            if (appHitRects.get(i).contains(x, y)) return appHitIds.get(i);
        }
        return -1;
    }

    /** 滚动内容里的命中区需要换算回视图坐标；标签栏在滚动裁剪之外，不换算。 */
    private boolean appHitScrolled = false;
    private void registerAppHit(int id, RectF rect) {
        RectF r = new RectF(rect);
        if (appHitScrolled) r.offset(0f, -appearanceScrollY);
        appHitRects.add(r);
        appHitIds.add(id);
    }
    private void updateAppearanceStrength(float x) { invalidate(); }

    /** {@code AppearancePage.kt} TAB_QUESTIONS，九个问题的顺序即四个标签的内容顺序。 */
    private static final int[] TAB_QUESTIONS = {0, 1, 2, 3, 4, 5, 6, 7, 8};

    /** AppearancePage 的 onSelect 语义：每个选项都真正生效并持久化（KitAppearance / oc.* 键）。 */
    private void handleAppearanceHit(int id) {
        if (id >= 10 && id <= 13) {
            appearanceTab = id - 10;
            appearanceScrollY = 0f; appearanceMaxScrollY = 0f;
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            invalidate(); return;
        }
        boolean held = appMode == Appearance.AppearanceMode.Saver;
        if (id == 231) { appSeeAllThemes = !appSeeAllThemes; invalidate(); return; }
        if (id == 908) { appSeeAllLooks = !appSeeAllLooks; invalidate(); return; }
        if (id >= 100 && id <= 103) {
            appMode = new Appearance.AppearanceMode[]{Appearance.AppearanceMode.System,
                    Appearance.AppearanceMode.Light, Appearance.AppearanceMode.Dark,
                    Appearance.AppearanceMode.Saver}[id - 100];
        } else if (id >= 200 && id < 231) {
            Packs.PackId[] ids = appSeeAllThemes ? Packs.PackId.values() : Packs.MOST_USED;
            int idx = id - 200;
            if (idx >= ids.length) return;
            appPack = ids[idx];
        } else if (id >= 300 && id <= 310) {
            appAccentId = accentIdForHit(id);
        } else if (id >= 400 && id < 406) {
            if (held) return;
            appStyle = Appearance.Style.values()[id - 400];
            appFineTune = Appearance.FineTuneChoice.None;
            appCorners = StyleResolver.spec(appStyle).defaults.corners;   // KitStyles.choose
            appDensity = Appearance.Density.Comfortable;
            if (StyleResolver.offWhenChosen(appStyle)) appLiveStyle = null;   // Paper / Signal 关闭实时背景
        } else if (id >= 500 && id <= 502) {
            if (held) return;
            appCorners = Appearance.Corners.values()[id - 500];
            appFineTune = Appearance.FineTuneChoice.Custom;
        } else if (id >= 600 && id <= 601) {
            if (held) return;
            appDensity = Appearance.Density.values()[id - 600];
            appFineTune = Appearance.FineTuneChoice.Custom;
        } else if (id >= 700 && id <= 701) {
            if (held || appStyle != Appearance.Style.Glass) return;
            appGlassLook = Appearance.GlassLooks.OFFERED[id - 700];
            appFineTune = Appearance.FineTuneChoice.Custom;
        } else if (id == 800) {
            StyleResolver.Knobs def = StyleResolver.spec(appStyle).defaults;
            appCorners = def.corners; appDensity = Appearance.Density.Comfortable;
            appGlassLook = Appearance.GlassLookId.Glossy;
            appFineTune = Appearance.FineTuneChoice.None;
        } else if (id >= 900 && id <= 907) {
            if (held) return;
            int li = id - 901;
            if (li >= LIVE_LOOKS.length) return;
            appLiveStyle = id == 900 ? null : LIVE_LOOKS[li];
        } else if (id >= 1000 && id <= 1002) {
            if (held || appLiveStyle == null) return;
            appLiveStrength = id - 1000;
        } else if (id >= 1100 && id <= 1103) {
            appTextSize = Appearance.AppTextSize.values()[id - 1100];
        } else if (id >= 1200 && id <= 1202) {
            if (held) return;
            appMotion = Appearance.MotionLevel.values()[id - 1200];
        } else if (id >= 1300 && id <= 1301) {
            appWaitColour = id == 1301;
        } else return;
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        saveAppearancePrefs();
        applyAppearance();
        invalidate();
    }

    private static String accentIdForHit(int id) {
        if (id == 300) return null;                     // Match theme
        int i = id - 301;
        if (i < Accents.SWATCHES.length) return Accents.SWATCHES[i].id;
        i -= Accents.SWATCHES.length;
        return i < Accents.GRAPHITE.length ? Accents.GRAPHITE[i].id : null;
    }
    private static int accentHitOf(String id) {
        if (id == null) return 300;
        for (int i = 0; i < Accents.SWATCHES.length; i++)
            if (Accents.SWATCHES[i].id.equals(id)) return 301 + i;
        for (int i = 0; i < Accents.GRAPHITE.length; i++)
            if (Accents.GRAPHITE[i].id.equals(id)) return 301 + Accents.SWATCHES.length + i;
        return 300;
    }
    private static String accentWords(String id) {
        if ("mint".equals(id)) return t("Mint", "薄荷");
        if ("teal".equals(id)) return t("Teal", "青碧");
        if ("blue".equals(id)) return t("Blue", "蓝");
        if ("violet".equals(id)) return t("Violet", "紫");
        if ("pink".equals(id)) return t("Pink", "粉");
        if ("mono".equals(id)) return t("Mono", "单色");
        if ("silver".equals(id)) return t("Silver", "银");
        if ("indigo".equals(id)) return t("Indigo", "靛蓝");
        if ("sky".equals(id)) return t("Sky", "天蓝");
        if ("sage".equals(id)) return t("Sage", "鼠尾草");
        return t("Match", "跟随");
    }
    /** KitAccentRow: swatch 在主题上经 withPartner 保护后的颜色；Graphite 三色走 withAccent。 */
    private static int accentSwatchColor(Packs.PackId pack, String id, boolean dark) {
        Roles own = Packs.of(pack).palette(dark).roles();
        Accents.AccentSwatch sw = Accents.byId(id);
        if (sw != null) return own.withPartner(sw.of(dark)).partner;
        for (Accents.AccentSwatch g : Accents.GRAPHITE)
            if (g.id.equals(id)) return own.withAccent(g.of(dark)).accent;
        return own.accent;
    }
    private static String packWords(Packs.PackId id) { return Packs.of(id).label; }
    private static String styleWords(Appearance.Style s) {
        switch (s) {
            case Glass: return t("Glass", "毛玻璃");
            case Soft: return t("Soft", "柔和");
            case Brutal: return t("Brutal", "硬朗");
            case Paper: return t("Paper", "纸感");
            case Signal: return t("Signal", "信号");
            default: return t("Solid", "纯色");
        }
    }
    private static String cornersWords(Appearance.Corners c) {
        return c == Appearance.Corners.Round ? t("Round", "圆润")
                : c == Appearance.Corners.Soft ? t("Soft", "柔和") : t("Sharp", "锐角");
    }
    private static String densityWords(Appearance.Density d) {
        return d == Appearance.Density.Compact ? t("Compact", "紧凑") : t("Comfortable", "舒适");
    }
    private static String glassLookWords(Appearance.GlassLookId g) {
        return g == Appearance.GlassLookId.Frosted ? t("Frosted", "磨砂") : t("Glossy", "通透");
    }
    private boolean systemMotionOff() {
        try {
            return android.provider.Settings.Global.getFloat(getContext().getContentResolver(),
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
        } catch (Throwable ignored) { return false; }
    }

    private void KitButton(Canvas canvas, RectF r, String label, boolean selected, int id) {
        registerAppHit(id, r);
        paint.setColor(selected ? appAccentColor() : colorControlBg);
        canvas.drawRoundRect(r, 13f, 13f, paint); paint.clearShadowLayer();
        textPaint.setColor(selected ? Color.WHITE : colorTextMain);
        textPaint.setTextSize(20f); textPaint.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        textPaint.setTextAlign(Paint.Align.CENTER);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        canvas.drawText(label, r.centerX(), r.centerY() - (fm.descent + fm.ascent) / 2f, textPaint);
        textPaint.setTextAlign(Paint.Align.LEFT);
    }

    private float KitButtons(Canvas canvas, float left, float totalW, float y, String[] labels, int selected, int baseId, int cols) {
        float gap = 10f, w = (totalW - gap * (cols - 1)) / cols, h = 46f;
        for (int i = 0; i < labels.length; i++) {
            int col = i % cols, row = i / cols;
            RectF r = new RectF(left + col * (w + gap), y + row * (h + 8f), left + col * (w + gap) + w, y + row * (h + 8f) + h);
            KitButton(canvas, r, labels[i], i == selected, baseId + i);
        }
        int rows = (labels.length + cols - 1) / cols;
        return rows * (h + 8f);
    }

    /** KitSegmented / KitModeSegmented：分段控件（可带 Phosphor 图标），命中区跟随滚动修正。 */
    private float KitSegmented(Canvas canvas, float x, float w, float y, String[] labels, int selected,
                               int baseId, String[] icons, boolean enabled) {
        float gap = 8f, cw = (w - gap * (labels.length - 1)) / labels.length, h = 54f;
        for (int i = 0; i < labels.length; i++) {
            RectF r = new RectF(x + i * (cw + gap), y, x + i * (cw + gap) + cw, y + h);
            boolean sel = i == selected;
            if (enabled) registerAppHit(baseId + i, r);
            paint.setColor(sel ? appAccentColor() : colorControlBg);
            canvas.drawRoundRect(r, 14f, 14f, paint);
            if (icons != null && i < icons.length && icons[i] != null) {
                KitToolGlyph.draw(canvas, iconPaint, icons[i], r.centerX(), y + 16f, 18f,
                        sel ? currentRoles.onAccent : colorTextSub);
                iconPaint.setStyle(Paint.Style.STROKE); iconPaint.setStrokeWidth(u(3.5f));
            }
            textPaint.setColor(sel ? currentRoles.onAccent : colorTextMain);
            textPaint.setTextSize(18f); textPaint.setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            textPaint.setTextAlign(Paint.Align.CENTER);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            canvas.drawText(labels[i], r.centerX(), y + (icons != null ? 44f : h / 2f - (fm.descent + fm.ascent) / 2f), textPaint);
            textPaint.setTextAlign(Paint.Align.LEFT);
        }
        return h + 10f;
    }

    private void appSectionTitle(Canvas canvas, String title, float x, float y) {
        textPaint.setColor(colorTextMain); textPaint.setTextSize(23f); textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        canvas.drawText(title, x, y, textPaint);
    }

    private void appSectionNote(Canvas canvas, String note, float x, float y, float maxW) {
        textPaint.setColor(colorTextSub); textPaint.setTextSize(18f); textPaint.setTypeface(Typeface.DEFAULT);
        int lines = 0;
        for (String line : wrapText(note, textPaint, maxW)) {
            if (lines >= 2) break;
            canvas.drawText(line, x, y + lines * 24f, textPaint); lines++;
        }
    }

    /** KitThemeOptionCard 的网格：一行 2/3 张，随字体缩放（themeColumns），色板来自真实 PackPalette。 */
    private float AppearanceGrid(Canvas canvas, float x, float w, float y, Packs.PackId[] ids, int cols, boolean enabled) {
        float gap = 12f, cw = (w - gap * (cols - 1)) / cols, ch = 92f;
        for (int i = 0; i < ids.length; i++) {
            int col = i % cols, row = i / cols;
            RectF r = new RectF(x + col * (cw + gap), y + row * (ch + gap), x + col * (cw + gap) + cw, y + row * (ch + gap) + ch);
            if (enabled) registerAppHit(200 + i, r);
            Roles pr = Packs.of(ids[i]).palette(!isLightTheme).roles();
            paint.setColor(pr.ground);
            canvas.drawRoundRect(r, 16f, 16f, paint);
            // 小对话预览：surface2 卡片 + accent 圆点 + text2 线条
            paint.setColor(pr.surface2);
            canvas.drawRoundRect(new RectF(r.left + 12f, r.top + 12f, r.right - 12f, r.top + 48f), 9f, 9f, paint);
            paint.setColor(pr.accent);
            canvas.drawCircle(r.left + 26f, r.top + 30f, 9f, paint);
            paint.setColor(pr.text3);
            canvas.drawRoundRect(new RectF(r.left + 42f, r.top + 24f, r.right - 22f, r.top + 28f), 2f, 2f, paint);
            canvas.drawRoundRect(new RectF(r.left + 42f, r.top + 34f, r.right - 40f, r.top + 38f), 2f, 2f, paint);
            textPaint.setColor(pr.text1); textPaint.setTextSize(18f);
            textPaint.setTypeface(ids[i] == appPack ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            canvas.drawText(ellipsizeText(packWords(ids[i]), textPaint, cw - 24f), r.left + 12f, r.top + 76f, textPaint);
            if (ids[i] == appPack) {
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2.5f); paint.setColor(currentRoles.accent);
                canvas.drawRoundRect(r, 16f, 16f, paint); paint.setStyle(Paint.Style.FILL);
            }
        }
        int rows = (ids.length + cols - 1) / cols;
        return rows * (ch + gap);
    }

    /** KitAccentRow.grid：Match 先，随后 7 个 swatch 与 Graphite 的 indigo/sky/sage，四列。 */
    private float KitAccentRow(Canvas canvas, float x, float w, float y) {
        float gap = 12f, cols = 4f, cw = (w - gap * (cols - 1)) / cols, ch = 58f;
        int total = 1 + Accents.SWATCHES.length + Accents.GRAPHITE.length;
        boolean dark = !isLightTheme;
        for (int i = 0; i < total; i++) {
            int col = i % (int) cols, row = i / (int) cols;
            RectF r = new RectF(x + col * (cw + gap), y + row * (ch + gap),
                    x + col * (cw + gap) + cw, y + row * (ch + gap) + ch);
            int hit = 300 + i;
            registerAppHit(hit, r);
            boolean sel = hit == accentHitOf(appAccentId);
            String id = i == 0 ? null : (i <= Accents.SWATCHES.length
                    ? Accents.SWATCHES[i - 1].id : Accents.GRAPHITE[i - 1 - Accents.SWATCHES.length].id);
            paint.setColor(sel ? currentRoles.surface3 : currentRoles.surface2);
            canvas.drawRoundRect(r, 13f, 13f, paint);
            int colour = id == null ? Packs.of(appPack).palette(dark).roles().accent
                    : accentSwatchColor(appPack, id, dark);
            paint.setColor(colour);
            if (id == null) {
                canvas.drawCircle(r.left + 22f, r.centerY(), 13f, paint);
            } else {
                canvas.drawCircle(r.left + 22f, r.centerY(), 13f, paint);
                if (sel) {
                    KitToolGlyph.draw(canvas, iconPaint, "check", r.left + 22f, r.centerY(),
                            18f, currentRoles.onAccent);
                }
            }
            textPaint.setColor(currentRoles.text1); textPaint.setTextSize(17f);
            textPaint.setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            canvas.drawText(ellipsizeText(accentWords(id), textPaint, cw - 46f), r.left + 42f,
                    r.centerY() - (textPaint.getFontMetrics().descent + textPaint.getFontMetrics().ascent) / 2f, textPaint);
            if (sel) {
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2f); paint.setColor(currentRoles.accent);
                canvas.drawRoundRect(r, 13f, 13f, paint); paint.setStyle(Paint.Style.FILL);
            }
        }
        int rows = (total + (int) cols - 1) / (int) cols;
        return rows * (ch + gap);
    }

    /** KitStyleOptionCard：六张卡片（Solid/Glass/Soft/Brutal/Paper/Signal），Saver 持有该页时禁用。 */
    private float KitStyleOptionGrid(Canvas canvas, float x, float w, float y, boolean enabled) {
        float gap = 12f, cw = (w - gap) / 2f, ch = 76f;
        Appearance.Style[] styles = Appearance.Style.values();
        for (int i = 0; i < styles.length; i++) {
            int col = i % 2, row = i / 2;
            RectF r = new RectF(x + col * (cw + gap), y + row * (ch + gap),
                    x + col * (cw + gap) + cw, y + row * (ch + gap) + ch);
            if (enabled) registerAppHit(400 + i, r);
            boolean sel = styles[i] == appStyle;
            Roles pr = StyleResolver.adjustRoles(currentRoles, styles[i]);
            paint.setColor(sel ? currentRoles.surface3 : pr.surface2);
            canvas.drawRoundRect(r, 14f, 14f, paint);
            paint.setColor(pr.accent);
            canvas.drawRoundRect(new RectF(r.left + 14f, r.top + 14f, r.left + 44f, r.top + 44f), 8f, 8f, paint);
            textPaint.setColor(pr.text1); textPaint.setTextSize(20f);
            textPaint.setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            canvas.drawText(styleWords(styles[i]), r.left + 56f, r.top + 36f, textPaint);
            textPaint.setColor(pr.text2); textPaint.setTextSize(16f); textPaint.setTypeface(Typeface.DEFAULT);
            String note = cornersWords(StyleResolver.spec(styles[i]).defaults.corners);
            canvas.drawText(note, r.left + 56f, r.top + 60f, textPaint);
            if (sel) {
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2.5f); paint.setColor(currentRoles.accent);
                canvas.drawRoundRect(r, 14f, 14f, paint); paint.setStyle(Paint.Style.FILL);
            }
        }
        return 3 * (ch + gap);
    }

    /** KitLookOptionCard：Off + 实时背景（LOOK_PICKS / See all），每个都是一张小预览卡。 */
    private float KitLookOptionGrid(Canvas canvas, float x, float w, float y, String[] looks, int cols, boolean enabled) {
        float gap = 12f, cw = (w - gap * (cols - 1)) / cols, ch = 68f;
        for (int i = 0; i < looks.length; i++) {
            int col = i % cols, row = i / cols;
            RectF r = new RectF(x + col * (cw + gap), y + row * (ch + gap),
                    x + col * (cw + gap) + cw, y + row * (ch + gap) + ch);
            int idx = 0;
            if (looks[i] != null) {
                for (int k = 0; k < LIVE_LOOKS.length; k++) if (LIVE_LOOKS[k].equals(looks[i])) idx = k + 1;
            }
            // 未知 look（旧 prefs 里的值）不能再取 [idx-1] = [-1]。
            String label = looks[i] == null ? t("Off", "关闭")
                    : (idx <= 0 ? looks[i] : t(LIVE_LOOK_WORDS_EN[idx - 1], LIVE_LOOK_WORDS_ZH[idx - 1]));
            if (enabled) registerAppHit(900 + idx, r);
            boolean sel = looks[i] == null ? appLiveStyle == null : looks[i].equals(appLiveStyle);
            paint.setColor(sel ? currentRoles.surface3 : currentRoles.surface2);
            canvas.drawRoundRect(r, 14f, 14f, paint);
            if (looks[i] != null) {
                paint.setColor(Argb.over(new Argb(currentRoles.accent).withAlpha(0.35f), currentRoles.surface2));
                canvas.drawRoundRect(new RectF(r.left + 12f, r.top + 12f, r.left + 48f, r.bottom - 12f), 9f, 9f, paint);
            }
            textPaint.setColor(sel ? currentRoles.text1 : currentRoles.text2);
            textPaint.setTextSize(19f); textPaint.setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            canvas.drawText(ellipsizeText(label, textPaint, cw - 68f), r.left + 58f,
                    r.centerY() - (textPaint.getFontMetrics().descent + textPaint.getFontMetrics().ascent) / 2f, textPaint);
            if (sel) {
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(2.5f); paint.setColor(currentRoles.accent);
                canvas.drawRoundRect(r, 14f, 14f, paint); paint.setStyle(Paint.Style.FILL);
            }
        }
        int rows = (looks.length + cols - 1) / cols;
        return rows * (ch + gap);
    }

    /** KitStepSlider：Text 的 4 档枚举步进滑块，命中区为四个节点。 */
    private float KitStepSlider(Canvas canvas, float x, float w, float y) {
        float h = 62f;
        RectF track = new RectF(x + 14f, y + 16f, x + w - 14f, y + 22f);
        paint.setColor(colorControlBg); paint.setStrokeWidth(6f); paint.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawLine(track.left, track.centerY(), track.right, track.centerY(), paint);
        int sel = appTextSize.ordinal();
        float step = (track.right - track.left) / 3f;
        paint.setColor(currentRoles.accent);
        canvas.drawLine(track.left, track.centerY(), track.left + step * sel, track.centerY(), paint);
        Appearance.AppTextSize[] vals = Appearance.AppTextSize.values();
        String[] words = {t("Smallest", "最小"), t("Small", "小"), t("Normal", "标准"), t("Large", "大")};
        for (int i = 0; i < 4; i++) {
            float cx = track.left + step * i;
            RectF hit = new RectF(cx - 22f, y, cx + 22f, y + h);
            registerAppHit(1100 + i, hit);
            paint.setColor(i <= sel ? currentRoles.accent : colorSwitchBg);
            canvas.drawCircle(cx, track.centerY(), i == sel ? 12f : 8f, paint);
            textPaint.setColor(i == sel ? colorTextMain : colorTextSub);
            textPaint.setTextSize(16f); textPaint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(words[i], cx, y + 56f, textPaint);
            textPaint.setTextAlign(Paint.Align.LEFT);
        }
        paint.setStrokeCap(Paint.Cap.BUTT);
        return h + 12f;
    }

    /** 参考 AppearancePage.kt 的四个标签：Colours / Style / Background / Comfort。 */
    private void drawAppearancePage(Canvas canvas, float listTop, float listBottom) {
        ensureAppearancePrefs();
        float left = sidebarRect.right + 30f, right = panelRect.right - 30f, contentW = right - left;
        appAreaRect.set(left, listTop, right, listBottom);
        appHitRects.clear(); appHitIds.clear(); appHitScrolled = false;
        float anim = Math.max(0f, Math.min(1f, appearanceAnim));
        int save = canvas.saveLayerAlpha(left - 20f, listTop - 10f, right + 20f, listBottom + 10f, (int) (255 * anim));
        if (appMotion == Appearance.MotionLevel.Full) canvas.translate((1f - anim) * 26f, 0f);

        String[] tabs = {t("Colours", "配色"), t("Style", "风格"), t("Background", "背景"), t("Comfort", "舒适")};
        float gap = 10f, tw = (contentW - gap * 3f) / 4f, th = 44f;
        for (int i = 0; i < 4; i++) {
            RectF r = new RectF(left + i * (tw + gap), listTop, left + i * (tw + gap) + tw, listTop + th);
            appTabRects[i].set(r);
            boolean sel = i == appearanceTab;
            paint.setColor(sel ? appAccentColor() : colorControlBg);
            canvas.drawRoundRect(r, 22f, 22f, paint);
            textPaint.setColor(sel ? currentRoles.onAccent : colorTextSub);
            textPaint.setTextSize(20f); textPaint.setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            textPaint.setTextAlign(Paint.Align.CENTER);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            canvas.drawText(tabs[i], r.centerX(), r.centerY() - (fm.descent + fm.ascent) / 2f, textPaint);
            textPaint.setTextAlign(Paint.Align.LEFT);
            registerAppHit(10 + i, r);
        }

        float contentTop = listTop + th + 14f;
        float viewH = listBottom - contentTop;
        canvas.save();
        canvas.clipRect(left, contentTop, right, listBottom);
        canvas.translate(0, -appearanceScrollY);
        appHitScrolled = true;

        float x = left + 2f, y = contentTop + 22f, w = contentW - 4f;
        boolean held = appMode == Appearance.AppearanceMode.Saver;

        if (appearanceTab == 0) {
            // --- Colours: Mode / Theme / Accent / Wait marks ---
            appSectionTitle(canvas, t("Mode", "模式"), x, y); y += 16f;
            String[] modes = {t("System", "跟随系统"), t("Light", "浅色"), t("Dark", "深色"), t("Saver", "省电")};
            String[] modeIcons = {"globe", "add", "settings", "checkCircle"};
            y += KitSegmented(canvas, x, w, y, modes, appMode.ordinal(), 100, modeIcons, true);
            String modeNote = appMode == Appearance.AppearanceMode.System
                    ? t("Follows the system light or dark setting.", "跟随系统自动切换浅色或深色。")
                    : appMode == Appearance.AppearanceMode.Saver
                    ? t("Saver uses true black, turns effects off and holds Style and Background.",
                         "省电模式使用纯黑，关闭动效并接管风格与背景。")
                    : t("Always use the chosen light or dark look.", "始终使用所选的浅色或深色外观。");
            appSectionNote(canvas, modeNote, x, y + 16f, w); y += 56f;

            appSectionTitle(canvas, t("Theme", "主题"), x, y); y += 16f;
            int cols = themeColumns(false, appTextScale);
            Packs.PackId[] all = Packs.PackId.values();
            Packs.PackId[] shown;
            if (appSeeAllThemes) shown = all;
            else {
                int n = Math.min(Packs.MOST_USED.length, cols * 2);
                shown = new Packs.PackId[n];
                for (int i = 0; i < n; i++) shown[i] = Packs.MOST_USED[i];
            }
            y += AppearanceGrid(canvas, x, w, y, shown, cols, true);
            if (!appSeeAllThemes) {
                RectF seeAll = new RectF(x, y, x + 190f, y + 44f);
                KitButton(canvas, seeAll, t("See all " + all.length + " themes", "查看全部 " + all.length + " 个主题"), false, 231);
                y += 62f;
            } else y += 12f;

            appSectionTitle(canvas, t("Accent colour", "强调色"), x, y); y += 16f;
            y += KitAccentRow(canvas, x, w, y);
            appSectionNote(canvas, t("Match follows " + packWords(appPack) + "'s accent. Pick a swatch to override it.",
                    "跟随使用 " + packWords(appPack) + " 的强调色，也可选色板覆盖。"), x, y + 12f, w); y += 52f;

            appSectionTitle(canvas, t("Wait marks", "等待标记"), x, y); y += 16f;
            y += KitSegmented(canvas, x, w, y,
                    new String[]{t("Ink", "墨色"), t("Colour", "彩色")}, appWaitColour ? 1 : 0,
                    1300, null, true);
            appSectionNote(canvas, t("Ink uses the text colour; Colour uses the accent.",
                    "墨色用文字颜色，彩色用强调色。"), x, y + 12f, w); y += 56f;

        } else if (appearanceTab == 1) {
            // --- Style: six cards, Shape knobs, Glass look, fine-tune reset ---
            appSectionTitle(canvas, t("Surface style", "表面风格"), x, y); y += 16f;
            y += KitStyleOptionGrid(canvas, x, w, y, !held);
            if (held) {
                appSectionNote(canvas, t("Saver holds Style: effects are off and the style is Solid.",
                        "省电模式接管风格页：关闭效果并固定为纯色。"), x, y + 12f, w); y += 52f;
            }
            // appSectionTitle 的 y 是文字 baseline，字高 23 会向上伸；前面的卡片
            // 只留了 12px，标题会压在卡片下沿。先给标题让出字高再画。
            y += 18f;
            appSectionTitle(canvas, t("Shape", "形状"), x, y); y += 22f;
            appSectionNote(canvas, t("Corners", "圆角"), x, y + 12f, w); y += 30f;
            y += KitSegmented(canvas, x, w, y, new String[]{t("Round", "圆润"), t("Soft", "柔和"), t("Sharp", "锐角")},
                    appCorners.ordinal(), 500, null, !held);
            appSectionNote(canvas, t("Spacing", "间距"), x, y + 12f, w); y += 30f;
            y += KitSegmented(canvas, x, w, y, new String[]{t("Comfortable", "舒适"), t("Compact", "紧凑")},
                    appDensity.ordinal(), 600, null, !held);
            if (appStyle == Appearance.Style.Glass) {
                appSectionNote(canvas, t("Glass look", "毛玻璃观感"), x, y + 12f, w); y += 30f;
                String[] looks = new String[Appearance.GlassLooks.OFFERED.length];
                for (int i = 0; i < looks.length; i++) looks[i] = glassLookWords(Appearance.GlassLooks.OFFERED[i]);
                int sel = 0;
                for (int i = 0; i < Appearance.GlassLooks.OFFERED.length; i++)
                    if (Appearance.GlassLooks.OFFERED[i] == appGlassLook) sel = i;
                y += KitSegmented(canvas, x, w, y, looks, sel, 700, null, !held);
                if (appGlassLook == Appearance.GlassLookId.Frosted) {
                    appSectionNote(canvas, t("Frosted scatters the lens; surfaces read lighter.",
                            "磨砂会散射镜面，表面看起来更亮。"), x, y + 12f, w); y += 46f;
                }
            }
            StyleResolver.Knobs def = StyleResolver.spec(appStyle).defaults;
            appSectionNote(canvas, t(styleWords(appStyle) + " starts with " + cornersWords(def.corners)
                            + " corners and comfortable spacing.",
                    styleWords(appStyle) + " 默认 " + cornersWords(def.corners) + " 圆角、舒适间距。"), x, y + 20f, w);
            y += 56f;
            if (appFineTune == Appearance.FineTuneChoice.Custom && !held) {
                RectF reset = new RectF(x, y, x + 210f, y + 44f);
                KitButton(canvas, reset, t("Reset fine tune", "重置微调"), false, 800);
                y += 62f;
            }

        } else if (appearanceTab == 2) {
            // --- Background: Look (Off + picks, See all) and Strength ---
            appSectionTitle(canvas, t("Look", "实时外观"), x, y); y += 16f;
            int cols = themeColumns(false, appTextScale);
            java.util.List<String> list = new ArrayList<>();
            list.add(null); // Off
            int picks = appSeeAllLooks ? LIVE_LOOKS.length : Math.min(5, LIVE_LOOKS.length);
            for (int i = 0; i < picks; i++) list.add(LIVE_LOOKS[i]);
            if (appLiveStyle != null && !list.contains(appLiveStyle)) list.add(appLiveStyle);
            String[] looks = list.toArray(new String[0]);
            y += KitLookOptionGrid(canvas, x, w, y, looks, cols, !held);
            if (!appSeeAllLooks) {
                RectF seeAll = new RectF(x, y, x + 190f, y + 44f);
                KitButton(canvas, seeAll, t("See all looks", "查看全部外观"), false, 908);
                y += 62f;
            } else y += 12f;
            if (held) {
                appSectionNote(canvas, t("Saver holds Background: the live background is off.",
                        "省电模式接管背景页：实时背景关闭。"), x, y + 12f, w); y += 52f;
            }
            appSectionTitle(canvas, t("Strength", "强度"), x, y); y += 16f;
            if (appLiveStyle == null) {
                appSectionNote(canvas, t("Strength appears once a live look is chosen.",
                        "选择实时外观后才会出现强度选项。"), x, y + 16f, w); y += 56f;
            } else {
                y += KitSegmented(canvas, x, w, y,
                        new String[]{t("Subtle", "轻微"), t("Normal", "标准"), t("Bold", "强烈")},
                        appLiveStrength, 1000, null, !held);
                appSectionNote(canvas, t("Strength controls how visible the live background is.",
                        "强度控制实时背景的可见程度。"), x, y + 20f, w); y += 56f;
            }

        } else {
            // --- Comfort: Text step slider and Motion segments ---
            appSectionTitle(canvas, t("Text", "文字大小"), x, y); y += 16f;
            y += KitStepSlider(canvas, x, w, y);
            RectF preview = new RectF(x, y, right - 2f, y + 92f);
            paint.setColor(colorCardBg);
            canvas.drawRoundRect(preview, 16f, 16f, paint);
            drawGlassHighlight(canvas, preview, 16f);
            textPaint.setColor(colorTextMain); textPaint.setTextSize(22f * appTextSize.factor);
            textPaint.setTypeface(Typeface.DEFAULT);
            canvas.drawText(t("Aa  The quick brown fox", "Aa  外观文字预览"), x + 20f, y + 42f, textPaint);
            textPaint.setColor(colorTextSub); textPaint.setTextSize(17f);
            canvas.drawText(t("Preview of the selected text size", "所选文字大小的预览效果"), x + 20f, y + 72f, textPaint);
            y += 110f;

            y += 10f;
            appSectionTitle(canvas, t("Motion", "动效"), x, y); y += 16f;
            int motionSel = held || systemMotionOff() ? Appearance.MotionLevel.Off.ordinal() : appMotion.ordinal();
            y += KitSegmented(canvas, x, w, y,
                    new String[]{t("Full", "完整"), t("Calm", "减弱"), t("Off", "关闭")},
                    motionSel, 1200, null, !held && !systemMotionOff());
            appSectionNote(canvas, held
                    ? t("Saver turns motion off.", "省电模式关闭动效。")
                    : systemMotionOff()
                    ? t("System motion is off; in-app motion is paused too.", "系统动效已关闭，应用内动效也会停止。")
                    : t("Calm shortens animations; Off stops the live background animation.",
                         "减弱缩短动画，关闭停止实时背景动画。"), x, y + 20f, w);
            y += 56f;
        }

        float totalH = y - (contentTop + 22f) + 30f;
        appearanceMaxScrollY = Math.max(0f, totalH - viewH);
        if (appearanceScrollY > appearanceMaxScrollY) appearanceScrollY = appearanceMaxScrollY;
        if (appearanceScrollY < 0f) appearanceScrollY = 0f;

        canvas.restore();
        appHitScrolled = false;

        if (appearanceMaxScrollY > 1f) {
            float barH = Math.max(36f, viewH * viewH / (viewH + appearanceMaxScrollY));
            float barY = contentTop + (viewH - barH) * (appearanceScrollY / appearanceMaxScrollY);
            paint.setColor(colorSwitchBg);
            canvas.drawRoundRect(new RectF(right - 5f, barY, right - 1f, barY + barH), 2f, 2f, paint);
        }
        canvas.restoreToCount(save);
    }

    private void drawAiPanel(Canvas canvas, float listTop, float listBottom) {
        // 与 Render 列表、外观页共用同一条左边界，AI 列表不再单独向右偏。
        float contentLeft = sidebarRect.right + 30f;
        float contentRight = panelRect.right - 30f;
        float contentW = contentRight - contentLeft;
        aiSessionRows.clear(); aiSessionMoreRects.clear(); aiSessionRowIdx.clear(); aiMenuItemRects.clear();
        aiListAreaRect.set(contentLeft, listTop, contentRight, listBottom);
        aiChatAreaRect.setEmpty(); aiNewChatRect.setEmpty(); aiSendRect.setEmpty(); aiInputRect.setEmpty();
        textPaint.setAlpha(255); paint.setAlpha(255); iconPaint.setAlpha(255);

        boolean showList = !aiInSession || aiPageAnim < 0.999f;
        boolean showChat = aiInSession && aiPageAnim > 0.001f;

        if (showList) {
            boolean trans = aiInSession;
            if (trans) {
                canvas.saveLayerAlpha(0f, 0f, getWidth(), getHeight(), (int) (255f * (1f - aiPageAnim)));
                canvas.translate(-70f * aiPageAnim, 0f);
            }

            // 会话列表的行高、字号和图标与会话内保持同一缩放比例，不再停留在旧的 1x 尺寸。
            final float listScale = AI_CHAT_SCALE;
            float rowH = 86f * listScale, gap = 14f * listScale;
            int count = AIChatStore.sessions.size();
            float contentHeight = count * (rowH + gap) + 110f * listScale;
            float visibleH = listBottom - listTop - 10f;
            aiSessionMaxScrollY = contentHeight > visibleH ? contentHeight - visibleH : 0f;
            if (aiSessionScrollY > aiSessionMaxScrollY) aiSessionScrollY = aiSessionMaxScrollY;
            if (aiSessionScrollY < 0f) aiSessionScrollY = 0f;

            long now = System.currentTimeMillis();
            if (aiListEnterStart > 0L && now - aiListEnterStart > 1600L) aiListEnterStart = 0L;
            boolean entering = aiListEnterStart > 0L;

            // 列表项滚动时限制在列表区内，不能盖住顶部标题/返回按钮。
            canvas.save();
            canvas.clipRect(-10000f, listTop, 10000f, listBottom + 60f);
            if (count == 0) {
                String hint = t("No chats yet. Tap + to start.", "暂无会话，点击右下角 + 新建对话");
                textPaint.setColor(colorTextSub); textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Body) * listScale); textPaint.setTypeface(Typeface.DEFAULT);
                textPaint.setTextAlign(Paint.Align.CENTER);
                Paint.FontMetrics fm = textPaint.getFontMetrics();
                canvas.drawText(hint, contentLeft + contentW / 2f, (listTop + listBottom) / 2f - (fm.descent + fm.ascent) / 2f, textPaint);
                textPaint.setTextAlign(Paint.Align.LEFT);
            }

            for (int i = 0; i < count; i++) {
                AIChatStore.Session sess = AIChatStore.sessions.get(i);
                float y = listTop + 10f * listScale + i * (rowH + gap) - aiSessionScrollY;
                if (y + rowH < listTop || y > listBottom) continue;

                float enterP = 1f;
                if (entering) {
                    float e = (now - aiListEnterStart - i * 45f) / 240f;
                    enterP = Math.max(0f, Math.min(1f, e));
                    enterP = 1f - (1f - enterP) * (1f - enterP) * (1f - enterP); // easeOutCubic
                    if (enterP < 1f) postInvalidateOnAnimation();
                }

                RectF rowRect = new RectF(contentLeft, y, contentRight, y + rowH);
                int rowIndex = aiSessionRows.size();
                aiSessionRows.add(rowRect);
                aiSessionRowIdx.add(i);
                RectF moreRect = new RectF(contentRight - 66f * listScale, y, contentRight, y + rowH);
                aiSessionMoreRects.add(moreRect);

                boolean rowTrans = enterP < 0.999f;
                if (rowTrans) {
                    canvas.saveLayerAlpha(contentLeft - 80f * listScale, y - 4f * listScale, contentRight + 20f * listScale, y + rowH + 4f * listScale, (int) (255f * enterP));
                    canvas.translate((1f - enterP) * 46f * listScale, 0f);
                }
                boolean pressed = rowIndex == aiPressedRow;
                canvas.save();
                if (pressed) canvas.scale(0.985f, 0.985f, rowRect.centerX(), rowRect.centerY());

                paint.setColor(pressed ? blendColors(colorCardBg, colorAccent, 0.10f) : colorCardBg);
                if (isLightTheme && !isLiquidGlass) paint.setShadowLayer(8f * listScale, 0, 4f * listScale, Color.parseColor("#15000000"));
                float listRadius = appCardRadius() * listScale;
                canvas.drawRoundRect(rowRect, listRadius, listRadius, paint); paint.clearShadowLayer();
                drawGlassHighlight(canvas, rowRect, listRadius);

                String title = sess.title == null || sess.title.trim().isEmpty() ? t("New Chat", "新对话") : sess.title;
                String preview = null;
                for (int j = sess.messages.size() - 1; j >= 0; j--) {
                    AIChatStore.Msg m = sess.messages.get(j);
                    if (("user".equals(m.role) || "assistant".equals(m.role)) && !m.isHidden()) { preview = m.content; break; }
                }
                if (preview == null || preview.trim().isEmpty()) preview = t("No messages yet", "暂无消息");
                preview = preview.replace("\n", " ");

                String time = relativeTime(sess.updatedAt);
                textPaint.setColor(colorTextSub); textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Caption) * listScale); textPaint.setTypeface(Typeface.DEFAULT);
                float timeW = textPaint.measureText(time);
                canvas.drawText(time, contentRight - 70f * listScale - timeW, y + 38f * listScale, textPaint);

                textPaint.setColor(colorTextMain); textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.RowTitle) * listScale); textPaint.setTypeface(Typeface.DEFAULT_BOLD);
                float maxTitleW = Math.max(60f * listScale, (contentRight - 70f * listScale - 14f * listScale - timeW) - (contentLeft + 26f * listScale));
                canvas.drawText(ellipsizeText(title, textPaint, Math.min(maxTitleW, contentW - 150f * listScale)), contentLeft + 26f * listScale, y + 38f * listScale, textPaint);

                textPaint.setColor(colorTextSub); textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Secondary) * listScale); textPaint.setTypeface(Typeface.DEFAULT);
                canvas.drawText(ellipsizeText(preview, textPaint, contentW - 150f * listScale), contentLeft + 26f * listScale, y + 66f * listScale, textPaint);

                float cy = y + rowH / 2f;
                paint.setColor(colorTextSub);
                for (int k = -1; k <= 1; k++) canvas.drawCircle(contentRight - 34f * listScale + k * 11f * listScale, cy, 3.5f * listScale, paint);

                canvas.restore();
                if (rowTrans) canvas.restore();
            }

            // 新建会话按钮：按压缩放 + 点击波纹
            float ballR = 30f;
            float ballCx = contentRight - 12f - ballR;
            float ballCy = listBottom - 12f - ballR;
            aiNewChatRect.set(ballCx - 46f, ballCy - 46f, ballCx + 46f, ballCy + 46f);

            if (aiFabRippleStart > 0L) {
                float rp = (System.currentTimeMillis() - aiFabRippleStart) / 420f;
                if (rp < 1f) {
                    paint.setColor(colorAccent);
                    paint.setAlpha((int) (140f * (1f - rp)));
                    canvas.drawCircle(ballCx, ballCy, ballR + 46f * rp, paint);
                    paint.setAlpha(255);
                    postInvalidateOnAnimation();
                } else aiFabRippleStart = 0L;
            }

            float fabScale = 1f - 0.14f * aiFabPressAnim;
            if (isLightTheme && !isLiquidGlass) paint.setShadowLayer(10f, 0, 5f, Color.parseColor("#33000000"));
            paint.setColor(colorAccent);
            canvas.drawCircle(ballCx, ballCy, ballR * fabScale, paint);
            paint.clearShadowLayer();
            KitToolGlyph.draw(canvas, iconPaint, "add", ballCx, ballCy, 26f * fabScale, Color.WHITE);

            canvas.restore();
            if (trans) canvas.restore();
        }

        if (showChat) {
            boolean trans = aiPageAnim < 0.999f;
            if (trans) {
                canvas.saveLayerAlpha(0f, 0f, getWidth(), getHeight(), (int) (255f * aiPageAnim));
                canvas.translate(70f * (1f - aiPageAnim), 0f);
            }
            AIChatStore.Session sess = activeAiSession;
            float inputH = u(52f);
            float inputBottom = listBottom - u(14f);
            float inputTop = inputBottom - inputH;
            boolean replyRunning = sess != null && sess.busy;
            float sendW = u(ComposerChrome.ACTION_BUTTON_W);
            float gap = u(ComposerChrome.ACTION_BUTTON_GAP);
            // 运行态：发送 + 停止并列（chat-template 的 composer 横排 / ChatGPUI 的 StopEvent）；
            // 空闲只有发送。停止按钮在发送按钮右边，两个动作共享一个玻璃 pill。
            aiStopButtonRect.setEmpty();
            if (replyRunning) {
                aiStopButtonRect.set(contentRight - sendW, inputTop, contentRight, inputBottom);
                aiSendRect.set(contentRight - sendW - gap - sendW, inputTop,
                        contentRight - sendW - gap, inputBottom);
            } else {
                aiSendRect.set(contentRight - sendW, inputTop, contentRight, inputBottom);
            }
            aiInputRect.set(contentLeft, inputTop, aiSendRect.left - gap, inputBottom);
            aiComposerPill.set(aiInputRect.left, aiInputRect.top,
                    replyRunning ? aiStopButtonRect.right : aiSendRect.right, aiSendRect.bottom);
            String draft = aiInputBridge != null ? aiInputBridge.getAiInputText() : "";
            ComposerChrome.SteerMode steerMode = ComposerChrome.resolveSteerMode(
                    replyRunning, aiTurnStopped, aiTurnRound, AI_MAX_TOOL_ROUNDS);
            boolean steerOn = steerMode == ComposerChrome.SteerMode.Steer
                    && draft != null && !draft.trim().isEmpty();
            // The explanation belongs to the composer's note line (steer-not-queue QA),
            // not to the field's hint: the hint is a placeholder shown only when empty.
            String note = steerOn ? ComposerChrome.noteCopy(isEnglish) : "";
            if (!isMini) drawComposerStatusStrip(canvas, aiComposerPill, replyRunning, note, steerMode);

            float msgTop = listTop + u(8f);
            // 运行态的「工作中…」状态条占据 composer 上方 48dp；消息区必须在它之上收住，
            // 否则最后一行的工具卡标题会与状态条文字压在一起（半路截图实测重叠 0.84）。
            // 小窗不画状态条，消息区直接贴到输入框。
            float msgBottom = (replyRunning && !isMini) ? composerStripTop() - u(12f) : inputTop - u(10f);
            aiChatAreaRect.set(contentLeft, msgTop, contentRight, msgBottom);
            drawAiMessages(canvas, sess, contentLeft, contentRight, msgTop, msgBottom);

            String inputText = aiInputBridge != null ? aiInputBridge.getAiInputText() : "";
            boolean canSend = sess != null && !sess.busy && inputText != null && !inputText.trim().isEmpty();
            boolean canSteer = ComposerChrome.canSteer(steerMode, steerPhase, replyRunning,
                    aiTurnStopped, aiTurnRound, AI_MAX_TOOL_ROUNDS, inputText);
            canvas.save();
            if (aiSendPressed) canvas.scale(0.94f, 0.94f, aiSendRect.centerX(), aiSendRect.centerY());
            if (replyRunning) {
                // The ONE send action while a steer-capable turn runs: "Add to this turn".
                // Stop has its own place on the status strip (KitComposerStatusStrip stop=...).
                String steerText = ComposerChrome.steerCopy(steerPhase, isEnglish);
                paint.setColor(canSteer ? colorAccent : colorSwitchBg);
                canvas.drawRoundRect(aiSendRect, u(14f), u(14f), paint);
                textPaint.setColor(canSteer ? Color.WHITE : colorTextSub);
                textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Button)); textPaint.setTypeface(Typeface.DEFAULT_BOLD);
                Paint.FontMetrics stfm = textPaint.getFontMetrics();
                canvas.drawText(ellipsizeText(steerText, textPaint, aiSendRect.width() - u(12f)),
                        aiSendRect.centerX() - Math.min(textPaint.measureText(steerText), aiSendRect.width() - u(12f)) / 2f,
                        aiSendRect.centerY() - (stfm.descent + stfm.ascent) / 2f, textPaint);
                textPaint.setTypeface(Typeface.DEFAULT);
            } else {
                paint.setColor(canSend ? colorAccent : colorSwitchBg);
                canvas.drawRoundRect(aiSendRect, u(14f), u(14f), paint);
                String sendText = t("Send", "发送");
                textPaint.setColor(canSend ? Color.WHITE : colorTextSub);
                textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Button)); textPaint.setTypeface(Typeface.DEFAULT_BOLD);
                Paint.FontMetrics sfm = textPaint.getFontMetrics();
                canvas.drawText(sendText, aiSendRect.centerX() - textPaint.measureText(sendText) / 2f,
                        aiSendRect.centerY() - (sfm.descent + sfm.ascent) / 2f, textPaint);
                textPaint.setTypeface(Typeface.DEFAULT);
            }
            canvas.restore();
            if (replyRunning && !aiStopButtonRect.isEmpty()) {
                // ChatGPUI: Button("stop") .danger() / OnyxAgent: stopGeneration —— 独立的第二个动作，
                // 放在发送按钮右边，不再藏在状态条尾部。
                paint.setColor(isLightTheme ? Color.parseColor("#66EF4444") : Color.parseColor("#55EF4444"));
                canvas.drawRoundRect(aiStopButtonRect, u(14f), u(14f), paint);
                String stopText = ComposerChrome.stopCopy(isEnglish);
                textPaint.setColor(Color.WHITE);
                textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Button));
                textPaint.setTypeface(Typeface.DEFAULT_BOLD);
                Paint.FontMetrics zfm = textPaint.getFontMetrics();
                canvas.drawText(stopText,
                        aiStopButtonRect.centerX() - textPaint.measureText(stopText) / 2f,
                        aiStopButtonRect.centerY() - (zfm.descent + zfm.ascent) / 2f, textPaint);
                textPaint.setTypeface(Typeface.DEFAULT);
            }
            if (trans) canvas.restore();
        }
        syncAiInput();
    }

    private static class AiBubble {
        final boolean user, error, tool, thinking, fold, group;
        final List<String> lines; float w; float h;
        /** 自适应网格展开：内容交给网格测量，高度由当前 reveal 进度自适应，不预先算死。 */
        List<AdaptiveGrid.Row> gridRows;
        float[] gridProg;
        List<String> gridLines;
        float gridLineH;
        String gridKey;
        /** {@code KitStepItem(nested=true)}: the row stands one step in from the rail, so the
         *  rail S-bends in to it and back out (KitStepList.stepListRail / StepTreeRules.sequence). */
        boolean nested;
        final AIChatStore.Msg toolMsg;
        final List<String> toolDetail;
        final boolean expanded;
        final String thinkingKey;
        final boolean thinkingExpanded;
        /** 思考步的收尾时刻（KitToolNode 的 tick+spring 从这里起算）；0 = 还在运行。 */
        long settleAt;
        /** KitStepList.KitStepFoldLine / KitStepGroup: the fold and group rows on the rail. */
        final KitStepRules.KitStepFoldLine foldLine;
        final String groupKey, groupTitle, groupNote;
        final List<AiBubble> children;
        /** KitStepTimeline.iconFor / kitWorkIcon: 一段工作的引导图标由工具种类计数决定，不是固定 terminal。 */
        String groupIcon = "tools";
        /** KitStepGroup → KitStepTree(Parallel): 子代理挂在安静 trunk 的圆角分支上，
         *  不进 KitStepList 的 columns（不产生 S-bend）。 */
        boolean parallelChild;
        boolean timeline() { return tool || thinking || fold || group; }
        AiBubble(boolean user, boolean error, List<String> lines, float w, float h) {
            this.user = user; this.error = error; this.tool = false; this.thinking = false;
            this.fold = false; this.group = false; this.lines = lines; this.w = w; this.h = h; this.toolMsg = null;
            this.toolDetail = null; this.expanded = false;
            this.thinkingKey = null; this.thinkingExpanded = false;
            this.foldLine = null; this.groupKey = null; this.groupTitle = null; this.groupNote = null; this.children = null;
        }
        AiBubble(List<String> lines, float w, float h, boolean thinking, String key, boolean expanded) {
            this.user = false; this.error = false; this.tool = false; this.thinking = true;
            this.fold = false; this.group = false; this.lines = lines; this.w = w; this.h = h; this.toolMsg = null;
            this.toolDetail = null; this.expanded = false;
            this.thinkingKey = key; this.thinkingExpanded = expanded;
            this.foldLine = null; this.groupKey = null; this.groupTitle = null; this.groupNote = null; this.children = null;
        }
        AiBubble(AIChatStore.Msg toolMsg, float w, float h, List<String> toolDetail, boolean expanded) {
            this.user = false; this.error = false; this.tool = true; this.thinking = false;
            this.fold = false; this.group = false; this.lines = new ArrayList<>(); this.w = w; this.h = h; this.toolMsg = toolMsg;
            this.toolDetail = toolDetail; this.expanded = expanded;
            this.thinkingKey = null; this.thinkingExpanded = false;
            this.foldLine = null; this.groupKey = null; this.groupTitle = null; this.groupNote = null; this.children = null;
        }
        /** {@code StepFoldRow} / {@code KitStepGroup}'s fold row: one 32 dp line on the rail. */
        AiBubble(float w, float h, KitStepRules.KitStepFoldLine foldLine, String groupTitle,
                 String groupNote, String groupKey, boolean group, boolean expanded,
                 List<AiBubble> children) {
            this.user = false; this.error = false; this.tool = false; this.thinking = false;
            this.fold = !group; this.group = group;
            this.lines = new ArrayList<>(); this.w = w; this.h = h; this.toolMsg = null;
            this.toolDetail = null; this.expanded = expanded;
            this.thinkingKey = null; this.thinkingExpanded = false;
            this.foldLine = foldLine; this.groupKey = groupKey; this.groupTitle = groupTitle;
            this.groupNote = groupNote; this.children = children;
        }
    }

    private static String toolKey(AIChatStore.Msg tm) {
        if (tm == null) return "";
        if (tm.toolCallId != null && !tm.toolCallId.isEmpty()) return tm.toolCallId;
        return (tm.toolName == null ? "tool" : tm.toolName) + "@" + System.identityHashCode(tm);
    }

    private boolean isToolExpanded(AIChatStore.Msg tm) {
        Boolean b = aiToolExpanded.get(toolKey(tm));
        return b != null && b;
    }

    private void toggleToolExpanded(AIChatStore.Msg tm) {
        String k = toolKey(tm);
        boolean now = !isToolExpanded(tm);
        aiToolExpanded.put(k, now);
        if (now) aiGridStart.put(k, System.currentTimeMillis());
        else aiGridStart.remove(k);   // 折叠：高度立刻回到一行，下一次展开重新丝滑 reveal
    }

    private String toolDetailRaw(AIChatStore.Msg tm) {
        StringBuilder sb = new StringBuilder();
        String args = tm.toolArgs == null ? "" : tm.toolArgs.trim();
        if (!args.isEmpty() && !"{}".equals(args) && !"null".equals(args)) {
            sb.append(t("Arguments", "参数")).append(": ").append(args.length() > 500 ? args.substring(0, 500) + "..." : args);
        }
        String res = tm.toolResult == null ? "" : tm.toolResult.trim();
        if (!res.isEmpty()) {
            if (sb.length() > 0) sb.append("\n");
            String sum = AiTools.summarize(res, 900);
            if (sum.isEmpty()) sum = res.length() > 900 ? res.substring(0, 900) + "..." : res;
            sb.append(t("Result", "结果")).append(": ").append(sum);
        }
        if (sb.length() == 0) {
            String status = tm.toolStatus == null ? "queued" : tm.toolStatus;
            if ("error".equals(status)) sb.append(t("The tool returned an error.", "工具执行失败。"));
            else if ("running".equals(status) || "queued".equals(status)) sb.append(AiTools.actionPhrase(tm.toolName, tm.toolArgs));
            else if ("waiting".equals(status)) sb.append(t("Waiting for the floating UI to close.", "等待悬浮窗关闭后继续。"));
            else sb.append(t("Completed with no output.", "已完成，没有返回内容。"));
        }
        return sb.toString();
    }

    /** Kit measure -> host px. The host Canvas is a fixed-px coordinate system, so this is 1:1;
     *  kept as one knob so every ported dp value stays in one scale. */
    private static float U = 1f;
    private static float u(float dp) { return dp * U; }
    /** AI 会话内（消息、工具步骤、思考、折叠行）整体缩放：2.0 × 0.7 = 1.4。 */
    private static final float AI_CHAT_SCALE = 1.4f;

    /** 逻辑坐标的 AI 消息命中框 → 屏幕坐标（渲染时整体缩放）。 */
    private static RectF aiScreenRect(float x, float y, float w, float h,
                                      float pivotX, float pivotY, float scale) {
        return new RectF(
                pivotX + (x - pivotX) * scale,
                pivotY + (y - pivotY) * scale,
                pivotX + (x + w - pivotX) * scale,
                pivotY + (y + h - pivotY) * scale);
    }
    /** Port of {@code KitStepTimeline.kt} {@code RailMeasures} / {@code railMeasures()}:
     *  glyph = KitIconSize.Large(24dp) × min(scale, tokens.maxIconScale),
     *  first = 20dp × scale, stepLine = max(32dp, 20dp×scale + Space.S1×2),
     *  column = glyph + Space.S3, wide = chosen >= 1.3f. All in px = dp × density. */
    private static final class RailMeasures {
        final float glyph, first, stepLine, scale, chosen;
        RailMeasures(float glyph, float first, float stepLine, float scale, float chosen) {
            this.glyph = glyph; this.first = first; this.stepLine = stepLine;
            this.scale = scale; this.chosen = chosen;
        }
        float column() { return glyph + u(Appearance.Space.S3); }
        boolean wide() { return chosen >= 1.3f; }
    }
    private static RailMeasures railMeasures() {
        float scale = appTextScale;
        // 图标比例对齐消息字号：普通完成态 glyph 与 Body 字号 1:1（framed 的 18/24 仍由 KitStepTile 决定）。
        float bodySize = TypeRoles.hostSize(TypeRoles.Role.Body) * Math.min(scale, new Appearance.Tokens().maxIconScale);
        float glyph = bodySize / KitStepTile.GLYPH_SHARE;
        float first = u(20f) * scale;
        float stepLine = Math.max(u(32f),
                Math.max(glyph + u(Appearance.Space.S2) * 2f, first + u(Appearance.Space.S1) * 2f));
        return new RailMeasures(glyph, first, stepLine, scale, appTextScale);
    }
    private static final float RAIL_STROKE = 2f;   // KitStepTimeline.kt:129 (two physical px)
    /** {@code KitStepTimeline.kt} GLYPH_RAIL_REACH / railGlyphHalf: a still glyph's rail meets its ink. */
    private static final float GLYPH_RAIL_REACH = .78f;
    private static float railGlyphHalf() { return railMeasures().glyph * GLYPH_RAIL_REACH / 2f; }
    /** Frame-clock epoch for the lap (KitStepLight.kt rememberLoopPhase), not wall-clock millis. */
    private static final long LIGHT_EPOCH_MS = System.currentTimeMillis();
    /** {@code KitStepTimeline.kt} StepRail centre: the node sits on the rail, the words start at x. */
    /** StepTreeRules / KitStepList: rail sits at glyph/2, words at column, so the words
     *  start (column - glyph/2) to the right of the rail. No ad-hoc 7 px offset. */
    private static float railX(float wordsLeft) {
        RailMeasures m = railMeasures();
        return wordsLeft - (m.column() - m.glyph / 2f);
    }
    /** {@code KitToolRowTimeline.kt} TimelineStep: one line, at least 32 dp. */
    /** KitStepList's step line (32 dp), not the 48 dp touch target. */
    private static float stepRowHeight() { return railMeasures().stepLine; }
    private static float stepNodeY(float cardY) { return cardY + stepRowHeight() / 2f; }
    /** KitToolNode / KitStepTile / KitStepLight 在 Canvas 上的节点绘制入口。 */
    private void drawStepNode(Canvas canvas, KitToolView view, float cx, float cy,
                              boolean animate, long elapsedSinceFinish,
                              StepLightRail.Light light, float phase) {
        // KitStepLight.kt: KitStepLight(Working, accent, size, animate, rail = StepLightRail).
        KitToolNode.draw(canvas, iconPaint, view, railMeasures().glyph, cx, cy, currentRoles,
                animate && !view.still, phase, light.above, light.below, light.last,
                elapsedSinceFinish, appStyle == Appearance.Style.Signal);
        iconPaint.setStyle(Paint.Style.STROKE); iconPaint.setStrokeWidth(u(3.5f));
    }

    /** The travelling light on the rail (KitStepLight.kt's vertical-gradient rail span, 2 dp round). */
    private void drawRailLight(Canvas canvas, float x, float railTop, float railEnd,
                               float from, float to, int color) {
        int transparent = new Argb(color).withAlpha(0f);
        Paint.Style oldStyle = paint.getStyle();
        float oldWidth = paint.getStrokeWidth();
        int oldColor = paint.getColor();
        android.graphics.Shader oldShader = paint.getShader();
        Paint.Cap oldCap = paint.getStrokeCap();
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(u(KitStepLightLap.LIGHT_WIDTH));
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setShader(new android.graphics.LinearGradient(0f, railTop, 0f, railEnd,
                new int[]{transparent, color, color}, new float[]{0f, .4f, 1f},
                android.graphics.Shader.TileMode.CLAMP));
        canvas.drawLine(x, railTop + from, x, railTop + to, paint);
        paint.setShader(oldShader);
        paint.setStrokeCap(oldCap);
        paint.setStyle(oldStyle); paint.setStrokeWidth(oldWidth); paint.setColor(oldColor);
    }

    /** {@code KitStepList} / {@code KitStepGroup} / {@code StepFoldRow} on the Java side. */
    private List<AiBubble> portStepListRows(List<AiBubble> in, float toolMaxW) {
        List<AiBubble> out = new ArrayList<>();
        int i = 0;
        while (i < in.size()) {
            // A run of at least three finished tool steps folds into one work line.
            if (in.get(i).tool) {
                int j = i;
                while (j < in.size() && in.get(j).tool
                        && in.get(j).toolMsg != null
                        && ("done".equals(in.get(j).toolMsg.toolStatus)
                            || "error".equals(in.get(j).toolMsg.toolStatus))) j++;
                int count = j - i;
                if (count >= 3) {
                    String key = "group@" + toolKey(in.get(i).toolMsg) + "@" + count;
                    List<AiBubble> children = new ArrayList<>(in.subList(i, j));
                    // KitStepTimeline.iconFor (Dart) / kitWorkIcon: 按这段工作里各类工具的数量
                    // 挑引导图标，最大者胜、平局按固定顺序、全 0 为 tools。旧代码写死 terminal。
                    List<AIChatStore.Msg> msgs = new ArrayList<>();
                    List<StepListRules.AiState> states = new ArrayList<>();
                    for (AiBubble c : children) {
                        msgs.add(c.toolMsg);
                        states.add(StepListRules.AiState.of(c.toolMsg));
                    }
                    String glyph = StepListRules.kitWorkIcon(StepListRules.tally(msgs));
                    // KitStepTree: state.fold[ROOT] ?: autoOpen；StepTreeRules.open 决定自动展开
                    // （任一步 Working / NeedsYou / Failed，或递归子层），全部 Done 则自动折叠。
                    Boolean eb = aiToolExpanded.get(key);
                    boolean open = eb != null ? eb : StepListRules.open(states);
                    String note = AiPrompt.toolTitle(in.get(i).toolMsg.toolName);
                    if (count > 1) note += " · " + AiPrompt.toolTitle(in.get(i + 1).toolMsg.toolName);
                    AiBubble group = new AiBubble(toolMaxW, stepRowHeight(),
                            null, isEnglish ? "Ran " + count + " commands" : "运行了 " + count + " 条命令",
                            note, key, true, open, children);
                    group.groupIcon = glyph;
                    out.add(group);
                    if (open) {
                        // KitStepGroup draws its children on the shared KitStepTree(Parallel):
                        // a quiet trunk + one rounded branch per child. They are NOT a
                        // KitStepItem(nested) run, so they do NOT move to a deeper column
                        // and the sequence rail does NOT S-bend here.
                        for (AiBubble c : children) c.parallelChild = true;
                        out.addAll(children);
                    }
                    i = j;
                    continue;
                }
            }
            out.add(in.get(i));
            i++;
        }
        // Fold older steps behind the first row (KitStepFoldLine)。
        // 折叠/展开统一用 aiFoldAnim 插值：行数随动画逐个收合/展开，双向都有动画。
        int steps = 0;
        for (AiBubble b : out) if (b.timeline()) steps++;
        int keep = 5;
        if (steps > keep) {
            int hidden = Math.round((steps - keep) * (1f - aiFoldAnim));
            List<AiBubble> folded = new ArrayList<>();
            int seen = 0;
            for (AiBubble b : out) {
                if (b.timeline()) {
                    seen++;
                    if (seen <= hidden) continue;   // older steps stay folded
                }
                folded.add(b);
            }
            int nestCount = steps - keep, seen2 = 0;
            for (AiBubble b : folded) {
                if (!b.timeline()) continue;
                seen2++;
                if (seen2 <= nestCount) { b.nested = true; b.w = Math.max(0f, b.w - u(StepTree.Dims.RUN_INSET) * aiFoldAnim); }
            }
            out = folded;
            if (hidden > 0) {
                out.add(0, new AiBubble(toolMaxW, stepRowHeight(),
                        new KitStepRules.KitStepFoldLine(
                                KitStepRules.foldLabel(false, hidden, isEnglish), null, false),
                        null, null, "fold@steps", false, false, null));
            } else if (aiFoldAnim > 0f) {
                out.add(0, new AiBubble(toolMaxW, stepRowHeight(),
                        new KitStepRules.KitStepFoldLine(
                                KitStepRules.foldLabel(true, steps - keep, isEnglish), null, true),
                        null, null, "fold@steps", false, true, null));
            }
        }
        return out;
    }

    /** 把展开内容交给自适应网格测量：宽度来自每行自己的文字，高度来自行高，
     *  不再用 lines.size()*lineH 这类写死的算式预估卡片高度。 */
    private void setupGrid(AiBubble b, String key, List<String> lines, TypeRoles.Role role, float availW) {
        if (lines == null || lines.isEmpty()) return;
        textPaint.setTextSize(TypeRoles.hostSize(role)); textPaint.setTypeface(Typeface.DEFAULT);
        float lh = TypeRoles.hostLineHeight(role);
        float[] widths = new float[lines.size()];
        float[] heights = new float[lines.size()];
        for (int i = 0; i < lines.size(); i++) {
            widths[i] = Math.min(availW, textPaint.measureText(lines.get(i)) + u(8f));
            heights[i] = lh;
        }
        b.gridKey = key;
        b.gridLines = lines;
        b.gridLineH = lh;
        b.gridRows = AdaptiveGrid.measure(widths, heights, Math.max(u(40f), availW));
        b.gridProg = new float[b.gridRows.size()];
    }

    /** 命中缓存的整段换行：内容、宽度、字号任一变化才重算（流式时只有正在到达的那条会变）。 */
    private MsgLayout layoutMsg(AIChatStore.Msg m, String content, float maxW, TypeRoles.Role role) {
        float ts = TypeRoles.hostSize(role);
        MsgLayout e = aiLayoutCache.get(m);
        if (e == null) { e = new MsgLayout(); aiLayoutCache.put(m, e); }
        if (e.lines == null || e.width != maxW || e.textSize != ts
                || e.content == null || !e.content.equals(content)) {
            textPaint.setTextSize(ts); textPaint.setTypeface(Typeface.DEFAULT);
            e.content = content; e.width = maxW; e.textSize = ts;
            e.lines = wrapText(content, textPaint, maxW);
            e.textW = 0f;
            for (String line : e.lines) e.textW = Math.max(e.textW, textPaint.measureText(line));
        }
        return e;
    }

    /** 展开态的参数/结果换行：按两个字符串的引用与长度判变，静止帧零重建。 */
    private List<String> detailLines(AIChatStore.Msg m, float maxW) {
        String args = m.toolArgs == null ? "" : m.toolArgs;
        String res = m.toolResult == null ? "" : m.toolResult;
        MsgLayout e = aiLayoutCache.get(m);
        if (e == null) { e = new MsgLayout(); aiLayoutCache.put(m, e); }
        if (e.detailLines == null || e.detailW != maxW || e.detailArgs != args || e.detailRes != res
                || e.detailArgsLen != args.length() || e.detailResLen != res.length()) {
            textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Mono)); textPaint.setTypeface(Typeface.DEFAULT);
            e.detailArgs = args; e.detailRes = res;
            e.detailArgsLen = args.length(); e.detailResLen = res.length(); e.detailW = maxW;
            e.detailLines = wrapText(toolDetailRaw(m), textPaint, maxW);
            if (e.detailLines.size() > 10) {
                e.detailLines = new ArrayList<>(e.detailLines.subList(0, 10));
                e.detailLines.add("...");
            }
        }
        return e.detailLines;
    }

    /** 每帧让网格自己给出高度并驱动 reveal；返回是否还需要下一帧。 */
    private boolean updateGridHeights(List<AiBubble> bubbles, long now, float speed) {
        boolean running = false;
        for (AiBubble b : bubbles) {
            if (b.gridRows == null || b.gridRows.isEmpty()) continue;
            Long st = aiGridStart.get(b.gridKey);
            if (st == null) { st = now; aiGridStart.put(b.gridKey, st); }
            for (int i = 0; i < b.gridRows.size(); i++)
                b.gridProg[i] = AdaptiveGrid.progress(now, st, i, speed);
            // 高度 = 一行的标题 + 网格当前已 reveal 出来的行高之和（自适应、连续）
            b.h = stepRowHeight() + AdaptiveGrid.height(b.gridRows, now, st, speed, 1f);
            if (AdaptiveGrid.running(now, st, b.gridRows.size(), speed)) running = true;
        }
        return running;
    }

    /** 按网格行逐个 reveal：cubic-bezier(.16,1,.3,1) 的 alpha + 24dp 墨迹位移，
     *  与逐字出字用同一条缓动曲线；已 reveal 的行合并重绘，静止后零额外开销。 */
    private void drawGridContent(Canvas canvas, AiBubble b, float x, float y, TypeRoles.Role role,
                                 boolean mono, int accentColor) {
        if (b.gridRows == null || b.gridRows.isEmpty()) return;
        int oldAlpha = textPaint.getAlpha();
        textPaint.setTypeface(mono ? Typeface.MONOSPACE : Typeface.DEFAULT);
        textPaint.setTextSize(TypeRoles.hostSize(role));
        float yy = y;
        for (int i = 0; i < b.gridRows.size(); i++) {
            AdaptiveGrid.Row row = b.gridRows.get(i);
            float p = b.gridProg[i];
            if (p <= 0f) { yy += row.height * p; continue; }
            textPaint.setAlpha(Math.round(oldAlpha * p));
            float dy = (1f - p) * u(AdaptiveGrid.FADE_DP);
            for (int j = row.start; j < row.end; j++) {
                String line = b.gridLines.get(j);
                textPaint.setColor(mono && line.startsWith(t("Arguments", "参数"))
                        ? currentRoles.codeKeyword : (mono ? currentRoles.codeString : currentRoles.text2));
                canvas.drawText(line, x, yy + b.gridLineH + dy, textPaint);
            }
            yy += row.height * p;   // 与 AdaptiveGrid.height 同一套自适应累加，内容不会画到卡外
        }
        textPaint.setAlpha(oldAlpha);
        textPaint.setTypeface(Typeface.DEFAULT);
    }

    private void drawAiMessages(Canvas canvas, AIChatStore.Session sess, float left, float right, float top, float bottom) {
        final float aiScale = AI_CHAT_SCALE;
        final float screenLeft = left, screenTop = top;
        // 消息滚动后不能画到顶部返回/标题栏和输入框上：只允许在消息区矩形内绘制。
        canvas.save();
        canvas.clipRect(left, top, right, bottom);
        // 在逻辑坐标系里照旧排版，画布整体 ×2：字号、图标、圆角、间距与动画一起放大。
        right = left + (right - left) / aiScale;
        bottom = top + (bottom - top) / aiScale;
        canvas.save();
        canvas.scale(aiScale, aiScale, left, top);

        float maxBubbleW = (right - left) * 0.78f;
        // KitStepList: the words keep one column in from the rail, the row fills the rest.
        float toolMaxW = Math.min(right - left,
                Math.max(u(220f), right - (left + railMeasures().column())));
        float padX = u(18f), padY = u(12f), gap = u(12f), lineH = TypeRoles.hostLineHeight(TypeRoles.Role.Body);
        List<AiBubble> bubbles = new ArrayList<>();
        aiToolHitRects.clear(); aiToolHitKeys.clear();
        boolean hasActiveTool = false;
        boolean hasStreamingText = false;
        long nowMs = System.currentTimeMillis();
        int tickSpring = Appearance.MotionTokens.STEP_TICK + Appearance.MotionTokens.STEP_SPRING;
        long lastFinishAt = 0L;
        boolean freshThinking = false;
        boolean busySettling = false;
        if (sess != null) {
            for (AIChatStore.Msg m : sess.messages) {
                if (m.isHidden()) continue;
                if ("thinking".equals(m.role)) {
                    String body = m.content == null ? "" : m.content.trim();
                    if (body.isEmpty()) continue;
                    float wrapW = toolMaxW - padX * 2f - u(14f);
                    MsgLayout L = layoutMsg(m, body, wrapW, TypeRoles.Role.Secondary);
                    List<String> lines = L.lines;
                    String key = "thinking@" + System.identityHashCode(m);
                    Boolean eb = aiToolExpanded.get(key);
                    boolean expanded = eb != null && eb;
                    AiBubble tb = new AiBubble(lines, Math.min(toolMaxW, Math.max(u(180f), L.textW + padX * 2f + u(14f))),
                            stepRowHeight(), true, key, expanded);
                    tb.settleAt = m.toolUpdatedAt;   // KitToolNode 的收尾从思考结束的时刻起算
                    if (m.toolUpdatedAt > 0L) {
                        lastFinishAt = Math.max(lastFinishAt, m.toolUpdatedAt);
                        if (nowMs - m.toolUpdatedAt < tickSpring) freshThinking = true;
                    }
                    if (expanded) setupGrid(tb, key, lines, TypeRoles.Role.Secondary, wrapW);
                    bubbles.add(tb);
                    continue;
                }
                if (m.isTool()) {
                    boolean expanded = isToolExpanded(m);
                    List<String> detail = expanded
                            ? detailLines(m, toolMaxW - u(76f)) : new ArrayList<String>();
                    AiBubble tb = new AiBubble(m, toolMaxW, stepRowHeight(), detail, expanded);
                    if (expanded) setupGrid(tb, toolKey(m), detail, TypeRoles.Role.Mono, toolMaxW - u(76f));
                    bubbles.add(tb);
                    if (!"done".equals(m.toolStatus) && !"error".equals(m.toolStatus)) hasActiveTool = true;
                    else if (m.toolUpdatedAt > 0L) lastFinishAt = Math.max(lastFinishAt, m.toolUpdatedAt);
                    continue;
                }
                boolean user = "user".equals(m.role);
                boolean error = "error".equals(m.role);
                String body = m.content == null ? "" : m.content;
                if (body.trim().isEmpty()) continue;
                if (m.streaming) hasStreamingText = true;
                MsgLayout L = layoutMsg(m, body, maxBubbleW - padX * 2f, TypeRoles.Role.Body);
                List<String> lines = L.lines;
                float w = Math.min(maxBubbleW, L.textW + padX * 2f);
                float h = lines.size() * lineH + padY * 2f;
                bubbles.add(new AiBubble(user, error, lines, w, h));
            }
            // 思考指示：没有在跑的工具、也没有正文在流式输出时，只画一枚运行中的灯泡
            // 图标（Running look + rail 流光），不再有“AI 正在思考...”文字。这一轮结束后
            // 照 KitToolNode 收尾——对勾闪一次再弹回图标，然后整行退场。
            if (sess == null) { aiBusyWas = false; aiBusyEndedAt = 0L; }
            else if (sess.busy) { aiBusyWas = true; aiBusyEndedAt = 0L; }
            else if (aiBusyWas) { aiBusyWas = false; aiBusyEndedAt = nowMs; }
            boolean busyNow = sess != null && sess.busy && !hasActiveTool && !hasStreamingText;
            busySettling = !busyNow && !freshThinking && aiBusyEndedAt > 0L
                    && nowMs - aiBusyEndedAt < tickSpring && !hasActiveTool && !hasStreamingText;
            if (busyNow || busySettling) {
                textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Secondary));
                textPaint.setTypeface(Typeface.DEFAULT);
                float bw = textPaint.measureText(t("Thinking", "正在思考")) + u(24f);
                AiBubble tb = new AiBubble(new ArrayList<String>(), bw, stepRowHeight(),
                        true, "thinking@busy", false);
                tb.settleAt = busyNow ? 0L : aiBusyEndedAt;
                bubbles.add(tb);
            }
        }
        boolean settlingNow = lastFinishAt > 0L && nowMs - lastFinishAt < tickSpring + 120L;
        boolean anyActive = hasActiveTool || (sess != null && sess.busy) || settlingNow || busySettling;
        // KitStepList.kt: a group of steps reads as one work line ("Ran 3 commands"), and older
        // steps fold behind a first row; both are steps on the same rail, with the same node.
        bubbles = portStepListRows(bubbles, toolMaxW);

        // 自适应网格丝滑展开：高度由网格自己 reveal 的行决定，逐帧连续变化，
        // 不再用代码预估「多少行 × 行高」。未收完就请求下一帧，收完后零开销。
        float gridSpeed = appMotion == Appearance.MotionLevel.Full
                && appMode != Appearance.AppearanceMode.Saver ? 1f
                : appMotion == Appearance.MotionLevel.Calm ? 2f : 0f;
        if (gridSpeed > 0f && updateGridHeights(bubbles, System.currentTimeMillis(), gridSpeed))
            postInvalidateOnAnimation();

        // 新消息气泡入场动画追踪
        String sid = sess == null ? "" : sess.id;
        int msgCount = sess == null ? 0 : sess.messages.size();
        if (!sid.equals(aiSeenSessionId)) {
            aiSeenSessionId = sid; aiSeenMsgCount = msgCount; aiMsgAnimStart = 0L;
            aiLayoutCache.clear();
            aiBusyWas = false; aiBusyEndedAt = 0L;
        } else if (msgCount > aiSeenMsgCount) {
            aiSeenMsgCount = msgCount; aiMsgAnimStart = System.currentTimeMillis();
        } else if (msgCount < aiSeenMsgCount) {
            aiSeenMsgCount = msgCount;
        }

        float totalH = 0f;
        for (AiBubble b : bubbles) totalH += b.h + gap;
        if (!bubbles.isEmpty()) totalH -= gap;
        float visibleH = bottom - top;
        // 逻辑高度差 × 整体缩放 = 屏幕滚动范围；aiChatScrollY 仍按屏幕像素保存，触摸不用换算。
        aiChatMaxScrollY = totalH > visibleH ? (totalH - visibleH) * aiScale : 0f;
        if (aiChatScrollY > aiChatMaxScrollY) aiChatScrollY = aiChatMaxScrollY;
        if (aiChatScrollY < 0f) aiChatScrollY = 0f;
        float scrollLogical = aiChatScrollY / aiScale;

        if (sess == null || (bubbles.isEmpty() && !sess.busy)) {
            String hint = t("Type a message to start this chat.", "输入消息，开始这场对话。");
            textPaint.setColor(colorTextSub); textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Body)); textPaint.setTypeface(Typeface.DEFAULT);
            textPaint.setTextAlign(Paint.Align.CENTER);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            canvas.drawText(hint, left + (right - left) / 2f, (top + bottom) / 2f - (fm.descent + fm.ascent) / 2f, textPaint);
            textPaint.setTextAlign(Paint.Align.LEFT);
            canvas.restore();
            canvas.restore();
            return;
        }

        // 计算每张卡片的位置，供时间线连线与点击命中复用
        int n = bubbles.size();
        float[] tops = new float[n];
        float yBottom = bottom + scrollLogical;
        for (int i = n - 1; i >= 0; i--) {
            AiBubble b = bubbles.get(i);
            float t0 = yBottom - b.h;
            tops[i] = t0;
            yBottom = t0 - gap;
        }

        // KitStepTimeline.kt: drawBehind 是「一个打开的 step 列表」自己的局部 rail，
        // 从 startY 画到最后一个 node 的 centre，只覆盖该列表内部。工程把整页消息
        // 也当成步骤表，因此必须按连续的步骤行分段：user / error / 正文（AI 的回答）
        // 这些非步骤行要打断 rail，否则一条竖线会跨过红色错误气泡（截图实测）。
        class RailSeg {
            final StepLightRail rail = new StepLightRail();
            final List<float[]> spans = new ArrayList<>();
            final List<Float> cols = new ArrayList<>();
            final List<StepTree.Mark> marks = new ArrayList<>();
            float headerStart = -1f;
            int groupKey = -1;
        }
        RailMeasures rm = railMeasures();
        float railCentre = rm.glyph / 2f;                 // x from the list's left edge
        StepLightRail[] railForRow = new StepLightRail[n];
        List<RailSeg> segs = new ArrayList<>();
        RailSeg cur = null;
        for (int i = 0; i < n; i++) {
            AiBubble b = bubbles.get(i);
            // KitStepTimeline.kt: 只有 KitStepTimeline 内部的 KitToolRow(step) /
            // KitStepSentence / StepFoldRow / KitStepGroup 才提供 LocalKitStepRail；
            // 普通消息在 timeline 之外，rail 到它们之前必须结束。
            if (!b.timeline()) { cur = null; continue; }
            if (cur == null) { cur = new RailSeg(); segs.add(cur); }
            // 直接搬 KitToolRowTimeline.kt TimelineStep 的 RailNode 规则：
            // "A node in an outline (the step light, queued, waiting) meets the rail at its box;
            //  a still glyph at its ink." → half = if (outlined) null else railGlyphHalf(m)，
            // 而 KitStepTimeline.kt RailNode 的 null 取 m.glyph / 2（节点 box 边缘）。
            // 工程旧代码对所有行一律用 ink 半高，运行时有 outline 的图标会被 rail 插进去。
            KitToolView.KitToolStatus st = b.toolMsg == null ? null
                    : KitToolView.statusOf(b.toolMsg.toolStatus);
            // 思考占位行运行中也是 Running look：导轨到它的 tile 边缘为止。
            boolean outlined = st == KitToolView.KitToolStatus.Running
                    || st == KitToolView.KitToolStatus.Pending
                    || st == KitToolView.KitToolStatus.WaitingForYou
                    || (b.thinking && (b.lines == null || b.lines.isEmpty()) && b.settleAt == 0L);
            float nodeHalf = outlined ? rm.glyph / 2f : railGlyphHalf();
            float cy = tops[i] + stepNodeY(0f);
            cur.rail.put(i, cy, cy - nodeHalf, cy + nodeHalf);
            cur.spans.add(new float[]{cy - nodeHalf, cy + nodeHalf});
            railForRow[i] = cur.rail;
            // StepRail.columns[key] = 节点实测的 x。只有 KitStepItem(nested) 的 earlier 行
            // 站进第二列；KitStepGroup 的 parallel children 仍在第一列（走 Parallel 分支）。
            float col = railCentre + (b.nested ? u(StepTree.Dims.RUN_INSET) : 0f);
            cur.cols.add(col);
            // KitStepGroup → KitStepTree(Parallel)：父 glyph 与其 children 的 marks。
            if (b.group) { cur.groupKey = i; cur.marks.add(new StepTree.Mark(col, cy, nodeHalf, 1, i, null, 1)); }
            else if (b.parallelChild && cur.groupKey >= 0)
                cur.marks.add(new StepTree.Mark(col, cy, nodeHalf, 2, i, cur.groupKey, 0));
            if (cur.groupKey >= 0 && !b.parallelChild && !b.group) cur.groupKey = -1;
            // headerStart: the rail's stub starts under the line's glyph (KitStepTimeline.kt:114).
            if (cur.headerStart < 0f) {
                cur.headerStart = cy - stepRowHeight() / 2f;
                cur.rail.headerStart(cur.headerStart);
            }
        }
        boolean motionOff = appMotion == Appearance.MotionLevel.Off
                || appMode == Appearance.AppearanceMode.Saver;
        int lap = KitStepLightLap.lapMs(KitStepLightLap.KitStepLightState.Working);
        double speed = appMotion == Appearance.MotionLevel.Calm ? .5 : 1.0;
        float phase = KitStepLightLap.phase(
                (long) ((System.currentTimeMillis() - LIGHT_EPOCH_MS) * speed), lap);
        boolean hasRail = false;
        for (RailSeg s : segs) {
            Float lastNodeY = s.rail.maxCentre();
            if (lastNodeY == null || lastNodeY <= s.headerStart) continue;
            hasRail = true;
            // drawBehind: the guide rail through the sequence of marks (1.5 dp, round caps, ink at 22%).
            List<StepTree.Stroke> strokes = StepTree.stepListRail(s.spans, s.cols,
                    railCentre, right - left, false, u(StepTree.Dims.BEND));
            if (!strokes.isEmpty()) {
                canvas.save();
                canvas.translate(left, 0f);
                StepTree.Ink treeInk = new StepTree.Ink(U * TypeRoles.HOST_K, appStyle, currentRoles);
                StepTree.drawStepStrokes(canvas, paint, strokes, treeInk, 1f, bottom);
                // KitStepTree(Parallel) inside KitStepGroup: quiet trunk + one rounded branch
                // per opened child, in the SAME drawBehind as the sequence rail.
                if (s.marks.size() >= 2) {
                    List<StepTree.Stroke> branches = StepTree.Rules.parallel(s.marks,
                            u(StepTree.Dims.BRANCH_R));
                    StepTree.drawStepStrokes(canvas, paint, branches, treeInk, 1f, bottom);
                }
                canvas.restore();
            }
            if (motionOff || !anyActive) continue;
            // KitStepLight.kt: the light runs down this segment's rail on the frame clock.
            // 每段只铺在节点之间的真实导轨上（span 边缘到 span 边缘），
            // 不再穿过节点方块——参考里光进入节点由节点自己的流光外框负责。
            List<float[]> lightSegs = new ArrayList<>();  // {x, y1, y2}
            float prevY = s.headerStart, prevHalf = 0f;
            for (int i = 0; i < s.spans.size(); i++) {
                float cy = (s.spans.get(i)[0] + s.spans.get(i)[1]) / 2f;
                float col = s.cols.get(i);
                float half = (s.spans.get(i)[1] - s.spans.get(i)[0]) / 2f;
                if (i == 0 || Math.abs(s.cols.get(i - 1) - col) < 0.01f)
                    lightSegs.add(new float[]{left + col, prevY + prevHalf, cy - half});
                prevY = cy; prevHalf = half;
            }
            KitStepLightLap.Frame f = KitStepLightLap.frameAt(phase, lastNodeY - s.headerStart);
            if (f.hasRail()) {
                float fromY = s.headerStart + f.railFrom;
                float toY = s.headerStart + f.railTo;
                for (float[] seg : lightSegs) {
                    float y1 = Math.max(seg[1], fromY), y2 = Math.min(seg[2], toY);
                    if (y2 > y1)
                        drawRailLight(canvas, seg[0], s.headerStart, lastNodeY,
                                y1 - s.headerStart, y2 - s.headerStart, currentRoles.accent);
                }
            }
        }
        // rememberLoopPhase runs on the frame clock; a lap repeats while work is active.
        // 空闲（没有运行中的步骤/思考）不再逐帧重绘——长会话整页卡顿的主因就是这行
        // 无条件 postInvalidateOnAnimation 让排版循环一直跑。
        if (hasRail && !motionOff && anyActive) postInvalidateOnAnimation();

        for (int i = n - 1; i >= 0; i--) {
            AiBubble b = bubbles.get(i);
            float bubbleTop = tops[i];
            float bubbleBottom = bubbleTop + b.h;
            if (bubbleBottom >= top && bubbleTop <= bottom) {
                float inP = 1f;
                boolean isLast = i == bubbles.size() - 1;
                // 正文按服务端流式到达直接显示，不再用客户端逐字/水墨延迟重排速度。
                if (isLast && aiMsgAnimStart > 0L) {
                    float ep = (System.currentTimeMillis() - aiMsgAnimStart) / 260f;
                    if (ep < 1f) {
                        inP = Math.max(0f, ep);
                        inP = 1f - (1f - inP) * (1f - inP); // easeOutQuad
                        postInvalidateOnAnimation();
                    } else {
                        aiMsgAnimStart = 0L;
                    }
                }
                float bx = b.user ? right - b.w
                        : (b.timeline() ? left + railMeasures().column()
                                + (b.nested ? u(StepTree.Dims.RUN_INSET) : 0f) : left);
                boolean animBubble = inP < 0.999f;
                if (animBubble) {
                    canvas.saveLayerAlpha(bx - u(10f), bubbleTop + (1f - inP) * u(22f) - u(10f), bx + b.w + u(10f), bubbleTop + b.h + u(20f), (int) (255f * inP));
                    canvas.translate(0f, (1f - inP) * u(22f));
                }
                // StepRail.light(key, 14.dp tail)：用该行所在 rail 段的注册表，跨段的
                // 光不会从上一组步骤跳到被普通消息隔开的下一组。
                StepLightRail.Light light = b.timeline() && railForRow[i] != null
                        ? railForRow[i].light(i, 14f) : new StepLightRail.Light(0f, 0f, true, 0f);
                if (b.timeline() && !motionOff && railForRow[i] != null) railForRow[i].drawn(i, phase);
                if (b.fold || b.group) {
                    drawAiFoldCard(canvas, b, bx, bubbleTop);
                    aiToolHitRects.add(aiScreenRect(bx, bubbleTop, b.w, b.h,
                            screenLeft, screenTop, aiScale));
                    aiToolHitKeys.add(b.fold ? "fold@steps" : b.groupKey);
                } else if (b.tool) {
                    drawAiToolCard(canvas, b, bx, bubbleTop, light, phase);
                    aiToolHitRects.add(aiScreenRect(bx, bubbleTop, b.w, b.h,
                            screenLeft, screenTop, aiScale));
                    aiToolHitKeys.add(toolKey(b.toolMsg));
                } else if (b.thinking) {
                    drawAiThinkingCard(canvas, b, bx, bubbleTop, light, phase);
                    aiToolHitRects.add(aiScreenRect(bx, bubbleTop, b.w, b.h,
                            screenLeft, screenTop, aiScale));
                    aiToolHitKeys.add(b.thinkingKey);
                } else {
                    // 只保留用户消息的文本框；AI 正文和错误提示不再画气泡底板，
                    // 高度严格按已经到达并显示出来的行数计算，逐行增长。
                    if (b.user) {
                        paint.setColor(colorAccent);
                        float bubbleRadius = appCardRadius();
                        RectF bubbleRect = new RectF(bx, bubbleTop, bx + b.w, bubbleTop + b.h);
                        canvas.drawRoundRect(bubbleRect, bubbleRadius, bubbleRadius, paint);
                        drawBubbleStyleSurface(canvas, bubbleRect, bubbleRadius);
                    }
                    int txt = b.user ? Color.WHITE
                            : (b.error ? (isLightTheme ? Color.parseColor("#B3261E") : Color.parseColor("#FF8A8A"))
                            : colorTextMain);
                    textPaint.setColor(txt);
                    textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Body)); textPaint.setTypeface(Typeface.DEFAULT);
                    float ly = bubbleTop + padY + lineH * 0.75f;
                    for (String line : b.lines) {
                        if (ly > bottom + lineH) break;
                        canvas.drawText(line, bx + padX, ly, textPaint);
                        ly += lineH;
                    }
                }
                if (animBubble) canvas.restore();
            }
        }
        canvas.restore();
        canvas.restore();
    }

    /**
     * 水墨晕染式打字（图：blur(6px)→0 / 每字 120ms / 相邻错开 30ms / cubic-bezier(.16,1,.3,1)）。
     * 已收墨的字合并成一段 drawText；只有正在晕开的最多 4 个字（120/30）单独带 MaskFilter，
     * 未完成帧才请求重绘，不额外拖慢静止页面。返回 true 表示这一行还没收完墨。
     */
    private boolean drawInkLine(Canvas canvas, String line, float x, float y, Paint tp,
                                long start, float speed, int charIndex) {
        // OnyxAgent useTypewriter：超长文本跳到尾部再出字，不让逐字节奏拖垮一整段回答。
        long now = System.currentTimeMillis() + InkReveal.jumpAheadMs(line.codePointCount(0, line.length()), speed);
        int oldAlpha = tp.getAlpha();
        boolean running = false;
        float cx = x, runStart = x;
        StringBuilder run = new StringBuilder();
        int ci = charIndex;
        for (int i = 0; i < line.length();) {
            int cp = line.codePointAt(i);
            int n = Character.charCount(cp);
            String ch = line.substring(i, i + n);
            i += n;
            float adv = tp.measureText(ch);
            float lin = InkReveal.linear(now, start, ci, speed);
            if (lin <= 0f) {
                if (run.length() > 0) { canvas.drawText(run.toString(), runStart, y, tp); run.setLength(0); }
                running = true;                     // 字还没出现，留出它的位置
            } else if (lin >= 1f) {
                if (run.length() == 0) runStart = cx;
                run.append(ch);
            } else {
                if (run.length() > 0) { canvas.drawText(run.toString(), runStart, y, tp); run.setLength(0); }
                float p = InkReveal.ease(lin);
                tp.setAlpha(Math.round(oldAlpha * p));
                tp.setMaskFilter(new android.graphics.BlurMaskFilter(
                        InkReveal.blur(p), android.graphics.BlurMaskFilter.Blur.NORMAL));
                canvas.drawText(ch, cx, y, tp);
                tp.setMaskFilter(null);
                tp.setAlpha(oldAlpha);
                running = true;
            }
            cx += adv;
            ci++;
        }
        if (run.length() > 0) canvas.drawText(run.toString(), runStart, y, tp);
        return running;
    }

    /** 思考（reasoning）作为时间线中的一步：KitStepSentence 的灯泡节点压在同一条 rail 上。
     *  同一个图标的两种状态：运行中是 Running look（KitStepTile 的流光外框，无文字），
     *  结束后照 KitToolNode 的收尾——对勾闪一次再弹回图标，之后保持 Plain（无外框）。 */
    private void drawAiThinkingCard(Canvas canvas, AiBubble b, float x, float y,
                                   StepLightRail.Light light, float phase) {
        float railX = ClickGuiView.railX(x), nodeY = stepNodeY(y);
        boolean busyStep = b.lines == null || b.lines.isEmpty();
        boolean motionFull = appMotion == Appearance.MotionLevel.Full
                && appMode != Appearance.AppearanceMode.Saver;
        int tick = Appearance.MotionTokens.STEP_TICK, spring = Appearance.MotionTokens.STEP_SPRING;
        float tickShare = tick / (float) (tick + spring);
        long elapsed = b.settleAt > 0L ? Math.max(0L, System.currentTimeMillis() - b.settleAt) : -1L;
        boolean settling = elapsed >= 0L && elapsed < tick + spring;
        float progress = settling ? Math.min(1f, elapsed / (float) (tick + spring)) : 1f;
        boolean showTick = settling && progress < tickShare;
        float scale = 1f;
        if (settling && !showTick)
            scale = KitToolNode.SPRING_START_SCALE
                    + KitToolNode.SPRING_SPAN_SCALE * ((progress - tickShare) / (1f - tickShare));
        KitStepTile.KitStepNodeLook look = busyStep && b.settleAt == 0L
                ? KitStepTile.KitStepNodeLook.Running : KitStepTile.KitStepNodeLook.Plain;
        float gscale = scale;
        if (look == KitStepTile.KitStepNodeLook.Plain) gscale *= 1f / KitStepTile.GLYPH_SHARE;
        KitStepTile.draw(canvas, iconPaint, "idea", look, railMeasures().glyph, railX, nodeY,
                currentRoles, motionFull, phase,
                light != null ? light.above : 0f, light != null ? light.below : 0f,
                light == null || light.last, gscale, showTick ? currentRoles.success : 0, false);
        iconPaint.setStyle(Paint.Style.STROKE); iconPaint.setStrokeWidth(u(3.5f));
        textPaint.setColor(currentRoles.text1); textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Secondary));
        textPaint.setTypeface(Typeface.DEFAULT);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        canvas.drawText(busyStep ? t("Thinking", "正在思考") : t("Thought", "已思考"),
                x, nodeY - (fm.descent + fm.ascent) / 2f, textPaint);
        if (busyStep) return;
        KitToolGlyph.drawFoldChevron(canvas, iconPaint, b.thinkingExpanded, 1f,
                x + b.w - u(16f), nodeY, u(20f), currentRoles.text2);
        iconPaint.setStyle(Paint.Style.STROKE); iconPaint.setStrokeWidth(u(3.5f));
        if (b.thinkingExpanded) {
            drawGridContent(canvas, b, x, y + stepRowHeight() + u(4f),
                    TypeRoles.Role.Secondary, false, 0);
        }
    }

    /** {@code StepFoldRow} / {@code KitStepGroup}: the unfold glyph, the label, the quiet note,
     *  one step line on the rail; a group's chevron turns as its steps open under it. */
    private void drawAiFoldCard(Canvas canvas, AiBubble b, float x, float y) {
        float railX = ClickGuiView.railX(x), nodeY = stepNodeY(y);
        String icon = b.fold ? (b.foldLine != null && b.foldLine.open ? "unfoldLess" : "unfoldMore")
                : b.groupIcon;   // kitWorkIcon 的计数结果，参考 KitStepTimeline.iconFor
        KitToolGlyph.draw(canvas, iconPaint, icon, railX, nodeY,
                railMeasures().glyph * KitStepTile.GLYPH_SHARE, currentRoles.text2);
        iconPaint.setStyle(Paint.Style.STROKE); iconPaint.setStrokeWidth(u(3.5f));
        String label = b.fold ? b.foldLine.label : b.groupTitle;
        textPaint.setColor(currentRoles.text2); textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Secondary));
        textPaint.setTypeface(Typeface.DEFAULT);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float baseY = nodeY - (fm.descent + fm.ascent) / 2f;
        // Measure the label at its OWN (19f) size before switching to the note's 16f: measuring
        // it afterwards put the note on top of the words ("运行了 4 条命令在联网搜索...").
        float labelW = textPaint.measureText(label);
        float noteW = b.groupNote == null ? 0f : textPaint.measureText(b.groupNote) + u(Appearance.Space.S2);
        float labelRoom = Math.max(0f, b.w - u(40f) - noteW);
        String shownLabel = ellipsizeText(label, textPaint, labelRoom);
        canvas.drawText(shownLabel, x, baseY, textPaint);
        if (b.groupNote != null) {
            float noteX = x + Math.min(labelW, labelRoom) + u(Appearance.Space.S2);
            textPaint.setColor(currentRoles.text3); textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Caption));
            canvas.drawText(ellipsizeText(b.groupNote, textPaint,
                    Math.max(0f, x + b.w - (u(20f) + u(Appearance.Space.S1)) - noteX)),
                    noteX, baseY, textPaint);
        }
        if (b.group) {
            KitToolGlyph.drawFoldChevron(canvas, iconPaint, b.expanded, 1f,
                    x + b.w - u(16f), nodeY, u(20f), currentRoles.text2);
            iconPaint.setStyle(Paint.Style.STROKE); iconPaint.setStrokeWidth(u(3.5f));
        }
    }

    /** KitToolView.fromMsg + KitToolRowTimeline.TimelineStep：一行句子，节点压在同一条 rail 上。 */
    private void drawAiToolCard(Canvas canvas, AiBubble b, float x, float y,
                               StepLightRail.Light light, float phase) {
        AIChatStore.Msg tm = b.toolMsg;
        KitToolView view = KitToolView.fromMsg(tm, isEnglish);
        float railX = ClickGuiView.railX(x), nodeY = stepNodeY(y);
        boolean running = view.status == KitToolView.KitToolStatus.Running;
        // 节点外框只属于参考的 Running/Queued/Waiting look（KitStepTile 自带）：
        // 完成的步骤是 Plain——没有边框，也不再用纯色擦底盖住动态背景。
        boolean motionFull = appMotion == Appearance.MotionLevel.Full
                && appMode != Appearance.AppearanceMode.Saver;
        long elapsed = tm.toolUpdatedAt > 0L
                ? Math.max(0L, System.currentTimeMillis() - tm.toolUpdatedAt) : 100000L;
        drawStepNode(canvas, view, railX, nodeY, motionFull, elapsed, light, phase);

        // KitToolRowTimeline.kt TimelineStep: ONE line, the title at TITLE_SHARE, a mono
        // subject / plain detail after it, the end words (duration or status in words) at
        // WORDS_SHARE / STATUS_SHARE, the counts, and every row's chevron slot (20 dp).
        boolean wide = KitStepRules.wide(appTextScale);
        float pad = KitStepRules.pad(railMeasures().stepLine, railMeasures().first);
        float titleW = b.w * KitStepRules.TITLE_SHARE;
        float endShare = KitStepRules.endShare(view.status);
        float endW = b.w * endShare;
        // KitToolRowTimeline: the chevron has its OWN 20 dp slot; the end words stop
        // before it. The old slot (20+S1) let the duration's tail overlap the chevron ("2秒∨").
        float chevronSlot = u(20f) + u(Appearance.Space.S2);
        float wordsRight = x + b.w - chevronSlot - u(Appearance.Space.S1);
        float endLeft = wordsRight - endW - u(Appearance.Space.S2);
        float secondLeft = x + titleW + u(Appearance.Space.S1);
        float secondW = Math.max(0f, endLeft - secondLeft);
        boolean quiet = KitStepRules.quietTitle(view.status);
        textPaint.setColor(quiet ? currentRoles.text2 : currentRoles.text1);
        textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Secondary)); textPaint.setTypeface(Typeface.DEFAULT);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float baseY = nodeY - (fm.descent + fm.ascent) / 2f;
        boolean shell = KitStepRules.shellLine(view);
        boolean sweep = running && motionFull && !view.still;
        android.graphics.Shader oldTextShader = textPaint.getShader();
        if (sweep) {
            // KitTurn.kt KitLiveSweep: a light running across the working step's words.
            float sweepX = x + b.w * ((phase * 2f) % 1f);
            textPaint.setShader(new android.graphics.LinearGradient(sweepX - u(46f), 0f, sweepX + u(46f), 0f,
                    new int[]{currentRoles.text1, currentRoles.accent, currentRoles.text1},
                    new float[]{0f, .5f, 1f}, android.graphics.Shader.TileMode.CLAMP));
        }
        // 正常客户端的折叠态：主行只有步骤标题，调用参数 / 命令 / 结果摘要一律不露出；
        // 展开「详细工具调用」后，参数与结果才由自适应网格 reveal 出来（toolDetailRaw）。
        // 旧代码在这里无条件画 subject（=toolArgs）或 detail，导致没展开也能看见调用参数。
        String subject = KitStepRules.redacted(view.subject);
        String detail = KitStepRules.redacted(view.detail);
        if (shell && b.expanded) {
            textPaint.setTypeface(Typeface.MONOSPACE);
            canvas.drawText(ellipsizeText(subject, textPaint, Math.max(u(40f), wordsRight - x - u(20f))),
                    x, baseY, textPaint);
            textPaint.setTypeface(Typeface.DEFAULT);
        } else {
            canvas.drawText(ellipsizeText(view.title, textPaint, Math.max(u(40f), titleW)), x, baseY, textPaint);
            if (b.expanded) {
                String second = view.subject != null && !view.subject.isEmpty() ? subject : detail;
                if (second != null && !second.isEmpty() && secondW > 20f) {
                    textPaint.setColor(currentRoles.text2); textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Mono));
                    if (view.subject != null && !view.subject.isEmpty()) textPaint.setTypeface(Typeface.MONOSPACE);
                    canvas.drawText(ellipsizeText(second, textPaint, secondW), secondLeft, baseY, textPaint);
                    textPaint.setTypeface(Typeface.DEFAULT);
                }
            }
        }
        textPaint.setShader(oldTextShader);
        String counts = KitStepRules.counts(view.added, view.removed);
        if (!counts.isEmpty()) {
            textPaint.setColor(currentRoles.text2); textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Caption));
            textPaint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(counts, endLeft - u(Appearance.Space.S2), baseY, textPaint);
            textPaint.setTextAlign(Paint.Align.LEFT);
        }
        // TimelineStep.words: a status in words replaces the duration; Failed is plain text1.
        String ends = KitStepRules.showsStatusWords(view.status) ? view.statusLabel : view.durationLabel;
        if (ends != null && !ends.isEmpty()) {
            textPaint.setColor(KitStepRules.primaryWords(view.status) ? currentRoles.text1
                    : view.status == KitToolView.KitToolStatus.Running ? currentRoles.text2 : currentRoles.text3);
            textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Caption));
            textPaint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(ellipsizeText(ends, textPaint, endW), wordsRight, baseY, textPaint);
            textPaint.setTextAlign(Paint.Align.LEFT);
        }
        boolean waiting = view.status == KitToolView.KitToolStatus.Pending
                || view.status == KitToolView.KitToolStatus.WaitingForYou;
        if (waiting) {
            int oldColor = paint.getColor();
            paint.setColor(appWaitColour ? currentRoles.accent : currentRoles.text2);
            canvas.drawCircle(railX + u(15f), nodeY - u(15f), u(3f), paint);
            paint.setColor(oldColor);
        }
        KitToolGlyph.drawFoldChevron(canvas, iconPaint, b.expanded, 1f,
                x + b.w - u(16f), nodeY, u(20f), currentRoles.text2);
        iconPaint.setStyle(Paint.Style.STROKE); iconPaint.setStrokeWidth(u(3.5f));

        if (b.expanded) {
            // KitToolOutput / KitMonoText：等宽字、角色色的参数与结果，hairline 分隔
            float ruleY = y + stepRowHeight() + u(4f);
            int oldColor = paint.getColor();
            if (appStyle == Appearance.Style.Signal) {
                // KitStepSignal.kitDashedRules: dash 3, gap 3, weight 1.5 above and below the body.
                List<float[]> dashes = KitStepRules.KitStepSignal.dashes(b.w, 0f, false);
                for (float[] d : dashes) {
                    canvas.drawRect(x + d[0], ruleY, x + d[1], ruleY + u(KitStepRules.KitStepSignal.WEIGHT), paint);
                }
            } else {
                paint.setColor(currentRoles.hairline);
                canvas.drawRect(x, ruleY, x + b.w, ruleY + u(1.5f), paint);
            }
            paint.setColor(oldColor);
            drawGridContent(canvas, b, x, ruleY, TypeRoles.Role.Mono, true, 0);
        }
    }

    private String relativeTime(long then) {
        long diff = System.currentTimeMillis() - then;
        if (diff < 0L) diff = 0L;
        long min = diff / 60000L;
        if (min < 1L) return t("now", "刚刚");
        if (min < 60L) return t(min + "m ago", min + " 分钟前");
        long hr = min / 60L;
        if (hr < 24L) return t(hr + "h ago", hr + " 小时前");
        long day = hr / 24L;
        if (day < 7L) return t(day + "d ago", day + " 天前");
        return new java.text.SimpleDateFormat("MM/dd", java.util.Locale.getDefault()).format(new java.util.Date(then));
    }

    private void animateAiPage(final boolean toChat) {
        if (toChat) aiInSession = true;
        ValueAnimator va = ValueAnimator.ofFloat(aiPageAnim, toChat ? 1f : 0f);
        va.setDuration(animDuration(260));
        va.setInterpolator(new DecelerateInterpolator());
        va.addUpdateListener(a -> { aiPageAnim = (float) a.getAnimatedValue(); invalidate(); });
        va.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (!toChat) {
                    aiInSession = false; activeAiSession = null; aiChatScrollY = 0f;
                    aiListEnterStart = 0L;
                } else {
                    aiListEnterStart = 0L;
                }
                invalidate();
            }
        });
        va.start();
    }

    private void animateFabPress(boolean pressed) {
        if (aiFabPressed == pressed) return;
        aiFabPressed = pressed;
        ValueAnimator va = ValueAnimator.ofFloat(aiFabPressAnim, pressed ? 1f : 0f);
        va.setDuration(pressed ? 90 : 170);
        if (pressed) va.setInterpolator(new DecelerateInterpolator());
        else va.setInterpolator(new OvershootInterpolator(2.0f));
        va.addUpdateListener(a -> { aiFabPressAnim = (float) a.getAnimatedValue(); invalidate(); });
        va.start();
    }

    /**
     * KitLiveBackground.kt + LiveShaderLayer.kt + live/looks/*.kt 的 Java 投影：
     * 七个 look 的 AGSL 逐像素数学在 {@link com.pixelsight.gui.live.LiveLooks} 里逐函数搬运，
     * 这里只负责按参考的帧调度给参数（uRes/uDensity/uTime/uIntensity/uDark + LivePalette），
     * 不再有任何"看起来像"的自写圆、线、网格或正弦曲线。
     */
    /** 页面共用的一支 live 时钟与帧调度：15fps 上限、后台算帧、静止/截图主机定格。 */
    private final LiveScheduler liveScheduler = new LiveScheduler(new Runnable() {
        @Override public void run() { invalidate(); }
    });

    private void drawLiveBackground(Canvas canvas, float left, float top, float right, float bottom) {
        ensureAppearancePrefs();
        // KitLiveBackground: on = liveBackground && !saver && strength > 0；关掉时时钟不持有、不排帧。
        boolean animates = appLiveStyle != null && right > left && bottom > top
                && appMode != Appearance.AppearanceMode.Saver
                && appMotion == Appearance.MotionLevel.Full
                && liveStrengthValue(appLiveStrength) > 0f;
        liveScheduler.setAnimated(animates);
        liveScheduler.setHeld(!isVisible);
        if (appLiveStyle == null || right <= left || bottom <= top) return;
        if (appMode == Appearance.AppearanceMode.Saver) return;
        float strength = liveStrengthValue(appLiveStrength); // 已含 style.spec.tokens.live.cap
        if (strength <= 0f) return;
        // rememberLiveTime：Full 动时 15fps 步进，Calm/Off/静止/截图主机定格 STILL_SECONDS。
        float time = liveScheduler.time();
        // LiveShaderLayer: density = LocalDensity.current.density；uRes = 绘制尺寸（横竖屏自适应）。
        float density = 1f;
        try {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            if (dm != null && dm.density > 0f) density = dm.density;
        } catch (Throwable ignored) {}
        // LivePalette: ground/accent/partner 取 kit 角色，glow = lerp(accent, text1, .3)，ink = text1。
        int ground = currentRoles.ground, accent = currentRoles.accent;
        int partner = currentRoles.partner, ink = currentRoles.text1;
        int glow = Argb.lerp(accent, ink, .3f);
        RectF dst = new RectF(left, top, right, bottom);
        // 缩放动画期间面板每帧都在变；frameKey 含 dst 时每帧缓存未命中 → 先铺底色再后台重算，
        // 视觉上就是"点击缩放背景重载"。key/渲染尺寸固定用动画目标端点，位图按当前 dst 缩放绘制。
        RectF keyRect = new RectF(dst);
        if (fullscreenAnim > 0f && fullscreenAnim < 1f) {
            float viewW = getWidth(), viewH = getHeight();
            float normW = viewW * 0.78f, normH = viewH * 0.90f;
            float fullW = viewW - 50f, fullH = viewH - 50f;
            float curW = normW + (fullW - normW) * (isFullscreen ? 1f : 0f);
            float curH = normH + (fullH - normH) * (isFullscreen ? 1f : 0f);
            float pl = (viewW - curW) / 2f, pt = (viewH - curH) / 2f;
            keyRect.set(pl + curW * 0.20f, pt, pl + curW, pt + curH);
        }
        // ShaderFrame key：一帧像素的全部输入。命中缓存就不重算，clock step 只 blit 背景层。
        String key = LiveLooks.frameKey(appLiveStyle, keyRect, density, time, strength,
                !isLightTheme, ground, accent, partner, glow, ink);
        Paint livePaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        canvas.save(); canvas.clipRect(left, top, right, bottom);
        if (!LiveLooks.draw(canvas, dst, livePaint, key, ground)) {
            // 首帧同步补算（每个 key 只做一次）：白屏一闪比一次几十毫秒的同步渲染更伤观感。
            android.graphics.Bitmap first = null;
            if (!SYNC_LIVE_KEYS.contains(key)) {
                SYNC_LIVE_KEYS.add(key);
                if (SYNC_LIVE_KEYS.size() > 24) SYNC_LIVE_KEYS.clear();
                try {
                    first = LiveLooks.compute(key, appLiveStyle, keyRect, density, time, strength,
                            !isLightTheme, ground, accent, partner, glow, ink);
                } catch (Throwable ignored) {}
            }
            if (first != null) {
                canvas.drawBitmap(first, null, dst, livePaint);
            } else {
                paint.setStyle(Paint.Style.FILL); paint.setColor(ground);
                canvas.drawRect(dst, paint);
            }
        }
        canvas.restore();
        // 逐像素 shader 在后台线程跑；主线程这一帧到此为止，不再 postInvalidateOnAnimation 跟随显示帧率。
        liveScheduler.prepare(key, appLiveStyle, keyRect, density, time, strength,
                !isLightTheme, ground, accent, partner, glow, ink);
        liveScheduler.schedule();
    }

    static List<String> wrapText(String text, Paint paint, float maxWidth) {
        List<String> lines = new ArrayList<>();
        if (text == null) return lines;
        if (maxWidth <= 10f) maxWidth = 10f;
        String[] paragraphs = text.split("\n", -1);
        for (String para : paragraphs) {
            if (para.isEmpty()) { lines.add(""); continue; }
            StringBuilder line = new StringBuilder();
            float w = 0f;
            for (int i = 0; i < para.length(); i++) {
                char c = para.charAt(i);
                line.append(c);
                // 单字 advance 累加：原来每加一个字都对整行 measureText，一段长文
                // 是 O(n²) 次测量，长会话每帧全量重排就是这么卡住的。
                w += paint.measureText(line, line.length() - 1, line.length());
                if (w > maxWidth && line.length() > 1) {
                    char last = line.charAt(line.length() - 1);
                    line.deleteCharAt(line.length() - 1);
                    lines.add(line.toString());
                    line.setLength(0);
                    line.append(last);
                    w = paint.measureText(line, 0, 1);
                }
            }
            if (line.length() > 0) lines.add(line.toString());
        }
        return lines;
    }

    /** {@code KitComposerStatusStrip} + {@code KitWorkingMark}: the "Working..." line, the
     *  composer's note line ("The agent will read this while it works."), the Stop ring at the
     *  strip's trailing edge (KitComposerStatusStrip's {@code stop} slot, fades in/on QUICK),
     *  and the joined "Jump to latest" pill standing on the composer box. */
    /** KitComposerStatusStrip 的上沿：composer pill 之上 48dp + S1。状态条与消息区共用，避免各算一套。 */
    private float composerStripTop() {
        return aiComposerPill.top
                - (u(ComposerChrome.ACTION_SIZE) + u(8f))
                - u(Appearance.Space.S1);
    }

    private void drawComposerStatusStrip(Canvas canvas, RectF pill, boolean running,
                                        String note, ComposerChrome.SteerMode mode) {
        aiJumpRect.setEmpty(); aiStopRect.setEmpty();
        if (!running) { composerNoteLast = ""; return; }
        float stripH = u(ComposerChrome.ACTION_SIZE) + u(8f);   // the strip's 48 dp target
        // The status strip sits wholly ABOVE the composer pill (the Stop ring's 44 dp target
        // must not fall inside the send button's hit box); only the jump pill sinks into it.
        float stripTop = composerStripTop();
        float stripCy = stripTop + stripH / 2f;
        // Stop 已移到 composer 内「发送」右边的独立按钮（用户指定），状态条右端不再画第二个停止环。
        aiStopRect.setEmpty();

        Paint.Style oldStyle = paint.getStyle();
        float oldWidth = paint.getStrokeWidth();
        int oldColor = paint.getColor();
        // KitWorkingMark: a 270° arc in the accent, turning on the lap (Full motion only).
        float markR = u(ComposerChrome.WORKING_SIZE_DP) / 2f;
        float markCx = pill.left + u(10f) + markR;
        RectF markBox = new RectF(markCx - markR, stripCy - markR, markCx + markR, stripCy + markR);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(markR * ComposerChrome.WORKING_STROKE_SHARE * 2f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(currentRoles.accent);
        float turn = (appMotion == Appearance.MotionLevel.Full)
                ? ComposerChrome.lapPhase(System.currentTimeMillis() - GLOW_EPOCH_MS,
                        Appearance.MotionTokens.SPINNER_LAP, 1f) * ComposerChrome.WORKING_FULL_TURN : 0f;
        canvas.drawArc(markBox, -90f + turn, ComposerChrome.WORKING_ARC_SWEEP, false, paint);
        textPaint.setColor(currentRoles.text2); textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Secondary));
        textPaint.setTypeface(Typeface.DEFAULT);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        String working = t("Working...", "工作中…");
        float wordsX = markCx + markR + u(Appearance.Space.S2);
        canvas.drawText(working, wordsX, stripCy - (fm.descent + fm.ascent) / 2f, textPaint);
        float noteX = wordsX + textPaint.measureText(working) + u(Appearance.Space.S2);
        // The note line cross-fades when its words change (KitSwap, 150 ms QUICK).
        if (!note.equals(composerNoteLast)) { composerNoteLast = note; composerNoteStart = System.currentTimeMillis(); }
        if (!note.isEmpty()) {
            float alpha = appMotion == Appearance.MotionLevel.Off ? 1f
                    : ComposerChrome.fadeProgress(System.currentTimeMillis() - composerNoteStart,
                            ComposerChrome.NOTE_FADE_MS);
            textPaint.setColor(currentRoles.text3); textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Caption));
            textPaint.setAlpha(Math.round(255f * alpha));
            canvas.drawText(ellipsizeText(note, textPaint, pill.right - noteX - u(Appearance.Space.S2)),
                    noteX, stripCy - (fm.descent + fm.ascent) / 2f, textPaint);
            textPaint.setAlpha(255);
            if (alpha < 0.999f) postInvalidateOnAnimation();
        }
        // "Jump to latest" stands on the message box (JoinOutline c26); shown once away from
        // the latest, and kept clear of the Stop ring in the strip's trailing slot.
        boolean away = aiChatScrollY > Appearance.MotionTokens.FOLLOW_SLACK_DP;
        if (away) {
            String jump = t("Jump to latest", "跳到最新");
            textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Label));
            float jw = textPaint.measureText(jump) + u(Appearance.Space.S4) + u(20f);
            float jr = pill.right - u(ComposerChrome.RING) - u(Appearance.Space.S2);
            aiJumpRect.set(jr - jw,
                    pill.top + u(Effects.LiquidJoin.PILL_SINK_DP) - u(ComposerChrome.PILL_HEIGHT_DP),
                    jr, pill.top + u(Effects.LiquidJoin.PILL_SINK_DP));
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(new Argb(currentRoles.surface2).withAlpha(.92f));
            canvas.drawRoundRect(aiJumpRect, aiJumpRect.height() / 2f, aiJumpRect.height() / 2f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(u(1.2f));
            paint.setColor(currentRoles.hairline);
            canvas.drawRoundRect(aiJumpRect, aiJumpRect.height() / 2f, aiJumpRect.height() / 2f, paint);
            textPaint.setColor(currentRoles.text1);
            Paint.FontMetrics jfm = textPaint.getFontMetrics();
            canvas.drawText(jump, aiJumpRect.left + u(Appearance.Space.S2),
                    aiJumpRect.centerY() - (jfm.descent + jfm.ascent) / 2f, textPaint);
            KitToolGlyph.draw(canvas, iconPaint, "down",
                    aiJumpRect.right - u(14f), aiJumpRect.centerY(), u(18f), currentRoles.text2);
            iconPaint.setStyle(Paint.Style.STROKE); iconPaint.setStrokeWidth(u(3.5f));
        }
        // AfterReply / Restart / Unknown must never be labelled steering; the honest words
        // sit on the composer's own note line instead of promising a join that cannot happen.
        if (mode == ComposerChrome.SteerMode.AfterReply) {
            textPaint.setColor(currentRoles.text3); textPaint.setTextSize(TypeRoles.hostSize(TypeRoles.Role.Caption));
            canvas.drawText(t(ComposerChrome.AFTER_REPLY_EN, ComposerChrome.AFTER_REPLY_ZH),
                    noteX, stripCy - (fm.descent + fm.ascent) / 2f, textPaint);
        }
        paint.setStyle(oldStyle); paint.setStrokeWidth(oldWidth); paint.setColor(oldColor);
    }

    /** {@code KitComposerStopRing}: Send turns into a neutral disc with the stop square and a
     *  turning arc in the live colour (STOP_RING_LAP = 2000 ms); still under reduced motion. */
    private void drawComposerStop(Canvas canvas, RectF action) {
        float cx = action.centerX(), cy = action.centerY();
        float disc = u(ComposerChrome.DISC);
        Paint.Style oldStyle = paint.getStyle();
        float oldWidth = paint.getStrokeWidth();
        int oldColor = paint.getColor();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(currentRoles.text1);
        canvas.drawCircle(cx, cy, disc / 2f, paint);
        KitToolGlyph.draw(canvas, iconPaint, "stopCircle", cx, cy,
                u(ComposerChrome.STOP_SQUARE) * 1.6f, currentRoles.surface1);
        iconPaint.setStyle(Paint.Style.STROKE); iconPaint.setStrokeWidth(u(3.5f));
        float ring = u(ComposerChrome.RING);
        RectF box = new RectF(cx - ring / 2f, cy - ring / 2f, cx + ring / 2f, cy + ring / 2f);
        int lap = ComposerChrome.stopRingLap();
        float start = (appMotion == Appearance.MotionLevel.Full)
                ? -90f + ComposerChrome.lapPhase(System.currentTimeMillis() - GLOW_EPOCH_MS, lap, 1f) * 360f
                : -90f;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(u(2.6f));
        paint.setColor(currentRoles.accent);
        canvas.drawArc(box, start, 90f, false, paint);
        paint.setStyle(oldStyle); paint.setStrokeWidth(oldWidth); paint.setColor(oldColor);
        postInvalidateOnAnimation();
    }

    /** KitComposerStop: end the running turn; the AI loop checks {@code aiTurnStopped}. */
    private void stopAiTurn() {
        AIChatStore.Session s = activeAiSession;
        if (s == null || !s.busy) return;
        aiTurnStopped = true;
        aiStoppedHint = true;   // 停止后输入框提示「向 AI 提问...」，直到下一次发送
        s.busy = false;
        for (AIChatStore.Msg m : s.messages) {
            if (m.isTool() && ("running".equals(m.toolStatus) || "queued".equals(m.toolStatus)
                    || "waiting".equals(m.toolStatus))) {
                m.toolStatus = "stopped";
                long stopAt = System.currentTimeMillis();
                if (m.toolStartedAt > 0L) m.toolDurationMs = Math.max(0L, stopAt - m.toolStartedAt);
                m.toolUpdatedAt = stopAt;
            }
        }
        // Interruption is a separate action: a steer draft that was never read stays in the field.
        if (steerPhase == ComposerChrome.SteerPhase.Sending && pendingSteer != null) {
            if (aiInputBridge != null) aiInputBridge.setAiInputText(pendingSteer);
            pendingSteer = null;
            steerPhase = ComposerChrome.SteerPhase.Idle;
        }
        s.messages.add(new AIChatStore.Msg("error", t("Stopped.", "已停止。")));
        s.updatedAt = System.currentTimeMillis();
        AIChatStore.save(getContext());
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        invalidate();
        // 灵动岛埋点④：停止态后清状态（setAiStatus/clearAiStatus 内部自带主线程切换）。
        aiIsland(s, t("Stopped", "已停止"), "stopped");
        DynamicIslandView.clearAiStatus();
    }

    // ===== 全局熔断（电源键/熄屏急停，X1/K1）=====
    // 与 stopAiTurn() 的关系：stopAiTurn 只作用于 activeAiSession 且是「结束当前一轮」；
    // 这里是「停止所有会话」——进程级熔断位 + 遍历 AIChatStore.sessions 冻结状态。
    // stopAiTurn 的原逻辑一行未改，会话级冻结口径与其保持一致（toolStatus/Duration/UpdatedAt）。

    /** 静态门面：供 AiAccessibilityService（熄屏/电源键代理）一行调用，无参、幂等、绝不抛。
     *  拿不到 View 实例时不做任何实例态操作，也不造静态 Context 引用（见 {@link #emergencyStopSessions()}）。 */
    public static void emergencyStopAllAi() {
        try {
            aiEmergencyStop = true;                 // ① 先置进程级熔断位，拦住在途续轮
            freezeAllSessionsForStop();             // ② 遍历会话冻结（纯静态数据，无需 View/Context）
            ClickGuiView v = instance;              // ③ 仅通过既有 public static instance 做实例态清理
            if (v != null) v.emergencyStopSessions();
            else { /* 实例未创建或已销毁：pendingPassive / aiPendMonitor 是实例字段，
                      无实例即无在途轮次可复活，按设计保持零改动、不造全局引用 */ }
            try { com.pixelsight.ai.AiTools.stopPassiveEvents(); } catch (Throwable ignored) {}
            try {
                android.content.Context c = com.pixelsight.ai.AiEnv.context();
                if (c != null) com.pixelsight.shell.AiCaptureService.stop(c);
            } catch (Throwable ignored) {}
            DynamicIslandView.clearAiStatus();      // ④ Y6 静态方法，自带主线程切换
        } catch (Throwable ignored) {               // 幂等：不抛、不弹窗、不联网
        }
    }

    /** 会话级冻结（抽自 stopAiTurn():3667-3684 的冻结口径，行为与其逐字一致，不含 active 专属的 steer 回灌）。
     *  纯静态：只碰 AIChatStore.sessions 这个 public static final List，不需要 View 实例。 */
    private static void freezeAllSessionsForStop() {
        long now = System.currentTimeMillis();
        for (AIChatStore.Session s : AIChatStore.sessions) {
            if (s == null) continue;
            if (s.busy) s.busy = false;
            if (s.messages != null) {
                for (AIChatStore.Msg m : s.messages) {
                    if (m != null && m.isTool() && ("running".equals(m.toolStatus)
                            || "queued".equals(m.toolStatus) || "waiting".equals(m.toolStatus))) {
                        m.toolStatus = "stopped";
                        if (m.toolStartedAt > 0L) m.toolDurationMs = Math.max(0L, now - m.toolStartedAt);
                        m.toolUpdatedAt = now;
                    }
                }
                s.messages.add(new AIChatStore.Msg("error", "已停止。"));
            }
            s.updatedAt = now;
        }
        // AIChatStore.save 在 prefs 已初始化时允许 context 为 null（save():155/164：prefs!=null 即落盘，
        // 否则直接 return）。GUI 一旦创建过就会 load() 初始化 prefs，故此处传 null 不会 NPE、不造静态 Context。
        try { AIChatStore.save(null); } catch (Throwable ignored) {}
    }

    /** 实例态清理：只清本文件的实例字段，语义独立、不碰插入时机。
     *  pendingPassive / aiPendMonitor 在此清空属「熔断即丢弃未消费被动事件」，
     *  其插入逻辑（onAiPassiveEvent 入队）、drain 时机（runAiTurn 末尾工具结果之后）、
     *  aiPendMonitor 的置位（onAiMonitorDone）与消费（下一轮起轮）均零改动。 */
    private void emergencyStopSessions() {
        try {
            pendingPassive.clear();
            aiPendMonitor = false;
            aiTurnRound = 0;
            aiTurnStartAt = 0L;
            aiStoppedHint = true;   // 与 stopAiTurn 一致：提示切「向 AI 提问...」，下次发送清
            invalidate();
            DynamicIslandView.clearAiStatus();
        } catch (Throwable ignored) {}
    }

    /** One entry point for typed text, keyboard send and the composer's send button:
     *  a running steer-capable turn STEERS; an idle session sends a new turn (steering-contract:
     *  "all entry points steer while supported and running", no queue choice). */
    public void submitComposerText() {
        AIChatStore.Session s = activeAiSession;
        if (s != null && s.busy) {
            ComposerChrome.SteerMode mode = ComposerChrome.resolveSteerMode(
                    s.busy, aiTurnStopped, aiTurnRound, AI_MAX_TOOL_ROUNDS);
            if (mode == ComposerChrome.SteerMode.Steer) steerAiTurn();
            else if (steerPhase == ComposerChrome.SteerPhase.Idle) {
                // Steering not available: keep the draft and explain, never label it steering.
                showPanelToast(t(ComposerChrome.NO_STEER_EN, ComposerChrome.NO_STEER_ZH));
            }
        } else sendAiMessage();
    }

    /** "Add to this turn": the draft is consumed at the turn's next step boundary, never a new
     *  turn, never a queue option. Sending prevents a duplicate submission of the same draft. */
    private void steerAiTurn() {
        AIChatStore.Session s = activeAiSession;
        if (s == null || aiInputBridge == null) return;
        String text = aiInputBridge.getAiInputText();
        ComposerChrome.SteerMode mode = ComposerChrome.resolveSteerMode(
                s.busy, aiTurnStopped, aiTurnRound, AI_MAX_TOOL_ROUNDS);
        if (!ComposerChrome.canSteer(mode, steerPhase, s.busy, aiTurnStopped,
                aiTurnRound, AI_MAX_TOOL_ROUNDS, text)) return;
        pendingSteer = text.trim();
        steerPhase = ComposerChrome.SteerPhase.Sending;
        aiInputBridge.clearAiInputText();
        s.updatedAt = System.currentTimeMillis();
        AIChatStore.save(getContext());
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        invalidate();
    }

    /** The turn ended before its next step boundary could read the draft: restore the text and
     *  say so honestly ("That turn has finished. Your message is still here."). */
    private void checkSteerRace() {
        if (steerPhase != ComposerChrome.SteerPhase.Sending || pendingSteer == null) return;
        AIChatStore.Session s = activeAiSession;
        if (s != null && s.busy) return;
        if (aiInputBridge != null) aiInputBridge.setAiInputText(pendingSteer);
        pendingSteer = null;
        steerPhase = ComposerChrome.SteerPhase.Idle;
        showPanelToast(t(ComposerChrome.TURN_ENDED_EN, ComposerChrome.TURN_ENDED_ZH));
        invalidate();
    }

    private void syncAiInput() {
        checkSteerRace();
        if (aiInputBridge == null) return;
        boolean show = isVisible && currentCategoryIndex == 0 && searchText.isEmpty()
                && aiInSession && activeAiSession != null
                && rightPanelAnim <= 0.05f && modalType == 0 && modalAnim <= 0.05f
                && aiPageAnim > 0.95f;
        // 输入框 placeholder 随回合状态切换（用户指定）：运行 = 在运行时引导它...；
        // 刚停止 = 向 AI 提问...；空闲 = 输入消息...。送/停按钮才是动作，提示只是占位符。
        AIChatStore.Session s = activeAiSession;
        boolean running = s != null && s.busy;
        String hint = ComposerChrome.hintCopy(running, aiStoppedHint && !running, isEnglish);
        if (show) aiInputBridge.showAiInput(new RectF(aiInputRect), hint, true);
        else aiInputBridge.showAiInput(null, "", false);
    }

    private void createNewAiSession() {
        AIChatStore.ensureLoaded(getContext());
        AIChatStore.Session s = AIChatStore.createSession(getContext());
        activeAiSession = s;
        aiSeenSessionId = null; aiSeenMsgCount = -1; aiMsgAnimStart = 0L;
        aiChatScrollY = 0f;
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        animateAiPage(true);
        invalidate();
    }

    private void openAiSession(AIChatStore.Session s) {
        if (s == null) return;
        activeAiSession = s;
        aiSeenSessionId = null; aiSeenMsgCount = -1; aiMsgAnimStart = 0L;
        aiChatScrollY = 0f;
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        animateAiPage(true);
        invalidate();
    }

    private void showAiSessionMenu(final AIChatStore.Session s, RectF anchor) {
        if (s == null || anchor == null) return;
        aiMenuSession = s;
        aiMenuAnchor.set(anchor);
        aiMenuTouching = false;
        ValueAnimator va = ValueAnimator.ofFloat(aiMenuAnim, 1f);
        va.setDuration(animDuration(180));
        va.setInterpolator(new DecelerateInterpolator());
        va.addUpdateListener(a -> { aiMenuAnim = (float) a.getAnimatedValue(); invalidate(); });
        va.start();
    }

    private void closeAiSessionMenu() {
        if (aiMenuSession == null && aiMenuAnim == 0f) return;
        aiMenuTouching = false;
        ValueAnimator va = ValueAnimator.ofFloat(aiMenuAnim, 0f);
        va.setDuration(animDuration(150));
        va.addUpdateListener(a -> { aiMenuAnim = (float) a.getAnimatedValue(); invalidate(); });
        va.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                aiMenuSession = null; aiMenuAnim = 0f; invalidate();
            }
        });
        va.start();
    }

    private void drawAiSessionMenu(Canvas canvas) {
        if (aiMenuSession == null) return;
        float itemH = 62f, pad = 10f;
        float w = 300f;
        int itemCount = 3;
        float h = itemCount * itemH + pad * 2f;
        float x = aiMenuAnchor.centerX() - w;
        float y = aiMenuAnchor.top - h - 12f;
        if (y < panelRect.top + 90f) y = aiMenuAnchor.bottom + 12f;
        if (x < sidebarRect.right + 20f) x = sidebarRect.right + 20f;
        if (x + w > panelRect.right - 20f) x = panelRect.right - 20f - w;
        aiMenuRect.set(x, y, x + w, y + h);

        canvas.save();
        float px = aiMenuAnchor.centerX(), py = aiMenuAnchor.centerY();
        float sc = 0.86f + 0.14f * aiMenuAnim;
        canvas.scale(sc, sc, px, py);
        int alpha = (int) (255f * aiMenuAnim);

        paint.setAlpha(alpha);
        paint.setColor(withAlpha(isLightTheme ? colorBgPanel : colorCardBg, 0xF2));
        if (isLightTheme && !isLiquidGlass) paint.setShadowLayer(20f, 0, 10f, Color.parseColor("#30000000"));
        canvas.drawRoundRect(aiMenuRect, 20f, 20f, paint); paint.clearShadowLayer();
        drawGlassHighlight(canvas, aiMenuRect, 20f);

        aiMenuItemRects.clear();
        String[] labels = { t("Rename chat", "重命名会话"), t("Export chat", "导出会话"), t("Delete chat", "删除会话") };
        int[] textColors = { colorTextMain, colorTextMain, Color.parseColor("#EF4444") };

        for (int i = 0; i < itemCount; i++) {
            float iy = y + pad + i * itemH;
            RectF row = new RectF(x + pad, iy, x + w - pad, iy + itemH);
            aiMenuItemRects.add(row);

            float cx = x + pad + 26f, cy = iy + itemH / 2f;
            iconPaint.setAlpha(alpha);
            KitToolGlyph.draw(canvas, iconPaint,
                    i == 0 ? "edit" : i == 1 ? "upload" : "delete", cx, cy, 22f, textColors[i]);

            textPaint.setColor(textColors[i]);
            textPaint.setAlpha(alpha);
            textPaint.setTextSize(22f);
            textPaint.setTypeface(Typeface.DEFAULT);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            canvas.drawText(labels[i], x + pad + 54f, cy - (fm.descent + fm.ascent) / 2f, textPaint);

            if (i < itemCount - 1) {
                paint.setAlpha(alpha);
                paint.setColor(colorStroke);
                canvas.drawLine(x + pad + 14f, iy + itemH, x + w - pad - 14f, iy + itemH, paint);
            }
        }
        canvas.restore();

        paint.setAlpha(255); textPaint.setAlpha(255); iconPaint.setAlpha(255);
    }

    private void handleAiMenuItem(int index) {
        AIChatStore.Session s = aiMenuSession;
        closeAiSessionMenu();
        if (s == null) return;
        if (index == 0) {
            showRenameAiSessionDialog(s);
        } else if (index == 1) {
            exportAiSession(s);
        } else if (index == 2) {
            openConfirmModal(t("Delete chat", "删除会话"),
                    t("Delete this chat? This cannot be undone.", "确定删除该会话吗？删除后无法恢复。"),
                    t("Delete", "删除"), true, () -> deleteAiSession(s));
        }
    }

    private void deleteAiSession(AIChatStore.Session s) {
        if (s == null) return;
        int removedIdx = AIChatStore.sessions.indexOf(s);
        AIChatStore.sessions.remove(s);
        if (activeAiSession == s) {
            activeAiSession = null;
            aiInSession = false;
            aiPageAnim = 0f;
            aiChatScrollY = 0f;
        }
        aiPressedRow = -1;
        aiListEnterStart = System.currentTimeMillis() - Math.max(0, removedIdx) * 45L;
        AIChatStore.save(getContext());
        showPanelToast(t("Chat deleted", "会话已删除"));
        invalidate();
    }

    private void exportAiSession(AIChatStore.Session s) {
        if (s == null) return;
        try {
            File base = getContext().getExternalFilesDir(null);
            if (base == null) {
                showPanelToast(t("Storage unavailable", "无法访问存储"));
                return;
            }
            File dir = new File(base, "EggyAuctionking/exports");
            if (!dir.exists() && !dir.mkdirs()) {
                Toast.makeText(getContext(), t("Export failed: cannot create folder", "导出失败：无法创建目录"), Toast.LENGTH_SHORT).show();
                return;
            }
            String title = s.title == null || s.title.trim().isEmpty() ? t("New Chat", "新对话") : s.title.trim();
            String safe = title.replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
            if (safe.length() > 40) safe = safe.substring(0, 40);
            String fileName = safe + "_" + s.id + ".md";
            File out = new File(dir, fileName);
            StringBuilder md = new StringBuilder();
            md.append("# ").append(title).append("\n\n");
            md.append(t("Exported at: ", "导出时间: ")).append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(new java.util.Date())).append("\n\n");
            for (AIChatStore.Msg m : s.messages) {
                if (m.isHidden()) continue;   // 系统注入上下文/被动事件不导出成「我」或「错误」
                String role = "user".equals(m.role) ? t("You", "我") : ("assistant".equals(m.role) ? "AI" : t("Error", "错误"));
                md.append("**").append(role).append("**: ").append(m.content == null ? "" : m.content.replace("\n", "  \n")).append("\n\n");
            }
            try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(out), StandardCharsets.UTF_8))) {
                bw.write(md.toString());
            }
            showPanelToast(t("Exported: ", "已导出: ") + out.getAbsolutePath());
        } catch (Throwable e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            showPanelToast(t("Export failed: ", "导出失败: ") + msg);
        }
    }

    private void showRenameAiSessionDialog(final AIChatStore.Session s) {
        openTextModal(t("Rename chat", "重命名该会话"), s.title == null ? "" : s.title, false, false, "", value -> {
            s.title = value;
            s.updatedAt = System.currentTimeMillis();
            AIChatStore.save(getContext());
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            invalidate();
        });
    }

    public void sendAiMessage() {
        aiTurnStopped = false;
        // 用户主动发起新消息才清全局熔断位（工具续轮 runAiTurn 只读不清）；
        // steerAiTurn（在途追加引导）不走这里，不会误清熔断。
        aiEmergencyStop = false;
        aiStoppedHint = false;
        steerPhase = ComposerChrome.SteerPhase.Idle;
        pendingSteer = null;
        aiTurnRound = 0;
        if (!isVisible || currentCategoryIndex != 0 || !aiInSession || activeAiSession == null || aiInputBridge == null) return;
        if (activeAiSession.busy) return;
        AIConfig.ensureLoaded(getContext());
        String text = aiInputBridge.getAiInputText();
        if (text == null) text = "";
        text = text.trim();
        if (text.isEmpty()) return;

        if (AIConfig.apiUrl.trim().isEmpty() || AIConfig.model.trim().isEmpty()) {
            activeAiSession.messages.add(new AIChatStore.Msg("error",
                    t("Please configure URL and model in Settings > AI Access first.",
                            "请先在 设置 > AI接入 配置接口 URL、密钥并选择模型")));
            AIChatStore.save(getContext());
            invalidate();
            return;
        }

        activeAiSession.messages.add(new AIChatStore.Msg("user", text));
        if (activeAiSession.title == null || activeAiSession.title.trim().isEmpty()) {
            activeAiSession.title = text.length() > 20 ? text.substring(0, 20) + "..." : text;
        }
        activeAiSession.updatedAt = System.currentTimeMillis();
        aiChatScrollY = 0f;
        aiInputBridge.clearAiInputText();
        AIChatStore.save(getContext());
        invalidate();
        runAiTurn(activeAiSession, 0);
    }

    // ===== 被动输入（情报卡事件等）=====
    /** 注册被动事件监听；setPassiveListener 内部已确保轮询线程启动。回调统一回主线程。 */
    private void registerAiPassiveListener() {
        AiTools.setPassiveListener(content -> handler.post(() -> onAiPassiveEvent(content)));
    }

    /** 被动事件到达（主线程）。忙 → 只入队，不起新轮、不打断、不写历史；闲 → 直接落一条 monitor 消息并起一轮。 */
    private void onAiPassiveEvent(String content) {
        if (content == null || content.trim().isEmpty()) return;
        if (activeAiSession == null) return;
        AIChatStore.Session session = activeAiSession;
        Context ctx = getContext();
        if (ctx == null) return;
        String body = content.trim();
        if (session.busy) {
            pendingPassive.add(body);
            return;
        }
        session.messages.add(new AIChatStore.Msg("monitor", body));
        session.updatedAt = System.currentTimeMillis();
        AIChatStore.save(ctx);
        invalidate();
        runAiTurn(session, 0);
    }

    /** 在 runAiTurn 开头、buildAiHistory 之前调用：把队列按到达顺序追加为 monitor 消息。
     *  此时 messages 末尾必然是最后一条 tool 结果，追加即「最后一个工具返回结果之后插入」。 */
    private void drainPendingPassive(AIChatStore.Session session, Context ctx) {
        if (pendingPassive.isEmpty()) return;
        for (String c : pendingPassive) {
            session.messages.add(new AIChatStore.Msg("monitor", c));
        }
        pendingPassive.clear();
        session.updatedAt = System.currentTimeMillis();
        AIChatStore.save(ctx);
    }

    /** 截图 user 消息的文本内容（同时作为多模态数组的 text 段）。 */
    private static final String SHOT_PROMPT = "当前屏快照（附图），据图判断要点哪里，再用 touch 执行。";
    /** 写回 toolResult 时替换 base64 的短标记。 */
    private static final String IMG_PLACEHOLDER = "<image attached>";
    /**
     * NVIDIA NIM 免费端点（integrate.api.nvidia.com）对 base64 图片有硬阈值：
     * 官方 API 参考写明「图片超过 180KB / 200KB 必须改用 NVCF asset 上传」，
     * payload 超限的带图请求会被网关静默挂起（不发首包）或 400，
     * 表现正是「screenshot 已返回、随后一直思考到超时」。
     * 2400x1176 整屏 JPEG(q80) 实测约 250KB，稳稳越线；q60 约 165KB 可过。
     * 保守取 170KB，留足余量。
     */
    private static final int VISION_MAX_IMAGE_BYTES = 170 * 1024;

    /**
     * 把截图压到 VISION_MAX_IMAGE_BYTES 以内再发给模型。
     * 只降 JPEG 质量、绝不改宽高 —— 图上坐标必须继续等于屏幕物理像素，
     * 否则 AI 据图给出的 touch 坐标会整体偏。返回 NO_WRAP 的 base64。
     */
    private static String fitVisionJpeg(String b64) {
        try {
            byte[] raw = android.util.Base64.decode(b64, android.util.Base64.NO_WRAP);
            if (raw.length <= VISION_MAX_IMAGE_BYTES) return b64;
            android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.length);
            if (bmp == null) return b64;
            byte[] best = null;
            for (int q : new int[]{70, 60, 50, 40, 30, 20}) {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, q, bos);
                byte[] out = bos.toByteArray();
                if (best == null || out.length < best.length) best = out;
                if (out.length <= VISION_MAX_IMAGE_BYTES) break;
            }
            bmp.recycle();
            return best == null ? b64
                    : android.util.Base64.encodeToString(best, android.util.Base64.NO_WRAP);
        } catch (Throwable ignored) {
            return b64;
        }
    }

    /**
     * 截图结果里的图片载体：预览桥把工具结果包在 "result" 里，正式包 AiNativeTools
     * 直接返回裸工具结果（含 image_base64）。两种都认，取不到返回 null。
     * 之前只认 "result"，正式包 base64 既不剥离也不插图，AI 永远看不到画面。
     */
    private static JSONObject screenshotPayload(String res) {
        if (res == null || res.isEmpty()) return null;
        try {
            JSONObject root = new JSONObject(res);
            JSONObject r = root.optJSONObject("result");
            if (r != null && r.has("image_base64")) return r;
            if (root.has("image_base64")) return root;
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * 从 screenshot 工具结果里剥掉 image_base64，返回可安全落盘/回灌的文本 JSON。
     * 解析失败或没有图片时返回 null（调用方保持 finalResult 原样，绝不让工具写回失败）。
     */
    private static String stripScreenshotImage(String res) {
        if (res == null || res.isEmpty()) return null;
        try {
            JSONObject root = new JSONObject(res);
            // 必须拿 root 里的对象引用：screenshotPayload 内部会重新解析一份，
            // 改它不会写回 root，剥离就失效（base64 仍会落盘并回灌给模型）
            JSONObject r = root.optJSONObject("result");
            if (r == null || !r.has("image_base64")) r = root;
            String b64 = r.optString("image_base64", "");
            if (b64 == null || b64.isEmpty()) return null;
            r.put("image_base64", IMG_PLACEHOLDER);
            r.put("image_bytes", b64.length());
            return root.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 取截图 base64，构造一条 role=user 的 transientMedia 消息追加到会话末尾。
     * result.ok=false（无帧）或解析异常时只跳过插图，不报错、不影响工具结果写回。
     */
    private void attachScreenshotImageMsg(AIChatStore.Session session, String res) {
        if (session == null || res == null || res.isEmpty()) return;
        String b64 = null;
        String mime = "image/jpeg";
        try {
            JSONObject r = screenshotPayload(res);
            if (r != null) {
                String s = r.optString("image_base64", "");
                if (s != null && !s.isEmpty()) {
                    b64 = s;
                    String m = r.optString("mime", "");
                    if (m != null && !m.isEmpty()) mime = m;
                }
            }
        } catch (Throwable ignored) {
            return;
        }
        if (b64 == null) return;
        // 先看图网关的体积阈值：整屏原帧超限就降质到阈值内，宽高不变。
        // toolResult 里的 image_bytes 仍记原始截图大小（UI 展示），实际发出的以此为准。
        b64 = fitVisionJpeg(b64);
        try {
            JSONArray media = new JSONArray();
            media.put(new JSONObject().put("type", "text").put("text", SHOT_PROMPT));
            // NVIDIA NIM / OpenAI 兼容官方示例的 image_url 只有 url 一个字段；
            // 之前自作主张补的 detail:"high" 是 OpenAI 专有扩展，NIM 的 schema
            // 不认，带图请求会被 400 或静默挂起，表现为「发完截图一直思考到超时」。
            media.put(new JSONObject().put("type", "image_url")
                    .put("image_url", new JSONObject()
                            .put("url", "data:" + mime + ";base64," + b64)));
            AIChatStore.Msg img = new AIChatStore.Msg("user", SHOT_PROMPT);
            img.injected = true;   // 系统自动注入的截图上下文，不是用户发言，渲染层跳过
            img.transientMedia = media;
            session.messages.add(img);
        } catch (Throwable ignored) {
            // 构造失败只跳过插图
        }
    }

    private List<AIConfig.ChatMessage> buildAiHistory(AIChatStore.Session session) {
        List<AIConfig.ChatMessage> history = new ArrayList<>();
        history.add(new AIConfig.ChatMessage("system", AiPrompt.systemPrompt()));
        // 图片上下文只保留最近一张。进程内每张 injected 截图消息都带 transientMedia
        // （不落盘、重启才退化），若全量发，每轮请求都会把所有历史截图重发给模型：
        // 2400x1176 的 JPEG base64 约 0.31MB/张，多轮后请求体数 MB，视觉推理首字节
        // 延迟剧增；叠加 stream 长连接，就表现为「一直正在思考，最后超时自己关闭」。
        // tool 结果里的 <image attached> 短标记仍完整保留，tool_calls 配对不受影响。
        int lastImageIdx = -1;
        for (int i = 0; i < session.messages.size(); i++) {
            AIChatStore.Msg x = session.messages.get(i);
            if (x.injected && x.transientMedia != null) lastImageIdx = i;
        }
        for (int i = 0; i < session.messages.size(); i++) {
            AIChatStore.Msg m = session.messages.get(i);
            if ("user".equals(m.role)) {
                // 落盘回放的截图注入消息没有 transientMedia（图片不落盘），
                // 只剩「当前屏快照（附图）」这句无图提示；更早的截图上下文同理，
                // 一律不再当事实注入给模型，也不重复占请求体。
                if (m.injected && (m.transientMedia == null || i != lastImageIdx)) continue;
                AIConfig.ChatMessage um = new AIConfig.ChatMessage("user", m.content);
                // 截图等图片上下文：transientMedia 非 null 时作为 content 原样（数组）发给模型
                if (m.transientMedia != null) um.contentObj = m.transientMedia;
                history.add(um);
            } else if ("assistant".equals(m.role)) {
                if (m.toolCallsJson != null && !m.toolCallsJson.trim().isEmpty()) {
                    history.add(new AIConfig.ChatMessage("assistant", m.content, null, null, m.toolCallsJson));
                } else if (!m.isHidden()) {
                    history.add(new AIConfig.ChatMessage("assistant", m.content));
                }
            } else if ("tool".equals(m.role) && m.toolCallId != null) {
                String res = m.toolResult;
                if (res == null || res.isEmpty()) res = "{\"ok\":false,\"error\":\"" + (m.toolStatus == null ? "pending" : m.toolStatus) + "\"}";
                history.add(new AIConfig.ChatMessage("tool", res, m.toolCallId, m.toolName, null));
            } else if ("monitor".equals(m.role)) {
                history.add(new AIConfig.ChatMessage("user", m.content));
            }
        }
        return history;
    }

    /** 灵动岛「第 N 步」：跨轮累计已完成（done/error/stopped）的 tool 消息数 + 1，与步骤列表同源。异常或空返回 1。 */
    private static int aiStepNo(AIChatStore.Session session) {
        try {
            if (session == null || session.messages == null) return 1;
            int done = 0;
            for (AIChatStore.Msg m : session.messages) {
                if (m == null || !m.isTool()) continue;
                String st = m.toolStatus;
                if ("done".equals(st) || "error".equals(st) || "stopped".equals(st)) done++;
            }
            return done + 1;
        } catch (Throwable ignored) {
            return 1;
        }
    }

    /** 灵动岛状态推送的统一出口：appName 本轮统一传 ""（现工程无稳定前台包名来源，岛侧省略该段）。 */
    private static void aiIsland(AIChatStore.Session session, String phrase, String state) {
        DynamicIslandView.setAiStatus(phrase, "", aiStepNo(session),
                aiTurnStartAt > 0L ? aiTurnStartAt : System.currentTimeMillis(), state);
    }

    private void runAiTurn(final AIChatStore.Session session, final int round) {
        // 全局熔断（X1/K1）：拦住在途续轮（handler.post FIFO 已排队的 round+1）与空闲被动事件起轮。
        // 只读不清位——清位只发生在用户主动发送（sendAiMessage）。放在一切副作用之前，
        // 不动其后 busy=true / aiTurnRound / aiTurnStartAt / drainPendingPassive / buildAiHistory / early-return 顺序。
        if (aiEmergencyStop) {
            if (session != null) session.busy = false;
            invalidate();
            return;
        }
        final Context ctx = getContext();
        if (ctx == null || session == null) return;
        if (aiTurnStopped) {
            aiTurnStopped = false;
            session.busy = false;
            invalidate();
            return;
        }
        if (round > AI_MAX_TOOL_ROUNDS) {
            session.busy = false;
            session.messages.add(new AIChatStore.Msg("error", t("Too many tool call rounds, stopped.", "工具调用轮次过多，已停止。")));
            AIChatStore.save(ctx);
            invalidate();
            return;
        }
        session.busy = true;
        aiTurnRound = round;
        // 灵动岛：整轮用时起点只在 round==0 打一次；后续轮次复用同一基准。
        if (round == 0) aiTurnStartAt = System.currentTimeMillis();
        // 被动输入（情报卡事件等）：所有 early-return 之后、buildAiHistory 之前一次性 drain。
        // runAiTurn(session, round+1) 经同一 Handler FIFO 排在全部 toolResult 写入之后，
        // 此处 messages 末尾必是最后一条 tool 结果，追加即「最后一个工具返回结果之后插入」。
        drainPendingPassive(session, ctx);
        // "运行时引导它": the message goes right AFTER the last tool call that returned a
        // successful result. The tool thread has finished by this boundary, so its result is
        // in the list and the steer is read by THIS request (the agent receives it in time),
        // without stopping the turn or starting a new one.
        if (round > 0 && pendingSteer != null) {
            List<AIChatStore.Msg> msgs = session.messages;
            boolean[] toolRole = new boolean[msgs.size()];
            boolean[] success = new boolean[msgs.size()];
            for (int i = 0; i < msgs.size(); i++) {
                AIChatStore.Msg m = msgs.get(i);
                toolRole[i] = m.isTool();
                success[i] = m.isTool() && "done".equals(m.toolStatus)
                        && m.toolResult != null && !m.toolResult.trim().isEmpty()
                        && !AiTools.isErrorResult(m.toolResult);
            }
            int at = ComposerChrome.steerInsertIndex(toolRole, success);
            if (at >= 0) {
                msgs.add(at, new AIChatStore.Msg("user", pendingSteer));
                pendingSteer = null;
                steerPhase = ComposerChrome.SteerPhase.Added;
                showPanelToast(t(ComposerChrome.ADDED_EN, ComposerChrome.ADDED_ZH));
                handler.postDelayed(() -> {
                    if (steerPhase == ComposerChrome.SteerPhase.Added) steerPhase = ComposerChrome.SteerPhase.Idle;
                    invalidate();
                }, Appearance.MotionTokens.QUICK);
            }
            // No successful tool result yet: keep the draft in Sending and wait for the
            // next step boundary; checkSteerRace restores it if the turn ends first.
        }
        invalidate();
        List<AIConfig.ChatMessage> history = buildAiHistory(session);
        final AIChatStore.Msg[] streamDraft = new AIChatStore.Msg[1];
        AIConfig.sendToolChat(ctx, history, AiTools.toolsJson(), new AIConfig.ToolCallback() {
            @Override public void onDelta(final String content, final String reasoning) {
                String text = content == null ? "" : content;
                String thought = reasoning == null ? "" : reasoning;
                // 推理型模型看完截图后往往先只吐 reasoning_content、正文一直是空的。
                // 以前这里 text 为空就直接 return，思维链增量整段丢掉：界面只剩一枚
                // 转着的灯泡，看着像卡死，直到读超时才自己关掉。Msg.reasoning 本来
                // 就落盘、展开思考卡时要用，这里把它按累计增量接上；空正文草稿不会
                // 被排版画出（layoutMsg 对空 body 直接 continue），不改变任何视觉。
                if (text.isEmpty() && thought.isEmpty()) return;
                AIChatStore.Msg draft = streamDraft[0];
                if (draft == null) {
                    draft = new AIChatStore.Msg("assistant", text);
                    draft.streaming = true;
                    streamDraft[0] = draft;
                    session.messages.add(draft);
                } else {
                    draft.content = text;
                }
                if (!thought.isEmpty()) draft.reasoning = thought;
                session.updatedAt = System.currentTimeMillis();
                invalidate();
            }

            @Override public void onAssistant(final String content, final JSONArray toolCalls, final String reasoning) {
                AIChatStore.Msg draft = streamDraft[0];
                streamDraft[0] = null;
                if (draft != null) draft.streaming = false;
                if (reasoning != null && !reasoning.trim().isEmpty()) {
                    AIChatStore.Msg thought = new AIChatStore.Msg("thinking", reasoning.trim());
                    thought.toolUpdatedAt = System.currentTimeMillis();   // 思考步收尾动画的起点
                    int idx = draft == null ? -1 : session.messages.indexOf(draft);
                    if (idx >= 0) session.messages.add(idx, thought);
                    else session.messages.add(thought);
                }
                if (toolCalls == null || toolCalls.length() == 0) {
                    session.busy = false;
                    String finalText = content == null ? "" : content.trim();
                    if (!finalText.isEmpty()) {
                        if (draft != null) draft.content = finalText;
                        else session.messages.add(new AIChatStore.Msg("assistant", finalText));
                    } else if (draft != null) {
                        session.messages.remove(draft);
                    }
                    session.updatedAt = System.currentTimeMillis();
                    AIChatStore.save(ctx);
                    invalidate();
                    // 被动输入优先：队列非空则立即起下一轮（drain 在 runAiTurn 开头完成），
                    // 不先输出「已完成」再等下一轮；aiPendMonitor 语义保留，下一轮再消费。
                    if (!pendingPassive.isEmpty()) {
                        runAiTurn(session, 0);
                        return;
                    }
                    if (aiPendMonitor) {
                        aiPendMonitor = false;
                        runAiTurn(session, 0);
                        return;
                    }
                    // 灵动岛埋点③：确认无被动输入/挂起 monitor 续轮后才闪「完成」，避免与下一轮 running 抖动；
                    // 随后清态（岛侧 done 走淡出），不动 FIFO 与队列。
                    aiIsland(session, t("Done", "已完成"), "done");
                    DynamicIslandView.clearAiStatus();
                    return;
                }
                AIChatStore.Msg assistant = draft != null ? draft : new AIChatStore.Msg("assistant", "");
                assistant.content = content == null ? "" : content.trim();
                assistant.toolCallsJson = toolCalls.toString();
                assistant.toolUpdatedAt = System.currentTimeMillis();
                if (draft == null) session.messages.add(assistant);
                final List<AIChatStore.Msg> pending = new ArrayList<>();
                for (int i = 0; i < toolCalls.length(); i++) {
                    JSONObject tc = toolCalls.optJSONObject(i);
                    if (tc == null) continue;
                    JSONObject fn = tc.optJSONObject("function");
                    String tcId = tc.optString("id", "call_" + System.currentTimeMillis() + "_" + i);
                    String name = fn == null ? "" : fn.optString("name", "");
                    String args = fn == null ? "{}" : fn.optString("arguments", "{}");
                    AIChatStore.Msg tm = new AIChatStore.Msg("tool", "");
                    tm.toolCallId = tcId;
                    tm.toolName = name;
                    tm.toolArgs = args;
                    tm.toolStatus = "queued";
                    tm.toolUpdatedAt = System.currentTimeMillis();
                    session.messages.add(tm);
                    pending.add(tm);
                    NotificationView.showTool(AiPrompt.toolTitle(name), AiTools.actionPhrase(name, args));
                }
                session.updatedAt = System.currentTimeMillis();
                AIChatStore.save(ctx);
                invalidate();
                if (pending.isEmpty()) {
                    runAiTurn(session, round + 1);
                    return;
                }
                Thread t = new Thread(() -> {
                    for (final AIChatStore.Msg tm : pending) {
                        if (aiTurnStopped) break;
                        handler.post(() -> {
                            long startAt = System.currentTimeMillis();
                            tm.toolStatus = "running";
                            tm.toolStartedAt = startAt;
                            tm.toolUpdatedAt = startAt;
                            invalidate();
                            // 灵动岛埋点①：工具真正开跑（串行），phrase 取动作语义短句，与通知同源但不改 NotificationView。
                            aiIsland(session, AiTools.actionPhrase(tm.toolName, tm.toolArgs), "running");
                        });
                        String result = AiTools.execute(tm.toolName, tm.toolArgs, name -> handler.post(() -> {
                            tm.toolStatus = "waiting";
                            tm.toolUpdatedAt = System.currentTimeMillis();
                            NotificationView.showTool(t("Tool paused", "工具已挂起"),
                                    t("Close the floating UI to continue", "关闭悬浮窗后继续执行"));
                            invalidate();
                            // 灵动岛埋点②：挂起态。phrase 沿用同一动作语义，仅切 state，关窗后由结果写回自然覆盖。
                            aiIsland(session, AiTools.actionPhrase(tm.toolName, tm.toolArgs), "waiting");
                        }));
                        final String finalResult = result == null ? "" : result;
                        final boolean err = AiTools.isErrorResult(finalResult);
                        handler.post(() -> {
                            long doneAt = System.currentTimeMillis();
                            tm.toolResult = finalResult;
                            tm.toolStatus = err ? "error" : "done";
                            tm.toolUpdatedAt = doneAt;
                            long started = tm.toolStartedAt > 0L ? tm.toolStartedAt : doneAt;
                            tm.toolStartedAt = started;
                            tm.toolDurationMs = Math.max(0L, doneAt - started);
                            if ("start_monitor".equals(tm.toolName) && !err) {
                                try {
                                    JSONObject r = new JSONObject(finalResult);
                                    String taskId = r.optString("task_id", "");
                                    if (!taskId.isEmpty()) aiMonitorOwners.put(taskId, session.id);
                                } catch (Throwable ignored) {}
                            }
                            // screenshot：base64 绝不进 toolResult（save→SharedPreferences 会 ANR/token 爆炸），
                            // 剥离成短标记；图片另挂一条 user 消息的 transientMedia，紧跟本条 tool 结果。
                            if ("screenshot".equals(tm.toolName)) {
                                String stripped = stripScreenshotImage(finalResult);
                                if (stripped != null) tm.toolResult = stripped;
                                attachScreenshotImageMsg(session, finalResult);
                            }
                            session.updatedAt = System.currentTimeMillis();
                            AIChatStore.save(ctx);
                            invalidate();
                        });
                    }
                    handler.post(() -> runAiTurn(session, round + 1));
                }, "EggyAuctionking-AI-Tools");
                t.setDaemon(true);
                t.start();
            }

            @Override public void onError(final String message) {
                AIChatStore.Msg draft = streamDraft[0];
                streamDraft[0] = null;
                if (draft != null) {
                    draft.streaming = false;
                    if (draft.content == null || draft.content.trim().isEmpty()) session.messages.remove(draft);
                }
                session.busy = false;
                session.messages.add(new AIChatStore.Msg("error", message == null ? "请求失败" : message));
                session.updatedAt = System.currentTimeMillis();
                AIChatStore.save(ctx);
                invalidate();
                // 灵动岛埋点④：请求错误同样走停止态并清状态。
                aiIsland(session, t("Request failed", "请求失败"), "stopped");
                DynamicIslandView.clearAiStatus();
            }
        });
    }

    private void onAiMonitorDone(String taskId, String result) {
        Context ctx = getContext();
        if (ctx == null) return;
        String sid = aiMonitorOwners.remove(taskId);
        AIChatStore.Session session = AIChatStore.findById(sid);
        if (session == null) return;
        AIChatStore.Msg notice = new AIChatStore.Msg("monitor", "[后台任务 " + taskId + " 已完成]\n" + (result == null ? "" : result));
        session.messages.add(notice);
        session.updatedAt = System.currentTimeMillis();
        NotificationView.showTool(t("Background task finished", "后台任务完成"), AiTools.summarize(result, 60));
        AIChatStore.save(ctx);
        invalidate();
        if (!session.busy) runAiTurn(session, 0);
        else aiPendMonitor = true;
    }

    private void openPermissionDialog() {
        final Context ctx = getContext();
        if (ctx == null) return;
        List<String> items = new ArrayList<>();
        items.add((AiPermissions.hasOverlay(ctx) ? "✓ " : "○ ") + t("Overlay permission", "悬浮窗权限"));
        items.add((AiPermissions.hasAccessibility(ctx) ? "✓ " : "○ ") + t("Accessibility service", "无障碍服务"));
        items.add((AiPermissions.hasScreenCapture(ctx) ? "✓ " : "○ ") + t("Screen recording", "屏幕录制权限"));
        openListModal(t("AI permissions", "AI 权限"), items, null, item -> {
            if (item == null) return;
            if (item.contains(t("Overlay permission", "悬浮窗权限"))) AiPermissions.openOverlaySettings(ctx);
            else if (item.contains(t("Accessibility service", "无障碍服务"))) AiPermissions.openAccessibilitySettings(ctx);
            else if (item.contains(t("Screen recording", "屏幕录制权限"))) {
                if (ctx instanceof android.app.Activity) {
                    boolean ok = AiPermissions.requestScreenCapture((android.app.Activity) ctx, 9001);
                    if (!ok) showPanelToast(t("Screen capture unavailable", "无法发起屏幕录制授权"));
                } else showPanelToast(t("Screen capture unavailable", "无法发起屏幕录制授权"));
            }
        });
    }

    private void drawRightPanel(Canvas canvas, float mainCornerRadius, float listTop, float listBottom) {
        float availableW = panelRect.right - sidebarRect.right - 35f;
        float pW = availableW * 0.6f; 
        float rpLeft = panelRect.right - 30f - pW * rightPanelAnim; 
        rightPanelRect.set(rpLeft, listTop, rpLeft + pW, listBottom);
        
        paint.setColor(withAlpha(colorCardBg, isLightTheme ? 0xF2 : 0xE6));
        canvas.drawRoundRect(rightPanelRect, appCardRadius(), appCardRadius(), paint);
        drawGlassHighlight(canvas, rightPanelRect, appCardRadius());
        
        iconPaint.setColor(colorStroke); 
        canvas.drawLine(rightPanelRect.left, rightPanelRect.top, rightPanelRect.left, rightPanelRect.bottom, iconPaint);

        if (activePanelModule != null) {
            float x = rightPanelRect.left + 30f; float y = rightPanelRect.top + 60f;
            textPaint.setColor(colorTextMain); textPaint.setTextSize(40f); textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            canvas.drawText(t(activePanelModule.nameEn, activePanelModule.nameZh), x, y, textPaint);
            
            textPaint.setColor(colorAccent); textPaint.setTextSize(20f); textPaint.setTypeface(Typeface.DEFAULT);
            canvas.drawText(t("Configuration", "模块参数配置"), x, y + 30f, textPaint);

            canvas.save();
            canvas.clipRect(rightPanelRect.left, y + 40f, rightPanelRect.right, rightPanelRect.bottom - 20f);
            canvas.translate(0, rightPanelScrollY);
            drawModuleSettings(canvas, activePanelModule, rightPanelRect.left - 10f, y + 40f, pW, true);
            canvas.restore();
        }
    }

    private void drawModuleSettings(Canvas canvas, Module m, float x, float y, float w, boolean inSidePanel) {
        float curY = y + 10f;
        float contentX = inSidePanel ? x + 40f : x + 35f;
        float contentW = inSidePanel ? w - 80f : w - 70f;
        
        for (Setting s : m.settings) {
            if (s instanceof Slider || s instanceof ColorPicker) {
                float sliderY = curY + 20f; float sEndX = contentX + contentW;
                
                s.hitbox.set(contentX - 40f, sliderY - 30f + (inSidePanel ? rightPanelScrollY : scrollY), sEndX + 40f, sliderY + 50f + (inSidePanel ? rightPanelScrollY : scrollY));

                textPaint.setColor(colorTextSub); textPaint.setTextSize(22f); 
                canvas.drawText(t(s.nameEn, s.nameZh), contentX, sliderY, textPaint);

                float trackTop = sliderY + 8f; float trackBottom = sliderY + 26f; 
                float valBoxWidth = 70f; float trackEndX = sEndX - valBoxWidth - 15f;
                Paint.FontMetrics fm = textPaint.getFontMetrics();
                float valTextY = sliderY + 18f - (fm.descent + fm.ascent)/2f;

                if (s instanceof ColorPicker) {
                    ColorPicker cp = (ColorPicker) s;
                    paint.setColor(inputBgColor());
                    canvas.drawRoundRect(new RectF(sEndX - valBoxWidth, sliderY, sEndX, sliderY + 36f), 8f, 8f, paint);
                    String valStr = String.valueOf((int)cp.hue);
                    textPaint.setColor(colorTextMain); textPaint.setTypeface(Typeface.DEFAULT_BOLD);
                    canvas.drawText(valStr, sEndX - valBoxWidth/2f - textPaint.measureText(valStr)/2f, valTextY, textPaint);

                    LinearGradient lg = new LinearGradient(contentX, trackTop, trackEndX, trackTop, new int[]{Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED}, null, Shader.TileMode.CLAMP);
                    paint.setShader(lg); paint.setStrokeWidth(16f); paint.setStrokeCap(Paint.Cap.ROUND);
                    canvas.drawLine(contentX+8f, trackTop+8f, trackEndX-8f, trackTop+8f, paint); paint.setShader(null);
                    
                    float pX = contentX + ((trackEndX - contentX) * (cp.hue / 360f));
                    paint.setColor(Color.WHITE); paint.setShadowLayer(4f, 0, 2f, Color.parseColor("#80000000"));
                    canvas.drawRoundRect(new RectF(pX - 4f, trackTop - 3f, pX + 4f, trackBottom + 3f), 4f, 4f, paint); paint.clearShadowLayer();
                } else {
                    Slider sl = (Slider) s;
                    paint.setColor(inputBgColor());
                    canvas.drawRoundRect(new RectF(sEndX - valBoxWidth, sliderY, sEndX, sliderY + 36f), 8f, 8f, paint);
                    String valStr = String.valueOf(sl.val);
                    textPaint.setColor(colorTextMain); textPaint.setTypeface(Typeface.DEFAULT_BOLD);
                    canvas.drawText(valStr, sEndX - valBoxWidth/2f - textPaint.measureText(valStr)/2f, valTextY, textPaint);

                    paint.setColor(colorControlBg);
                    canvas.drawRoundRect(new RectF(contentX, trackTop, trackEndX, trackBottom), 6f, 6f, paint);
                    
                    float pX = contentX + ((trackEndX - contentX) * (sl.val / (float)sl.max));
                    if (pX > contentX) {
                        paint.setColor(colorAccent); 
                        canvas.drawRoundRect(new RectF(contentX, trackTop, pX, trackBottom), 6f, 6f, paint);
                    }
                    paint.setColor(isLightTheme ? Color.WHITE : Color.parseColor("#E8EAF0"));
                    paint.setShadowLayer(4f, 0, 0, Color.parseColor("#60000000"));
                    canvas.drawRoundRect(new RectF(pX - 4f, trackTop - 3f, pX + 4f, trackBottom + 3f), 4f, 4f, paint);
                    paint.clearShadowLayer();
                }
                curY += 55f; 
            } else if (s instanceof Mode) {
                Mode md = (Mode) s;
                float mY = curY + 20f;
                textPaint.setColor(colorTextSub); textPaint.setTextSize(22f); textPaint.setTypeface(Typeface.DEFAULT);
                canvas.drawText(t(md.nameEn, md.nameZh), contentX, mY, textPaint);

                int cols = inSidePanel ? 2 : 3;
                float btnW = (contentW - (cols - 1) * 15f) / cols;
                float bX = contentX; float btnY = mY + 15f;

                for (int i = 0; i < md.modesEn.length; i++) {
                    int row = i / cols; int col = i % cols;
                    float rX = bX + col * (btnW + 15f);
                    float rY = btnY + row * 55f;
                    
                    md.modeRects[i].set(rX, rY + (inSidePanel ? rightPanelScrollY : scrollY), rX + btnW, rY + 45f + (inSidePanel ? rightPanelScrollY : scrollY));
                    
                    int bgBtnColor = colorControlBg;
                    paint.setColor(i == md.current ? colorAccent : bgBtnColor); 
                    canvas.drawRoundRect(new RectF(rX, rY, rX + btnW, rY + 45f), 12f, 12f, paint); paint.clearShadowLayer();
                    
                    textPaint.setColor(i == md.current ? Color.WHITE : colorTextSub); 
                    textPaint.setTextAlign(Paint.Align.CENTER); 
                    Paint.FontMetrics fm = textPaint.getFontMetrics();
                    canvas.drawText(t(md.modesEn[i], md.modesZh[i]), rX + btnW / 2f, rY + 22.5f - (fm.descent+fm.ascent)/2f, textPaint); textPaint.setTextAlign(Paint.Align.LEFT);
                }
                int rows = (md.modesEn.length - 1) / cols + 1;
                curY += 35f + rows * 55f;
            } else if (s instanceof TextField) {
                TextField tf = (TextField) s;
                float off = inSidePanel ? rightPanelScrollY : scrollY;
                float fY = curY + 22f;
                s.hitbox.set(contentX - 20f, curY + 4f + off, contentX + contentW + 20f, curY + 90f + off);
                textPaint.setColor(colorTextSub); textPaint.setTextSize(22f); textPaint.setTypeface(Typeface.DEFAULT);
                canvas.drawText(t(tf.nameEn, tf.nameZh), contentX, fY, textPaint);

                float boxL = contentX, boxR = contentX + contentW, boxT = fY + 14f, boxB = boxT + 44f;
                paint.setColor(inputBgColor());
                canvas.drawRoundRect(new RectF(boxL, boxT, boxR, boxB), 10f, 10f, paint);
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.3f); paint.setColor(colorStroke);
                canvas.drawRoundRect(new RectF(boxL, boxT, boxR, boxB), 10f, 10f, paint); paint.setStyle(Paint.Style.FILL);
                String shown = tf.value == null ? "" : tf.value;
                if (tf.masked) {
                    StringBuilder sb = new StringBuilder();
                    for (int k = 0; k < shown.length(); k++) sb.append('*');
                    shown = sb.toString();
                }
                boolean empty = shown.isEmpty();
                if (empty) shown = t(tf.hintEn, tf.hintZh);
                textPaint.setColor(empty ? colorTextSub : colorTextMain);
                textPaint.setTextSize(20f); textPaint.setTypeface(Typeface.DEFAULT);
                canvas.drawText(ellipsizeText(shown, textPaint, boxR - boxL - 28f), boxL + 14f, boxT + 29f, textPaint);
                curY += 90f;
            } else if (s instanceof ModelSelector) {
                ModelSelector ms = (ModelSelector) s;
                float off = inSidePanel ? rightPanelScrollY : scrollY;
                float mLabelY = curY + 23f;
                textPaint.setColor(colorTextSub); textPaint.setTextSize(22f); textPaint.setTypeface(Typeface.DEFAULT);
                canvas.drawText(t(ms.nameEn, ms.nameZh), contentX, mLabelY, textPaint);

                float refreshW = 116f;
                ms.refreshRect.set(contentX + contentW - refreshW, curY + 2f + off, contentX + contentW, curY + 36f + off);
                if (AIConfig.loadingModels) {
                    float cx = ms.refreshRect.centerX(), cy = ms.refreshRect.centerY(), r = 9f;
                    float start = (System.currentTimeMillis() % 1000L) * 360f / 1000f;
                    spinnerPaint.setColor(colorAccent);
                    canvas.drawArc(new RectF(cx - r, cy - r, cx + r, cy + r), start, 270f, false, spinnerPaint);
                    paint.setColor(colorAccent); canvas.drawCircle(cx, cy, 2.5f, paint);
                    postInvalidateOnAnimation();
                } else {
                    String refreshText = t("Refresh Models", "刷新模型");
                    textPaint.setColor(colorAccent); textPaint.setTextSize(20f); textPaint.setTypeface(Typeface.DEFAULT);
                    canvas.drawText(refreshText, ms.refreshRect.right - textPaint.measureText(refreshText), mLabelY, textPaint);
                }

                float boxT = curY + 44f, boxB = boxT + 48f;
                ms.hitbox.set(contentX - 20f, curY + 4f + off, contentX + contentW + 20f, boxB + 8f + off);
                paint.setColor(inputBgColor());
                canvas.drawRoundRect(new RectF(contentX, boxT, contentX + contentW, boxB), 10f, 10f, paint);
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.3f); paint.setColor(colorStroke);
                canvas.drawRoundRect(new RectF(contentX, boxT, contentX + contentW, boxB), 10f, 10f, paint); paint.setStyle(Paint.Style.FILL);
                boolean selected = AIConfig.model != null && !AIConfig.model.trim().isEmpty();
                String modelText = selected ? AIConfig.model : t("Tap to choose a model", "点击选择模型");
                textPaint.setColor(selected ? colorTextMain : colorTextSub);
                textPaint.setTextSize(20f); textPaint.setTypeface(Typeface.DEFAULT);
                canvas.drawText(ellipsizeText(modelText, textPaint, contentW - 28f), contentX + 14f, boxT + 31f, textPaint);
                curY += 110f;
            }
        }
    }

    private String ellipsizeText(String text, Paint p, float maxWidth) {
        if (text == null) return "";
        if (p.measureText(text) <= maxWidth) return text;
        String ellipsis = "...";
        float ew = p.measureText(ellipsis);
        float w = 0f; int count = 0;
        while (count < text.length()) {
            float cw = p.measureText(text, count, count + 1);
            if (w + cw + ew > maxWidth) break;
            w += cw; count++;
        }
        return text.substring(0, count) + ellipsis;
    }

    private void openTextDialog(TextField field) {
        openTextModal(t(field.nameEn, field.nameZh), field.value == null ? "" : field.value,
                field.masked, field.numeric, t(field.hintEn, field.hintZh), value -> {
                    if (field.numeric) {
                        int n = 0;
                        try { n = Integer.parseInt(value.isEmpty() ? "0" : value); } catch (Throwable ignored) {}
                        n = Math.max(0, Math.min(100000, n));
                        field.value = String.valueOf(n);
                        AIConfig.setRpm(n);
                    } else {
                        if ("Key".equals(field.nameEn)) {
                            field.value = value;
                            AIConfig.setApiKey(value);
                        } else {
                            AIConfig.setApiUrl(value);
                            field.value = AIConfig.apiUrl + (AIConfig.apiAutoV1Disabled ? "#" : "");
                        }
                    }
                    if (onModuleToggled != null) onModuleToggled.run();
                    invalidate();
                });
    }

    private void showModelPicker() {
        if (AIConfig.models.isEmpty()) {
            showPanelToast(t("No models returned", "接口没有返回可用模型"));
            return;
        }
        openListModal(t("Select Model", "选择模型"), AIConfig.models, AIConfig.model, item -> {
            AIConfig.setModel(item);
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (onModuleToggled != null) onModuleToggled.run();
            invalidate();
        });
    }

    private void refreshAiModels() {
        if (AIConfig.loadingModels) return;
        AIConfig.loadingModels = true;
        invalidate();
        final Context ctx = getContext();
        AIConfig.fetchModels(ctx, new AIConfig.ModelsCallback() {
            @Override public void onSuccess(java.util.List<String> models) {
                AIConfig.loadingModels = false;
                if (onModuleToggled != null) onModuleToggled.run();
                invalidate();
                if (models.isEmpty()) {
                    showPanelToast(t("No models returned", "接口没有返回可用模型"));
                } else {
                    showModelPicker();
                }
            }
            @Override public void onError(String message) {
                AIConfig.loadingModels = false;
                invalidate();
                showPanelToast(t("Failed: ", "刷新失败: ") + message);
            }
        });
    }

    private boolean handleSettingTap(Setting s, float tx, float ty) {
        if (s instanceof TextField) {
            if (s.hitbox.contains(tx, ty)) {
                openTextDialog((TextField) s);
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                return true;
            }
        } else if (s instanceof ModelSelector) {
            ModelSelector ms = (ModelSelector) s;
            if (ms.refreshRect.contains(tx, ty)) {
                refreshAiModels();
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                return true;
            }
            if (ms.hitbox.contains(tx, ty)) {
                if (AIConfig.loadingModels) return true;
                if (AIConfig.models.isEmpty()) refreshAiModels(); else showModelPicker();
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isVisible) return false;
        float tx = event.getX(), ty = event.getY();
        // LiveFrameClock.touch: 一次触摸唤醒休息中的时钟并重启 30s 空闲倒计时，不消费触摸。
        liveScheduler.touch();

        switch (event.getAction()) {
            case MotionEvent.ACTION_DOWN:
                initialTouchX = tx; initialTouchY = ty; lastTouchY = ty; isScrolling = false; draggingSetting = null; hasLongPressed = false;
                aiDragMode = 0;
                aiPressedRow = -1; aiBackPressed = false; aiSendPressed = false;

                if (modalAnim > 0f || modalType != 0) {
                    if (!modalRect.contains(tx, ty)) {
                        if (modalAnim >= 0.95f) closeModal();
                        return true;
                    }
                    modalTouching = true;
                    modalDragMode = 0;
                    modalDragLastY = ty;
                    if (modalType == 2 && modalListRect.contains(tx, ty)) modalDragMode = 3;
                    return true;
                }

                if (aiMenuAnim > 0f || aiMenuSession != null) {
                    if (aiMenuRect.contains(tx, ty)) { aiMenuTouching = true; return true; }
                    closeAiSessionMenu();
                    return true;
                }

                if (appearanceOpen || appearanceAnim > 0f) {
                    if (appearanceOpen) {
                        appPendingHit = -1; appDragMode = 0; appDraggingStrength = false;
                        if (appBackPressed || appBackRect.contains(tx, ty)) {
                            if (appBackRect.contains(tx, ty)) { appBackPressed = true; return true; }
                        }
                        if (appAreaRect.contains(tx, ty)) {
                            int hit = findAppHit(tx, ty);
                            appPendingHit = hit;
                            appDragMode = 1; appDragLastY = ty;
                        } else {
                            closeAppearance();
                        }
                    }
                    return true;
                }

                if (currentCategoryIndex == 0 && searchText.isEmpty()) {
                    if (aiInSession && aiPageAnim >= 0.9f) {
                        if (aiBackRect.contains(tx, ty)) aiBackPressed = true;
                        if (aiSendRect.contains(tx, ty)) aiSendPressed = true;
                    } else if (!aiInSession && aiPageAnim < 0.1f) {
                        if (aiNewChatRect.contains(tx, ty)) {
                            animateFabPress(true);
                        } else {
                            for (int i = 0; i < aiSessionRows.size(); i++) {
                                if (aiSessionRows.get(i).contains(tx, ty) && !aiSessionMoreRects.get(i).contains(tx, ty)) {
                                    aiPressedRow = i; invalidate(); break;
                                }
                            }
                        }
                    }
                }

                if (currentCategoryIndex == 0 && searchText.isEmpty()) {
                    if (!aiInSession && aiPageAnim < 0.1f && aiListAreaRect.contains(tx, ty) && !aiNewChatRect.contains(tx, ty)) {
                        aiDragMode = 1; aiDragLastY = ty;
                    } else if (aiInSession && aiPageAnim > 0.9f && aiChatAreaRect.contains(tx, ty)) {
                        aiDragMode = 2; aiDragLastY = ty;
                    }
                }

                if (isMini) {
                    // 小窗拖动条：按住变深、跟手拖动整窗
                    if (miniDragHandle.contains(tx, ty)) {
                        miniDragging = true;
                        // 锚点用屏幕原始坐标：窗口移动后 getX/getY 会随窗口位置漂移，
                        // 与 MOVE 的增量不在同一坐标系，是小窗拖动乱飘的直接原因
                        miniDragDx = event.getRawX(); miniDragDy = event.getRawY();
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        invalidate();
                        return true;
                    }
                    // 右下角缩放握区：往左缩/往右放宽度，往下拉高（按下快照尺寸，每帧钳制）
                    if (miniResizeZone.contains(tx, ty)) {
                        miniResizing = true;
                        // 与拖动统一用屏幕原始坐标：缩放会逐帧改窗口宽高和画布平移，
                        // 局部坐标基准随之抖动，增量口径不一致就会出现自激反馈。
                        miniResDx = event.getRawX(); miniResDy = event.getRawY();
                        miniStartW = miniW > 0 ? miniW : getWidth() * 0.46f;
                        miniStartH = miniH > 0 ? miniH : getHeight() * 0.62f;
                        miniW = miniStartW; miniH = miniStartH;   // 初始化，避免首帧 -1 补偿跳变
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        invalidate();
                        return true;
                    }
                } else if (!panelRect.contains(tx, ty) && !searchRect.contains(tx, ty) && !langRect.contains(tx, ty) && !fullScreenHitbox.contains(tx, ty)) {
                    closeGui(); return false;
                }

                if (rightPanelAnim > 0f && rightPanelRect.contains(tx, ty)) {
                    if (activePanelModule != null) {
                        for (Setting s : activePanelModule.settings) {
                            if ((s instanceof Slider || s instanceof ColorPicker) && s.hitbox.contains(tx, ty)) { 
                                draggingSetting = s; updateSlider(s, tx); return true; 
                            }
                        }
                    }
                    return true;
                }

                for (Module m : allModules) {
                    if (isMini) break;   // 小窗模式：跳过模块卡命中（位置是大窗布局的残留）
                    if (m.cardHitbox.bottom < panelRect.top || m.cardHitbox.top > panelRect.bottom) continue;
                    if (m.isDrawerExpanded) {
                        for (Setting s : m.settings) {
                            if ((s instanceof Slider || s instanceof ColorPicker) && s.hitbox.contains(tx, ty)) { 
                                draggingSetting = s; updateSlider(s, tx); return true; 
                            }
                            if (s instanceof TextField && s.hitbox.contains(tx, ty)) return true;
                            if (s instanceof ModelSelector) {
                                ModelSelector ms = (ModelSelector) s;
                                if (ms.refreshRect.contains(tx, ty) || ms.hitbox.contains(tx, ty)) return true;
                            }
                        }
                    }
                    if (m.cardHitbox.contains(tx, ty) && !m.switchHitbox.contains(tx, ty) && m.hasSettings) {
                        longPressedModule = m; handler.postDelayed(longPressRunnable, 350); return true;
                    }
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (miniDragging) {
                    float rawX = event.getRawX(), rawY = event.getRawY();
                    float ddx = rawX - miniDragDx, ddy = rawY - miniDragDy;
                    miniDragDx = rawX; miniDragDy = rawY;
                    if (onMiniDrag != null) {
                        // 系统悬浮窗小窗：只移动窗口，绘制矩形/画布坐标系保持不动
                        // （Operit onMove 口径），避免窗口位移与画布反向平移互相补偿导致乱飘
                        onMiniDrag.onDrag(ddx, ddy);
                    } else {
                        miniOffX += ddx; miniOffY += ddy;
                    }
                    invalidate();
                    return true;
                }
                if (miniResizing) {
                    // 右下握把：对角（左上）锚定。宽高独立跟手并钳制。
                    // 位置公式 左缘 = W − 宽 − 40 + offX：宽变化 Δ 后公式自带 +Δ 的左缘位移，
                    // offX 必须反向抵消（+= 新宽 − 旧宽），左上角才真正钉死。
                    // 增量取 getRawX/getRawY，与拖动同一坐标系；窗口参数变化不再回灌到下一帧。
                    float rawX = event.getRawX(), rawY = event.getRawY();
                    // 缩放上限按「当前左缘锚点之后的剩余空间」算，与 computeMiniRect 同口径。
                    // 只按 viewW-60 钳制时，左缘离左边很远的特定比例下 tl+tw 会超出画布，
                    // 窗口右边被系统裁掉；同时 miniW/H 状态与真实矩形脱节会引发抖动。
                    float tlNow = getWidth() - miniW - 40f + miniOffX;
                    float ttNow = getHeight() - miniH - 60f + miniOffY;
                    tlNow = Math.max(8f, Math.min(getWidth() - MINI_MIN_W - 8f, tlNow));
                    ttNow = Math.max(8f, Math.min(getHeight() - MINI_MIN_H - 8f, ttNow));
                    float maxW = Math.max(MINI_MIN_W, getWidth() - 8f - tlNow);
                    float maxH = Math.max(MINI_MIN_H, getHeight() - 8f - ttNow);
                    float newW = Math.max(MINI_MIN_W, Math.min(Math.min(getWidth() - 60f, maxW),
                            miniStartW + (rawX - miniResDx)));
                    float newH = Math.max(MINI_MIN_H, Math.min(Math.min(getHeight() - 60f, maxH),
                            miniStartH + (rawY - miniResDy)));
                    miniOffX += newW - miniW;
                    miniOffY += newH - miniH;
                    miniW = newW;
                    miniH = newH;
                    if (onMiniResize != null) {
                        // 与 movePanel 一样同步改窗口参数：drawRect、lp 与画布平移同帧生效，
                        // 不走「绘制帧推矩形 → post → 下一帧 applyBoundsNow」的异步回路。
                        onMiniResize.onResize(computeMiniRect());
                    }
                    invalidate();
                    return true;
                }
                if (appearanceOpen || appearanceAnim > 0f) {
                    if (appearanceOpen) {
                        float mdy = ty - appDragLastY;
                        if (Math.abs(ty - initialTouchY) > touchSlop) appPendingHit = -1;
                        if (Math.abs(mdy) > 0.5f) {
                            appearanceScrollY -= mdy;
                            if (appearanceScrollY < 0f) appearanceScrollY = 0f;
                            if (appearanceScrollY > appearanceMaxScrollY) appearanceScrollY = appearanceMaxScrollY;
                            appDragLastY = ty; invalidate();
                        }
                    }
                    return true;
                }
                float dx = Math.abs(tx - initialTouchX); float dy = Math.abs(ty - initialTouchY);

                if (!isScrolling && Math.hypot(dx, dy) > 15f) {
                    if (aiPressedRow != -1) { aiPressedRow = -1; invalidate(); }
                    if (aiFabPressed) animateFabPress(false);
                    if (aiBackPressed || aiSendPressed) { aiBackPressed = false; aiSendPressed = false; invalidate(); }
                }
                
                if (draggingSetting != null) {
                    updateSlider(draggingSetting, tx);
                    return true; 
                }

                if (modalDragMode == 3) {
                    if (!isScrolling && Math.hypot(dx, dy) > 15f) { isScrolling = true; handler.removeCallbacks(longPressRunnable); }
                    if (isScrolling) {
                        float moveY = ty - modalDragLastY;
                        modalListScrollY = Math.max(0f, Math.min(modalListMaxScrollY, modalListScrollY - moveY));
                        modalDragLastY = ty; invalidate();
                    }
                    return true;
                }

                if (aiDragMode == 1) {
                    if (!isScrolling && Math.hypot(dx, dy) > 15f) { isScrolling = true; handler.removeCallbacks(longPressRunnable); }
                    if (isScrolling) {
                        float moveY = ty - aiDragLastY;
                        aiSessionScrollY = Math.max(0f, Math.min(aiSessionMaxScrollY, aiSessionScrollY - moveY));
                        aiDragLastY = ty; invalidate();
                    }
                    return true;
                }
                if (aiDragMode == 2) {
                    if (!isScrolling && Math.hypot(dx, dy) > 15f) { isScrolling = true; handler.removeCallbacks(longPressRunnable); }
                    if (isScrolling) {
                        float moveY = ty - aiDragLastY;
                        aiChatScrollY = Math.max(0f, Math.min(aiChatMaxScrollY, aiChatScrollY + moveY));
                        aiDragLastY = ty; invalidate();
                    }
                    return true;
                }
                
                float moveY = ty - lastTouchY;
                if (!isScrolling && Math.hypot(dx, dy) > 15f) { isScrolling = true; handler.removeCallbacks(longPressRunnable); } 
                if (isScrolling) { 
                    if (rightPanelAnim > 0f && rightPanelRect.contains(tx, ty)) {
                        rightPanelScrollY += moveY;
                        float pH = activePanelModule != null ? activePanelModule.panelHeightMax : 0f;
                        float vH = rightPanelRect.height() - 40f; 
                        maxRightPanelScrollY = pH > vH ? -(pH - vH) : 0f;
                        rightPanelScrollY = Math.max(maxRightPanelScrollY, Math.min(0f, rightPanelScrollY));
                    } else { scrollY += moveY; validateScroll(); }
                    lastTouchY = ty; invalidate(); 
                }
                break;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (miniDragging) { miniDragging = false; invalidate(); return true; }
                if (miniResizing) {
                    miniResizing = false;
                    notifyMiniRect(computeMiniRect());   // 同步最终矩形，清理滞后的 post
                    invalidate(); return true;
                }
                if (appearanceOpen || appearanceAnim > 0f) {
                    boolean appTap = Math.abs(tx - initialTouchX) < 15f && Math.abs(ty - initialTouchY) < 15f;
                    if (appearanceOpen) {
                        boolean wasBack = appBackPressed; appBackPressed = false;
                        if (wasBack) {
                            if (appTap && appBackRect.contains(tx, ty)) closeAppearance(); else invalidate();
                            return true;
                        }
                        appDraggingStrength = false;
                        int hit = appPendingHit; appPendingHit = -1;
                        if (event.getAction() == MotionEvent.ACTION_CANCEL) { invalidate(); return true; }
                        if (appTap && hit != -1) handleAppearanceHit(hit);
                        invalidate();
                    }
                    return true;
                }
                boolean isTap = Math.abs(tx - initialTouchX) < 15f && Math.abs(ty - initialTouchY) < 15f;
                handler.removeCallbacks(longPressRunnable);
                if (event.getAction() == MotionEvent.ACTION_CANCEL) {
                    if (aiFabPressed) animateFabPress(false);
                    if (aiPressedRow != -1) { aiPressedRow = -1; invalidate(); }
                    aiBackPressed = false; aiSendPressed = false;
                }

                if (modalAnim > 0f || modalType != 0) {
                    boolean modalTap = Math.abs(tx - initialTouchX) < 15f && Math.abs(ty - initialTouchY) < 15f;
                    if (modalTouching && modalTap) {
                        if (modalType == 1) {
                            if (modalOkRect.contains(tx, ty)) { confirmModalText(); return true; }
                            if (modalCancelRect.contains(tx, ty)) { closeModal(); return true; }
                        } else if (modalType == 2) {
                            for (int i = 0; i < modalItemRects.size(); i++) {
                                if (modalItemRects.get(i).contains(tx, ty)) {
                                    int idx = i < modalItemIdx.size() ? modalItemIdx.get(i) : -1;
                                    if (modalListCallback != null && idx >= 0 && idx < modalItems.size())
                                        modalListCallback.onPick(modalItems.get(idx));
                                    closeModal();
                                    return true;
                                }
                            }
                        } else if (modalType == 3) {
                            if (modalOkRect.contains(tx, ty)) {
                                Runnable action = modalConfirmAction;
                                modalConfirmAction = null;
                                closeModal();
                                if (action != null) action.run();
                                return true;
                            }
                            if (modalCancelRect.contains(tx, ty)) { closeModal(); return true; }
                        }
                    }
                    modalTouching = false;
                    modalDragMode = 0;
                    return true;
                }

                if (aiMenuAnim > 0f || aiMenuSession != null) {
                    boolean menuTap = Math.abs(tx - initialTouchX) < 15f && Math.abs(ty - initialTouchY) < 15f;
                    if (aiMenuTouching && menuTap) {
                        for (int i = 0; i < aiMenuItemRects.size(); i++) {
                            if (aiMenuItemRects.get(i).contains(tx, ty)) {
                                aiMenuTouching = false;
                                handleAiMenuItem(i);
                                return true;
                            }
                        }
                    }
                    aiMenuTouching = false;
                    return true;
                }

                if (draggingSetting != null) { draggingSetting = null; return true; }

                if (!isScrolling && event.getAction() == MotionEvent.ACTION_UP && isTap) {
                    
                    if (rightPanelAnim > 0f && rightPanelRect.contains(tx, ty)) {
                        if (activePanelModule != null) {
                            for (Setting s : activePanelModule.settings) {
                                if (s instanceof Mode) {
                                    Mode md = (Mode) s;
                                    for (int i=0; i<md.modesEn.length; i++) if (md.modeRects[i].contains(tx, ty)) { md.current = i; performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); if (onModuleToggled != null) onModuleToggled.run(); invalidate(); return true; }
                                } else if (handleSettingTap(s, tx, ty)) {
                                    return true;
                                }
                            }
                        }
                        return true; 
                    }

                    if (fullScreenHitbox.contains(tx, ty)) { toggleFullscreen(); performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); return true; }
                    if (!miniHitbox.isEmpty() && miniHitbox.contains(tx, ty)) {
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        if (isMini) exitMiniMode(); else enterMiniMode();
                        return true;
                    }
                    if (langRect.contains(tx, ty)) { isEnglish = !isEnglish; performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); invalidate(); if(onModuleToggled!=null)onModuleToggled.run(); return true; }
                    if (searchRect.contains(tx, ty) && onSearchRequest != null) { searchFocused = true; onSearchRequest.run(); invalidate(); return true; }

                    if (currentCategoryIndex == 0 && searchText.isEmpty()) {
                        if (aiInSession) {
                            if (isTap && aiChatAreaRect.contains(tx, ty)) {
                                for (int i = aiToolHitRects.size() - 1; i >= 0; i--) {
                                    if (aiToolHitRects.get(i).contains(tx, ty) && i < aiToolHitKeys.size() && activeAiSession != null) {
                                        String key = aiToolHitKeys.get(i);
                                        if ("fold@steps".equals(key)) {
                                            aiStepFoldOpen = !aiStepFoldOpen;
                                            animateFold();
                                            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                                            invalidate();
                                            return true;
                                        }
                                        if (key.startsWith("group@")) {
                                            Boolean cur = aiToolExpanded.get(key);
                                            boolean open = !(cur != null && cur);
                                            aiToolExpanded.put(key, open);
                                            if (open) aiGridStart.put(key, System.currentTimeMillis());
                                            else aiGridStart.remove(key);
                                            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                                            invalidate();
                                            return true;
                                        }
                                        for (AIChatStore.Msg tm : activeAiSession.messages) {
                                            if (tm.isTool() && key.equals(toolKey(tm))) {
                                                toggleToolExpanded(tm);
                                                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                                                invalidate();
                                                return true;
                                            }
                                            if ("thinking".equals(tm.role)
                                                    && key.equals("thinking@" + System.identityHashCode(tm))) {
                                                Boolean cur = aiToolExpanded.get(key);
                                                boolean open = !(cur != null && cur);
                                                aiToolExpanded.put(key, open);
                                                if (open) aiGridStart.put(key, System.currentTimeMillis());
                                                else aiGridStart.remove(key);
                                                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                                                invalidate();
                                                return true;
                                            }
                                        }
                                    }
                                }
                            }
                            boolean backWas = aiBackPressed; aiBackPressed = false;
                            if (backWas) {
                                if (aiBackRect.contains(tx, ty)) {
                                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                                    animateAiPage(false);
                                    return true;
                                }
                            }
                            if (!aiStopButtonRect.isEmpty() && aiStopButtonRect.contains(tx, ty)) {
                                stopAiTurn();
                                return true;
                            }
                            if (!aiJumpRect.isEmpty() && aiJumpRect.contains(tx, ty)) {
                                aiChatScrollY = 0f;   // "Jump to latest"
                                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                                invalidate();
                                return true;
                            }
                            boolean sendWas = aiSendPressed; aiSendPressed = false;
                            if (sendWas) {
                                invalidate();
                                if (aiSendRect.contains(tx, ty)) { submitComposerText(); return true; }
                            }
                        } else {
                            boolean fabWas = aiFabPressed;
                            if (aiFabPressed) animateFabPress(false);
                            int pressed = aiPressedRow; aiPressedRow = -1;
                            if (pressed != -1) invalidate();
                            if (fabWas && aiNewChatRect.contains(tx, ty)) {
                                aiFabRippleStart = System.currentTimeMillis();
                                createNewAiSession(); return true;
                            }
                            int count = Math.min(aiSessionRows.size(), Math.min(aiSessionMoreRects.size(), aiSessionRowIdx.size()));
                            for (int i = 0; i < count; i++) {
                                RectF more = aiSessionMoreRects.get(i);
                                RectF row = aiSessionRows.get(i);
                                int sessIdx = aiSessionRowIdx.get(i);
                                if (sessIdx >= AIChatStore.sessions.size()) continue;
                                if (more.contains(tx, ty)) {
                                    showAiSessionMenu(AIChatStore.sessions.get(sessIdx), more);
                                    return true;
                                }
                                if (row.contains(tx, ty)) {
                                    openAiSession(AIChatStore.sessions.get(sessIdx));
                                    return true;
                                }
                            }
                        }
                    }
                    
                    for (int i = 0; i < CAT_EN.length; i++) {
                        if (categoryRects[i].contains(tx, ty) && i != currentCategoryIndex) { searchText = ""; switchCategory(i); performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); return true; }
                    }

                    for (Module m : allModules) {
                        boolean matchSearch = !searchText.isEmpty() && (m.nameEn.toLowerCase(java.util.Locale.ROOT).contains(searchText) || m.nameZh.toLowerCase(java.util.Locale.ROOT).contains(searchText));
                        boolean matchCat = searchText.isEmpty() && m.categoryIndex == currentCategoryIndex;
                        if (!(matchSearch || matchCat) || m.cardHitbox.bottom < panelRect.top || m.cardHitbox.top > panelRect.bottom) continue; 

                        if (m.isDrawerExpanded) {
                            boolean drawerTapped = false;
                            for (Setting s : m.settings) {
                                if (s instanceof Mode) {
                                    Mode md = (Mode) s;
                                    for (int i=0; i<md.modesEn.length; i++) if (md.modeRects[i].contains(tx, ty)) { md.current = i; performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); if (onModuleToggled != null) onModuleToggled.run(); 
                                    if(m.nameEn.equals("Notifications")||m.nameEn.equals("ArrayList")||m.nameEn.equals("DynamicIsland")) NotificationView.show("Preview", "Settings Preview...", true);
                                    invalidate(); return true; }
                                } else if (s instanceof TextField && s.hitbox.contains(tx, ty)) {
                                    handleSettingTap(s, tx, ty); return true;
                                } else if (s instanceof ModelSelector) {
                                    ModelSelector ms = (ModelSelector) s;
                                    if (ms.refreshRect.contains(tx, ty) || ms.hitbox.contains(tx, ty)) { handleSettingTap(s, tx, ty); return true; }
                                }
                                if (s.hitbox.contains(tx, ty)) drawerTapped = true;
                            }
                            if (drawerTapped) return true;
                        }

                        if (m.cardHitbox.contains(tx, ty)) {
                            if ("Appearance".equals(m.nameEn)) {
                                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                                openAppearance(); return true;
                            }
                            if ("AIPermissions".equals(m.nameEn)) {
                                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                                openPermissionDialog(); return true;
                            }
                            if (m.switchHitbox.contains(tx, ty)) {
                                toggleModule(m); return true;
                            } 
                            else if (!hasLongPressed && m.hasSettings) { 
                                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                                { m.isDrawerExpanded = !m.isDrawerExpanded; animateDrawer(m, m.isDrawerExpanded); }
                            }
                            return true;
                        }
                    }
                }
                isScrolling = false; aiDragMode = 0; modalDragMode = 0; break;
        }
        return true; 
    }

    private void updateSlider(Setting s, float x) {
        float trackLeft = s.hitbox.left + 8f; float trackRight = s.hitbox.right - 85f;
        float r = Math.max(0f, Math.min(1f, (x - trackLeft) / (trackRight - trackLeft))); 
        if (s instanceof Slider) { Slider sl = (Slider) s; sl.val = Math.round(r * sl.max); } 
        else if (s instanceof ColorPicker) { ColorPicker cp = (ColorPicker) s; cp.hue = r * 360f; }
        if (onModuleToggled != null) onModuleToggled.run();
        invalidate();
    }
    
    private void animateDrawer(Module m, boolean expand) { ValueAnimator va = ValueAnimator.ofFloat(m.currentDrawerAnim, expand ? m.drawerHeightMax : 0f); va.setDuration(animDuration(300)); va.setInterpolator(new DecelerateInterpolator()); va.addUpdateListener(a -> { m.currentDrawerAnim = (float) a.getAnimatedValue(); validateScroll(); invalidate(); }); va.start(); }
    private void validateScroll() { scrollY = Math.max(maxScrollY, Math.min(0f, scrollY)); }
    private int blendColors(int c1, int c2, float r) { return Color.argb((int)(Color.alpha(c1)+(Color.alpha(c2)-Color.alpha(c1))*r), (int)(Color.red(c1)+(Color.red(c2)-Color.red(c1))*r), (int)(Color.green(c1)+(Color.green(c2)-Color.green(c1))*r), (int)(Color.blue(c1)+(Color.blue(c2)-Color.blue(c1))*r)); }

    public static abstract class Setting { String nameEn, nameZh; RectF hitbox = new RectF(); Setting(String nE, String nZ) { nameEn=nE; nameZh=nZ; } }
    public static class Slider extends Setting { public int val, max; public boolean isDragging = false; public Slider(String nE, String nZ, int min, int max, int val) { super(nE, nZ); this.max=max; this.val=val; } }
    public static class Mode extends Setting { public String[] modesEn, modesZh; public int current; public RectF[] modeRects = new RectF[10]; public Mode(String nE, String nZ, String[] mE, String[] mZ, int def) { super(nE, nZ); modesEn=mE; modesZh=mZ; current=def; for(int i=0;i<10;i++) modeRects[i]=new RectF(); } }
    public static class ColorPicker extends Setting { public float hue; public ColorPicker(String nE, String nZ, float h) { super(nE, nZ); hue=h; } }
    public static class TextField extends Setting {
        public String value, hintEn, hintZh; public boolean masked; public boolean numeric;
        public TextField(String nE, String nZ, String value, boolean masked, String hEn, String hZh) {
            this(nE, nZ, value, masked, false, hEn, hZh);
        }
        public TextField(String nE, String nZ, String value, boolean masked, boolean numeric, String hEn, String hZh) {
            super(nE, nZ); this.value = value == null ? "" : value; this.masked = masked; this.numeric = numeric; hintEn = hEn; hintZh = hZh;
        }
    }
    public static class ModelSelector extends Setting {
        public RectF refreshRect = new RectF();
        public ModelSelector(String nE, String nZ) { super(nE, nZ); }
    }

    public static class Module {
        public String nameEn, nameZh, descEn, descZh; public int categoryIndex; public boolean enabled; public float animProgress; 
        public RectF cardHitbox = new RectF(), switchHitbox = new RectF(), shortcutHitbox = new RectF();
        public boolean hasSettings; public boolean isDrawerExpanded = false, showShortcut = false; public boolean switchHidden = false; 
        public float shortcutX = -1f, shortcutY = -1f; 
        public float currentDrawerAnim = 0f, drawerHeightMax = 0f, panelHeightMax = 0f;
        public List<Setting> settings = new ArrayList<>();

        public Module(String nEn, String nZh, String dEn, String dZh, int cIdx, boolean e) {
            nameEn = nEn; nameZh = nZh; descEn = dEn; descZh = dZh; categoryIndex = cIdx; enabled = e; animProgress = e ? 1f : 0f;
        }

        public void calcHeights() {
            drawerHeightMax = 20f; panelHeightMax = 20f;
            for(Setting s : settings) {
                if (s instanceof Slider || s instanceof ColorPicker) { drawerHeightMax += 70f; panelHeightMax += 70f; }
                else if (s instanceof Mode) {
                    int dRows = (((Mode)s).modesEn.length - 1) / 3 + 1; 
                    int pRows = (((Mode)s).modesEn.length - 1) / 2 + 1; 
                    drawerHeightMax += 35f + dRows * 55f;
                    panelHeightMax += 35f + pRows * 55f;
                } else if (s instanceof TextField) {
                    drawerHeightMax += 90f; panelHeightMax += 90f;
                } else if (s instanceof ModelSelector) {
                    drawerHeightMax += 110f; panelHeightMax += 110f;
                }
            }
            drawerHeightMax += 20f; 
            panelHeightMax += 150f; 
            hasSettings = !settings.isEmpty();
        }
    }
}
