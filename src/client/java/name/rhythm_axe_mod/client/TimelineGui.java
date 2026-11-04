package name.rhythm_axe_mod.client;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import name.rhythm_axe_mod.networking.TimelinePayloads.ClientWindowPayload;
import name.rhythm_axe_mod.networking.TimelinePayloads.EventEntry;
import name.rhythm_axe_mod.networking.TimelinePayloads.NoteEntry;
import name.rhythm_axe_mod.networking.TimelinePayloads.ShowPayload;
import name.rhythm_axe_mod.networking.TimelinePayloads.TimingEntry;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 编辑器可视化时间轴（mod 版）客户端渲染。
 *
 * 顶部居中的黑色矩形内，从上到下七行轨道：时间点 / 事件 / 音符盒 / 木板 / 唱片机 / 混凝土 / 染色玻璃。
 * 播放头固定在前 1/3 处，内容随谱面播放向右→左滚动（PR/剪辑软件风格）。纯显示，无交互。
 * 数据来自服务端 TimelineSync 推送的 ShowPayload（最近一次缓存）。
 */
public final class TimelineGui implements HudElement {
	private static final Logger LOGGER = LoggerFactory.getLogger("rhythm_axe_timeline");
	private static final ShowPayload NONE = null;
	private static volatile ShowPayload data = NONE;
	private static volatile boolean visible = false;

	// 布局常量
	private static final int INFO_H = 16;   // 顶部信息行高
	private static final int ROW_H = 14;    // 每条轨道行高
	private static final int ROWS = 7;      // 轨道行数（时间点/事件/五音符）
	private static final int MARGIN = 8;    // 顶部/底部边距
	private static final int SIDE = 10;     // 左右留白百分比
	private static final int BOSS_BAR_CLEARANCE = 32; // 时间轴整体下移，避免盖住顶部 bossbar

	// 轨道行颜色（交替，区分行）
	private static final int ROW_BG = 0x10000000;
	private static final int ROW_BG_ALT = 0x08000000;

	// 音符类型固定色（0 音符盒 / 1 木板 / 2 唱片机）
	private static final int[] NOTE_TYPE_COLOR = { 0xFFE6C229, 0xFF8B5A2B, 0xFFB44FCC };

	// 节奏染色颜色（重拍优先，从粗到细）
	private static final int COLOR_BAR = 0xFFFFFFFF;  // 每小节（最粗）
	private static final int COLOR_BEAT = 0xE0FFFFFF; // 每拍
	private static final int COLOR_2 = 0xFFFF4D4D;   // 半拍 红
	private static final int COLOR_3 = 0xFFFF66CC;   // 三连 品红
	private static final int COLOR_4 = 0xFF4DA6FF;   // 四连 蓝
	private static final int COLOR_6 = 0xFFB36BFF;   // 六连 紫
	private static final int COLOR_8 = 0xFFFFD33D;   // 八连 黄
	private static final int COLOR_12 = 0xFF9E9E9E;  // 十二连 淡灰
	private static final int COLOR_DEF = 0xFF8A8A8A; // 默认刻 更亮灰

	// 时间范围选择（选择工具 + 蹲下右键设的入点/出点）：七行贯通色带 + 括住七行的大中括号
	private static final int COLOR_RANGE = 0x5A7FB8E8;
	private static final int COLOR_RANGE_BRACKET = 0xFF7FC8FF;

	// 时间轴尺寸缩放（1 = 默认；后续接收服务端设置）
	private static volatile float scale = 1f;
	// 闲置淡出：10 秒无变化则整体透明度减半，逐渐过渡
	private static volatile float alpha = 1f;
	private static long lastActivity;
	// 播放头显示位置（float 刻）：两种驱动方式，见 extractRenderState 里的「播放头显示位置」一节
	//   ① 播放中：按本帧游戏刻推进（线性、匀速）
	//   ② 暂停中 / 播放头整段跳变（快进快退、跳转、seek）：指数插值滑行
	private static volatile float displayPlayhead;
	private static boolean displayInitialized;
	/**
	 * 编辑器暂停期间的**锁定目标**（刻，★ 2026-11-04）。
	 *
	 * <p>为什么需要：暂停时若每帧都拿「当时收到的 `d.playhead()`」当滑行目标，
	 * 而服务端又因别的字段变化（点按钮/重绘/`content_ver` 自增）持续推新 payload，
	 * 各条 payload 的 `playhead` 只要有 ±1 刻差异，滑行方向就会来回翻转 ⇒ 时间轴原地抽搐。
	 * 锁一个固定目标后，暂停静止时显示位置单调收敛，绝不来回抖；
	 * 只有播放头真的被改变（拖播放头/快进快退，差 >0.5 刻）才换目标。
	 */
	private static volatile float pauseTarget;
	private static boolean pauseTargetInit;
	/** 临时诊断开关（★ 2026-11-04）：验证播放是否后退/卡段、暂停是否真停住、快进快退缓动。
	 * **验证已通过，默认关闭**。需要排查时改 true：会输出逐帧汇总与 seek 识别/缓动追踪。 */
	private static final boolean DEBUG_PAUSE = false;
	/** 逐帧抖动统计（★ 2026-11-04 临时诊断，定位抽搐/卡段）。 */
	private static float diagPrevStart;
	private static boolean diagHavePrev;
	private static long diagReportMs;
	private static int diagFrameCnt, diagBackCount, diagPauseCnt;
	/** 停滞帧：本帧 `start` 几乎没前进（< 1e-4 刻）的帧数 —— 低 tickrate 下卡段的直接指标 */
	private static int diagStallCnt;
	private static float diagMinFwd;
	private static float diagMaxBack, diagMaxFwd, diagMaxPauseDelta;
	/** 诊断：上一帧 payload 身份 + 累计「payload 被换掉」次数（判断数据源是否在抖）。 */
	private static int diagLastPayloadHash;
	private static int diagPayloadSwaps;
	/** 缓动追踪（★ 2026-11-04）：服务端值一变就开始逐帧记录剩余差值，看几帧收敛。 */
	private static int diagTrailSer = Integer.MIN_VALUE;
	private static float diagTrailLeft;
	private static int diagTrailFrames;
	private static boolean diagTrailActive;
	/**
	 * 播放中「跳变」的判定阈值（刻，★ 2026-11-04 最终版）：`跳变量 = 服务端刻跳变 − 本帧预期前进量`。
	 *
	 * <p>**为什么不能用「显示差 err」判**：`display` 通过锚点插值恒定领先 `ser` 约 0~1 刻
	 * （占 interl 相位），所以一次真实的 +1 刻 seek 在 err 上只表现为 `1 − 相位 ≈ 0.7 刻`，
	 * 永远不到 1 刻 ⇒ 旧写法（`|err| > 1.0`）**永远漏判** 1 刻 seek，直接吸附（无缓动）。
	 *
	 * <p>改用「服务端本身的跳变量」：正常推进时 `serDelta − 本帧预期前进` 对应一次正常刻跳，
	 * 其值在本编辑器允许的所有速度下恒 < 1.0；而 seek 在它上面**多出一整刻以上** ⇒ 超 1.0 必是 seek。
	 * 实测：1x 60fps 正常 0.68、seek 1.68；0.25x 正常 0.88、seek 1.88。
	 */
	private static final float PLAYHEAD_JUMP_EXCESS_TICKS = 1.0f;
	/**
	 * 播放中的**缓动偏移量**（刻，★ 2026-11-04 最终版）：`display = ideal − 本值`。
	 *
	 * <p>机制：日常帧不变（保持 0）⇒ `display` 与 `ideal` 恒等，**零延迟**；
	 * 一旦识别到 seek（见 {@link #PLAYHEAD_JUMP_EXCESS_TICKS}），把跳变量存进来，
	 * 然后每帧衰减 {@link #PLAYHEAD_GLIDE} ⇒ display 从旧位置「滑」到新位置（真正的缓动）。
	 */
	private static float playEaseOffset;
	/**
	 * 上一帧的服务端播放头（刻，★ 2026-11-04 最终版）：用来算「本次跳变量」。
	 * 与旧版不同，它**只服务于 seek 识别**，不参与日常推进（日常靠锚点插值）。
	 */
	private static int lastSerPlayhead = Integer.MIN_VALUE;
	/**
	 * 上一帧的时间戳（纳秒，★ 2026-11-04 最终版）：用来算「本帧预期前进了多少刻」。
	 */
	private static long lastFrameNs;
	/**
	 * 服务端播放头的**插值锚点**（★ 2026-11-04 晚）：`serAnchorPlayhead` = 最近一次收到的服务端值，
	 * `serAnchorNs` = 收到它的时刻。两者配合把**阶梯值**插成**连续位置**，见 {@link #serIdealPlayhead}。
	 */
	private static int serAnchorPlayhead = Integer.MIN_VALUE;
	private static long serAnchorNs;
	/**
	 * 单刻内的推进比例上限（★ 2026-11-04 晚）：插值最多推到 `锚点 + 1` 刻就停住等下一个锚点。
	 *
	 * <p>这就是「服务端卡住则显示冻结」的实现：锚点不更新 ⇒ 理想位置停留在 `锚点+1` ⇒ display 停住，
	 * **既不空转也不回拉**。而服务端正常推进时锚点每刻都刷新，理想位置就连续匀速前进（帧帧都在动）。
	 */
	private static final float SER_ANCHOR_MAX_RATIO = 1.0f;
	/** 暂停 / 跳变时的指数插值系数（每帧）：0.15 ≈ 110ms 内到位，跟手且不跳变 */
	private static final float PLAYHEAD_GLIDE = 0.15f;
	/**
	 * 暂停状态下**更换滑行目标的门槛**（刻，★ 2026-11-04）。
	 *
	 * <p>暂停期间服务端仍会补推 payload（点按钮 / refresh / `content_ver` 变化）。
	 * 若每帧都拿新 payload 的值当目标，而各条 payload 的 `playhead` 彼此有差异，滑行方向就会来回翻转。
	 *
	 * <p>★ 2026-11-04 由 2.5 **降到 0.5**：实测暂停静止时连续采样 12 次 `playhead`
	 * **完全不变**（都是同一个值），根本不需要那么大的容差；而 2.5 的代价是
	 * **点一次快进/后退 1 刻完全不响应**，得连点 3 次（累加 3 刻 > 2.5）才动一下
	 * —— 用户实测反馈的「积攒几刻才一起动」。
	 * 降到 0.5 后：任何 ≥ 1 刻的真实改变立即生效，同时仍能滤掉理论上的亚刻抖动。
	 */
	private static final float PAUSE_TARGET_UPDATE_TICKS = 0.5f;
	private static int lastSentLen;

	// 16 染料色（color 1-16；混凝土默认 9、玻璃默认 6）
	private static final int[] DYE = {
			0xFFF0F0F0, 0xFF7F7F7F, 0xFFD0D0D0, 0xFF1F1F1F, 0xFF56331C,
			0xFF993333, 0xFFD87F33, 0xFFF2C14D, 0xFF66CC33, 0xFF33CC33,
			0xFF0099CC, 0xFF7FCCD9, 0xFF3333CC, 0xFF9933CC, 0xFFCC33CC,
			0xFFED8DAC
	};
	private static final int DYE_UNSET = 0xFF808080;

	// 染料色号 1-16 对应的染色混凝土方块（26.2 起彩色方块常量改为 ColorCollection）
	private static final Block[] CONCRETE = {
			Blocks.CONCRETE.white(), Blocks.CONCRETE.gray(), Blocks.CONCRETE.lightGray(), Blocks.CONCRETE.black(),
			Blocks.CONCRETE.brown(), Blocks.CONCRETE.red(), Blocks.CONCRETE.orange(), Blocks.CONCRETE.yellow(),
			Blocks.CONCRETE.lime(), Blocks.CONCRETE.green(), Blocks.CONCRETE.cyan(), Blocks.CONCRETE.lightBlue(),
			Blocks.CONCRETE.blue(), Blocks.CONCRETE.purple(), Blocks.CONCRETE.magenta(), Blocks.CONCRETE.pink()
	};
	private static final Block[] GLASS = {
			Blocks.STAINED_GLASS.white(), Blocks.STAINED_GLASS.gray(), Blocks.STAINED_GLASS.lightGray(), Blocks.STAINED_GLASS.black(),
			Blocks.STAINED_GLASS.brown(), Blocks.STAINED_GLASS.red(), Blocks.STAINED_GLASS.orange(), Blocks.STAINED_GLASS.yellow(),
			Blocks.STAINED_GLASS.lime(), Blocks.STAINED_GLASS.green(), Blocks.STAINED_GLASS.cyan(), Blocks.STAINED_GLASS.lightBlue(),
			Blocks.STAINED_GLASS.blue(), Blocks.STAINED_GLASS.purple(), Blocks.STAINED_GLASS.magenta(), Blocks.STAINED_GLASS.pink()
	};

	public TimelineGui() {
	}

	public static void show(ShowPayload payload) {
		data = payload;
		visible = true;
		lastActivity = System.currentTimeMillis();
		// 首次收到 → 直接对齐；之后播放中按刻线性推进、暂停/跳变时指数滑行（见 extractRenderState）
		if (!displayInitialized) {
			displayPlayhead = payload.playhead();
			displayInitialized = true;
		}
	}

	public static void hide() {
		visible = false;
		data = NONE;
		alpha = 1f;
		displayInitialized = false;
		serAnchorPlayhead = Integer.MIN_VALUE;   // 重新显示时重设锚点，不沿用隐藏前的旧值
		lastSerPlayhead = Integer.MIN_VALUE;
		lastFrameNs = 0L;
		playEaseOffset = 0f;
	}

	/**
	 * 求**播放中的理想显示位置**（刻，★ 2026-11-04 晚）：把服务端阶梯值插成连续值。
	 *
	 * <p>规则：
	 * <ol>
	 *   <li>服务端值**变化**（前进了或跳转）→ 把 (值, 当前时刻) 记为新锚点；</li>
	 *   <li>理想位置 = 锚点值 + 从锚点时刻起按真实毫秒流逝的刻数；</li>
	 *   <li>单刻内**最多推到 锚点+1 刻**就停住（等下一个锚点刷新）——
	 *       这条同时实现了「不超速」和「服务端卡住即冻结」。</li>
	 * </ol>
	 *
	 * <p>于是无论 tickrate 多低（0.25x = 139ms/刻），理想位置都是在**每一帧**小幅前进，
	 * 而不是每 139ms 跳一次；而服务端一旦停住，理想位置也就停在原地（不空转、不回拉）。
	 */
	private static float serIdealPlayhead(ShowPayload d) {
		int ser = d.playhead();
		long now = System.nanoTime();
		if (ser != serAnchorPlayhead) {
			// 服务端给了新值（正常 +1 / 跳转 / 跳回记录点）：重设锚点
			serAnchorPlayhead = ser;
			serAnchorNs = now;
			return ser;
		}
		if (serAnchorNs == 0L) {
			return ser;
		}
		float msPerTick = 60000f / Math.max(1f, d.bpm() * d.tpb() * Math.max(0.01f, d.playSpeed()));
		float elapsed = (now - serAnchorNs) / 1.0e6f;
		float ratio = Math.min(elapsed / Math.max(1f, msPerTick), SER_ANCHOR_MAX_RATIO);
		return ser + ratio;
	}

	/** 把颜色按 f 缩放 alpha 通道（f 0~1），用于整体淡出。 */
	private static int withAlpha(int color, float f) {
		int a = (int) (((color >>> 24) & 0xFF) * f);
		if (a < 0) {
			a = 0;
		} else if (a > 255) {
			a = 255;
		}
		return (a << 24) | (color & 0xFFFFFF);
	}

	private static int dyeColor(int color) {
		if (color >= 1 && color <= 16) {
			return DYE[color - 1];
		}
		return DYE_UNSET;
	}

	/**
	 * 毫秒 →「分:秒.毫秒」（负数当 0；如 0:12.345 / 1:23.456）。时间轴顶部信息行显示音乐进度用。
	 */
	private static String fmtMs(int ms) {
		int v = Math.max(ms, 0);
		return String.format("%d:%02d.%03d", v / 60000, (v / 1000) % 60, v % 1000);
	}

	/**
	 * 音乐播放进度（当前 / 总长，都是「分:秒.毫秒」）。
	 * <p>
	 * 都是**编辑器口径**：刻 → 毫秒按工作副本时间点分段（每刻 = 60000/(bpm×tpb) ms），由服务端算好放进 payload。
	 * 1 刻 ≠ 50ms —— 编辑器内 tick rate 随时间点变；大厅预览那种「固定 50ms/刻」是另一个口径，别混。
	 * 当前值优先用客户端真正出声的位置（{@link RhythmAxeMusic#audibleMs()}）；没在播时退化为服务端播放头毫秒。
	 */
	private static String musicProgress(ShowPayload d) {
		int curMs = RhythmAxeMusic.audibleMs();
		if (curMs < 0) {
			curMs = Math.max(d.headMs(), 0);
		}
		return fmtMs(curMs) + "/" + (d.endMs() >= 0 ? fmtMs(d.endMs()) : "?");
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
		if (!visible || data == null) {
			return;
		}
		ShowPayload d = data;
		Minecraft mc = Minecraft.getInstance();
		// 闲置淡出：60 秒无变化 → 半透明，缓慢过渡
		long now = System.currentTimeMillis();
		float target = (now - lastActivity > 60000) ? 0.5f : 1f;
		alpha += (target - alpha) * 0.04f;
		if (alpha < 0.02f) {
			alpha = 0.02f;
		} else if (alpha > 1f) {
			alpha = 1f;
		}
		Font font = mc.font;
		int w = graphics.guiWidth();

		// ── 时间轴尺寸：方块边长 = 界面尺寸 × 8（界面尺寸 2 → 16px），高 = 7 格 ──
		int guiScale = Math.max(1, mc.options.guiScale().get());
		int grid = 8;                               // 固定每格 8px（不再随界面尺寸变大），面板能放更多格、音符铺满
		int infoH = grid;                            // 信息行高 = 一格
		int rows = 7;                                // 时间点/事件/五音符
		// 横向占屏幕 70%，格子(每刻间距)固定 = 界面尺寸×8(如 16px)，窗口格数 = 宽/grid
		int panelW = (int) (w * 0.70f);
		int x1 = (w - panelW) / 2;
		int x2 = x1 + panelW;
		// 显示刻数 = 面板能容纳的格数（每刻 = grid 固定间距）；服务端推全谱面，客户端按面板裁剪显示，音符完整呈现
		int len = Math.max(8, panelW / grid);
		float pxPerTick = grid;
		int top = grid / 2 + BOSS_BAR_CLEARANCE;   // 下移避开顶部 bossbar
		int timelineTop = top + infoH;
		int y2 = timelineTop + rows * grid + 2;
		int playheadX = x1 + (len / 3) * grid;
		// 向服务端上报当前显示的区间长度，服务端按此窗口裁剪推送数据
		if (len != lastSentLen) {
			lastSentLen = len;
			try {
				ClientPlayNetworking.send(new ClientWindowPayload(len));
			} catch (Exception ignored) {
			}
		}

		// ── 背景 + 边框（四条边线精确贴合黑色区域，避免 outline 右下外扩）──
		graphics.fill(x1, top, x2, y2, withAlpha(0xC0000000, alpha));
		graphics.fill(x1, top, x2, top + 1, withAlpha(0xFFFFFFFF, alpha));   // 上
		graphics.fill(x1, y2 - 1, x2, y2, withAlpha(0xFFFFFFFF, alpha));     // 下
		graphics.fill(x1, top, x1 + 1, y2, withAlpha(0xFFFFFFFF, alpha));    // 左
		graphics.fill(x2 - 1, top, x2, y2, withAlpha(0xFFFFFFFF, alpha));    // 右

		// ── 顶部信息行 ──
		String title = (d.title() == null || d.title().isEmpty()) ? "" : d.title();
		String artist = (d.artist() == null || d.artist().isEmpty()) ? "" : d.artist();
		String left = title + (artist.isEmpty() ? "" : " - " + artist);
		String mid = String.format("%.1fbpm %d/%d", d.bpm(), d.bpb(), d.tpb());
		// 状态栏右：播放速度 + 音符流速（note_speed，如 1.00x 16）+ 音乐进度 + 播放头/结尾
		// 音乐进度（分:秒.毫秒 / 分:秒.毫秒）放在「当前刻/总刻」左边（2026-10-01 用户定）
		String right = String.format("%.2fx %d流速", d.playSpeed(), d.noteSpeed())
				+ "  " + musicProgress(d)
				+ "  " + d.playhead() + "/"
				+ (d.hasEndTime() ? Integer.toString(d.endTime()) : "?");
		// 状态栏左：曲名-歌手（最左）+ 未保存编辑数（标题右侧）
		String unsavedText = d.unsavedCount() + (d.unsavedCapped() ? "+" : "") + "个未保存的编辑";
		int leftW = font.width(left);
		graphics.text(font, left, x1 + 2, top + 1, withAlpha(0xFFFFFFFF, alpha));
		graphics.text(font, unsavedText, x1 + 2 + leftW + 6, top + 1, withAlpha(0xFFFFFFB0, alpha));
		int midW = font.width(mid);
		graphics.text(font, mid, x1 + (x2 - x1) / 2 - midW / 2, top + 1, withAlpha(0xFFFFFFC0, alpha));
		int rightW = font.width(right);
		graphics.text(font, right, x2 - rightW - 2, top + 1, withAlpha(0xFFFFFFFF, alpha));

		// ── 播放头显示位置 ──
		// 服务端每刻才推一次播放头（**阶梯值**），0.25x 下要 200ms 才跳一格。若只靠「每帧向这个阶梯值
		// 指数逼近」，速度就会在「刚跳完（快）」与「快跳下一格（慢）」之间来回变（摆幅≈±100%）——看着就是一顿一顿。
		// 而播放头每刻固定走 **1 刻**（慢放是靠 tick rate 实现的，不是靠每刻多走，见数据包 advance_），
		// 所以直接按「本帧走了几个游戏刻」线性推进即可：与帧率、tick rate、播放速度全都无关，恒定匀速。
		//
		//   ① 播放中且偏差在**正常带宽**内 → 纯线性推进（零速度抖动；刻内也平滑，不局限在整刻上跳）
		//   ② 播放中但偏差超出带宽 → 额外回拉（吸收掉帧/刻率切换/丢包造成的偏移，限幅到带宽边缘，不振荡）
		//   ③ 编辑器暂停（playing=0），或偏差大到只可能是**快进快退/跳转/seek** → 指数滑行（跟手、不跳变）
		//   ④ 游戏暂停（单人按 Esc）→ 显示位置**整体冻结**
		//      服务端刻停住 ⇒ 不再推播放头，音乐也被 mod 一并暂停；但本帧仍在渲染，
		//      若继续按 ① 线性推进，就会与冻住的服务端值互相拉扯（推进 ↔ 回拉 ↔ 指数滑行）→ 看着就是抽搐。
		//      恢复后无需特殊处理：暂停期间两边都没动，差值仍在带宽内，直接续上匀速。
		boolean gamePaused = mc.isPaused();
		// ★ 2026-11-04 临时诊断：记录本帧看到的 payload 与上一帧相比是否换了（定位「抽搐」到底是显示计算
		//   抖动还是数据源抖动）。仅 DEBUG_PAUSE 时输出。
		if (DEBUG_PAUSE) {
			boolean payloadChanged = (diagLastPayloadHash != d.hashCode());
			if (payloadChanged) {
				diagPayloadSwaps++;
				diagLastPayloadHash = d.hashCode();
			}
		}
		if (!displayInitialized) {
			displayPlayhead = d.playhead();
			displayInitialized = true;
			serAnchorPlayhead = d.playhead();
			serAnchorNs = System.nanoTime();
			lastSerPlayhead = d.playhead();
			lastFrameNs = System.nanoTime();
			playEaseOffset = 0f;
		} else if (gamePaused) {
			// 冻结：不推进、不回拉、不滑行（保持暂停瞬间的显示位置）
		} else if (!d.playing()) {
			// ★ 2026-11-04 **编辑器暂停：恢复缓动，但目标取「稳定值」**。
			//
			//   历史来回：
			//   ① 每帧读 `d.playhead()` 当目标 → 暂停期间 payload 有 ±1 刻抖动 ⇒ 左右摆。
			//   ② 一律吸附 → 抽搐消失但**缓动没了**（用户要回来；暂停时点【跳回记录点】/拖播放头
			//      都应该平滑滑过去，而不是瞬移）。
			//
			//   现在：目标只在「与上次锁定的差 > {@link #PAUSE_TARGET_UPDATE_TICKS}」时才换
			//   （滤掉 ±1~2 刻的 payload 抖动），显示位置始终朝这个稳定目标做指数滑行 ⇒ 既有缓动又不抖。
			float jitter = d.playhead() - pauseTarget;
			if (!pauseTargetInit || Math.abs(jitter) > PAUSE_TARGET_UPDATE_TICKS) {
				pauseTarget = d.playhead();   // 真跳转（跳回记录点/拖播放头）：换目标
			}
			pauseTargetInit = true;
			float err = pauseTarget - displayPlayhead;
			if (Math.abs(err) > 0.01f) {
				displayPlayhead += err * PLAYHEAD_GLIDE;   // 缓动
			}
			// ★ 暂停期间保持「seek 识别 / 缓动」的状态干净：
			//   否则恢复播放的第一帧会把「暂停期间流逝的时间」当成 expectStep，
			//   或被暂停时的跳转残留偏移带进播放分支。
			lastSerPlayhead = d.playhead();
			lastFrameNs = System.nanoTime();
			playEaseOffset = 0f;
		} else {
			pauseTargetInit = false;   // 播放中不使用暂停目标
			// ★★ 2026-11-04 晚 **播放中：服务端锚点插值（anchor interpolation）**。
			//
			//   四代写法的演进（每代都有实测数据，改前务必读完）：
			//
			//   ① 「每帧 += deltaTicks + 位置反馈回拉」
			//      → 服务端卡住时客户端继续冲，`err` 变大负数后每帧被回拉
			//      ⇒ **先冲出去再被拽回来 = 抽搐**（实测后退 61~80 次/3s，幅度 -0.39 刻）。
			//
			//   ② 「服务端前进那一帧才走一步」
			//      → 抽搐消失，但 **低 tickrate 下卡段**：
			//        0.25x 播放 = 7.2tps = 139ms/刻，一个刻内约 8 个渲染帧，只有 1 帧动、7 帧停。
			//
			//   ③ 「配额 = 服务端前进量，按 deltaTicks 消费」
			//      → 停滞帧仍有 91%（`DeltaTracker.getGameTimeDeltaTicks()` 在低 tickrate 下
			//        绝大多数渲染帧返回 0），且配额稳态不归零 ⇒ display 恒定落后约 1.5 刻。
			//
			//   ④ 「真实时间推进 + 服务端阶梯值 +1 刻封顶」
			//      → display 贴着阶梯上限走 ⇒ 又变回「每 139ms 才动一次」，停滞帧 439~614/600+。
			//
			//   ── 现在（⑤）──
			//   把服务端**阶梯值**插成**连续位置**：记住「最近收到的服务端值 + 收到它的时刻」，
			//   每帧按真实流逝毫秒向前插值，**单刻内最多推到 锚点+1 刻就停住**。
			//   · 服务端正常：锚点每刻刷新 ⇒ 理想位置连续匀速前进，**每帧都在动**（与帧率/tickrate 无关）。
			//   · 服务端卡住：锚点不更新 ⇒ 理想位置停在 锚点+1 ⇒ display 停住，**不空转、不回拉**。
			//
			//   ── 分支策略（★ 2026-11-04 最终版）──
			//   核心：**用「服务端跳变量」识别 seek，而不是用「显示差」**。
			//   原因：display 靠锚点插值恒定领先 ser 0~1 刻（相位差），一次 +1 刻的 seek
			//   在显示差上只表现为 1−相位 ≈ 0.7 刻 ⇒ 任何「显示差阈值」都会漏判 1 刻 seek
			//   （旧写法阈值 1.0 / 2.5 都漏），结果 1 刻 seek 变成瞬移、看不到缓动。
			//
			//   · 正常推进：`display = ideal`（锚点插值本身连续匀速，再收敛只会白白落后）。
			//   · 识别到 seek：把跳变量存进 `playEaseOffset`，让它每帧衰减 0.15
			//     ⇒ `display = ideal − playEaseOffset` 从旧位置平滑滑到新位置 = **真正的缓动**。
			float ideal = serIdealPlayhead(d);
			int serNow = d.playhead();
			float msPerTick = 60000f / Math.max(1f, d.bpm() * d.tpb() * Math.max(0.01f, d.playSpeed()));
			float expectStep = 0f;   // 本帧「正常推进」应前进的刻数
			if (lastFrameNs != 0L && lastSerPlayhead != Integer.MIN_VALUE) {
				float elapsedMs = (System.nanoTime() - lastFrameNs) / 1.0e6f;
				expectStep = elapsedMs / Math.max(1f, msPerTick);
			}
			if (lastSerPlayhead != Integer.MIN_VALUE) {
				int serDelta = serNow - lastSerPlayhead;
				float excess = serDelta - expectStep;   // 超出「正常推进」的部分
				if (excess > PLAYHEAD_JUMP_EXCESS_TICKS || serDelta < 0) {
					// ★ seek（前进/后退/跳回记录点）：记录要滑动的量
					playEaseOffset = displayPlayhead - ideal;
					if (DEBUG_PAUSE) {
						LOGGER.info("[TimelineTrail] ▶ seek 识别 serDelta={} 预期={} 超出={} 滑行量={}",
								serDelta, String.format("%.2f", expectStep),
								String.format("%.2f", excess), String.format("%.3f", playEaseOffset));
					}
				}
			}
			playEaseOffset *= (1f - PLAYHEAD_GLIDE);
			if (Math.abs(playEaseOffset) < 0.01f) {
				playEaseOffset = 0f;   // 收敛即归零，之后恒等跟随
			}
			displayPlayhead = ideal + playEaseOffset;
			lastSerPlayhead = serNow;
			lastFrameNs = System.nanoTime();
		}

		// ── 节奏染色刻度：按时间点分段（每段用各自 tpb/bpb 画小节线；时间点存在即新小节起点） ──
		float start = displayPlayhead - len / 3.0f;
		int end = (int) (start + len);
		// ★ 2026-11-04 临时诊断（**逐帧**统计，不再每 10 帧采样 —— 采样会漏掉帧间抖动）：
		//   累计「本帧 start 与上一帧的差」，并统计「后退」次数与最大后退幅度。
		//   播放中应该**零后退**；暂停后应**零变化**。每 3 秒输出一次汇总。
		if (DEBUG_PAUSE) {
			if (diagHavePrev) {
				float delta = start - diagPrevStart;
				if (d.playing()) {
					diagFrameCnt++;
					if (delta < -0.005f) { diagBackCount++; if (delta < diagMaxBack) diagMaxBack = delta; }
					if (delta > diagMaxFwd) diagMaxFwd = delta;
					if (delta < diagMinFwd) diagMinFwd = delta;
					if (delta < 1e-4f) diagStallCnt++;   // 本帧几乎没动 = 视觉上的卡段
				} else {
					diagPauseCnt++;
					float ad = Math.abs(delta);
					if (ad > diagMaxPauseDelta) diagMaxPauseDelta = ad;
				}
			}
			diagPrevStart = start;
			diagHavePrev = true;
			long dn = System.currentTimeMillis();
			if (dn - diagReportMs >= 3000) {
				diagReportMs = dn;
				LOGGER.info("[TimelineDiag] 播放帧={} 停滞帧={} 后退={} 最小前进={} 最大前进={} ｜ 暂停帧={} 暂停最大帧间变化={} ｜ ser={} 显示={} 领先={} playing={}",
						diagFrameCnt, diagStallCnt, diagBackCount,
						String.format("%.4f", diagMinFwd), String.format("%.4f", diagMaxFwd),
						diagPauseCnt, String.format("%.4f", diagMaxPauseDelta),
						d.playhead(), String.format("%.3f", displayPlayhead),
						String.format("%.3f", displayPlayhead - d.playhead()), d.playing());
				diagFrameCnt = 0; diagBackCount = 0; diagStallCnt = 0; diagMinFwd = 0f; diagMaxBack = 0f; diagMaxFwd = 0f;
				diagPauseCnt = 0; diagMaxPauseDelta = 0f;
			}
			// ★ 缓动追踪：服务端值一变（快进/后退/跳转/记录点）就记下起始差值，
			//   之后每帧打印「剩余差值」，直到收敛到 0.01 刻或 60 帧超时。
			//   用来验证「1 刻跳变到底有没有缓动、几帧到位」。
			int serNow = d.playhead();
			if (serNow != diagTrailSer) {
				diagTrailSer = serNow;
				diagTrailLeft = serNow - displayPlayhead;
				diagTrailFrames = 0;
				diagTrailActive = Math.abs(diagTrailLeft) > 0.05f;
				if (diagTrailActive) {
					LOGGER.info("[TimelineTrail] ▶ 开始 ser={} 显示={} 起始差={} 刻 playing={}",
							serNow, String.format("%.3f", displayPlayhead),
							String.format("%.3f", diagTrailLeft), d.playing());
				}
			} else if (diagTrailActive) {
				diagTrailFrames++;
				float trailLeft = serNow - displayPlayhead;
				LOGGER.info("[TimelineTrail]   帧{} 剩余差={} 刻 显示={}",
						diagTrailFrames, String.format("%.4f", trailLeft),
						String.format("%.3f", displayPlayhead));
				if (Math.abs(trailLeft) < 0.01f || diagTrailFrames >= 60) {
					LOGGER.info("[TimelineTrail] ■ 收敛 共 {} 帧", diagTrailFrames);
					diagTrailActive = false;
				}
			}
		}

		List<TimingEntry> timings = d.timings();
		// 无时间点时用播放头所在段参数作全局网格（sectionStart=0）
		TimingEntry fallback = new TimingEntry(0, d.bpm(), d.tpb(), d.bpb(), true);
		int ti = 0; // 当前段索引（timings 按 time 升序）
		int tFirst = (int) Math.floor(start);
		for (int t = tFirst; t <= end; t++) {
			int x = x1 + (int) ((t - start) * pxPerTick);
			if (x <= x1 || x >= x2) {
				continue;
			}
			// 推进到 t 所在段：最后一个 time<=t 的时间点
			while (ti + 1 < timings.size() && timings.get(ti + 1).time() <= t) {
				ti++;
			}
			TimingEntry tp = timings.isEmpty() ? fallback : timings.get(ti);
			int tpb = Math.max(1, tp.tpb());
			int bpb = Math.max(1, tp.bpb());
			int beatLen = tpb * bpb;
			int rel = t - tp.time();                 // 相对段首
			int r = ((rel % tpb) + tpb) % tpb;       // 拍内偏移
			if (rel % beatLen == 0) {
				graphics.fill(x - 2, timelineTop, x + 1, y2 - 1, withAlpha(COLOR_BAR, alpha));
			} else if (r == 0) {
				graphics.fill(x, timelineTop, Math.min(x + 2, x2), y2 - 1, withAlpha(COLOR_BEAT, alpha));
			} else {
				graphics.fill(x, timelineTop, Math.min(x + 2, x2), y2 - 1, withAlpha(rhythmColor(tpb, r), alpha));
			}
		}

		// ── 行 0：时间点 → 红/绿混凝土材质 ──
		for (TimingEntry tp : d.timings()) {
			int x = xFor(start, d.playhead(), pxPerTick, x1, x2, tp.time());
			if (x < 0) {
				continue;
			}
			Block b = tp.red() ? Blocks.CONCRETE.red() : Blocks.CONCRETE.green();
			drawBlock(graphics, b, x, timelineTop + 1, grid);
		}

		// ── 行 1：事件 → 淡蓝混凝土材质；多条指令的事件点右下角显示指令数量 ──
		for (EventEntry ev : d.events()) {
			int x = xFor(start, d.playhead(), pxPerTick, x1, x2, ev.time());
			if (x < 0) {
				continue;
			}
			drawBlock(graphics, Blocks.CONCRETE.lightBlue(), x, timelineTop + grid + 1, grid);
			if (ev.commandCount() >= 2) {
				drawCountTag(graphics, font, x, timelineTop + grid + 1, grid, ev.commandCount(), alpha);
			}
		}

		// ── 行 2-6：五种音符 ──
		// 先统计每类音符每刻(格子)的覆盖数，用于右下角数量角标（>=2 才显示）
		Map<Integer, Map<Integer, Integer>> perType = new HashMap<>();
		for (NoteEntry n : d.notes()) {
			int t0 = n.time();
			// 混凝土(3) 覆盖 [time, time+duration) 的每一格（持续 duration 刻），其余仅占 time 一格；
			// duration=0 也计入 time 一格，便于同一刻度重合的多个零时长混凝土显示数量角标
			int t1 = (n.type() == 3) ? Math.max(n.time(), n.time() + n.duration() - 1) : n.time();
			Map<Integer, Integer> m = perType.computeIfAbsent(n.type(), k -> new HashMap<>());
			for (int t = t0; t <= t1; t++) {
				m.merge(t, 1, Integer::sum);
			}
		}
		// ── 行分割线（每格高；先绘制，音符最后绘制保证在最上层）──
		for (int r = 0; r <= rows; r++) {
			int ly = timelineTop + r * grid;
			graphics.fill(x1 + 1, ly, x2 - 1, ly + 1, withAlpha(0xA8A8A8A8, alpha));
		}
		// ── 音符最后绘制：显示在最上层（覆盖行分割线）──
		for (NoteEntry n : d.notes()) {
			drawNote(graphics, n, start, d.playhead(), pxPerTick, x1, x2, timelineTop, grid);
		}
		// 数量角标：该行(类型)该格覆盖数 >= 2 才显示
		for (Map.Entry<Integer, Map<Integer, Integer>> e : perType.entrySet()) {
			int row = 2 + e.getKey();
			int cellY = timelineTop + row * grid + 1;
			for (Map.Entry<Integer, Integer> c : e.getValue().entrySet()) {
				int cnt = c.getValue();
				if (cnt < 2) {
					continue;
				}
				int x = xFor(start, d.playhead(), pxPerTick, x1, x2, c.getKey());
				if (x < 0) {
					continue;
				}
				drawCountTag(graphics, font, x, cellY, grid, cnt, alpha);
			}
		}

		// ── 时间范围选择（选择工具 + 蹲下右键设的入点/出点）：画在最上层，盖住刻度线/音符/角标（仅播放头在其上）──
		// 色带：左端格左缘 → 右端格右缘（+1 格，盖住最后一列），七行贯通；
		// 括号：括住七行的大中括号，画在色带**内侧**（左括号在左端刻度线右边、右括号在右端刻度线左边，不压刻度线）；
		//       方向由 min/max 决定 —— 第二次点的刻比第一次早时两边自动翻过来，始终把范围夹在中间
		boolean hasIn = d.rangeInSet();
		boolean hasOut = d.rangeOutSet();
		// ★ 刚设入点、还没拉出范围（出入点同刻）时：当作「只有入点」画 —— 否则两个括号重叠在同一刻，
		//   看起来像「出点已经被定下了」。播放头拉出去后（或定下出点）自然就画出点与色带。
		if (hasIn && hasOut && d.rangeIn() == d.rangeOut()) {
			hasOut = false;
		}
		if (hasIn || hasOut) {
			int rangeLo = (hasIn && hasOut) ? Math.min(d.rangeIn(), d.rangeOut()) : (hasIn ? d.rangeIn() : d.rangeOut());
			int rangeHi = (hasIn && hasOut) ? Math.max(d.rangeIn(), d.rangeOut()) : (hasIn ? d.rangeIn() : d.rangeOut());
			int rangeRawL = xRaw(start, pxPerTick, x1, rangeLo);
			int rangeRawR = xRaw(start, pxPerTick, x1, rangeHi) + grid; // +1 格：右端那一列整列也要盖住
			if (hasIn && hasOut) {
				int bandL = Math.max(x1, Math.min(x2, rangeRawL));
				int bandR = Math.max(x1, Math.min(x2, rangeRawR));
				if (bandR > bandL) {
					graphics.fill(bandL, timelineTop, bandR, y2 - 1, withAlpha(COLOR_RANGE, alpha));
				}
			}
			if (rangeRawL >= x1 && rangeRawL <= x2) {
				drawRangeBracket(graphics, rangeRawL, timelineTop, y2 - 1, grid * 2, false, COLOR_RANGE_BRACKET, alpha);
			}
			if (hasIn && hasOut && rangeRawR >= x1 && rangeRawR <= x2) {
				drawRangeBracket(graphics, rangeRawR, timelineTop, y2 - 1, grid * 2, true, COLOR_RANGE_BRACKET, alpha);
			}
		}

		// ── 播放头（粗黄绿，贯穿所有行，固定）──
		graphics.fill(playheadX - 1, timelineTop - 1, playheadX + 2, y2 - 1, withAlpha(0xFFCCFF33, alpha));
		graphics.fill(playheadX - 3, timelineTop - 3, playheadX + 4, timelineTop + 1, withAlpha(0xFFCCFF33, alpha));

		// ── 记录点（半透明播放头）：蹲下点击播放/暂停工具设的播放头位置，暂停会自动跳回这里 ──
		//  与真播放头同形状但半透明（约 40% 不透明度），一眼区分“会跳回去的位置”。
		if (d.recordSet()) {
			int recordX = xRaw(start, pxPerTick, x1, d.recordHead());
			if (recordX >= x1 && recordX <= x2) {
				int color = withAlpha(0xFF8CFFB0, alpha * 0.40f);
				graphics.fill(recordX - 1, timelineTop - 1, recordX + 2, y2 - 1, color);
				graphics.fill(recordX - 3, timelineTop - 3, recordX + 4, timelineTop + 1, color);
			}
		}
	}

	/** 音符 time 换算到 x；在窗口外返回 -1。 */
	private static int xFor(float start, int playhead, float pxPerTick, int x1, int x2, int time) {
		int x = x1 + (int) ((time - start) * pxPerTick);
		if (x < x1 || x > x2) {
			return -1;
		}
		return x;
	}

	/** 时间 → x（不裁剪，可为面板外）。 */
	private static int xRaw(float start, float pxPerTick, int x1, int time) {
		return x1 + (int) ((time - start) * pxPerTick);
	}

	/** 时间范围两端的“大中括号”：竖杆 + 顶/底两条横臂，上下两半各占 halfH 高、中间留大空隙。
	 *  right=false 画左括号（横臂朝右）、right=true 画右括号（横臂朝左）→ 两条相向把范围夹住。 */
	private static void drawRangeBracket(GuiGraphicsExtractor g, int x, int top, int bot, int halfH, boolean right, int color, float alpha) {
		int c = withAlpha(color, alpha);
		int h = Math.max(4, bot - top);
		int half = Math.min(halfH, Math.max(2, h / 2 - 1)); // 每半高度（不超过整高一半，保证中间仍有缝）
		int arm = 5;                       // 横臂长度
		int bar = 2;                       // 竖杆宽度
		// 括号画在色带内侧：左括号贴左端刻度线右侧；右括号再往右一点点（+1px）压到刻度线上
		int barL = right ? x - bar + 1 : x;
		int xa = right ? barL - arm : barL;
		int xb = right ? barL + bar : barL + bar + arm;
		int yb = bot - half;               // 下半起点
		g.fill(barL, top, barL + bar, top + half, c);  // 上半：竖杆（占 halfH 高）
		g.fill(xa, top, xb, top + bar, c);             // 上半：横臂（顶）
		g.fill(barL, yb, barL + bar, bot, c);          // 下半：竖杆（占 halfH 高）
		g.fill(xa, bot - bar, xb, bot, c);             // 下半：横臂（底）
	}

	/** 在格子右下角绘制小数量角标（类物品栏数字；白字带阴影，随 alpha 淡出）。 */
	private static void drawCountTag(GuiGraphicsExtractor g, Font font, int cellX, int cellY,
			int cellSize, int count, float alpha) {
		String s = Integer.toString(count);
		int tx = cellX + cellSize - font.width(s) - 1;
		int ty = cellY + cellSize - font.lineHeight + 1;
		if (ty < cellY) {
			ty = cellY;
		}
		g.text(font, s, tx, ty, withAlpha(0xFFFFFFFF, alpha));
	}

	private static void drawNote(GuiGraphicsExtractor g, NoteEntry n, float start, int playhead,
			float pxPerTick, int x1, int x2, int timelineTop, int grid) {
		int row = 2 + n.type();
		int yTop = timelineTop + row * grid + 1;
		if (n.type() == 3) { // 混凝土：长条，显示 [time, time+duration) 与窗口的交集，头出窗口也画可见部分
			Block b = concreteBlock(n.color());
			float x0 = x1 + (n.time() - start) * pxPerTick;
			// 最终宽度：持续时长>0 时最后一刻只显示半格（宽 = duration - 0.5 格），让长条尾部收窄；
			// 时长=0 时显示四分之一格（此前 xEnd=x0，宽度为 0 被过滤，导致不显示）
			float durW = n.duration() > 0 ? (n.duration() - 0.5f) : 0.25f;
			float xEnd = x0 + durW * pxPerTick;
			float visL = Math.max(x0, x1);
			float visR = Math.min(xEnd, x2);
			if (visR - visL >= 1f) {
				int dw = (int) (visR - visL);
				drawBlock(g, b, (int) visL, yTop, dw, grid - 1);
				if (n.selected()) {
					outlineSelection(g, (int) visL, yTop, dw, grid - 1, alpha);
				}
			}
			return;
		}
		int x = xFor(start, playhead, pxPerTick, x1, x2, n.time());
		if (x < 0) {
			return;
		}
		Block block = (n.type() == 4) ? glassBlock(n.color()) : noteBlock(n.type());
		if (block != null) {
			int nw = (x + grid > x2) ? (x2 - x) : grid;
			drawBlock(g, block, x, yTop, nw, grid - 1);
			if (n.selected()) {
				outlineSelection(g, x, yTop, nw, grid - 1, alpha);
			}
		}
		// 引导线（引导线连接）画下边缘亮条作提示
		if (n.followingPoint() && n.type() <= 2) {
			g.fill(x, yTop + grid - 3, x + grid, yTop + grid - 1, withAlpha(0xFF33FFCC, alpha));
		}
	}

	/** 选中音符黄色描边：比音符大一圈（向外扩 1px），画 1px 边框，绘制在音符上方。 */
	private static void outlineSelection(GuiGraphicsExtractor g, int x, int y, int w, int h, float alpha) {
		int c = withAlpha(0xFFFFFF00, alpha);
		g.fill(x - 1, y - 1, x + w + 1, y, c);         // 上边
		g.fill(x - 1, y + h, x + w + 1, y + h + 1, c); // 下边
		g.fill(x - 1, y - 1, x, y + h + 1, c);         // 左边
		g.fill(x + w, y - 1, x + w + 1, y + h + 1, c); // 右边
	}

	/** 画一个方块纹理，size×size（正方形）。失败回退灰色方块。 */
	private static void drawBlock(GuiGraphicsExtractor g, Block block, int x, int y, int size) {
		drawBlock(g, block, x, y, size, size);
	}

	/** 画一个方块纹理，w×h（可拉伸成长条）。失败回退灰色方块。 */
	private static void drawBlock(GuiGraphicsExtractor g, Block block, int x, int y, int w, int h) {
		try {
			Minecraft mc = Minecraft.getInstance();
			BlockState state = block.defaultBlockState();
			TextureAtlasSprite sprite = mc.getModelManager().getBlockStateModelSet().getParticleMaterial(state).sprite();
			// 用 color 作 tint，alpha 通道缩放纹理 → 闲置淡出时音符也随整体变半透明
			g.blitSprite(RenderPipelines.GUI_TEXTURED_PREMULTIPLIED_ALPHA, sprite, x, y, w, h, withAlpha(0xFFFFFFFF, alpha));
		} catch (Exception e) {
			g.fill(x, y, x + w, y + h, withAlpha(0xFF808080, alpha));
		}
	}

	/** 音符类型 0/1/2 对应方块：音符盒 / 木板 / 唱片机。 */
	private static Block noteBlock(int type) {
		switch (type) {
			case 0: return Blocks.NOTE_BLOCK;
			case 1: return Blocks.OAK_PLANKS;
			case 2: return Blocks.JUKEBOX;
			default: return null;
		}
	}

	/** 染料色号 1-16 对应染色混凝土方块。 */
	private static Block concreteBlock(int color) {
		if (color < 1 || color > 16) {
			return Blocks.STONE;
		}
		return CONCRETE[color - 1];
	}

	/** 染料色号 1-16 对应染色玻璃方块。 */
	private static Block glassBlock(int color) {
		if (color < 1 || color > 16) {
			return Blocks.GLASS;
		}
		return GLASS[color - 1];
	}

	/** 节奏染色：按拍内偏移 r 与 tpb，返回细分段颜色（重拍优先）。 */
	private static int rhythmColor(int tpb, int r) {
		if (tpb % 2 == 0 && r == tpb / 2) {
			return COLOR_2;
		}
		if (tpb % 3 == 0 && (r == tpb / 3 || r == 2 * tpb / 3)) {
			return COLOR_3;
		}
		if (tpb % 4 == 0 && (r == tpb / 4 || r == 3 * tpb / 4)) {
			return COLOR_4;
		}
		if (tpb % 6 == 0) {
			int s6 = tpb / 6;
			if (r % s6 == 0) {
				return COLOR_6;
			}
		}
		if (tpb % 8 == 0) {
			int s8 = tpb / 8;
			if (r % s8 == 0) {
				return COLOR_8;
			}
		}
		if (tpb % 12 == 0) {
			int s12 = tpb / 12;
			if (r % s12 == 0) {
				return COLOR_12;
			}
		}
		return COLOR_DEF;
	}
}
