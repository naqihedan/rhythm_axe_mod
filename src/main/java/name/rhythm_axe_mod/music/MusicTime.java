package name.rhythm_axe_mod.music;

import java.util.Optional;
import java.util.ArrayList;
import name.rhythm_axe_mod.TickrateState;
import name.rhythm_axe_mod.TickrateSync;
import name.rhythm_axe_mod.mixin.MinecraftServerAccessor;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.CommandStorage;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.ReadOnlyScoreInfo;
import net.minecraft.world.scores.ScoreHolder;

/**
 * /playmusic 的 tick→毫秒 换算。
 *
 * 规则（见《工具组件.md》音频播放控件）：
 * 1. 正在编辑谱面（storage rhythm_axe:maps.editor 中 active=1 且有 mapid）且该谱面
 *    timing_points 非空 → 按时间点分段换算（BPM 可变，每刻毫秒 = 60000/(bpm×tpb)）；
 * 2. 否则回退：ms = tick × 当前服务端 mspt（未编辑时 20tps → 1tick=50ms）。
 *
 * storage 读取用 26.x 公开 API MinecraftServer.getCommandStorage()，无需 mixin。
 * 任何存储异常/数据缺失都静默回退到 mspt，保证 playmusic 永远可用。
 *
 * 另：{@link #gamePlayheadMs} 给「音乐对齐游戏」提供游戏播放头毫秒
 * （编辑器试玩 = maps.editor.playhead；正式游玩 = play_state.time），见《设置.md》对齐开关。
 */
public final class MusicTime {
	private static final Identifier EDITOR_STORAGE = Identifier.parse("rhythm_axe:maps.editor");
	/** 游玩的运行存储（开局从谱面拷贝，含 timing_points）与计分板（time = 音乐时间轴刻） */
	private static final Identifier RUNTIME_STORAGE = Identifier.parse("rhythm_axe:runtime");
	private static final String PLAY_OBJECTIVE = "play_state";
	private static final double MAX_MS = 2_000_000_000.0;

	private MusicTime() {
	}

	public record Result(int startMs, boolean fromTimingPoints) {
	}

	public static Result convert(CommandSourceStack source, int startTick) {
		MinecraftServer server = source.getServer();
		try {
			CommandStorage storage = server.getCommandStorage();
			CompoundTag editor = storage.get(EDITOR_STORAGE);
			if (editor != null && editor.getBooleanOr("active", false) && editor.contains("mapid")) {
				String mapid = editor.getStringOr("mapid", "");
				if (!mapid.isEmpty()) {
					// 编辑器播放的是工作副本（history[history_cursor]，未保存的编辑内容）→ 优先用它
					// （与编辑器 tickrate_ 读同一数据源，所见即所得；正式存储 maps.<mapid> 是上次保存的旧版本）
					Optional<ListTag> tps = workingCopyTimingPoints(editor);
					if (tps.isEmpty() || tps.get().isEmpty()) {
						// 工作副本无时间点（新谱面未建/无）→ 回退正式存储
						CompoundTag map = storage.get(Identifier.parse("rhythm_axe:maps." + mapid));
						tps = map == null ? Optional.empty() : map.getList("timing_points");
					}
					if (tps.isPresent() && !tps.get().isEmpty()) {
						double ms = piecewise(tps.get(), startTick, mapMusicOffsetMs(server));
						if (ms >= 0) {
							return new Result((int) Math.min(ms, MAX_MS), true);
						}
					}
				}
			}
		} catch (Exception ignored) {
			// 存储数据异常 → 回退 mspt
		}
		float msPerTick = server.tickRateManager().millisecondsPerTick();
		return new Result((int) Math.min((float) startTick * msPerTick, (float) MAX_MS), false);
	}

	/**
	 * **游戏播放头毫秒**（「音乐对齐游戏」的目标位置）：
	 * - 正在编辑谱面（maps.editor.active=1）→ 编辑器播放头（playhead 刻），时间点取编辑工作副本；
	 * - 正在游玩谱面（play_state.is_running=1）→ 歌曲时间轴（play_state.time 刻），
	 *   时间点取运行存储 {@code rhythm_axe:runtime.timing_points}（开局从谱面拷贝，与 tick rate 同源）；
	 * - 都不在 / 对齐开关关闭 / 音乐尚未开始（time&lt;0）/ 读取异常 → 返回 -1（调用方跳过对齐）。
	 *
	 * 开关 = options 计分板 {@code audio_align}（编辑器试玩与正式游玩**共用同一个开关**；
	 * 0=关，缺失或其它值=开，见《设置.md》）。
	 */
	public static int gamePlayheadMs(MinecraftServer server) {
		try {
			if (!alignEnabled(server)) {
				return -1;
			}
			return gamePlayheadMsNoSwitch(server);
		} catch (Exception ignored) {
			return -1;
		}
	}

	/**
	 * 同 {@link #gamePlayheadMs} 但**不看对齐开关**（★ 2026-10-28 新增）。
	 *
	 * <p>用途：「谱面音乐偏移」的正值（音乐延后）需要客户端**预卷静音**——等播放头走到
	 * 「偏移量」所在时刻再起声。这个等待必须能读到播放头，而播放头读取原本被
	 * `audio_align` 开关整体挡住（关掉对齐就连播放头都拿不到）。所以这里把开关判定拆出去：
	 * 对齐用 {@link #gamePlayheadMs}（受开关管），预卷用本方法（不受开关管）。
	 */
	public static int gamePlayheadMsNoSwitch(MinecraftServer server) {
		try {
			boolean editing = editorActive(server);
			int tick = editing ? editorPlayheadTick(server) : playTick(server);
			if (tick < 0) {
				return -1;   // 游玩：time<0 表示音乐还没开始，没有可对齐的目标
			}
			return clampMs(headMs(server, tick));
		} catch (Exception ignored) {
			return -1;
		}
	}

	/** 「音乐对齐游戏」开关（options 计分板 {@code audio_align}；0=关，缺失/其它=开）。 */
	public static boolean alignEnabled(MinecraftServer server) {
		return optionEnabled(server, "audio_align");
	}

	/**
	 * **「音乐本该落后播放头多少毫秒」**（★ 2026-11-04）：全局偏移 + 谱面偏移（正 = 音乐延后）。
	 *
	 * <p>服务端粗粒度诊断 `[MusicSync]` 需要它，否则判据永远错：测出的 `delta = 出声 − 播放头`
	 * 本身**包含**「谱面/全局偏移要求的延后」。mobilys（`music_offset=516`）实测 `delta ≈ −480ms`，
	 * 若直接拿 `|delta| > 150` 当异常判据，就会**每 5 秒刷一行**（看起来像"频繁 sync"，其实完全正常）。
	 * 必须比较 `|delta + 期望延后|`（即真正的偏差）。
	 *
	 * <p>注意这里**不含相位项与变速补偿**（那两项是客户端侧、需要相位/速度信息）：
	 * 服务端只做粗粒度兜底，容忍窗口本来就在百毫秒级，差一个刻无妨。
	 */
	public static int expectedDeferMs(MinecraftServer server) {
		int total = 0;
		try {
			Objective obj = server.getScoreboard().getObjective("options");
			if (obj != null) {
				ReadOnlyScoreInfo info = server.getScoreboard()
						.getPlayerScoreInfo(ScoreHolder.forNameOnly("music_offset"), obj);
				if (info != null) {
					total += (int) info.value();
				}
			}
		} catch (Exception ignored) {
			// 全局偏移读不到 → 按 0
		}
		total += mapMusicOffsetMs(server);
		return total;
	}

	/**
	 * 游戏播放头（刻）—— 编辑器播放头优先，其次游玩歌曲时间轴（{@code play_state.time}）；
	 * 都没有返回 {@link Integer#MIN_VALUE}。供诊断日志用（游玩的 time 可能为负 = 音乐尚未开始）。
	 */
	public static int gamePlayhead(MinecraftServer server) {
		if (editorActive(server)) {
			return editorPlayheadTick(server);
		}
		return playTick(server);
	}

	/**
	 * **谱面音乐偏移**（毫秒，★ 2026-10-28 新增；正 = 音乐延后，负数按 0 处理）。
	 *
	 * <p>与 options 计分板的「全局音乐偏移」({@code music_offset}) **同符号、独立叠加**：
	 * 本值是**谱面数据**的一部分（所有玩家一致，谱师对音频本身的对齐），
	 * 全局值是**玩家设备延迟补偿**（每人可不同）。
	 *
	 * <p>读取优先级（与 {@link #gamePlayheadMs} 同一套「编辑器优先、其次游玩」上下文判定）：
	 * <ol>
	 *   <li>正在编辑 → {@code maps.editor.panel_temp.music_offset}（谱面设置面板打开着 ⇒ 用**未保存的暂存值**，
	 *       这样边听边点 ± 能立刻听到效果）；</li>
	 *   <li>其次 → {@code maps.editor.history[history_cursor].music_offset}（工作副本）；</li>
	 *   <li>正在游玩 → {@code rhythm_axe:runtime.music_offset}（开局从谱面 merge 进来）；</li>
	 *   <li>都不在 / 字段缺失 / 异常 → 0（不偏移）。</li>
	 * </ol>
	 */
	public static int mapMusicOffsetMs(MinecraftServer server) {
		try {
			CompoundTag editor = server.getCommandStorage().get(EDITOR_STORAGE);
			if (editor != null && editor.getBooleanOr("active", false)) {
				// ① 面板设置暂存值（未保存也生效，便于实时试听）
				Optional<CompoundTag> panel = editor.getCompound("panel_temp");
				if (panel.isPresent() && panel.get().contains("music_offset")) {
					return Math.max(0, panel.get().getIntOr("music_offset", 0));
				}
				// ② 工作副本（已保存/已确认的值）
				Optional<ListTag> history = editor.getList("history");
				if (history.isPresent()) {
					ListTag list = history.get();
					int cursor = editor.getIntOr("history_cursor", 0);
					if (cursor >= 0 && cursor < list.size()) {
						CompoundTag snapshot = list.getCompoundOrEmpty(cursor);
						if (snapshot.contains("music_offset")) {
							return Math.max(0, snapshot.getIntOr("music_offset", 0));
						}
					}
				}
			}
			// ③ 正在游玩才读 runtime（★ 否则会捡到**上一局的残留值**：end_of_game 不清 runtime，
			//    大厅【▶ 预览】里读到的会是上一张谱面的 music_offset，听起来偏移无故生效）
			if (playTick(server) != Integer.MIN_VALUE) {
				CompoundTag runtime = server.getCommandStorage().get(RUNTIME_STORAGE);
				if (runtime != null && runtime.contains("music_offset")) {
					return Math.max(0, runtime.getIntOr("music_offset", 0));
				}
			}
		} catch (Exception ignored) {
			// 存储异常 → 不偏移
		}
		return 0;
	}

	/**
	 * 播放头刻 → 毫秒（按当前处于编辑器还是游玩自动选时间点来源，忽略对齐开关）。
	 * 诊断日志用；对齐目标请走 {@link #gamePlayheadMs}。
	 */
	public static double headMs(MinecraftServer server, int tick) {
		return editorActive(server) ? msAtTick(server, tick) : playMsAtTick(server, tick);
	}

	/** 是否正在编辑谱面（maps.editor.active）。 */
	private static boolean editorActive(MinecraftServer server) {
		try {
			CompoundTag editor = server.getCommandStorage().get(EDITOR_STORAGE);
			return editor != null && editor.getBooleanOr("active", false);
		} catch (Exception ignored) {
			return false;
		}
	}

	/** 编辑器播放头（刻）。 */
	private static int editorPlayheadTick(MinecraftServer server) {
		try {
			CompoundTag editor = server.getCommandStorage().get(EDITOR_STORAGE);
			return editor == null ? 0 : editor.getIntOr("playhead", 0);
		} catch (Exception ignored) {
			return 0;
		}
	}

	/**
	 * 游玩歌曲时间轴的当前刻（{@code play_state.time}）。
	 * 未在游玩（is_running≠1）/ 读取异常 → {@link Integer#MIN_VALUE}。
	 * 注意刻可以是负数（time 起点 = min(0, 最早出生) - 1），音乐起点是 time==0。
	 */
	private static int playTick(MinecraftServer server) {
		try {
			Objective obj = server.getScoreboard().getObjective(PLAY_OBJECTIVE);
			if (obj == null) {
				return Integer.MIN_VALUE;
			}
			ReadOnlyScoreInfo running = server.getScoreboard()
					.getPlayerScoreInfo(ScoreHolder.forNameOnly("is_running"), obj);
			if (running == null || running.value() != 1) {
				return Integer.MIN_VALUE;
			}
			ReadOnlyScoreInfo time = server.getScoreboard()
					.getPlayerScoreInfo(ScoreHolder.forNameOnly("time"), obj);
			return time == null ? Integer.MIN_VALUE : time.value();
		} catch (Exception ignored) {
			return Integer.MIN_VALUE;
		}
	}

	/**
	 * 游玩刻→毫秒：时间点取运行存储 {@code rhythm_axe:runtime.timing_points}（与 tick rate 同源）；
	 * 无时间点 / 数据异常 → 回退 tick×当前 mspt。
	 */
	private static double playMsAtTick(MinecraftServer server, int tick) {
		try {
			CompoundTag runtime = server.getCommandStorage().get(RUNTIME_STORAGE);
			if (runtime != null) {
				Optional<ListTag> tps = runtime.getList("timing_points");
				if (tps.isPresent() && !tps.get().isEmpty()) {
					double ms = piecewise(tps.get(), tick, mapMusicOffsetMs(server));
					if (ms >= 0) {
						return ms;
					}
				}
			}
		} catch (Exception ignored) {
			// 回退 mspt
		}
		return tick * server.tickRateManager().millisecondsPerTick();
	}

	/** 对齐开关：options 计分板 &lt;holder&gt;（0=关；缺失或 options 未初始化=开）。 */
	private static boolean optionEnabled(MinecraftServer server, String holder) {
		try {
			Objective obj = server.getScoreboard().getObjective("options");
			if (obj == null) {
				return true;
			}
			ReadOnlyScoreInfo info = server.getScoreboard()
					.getPlayerScoreInfo(ScoreHolder.forNameOnly(holder), obj);
			return info == null || info.value() != 0;
		} catch (Exception e) {
			return true;
		}
	}

	/** 毫秒钳到 int 安全范围。 */
	private static int clampMs(double ms) {
		return (int) Math.min(ms, MAX_MS);
	}

	/**
	 * 用调用方**自己缓存**的时间点列表做分段换算（避免每刻重读 storage：{@code getList} 是深拷贝）。
	 * tps 为空/异常时回退 {@code tick × fallbackMsPerTick}。
	 */
	public static double msAtTick(ListTag tps, int tick, double fallbackMsPerTick, int offset) {
		if (tps != null && !tps.isEmpty()) {
			double ms = piecewise(tps, tick, offset);
			if (ms >= 0) {
				return ms;
			}
		}
		return tick * fallbackMsPerTick;
	}

	/**
	 * 与 {@link #convert} 同一套规则的 tick→毫秒（不依赖 CommandSourceStack，供诊断/服务端逻辑用）。
	 * 优先工作副本时间点分段换算；回退 tick×当前 mspt。
	 */
	public static double msAtTick(MinecraftServer server, int tick) {
		try {
			CommandStorage storage = server.getCommandStorage();
			CompoundTag editor = storage.get(EDITOR_STORAGE);
			if (editor != null && editor.getBooleanOr("active", false) && editor.contains("mapid")) {
				Optional<ListTag> tps = workingCopyTimingPoints(editor);
				if (tps.isEmpty() || tps.get().isEmpty()) {
					String mapid = editor.getStringOr("mapid", "");
					if (!mapid.isEmpty()) {
						CompoundTag map = storage.get(Identifier.parse("rhythm_axe:maps." + mapid));
						tps = map == null ? Optional.empty() : map.getList("timing_points");
					}
				}
				if (tps.isPresent() && !tps.get().isEmpty()) {
					double ms = piecewise(tps.get(), tick, mapMusicOffsetMs(server));
					if (ms >= 0) {
						return ms;
					}
				}
			}
		} catch (Exception ignored) {
			// 回退 mspt
		}
		return tick * server.tickRateManager().millisecondsPerTick();
	}

	/** 从编辑工作副本（maps.editor.history[history_cursor]）取 timing_points，没有则空。 */
	private static Optional<ListTag> workingCopyTimingPoints(CompoundTag editor) {
		Optional<ListTag> history = editor.getList("history");
		if (history.isEmpty()) {
			return Optional.empty();
		}
		int cursor = editor.getIntOr("history_cursor", 0);
		ListTag list = history.get();
		if (cursor < 0 || cursor >= list.size()) {
			return Optional.empty();
		}
		CompoundTag snapshot = list.getCompoundOrEmpty(cursor);
		return snapshot.getList("timing_points");
	}

    // CommandStorage 的 NBT 可原地修改，缓存独立快照，避免相同游标下撤销/替换读到旧值。
    private static ListTag cached;
    private static int cachedOffset;
    private static TimingGrid grid;

    public static synchronized TimingGrid timeline(ListTag list, int offset) {
        if (list == null || list.isEmpty()) return null;
        if (offset == cachedOffset && list.equals(cached)) return grid;
        var points = TimingData.read(list, offset);
        cached = list.copy();
        cachedOffset = offset;
        try {
            grid = new TimingGrid(points);
        } catch (IllegalArgumentException e) {
            name.rhythm_axe_mod.RhythmAxeMod.LOGGER.warn("时间轴无效，回退原始 BPM：{}", e.getMessage());
            grid = null;
            var plain = points.stream().map(p -> TimingGrid.Point.plain(p.tick(), p.bpm(), p.tpb())).toList();
            try { grid = new TimingGrid(plain); } catch (IllegalArgumentException ignored) {}
        }
        return grid;
    }

    private static double piecewise(ListTag list, int tick, int offset) {
        TimingGrid g = timeline(list, offset);
        return g == null ? -1 : g.millis(Math.max(0, tick));
    }

    /** 数据包推进播放头后，仅在实际刻速改变时更新服务端和客户端。 */
    public static void applyTiming(MinecraftServer server) {
        CompoundTag editor = server.getCommandStorage().get(EDITOR_STORAGE);
        boolean editing = editor.getBooleanOr("active", false);
        if (editing && !editor.getBooleanOr("playing", false)) return;
        int tick = editing ? editorPlayheadTick(server) : playTick(server);
        if (tick < 0) return;
        var points = editing ? workingCopyTimingPoints(editor)
                : server.getCommandStorage().get(RUNTIME_STORAGE).getList("timing_points");
        TimingGrid g = timeline(points.orElse(null), mapMusicOffsetMs(server));
        if (g == null || !g.corrected()) return;
        double speed = editing ? editor.getDoubleOr("play_speed", 1) : 1;
        float rate = (float) (1000 * speed / g.mspt(tick));
        var manager = server.tickRateManager();
        if (!(rate >= 1 && rate <= 1000) || Math.abs(manager.tickrate() - rate) < 0.00001f) return;
        long before = manager.nanosecondsPerTick();
        manager.setTickRate(rate);
        var clock = (MinecraftServerAccessor) server;
        clock.setNextTickTimeNanos(clock.getNextTickTimeNanos() + manager.nanosecondsPerTick() - before);
        TickrateState.setClientTickRate(rate);
        TickrateSync.broadcast(server, rate);
    }
}
