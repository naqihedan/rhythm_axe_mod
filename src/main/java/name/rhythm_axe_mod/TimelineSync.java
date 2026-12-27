package name.rhythm_axe_mod;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import name.rhythm_axe_mod.music.MusicTime;
import name.rhythm_axe_mod.networking.TimelinePayloads;
import name.rhythm_axe_mod.networking.TimelinePayloads.EventEntry;
import name.rhythm_axe_mod.networking.TimelinePayloads.NoteEntry;
import name.rhythm_axe_mod.networking.TimelinePayloads.ShowPayload;
import name.rhythm_axe_mod.networking.TimelinePayloads.TimingEntry;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.CommandStorage;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.ReadOnlyScoreInfo;
import net.minecraft.world.scores.ScoreHolder;

/**
 * 编辑器可视化时间轴（mod 版）服务端数据推送。
 *
 * 由数据包侧 options 计分板 {@code editor_timeline_gui} 控制开关（编辑器进入置 1、退出置 0）。
 * 每游戏刻：
 *  - gui>0：读取谱面工作副本 maps.editor.history[history_cursor]，裁剪出播放头附近窗口，
 *    若数据有变化（播放中每刻、暂停时快进/快退/编辑都会变）则打包 ShowPayload 推给编辑玩家；
 *  - gui 从开转关：给所有在线玩家发 HidePayload 清理客户端残留。
 *
 * 变化检测键 = (playing, playhead, history_cursor)：播放中 playhead 每刻变→每刻推；
 * 暂停时快进/快退 playhead 变、编辑/撤销重做 history_cursor 变→再推；暂停静止→不推（省资源）。
 */
public final class TimelineSync {
	private static final Identifier EDITOR_STORAGE = Identifier.parse("rhythm_axe:maps.editor");

	/**
	 * 「刻→毫秒」结果写给数据包（数据包侧主菜单要显示同一口径的音乐进度）：
	 * {@code rhythm_axe:editor_time.head_ms / end_ms}（毫秒；end_ms < 0 = 结尾未定义）。
	 * 用独立 storage：不与数据包自己的 {@code rhythm_axe:editor.runtime} 混用，也就不必读-改-写。
	 */
	private static final Identifier TIME_STORAGE = Identifier.parse("rhythm_axe:editor_time");

	/** 工作副本时间点缓存（{@code getList} 是深拷贝，不能每刻重读）与它对应的游标/内容版本。 */
	private static ListTag cachedTimingPoints;
	private static boolean cachedHasEndTime;
	private static int cachedEndTime;
	private static int cachedTpsCursor = Integer.MIN_VALUE;
	private static int cachedTpsContentVer = Integer.MIN_VALUE;

	/** 编辑者 tag：数据包侧 editor/coop/join 打上、leave/exit 摘掉；时间轴 HUD 的推送目标 = 所有带它的人。 */
	private static final String EDITOR_TAG = "editor_active";

	// 上次推送状态（变化检测）
	private static boolean initialized;
	private static int lastPlayhead;
	private static int lastCursor;
	private static float lastPlaySpeed;
	private static int lastNoteSpeed;
	private static int lastUnsaved;
	private static int lastContentVer;
	private static String lastSelectionFp = "";
	private static String lastRangeFp = "";
	/** 记录点指纹（"-" = 未设；"r<刻>" = 已设在该刻）—— 设点/清除时立即推一次。 */
	private static String lastRecordFp = "";
	private static boolean wasOn;
	private static int windowLen = 64;
	private static int lastLoggedGui = -1;

	private TimelineSync() {
	}

	/** 客户端上报的显示区间长度。 */
	public static void setWindowLen(int len) {
		windowLen = Math.max(8, len);
	}

	/** 服务端（重）启动时重置变化检测与推送状态：
	 *  重进存档后 maps.editor 持久化仍在，但客户端 HUD 状态可能已被清（或上次 wasOn 残留），
	 *  若不重置 initialized，首刻 changed=false 会不推送 → 时间轴不出现。重置后首刻必推一次。 */
	private static void resetForServerStart() {
		initialized = false;
		wasOn = false;
		lastPlayhead = 0;
		lastCursor = 0;
		lastPlaySpeed = 1.0f;
		lastNoteSpeed = 0;
		lastUnsaved = 0;
		lastContentVer = 0;
		lastSelectionFp = "";
		lastRangeFp = "";
		lastRecordFp = "";
		lastLoggedGui = -1;
	}

	public static void register() {
		ServerLifecycleEvents.SERVER_STARTED.register(server -> resetForServerStart());
		ServerTickEvents.END_SERVER_TICK.register(server -> tick(server));
	}

	private static void tick(MinecraftServer server) {
		int gui = readGuiToggle(server);
		boolean on = gui > 0;
		if (gui != lastLoggedGui) {
			lastLoggedGui = gui;
		}
		if (on) {
			wasOn = true;
			CommandStorage storage = server.getCommandStorage();
			CompoundTag editor = storage.get(EDITOR_STORAGE);
			if (editor != null && editor.getBooleanOr("active", false)) {
				// 变化检测：播放中每刻、暂停时快进/快退/编辑/调速才推；暂停静止不推（省性能）
				boolean playing = editor.getBooleanOr("playing", false);
				int playhead = editor.getIntOr("playhead", 0);
				int cursor = editor.getIntOr("history_cursor", 0);
				float playSpeed = f(editor, "play_speed", 1.0f);
				int noteSpeed = readNoteSpeed(server);
				int unsaved = Math.abs(cursor - editor.getIntOr("saved_cursor", 0));
				// 未保存编辑数显示上限：达历史上限-1 时记为(上限-2)+（历史上限 = options.editor_history_limit，默认 50）
				int historyLimit = Math.max(1, readHistoryLimit(server));
				boolean unsavedCapped = unsaved >= historyLimit - 1;
				int unsavedDisplay = unsavedCapped ? Math.max(0, historyLimit - 2) : unsaved;
				int contentVer = editor.getIntOr("content_ver", 0);
				// —— 编辑器内「刻 → 毫秒」（音乐进度 / 时间轴信息行用）——
				// 口径：按工作副本时间点分段换算（每刻 = 60000/(bpm×tpb) ms）。⚠️ 编辑器内 tick rate 随时间点变，
				// 所以**1 刻 ≠ 50ms**；大厅预览（无 tick rate 调整、20tps）才按固定 50ms/刻，两个口径千万别混用。
				// 时间点列表只在游标/内容版本变化时重读（getList 是深拷贝，每刻读会拖慢），毫秒则每刻现算。
				int headMs = -1;
				int endMs = -1;
				try {
					if (cursor != cachedTpsCursor || contentVer != cachedTpsContentVer) {
						cachedTpsCursor = cursor;
						cachedTpsContentVer = contentVer;
						CompoundTag tpsSnap = currentSnapshot(editor);
						cachedTimingPoints = tpsSnap.getList("timing_points").orElse(null);
						cachedEndTime = tpsSnap.getIntOr("end_time", 0);
						cachedHasEndTime = tpsSnap.contains("end_time");
					}
					double msPerTickNow = server.tickRateManager().millisecondsPerTick();
					headMs = msToInt(MusicTime.msAtTick(cachedTimingPoints, playhead, msPerTickNow, MusicTime.mapMusicOffsetMs(server)));
					endMs = cachedHasEndTime
							? msToInt(MusicTime.msAtTick(cachedTimingPoints, cachedEndTime, msPerTickNow, MusicTime.mapMusicOffsetMs(server))) : -1;
					writeRuntime(storage, headMs, endMs);
				} catch (Exception ignored) {
					// 读取异常 → headMs/endMs 保持 -1，客户端退化为不显示具体位置
				}
				// content_ver：编辑器数据保存/修改时自增（数据包在确认保存处 bump），
				// 用于在 cursor/playhead/playing/speed 都不变时也强制刷新（如音符属性面板保存）。
				// selection_fp：选中音符集合变化（选中/取消/清空）→ 刷新让客户端画黄色选中描边。
				String selFp = selectionFingerprint(collectSelectedIds(editor));
				String rangeFp = rangeFingerprint(editor);
				// 记录点（蹲下点击播放/暂停工具设的播放头刻数，数据包写在 maps.editor.record_head）
				String recordFp = editor.contains("record_head") ? ("r" + editor.getIntOr("record_head", 0)) : "-";
				boolean changed = !initialized || playing || playhead != lastPlayhead
						|| cursor != lastCursor || playSpeed != lastPlaySpeed
						|| noteSpeed != lastNoteSpeed || unsaved != lastUnsaved
						|| contentVer != lastContentVer || !selFp.equals(lastSelectionFp)
						|| !rangeFp.equals(lastRangeFp) || !recordFp.equals(lastRecordFp);
				if (changed) {
					ShowPayload payload = buildPayload(editor, noteSpeed, unsavedDisplay, unsavedCapped, headMs, endMs);
					sendShow(server, payload);
				}
				initialized = true;
				lastPlayhead = playhead;
				lastCursor = cursor;
				lastPlaySpeed = playSpeed;
				lastNoteSpeed = noteSpeed;
				lastUnsaved = unsaved;
				lastContentVer = contentVer;
				lastSelectionFp = selFp;
				lastRangeFp = rangeFp;
				lastRecordFp = recordFp;
			}
		} else if (wasOn) {
			// 开关关闭/编辑器退出 → 清理所有客户端
			wasOn = false;
			initialized = false;
			for (ServerPlayer player : server.getPlayerList().getPlayers()) {
				ServerPlayNetworking.send(player, new TimelinePayloads.HidePayload());
			}
		}
	}

	/** 读取 options 计分板 editor_timeline_gui 值（无分返回 0）。 */
	private static int readGuiToggle(MinecraftServer server) {
		try {
			Objective obj = server.getScoreboard().getObjective("options");
			if (obj == null) {
				return 0;
			}
			ReadOnlyScoreInfo info = server.getScoreboard()
					.getPlayerScoreInfo(ScoreHolder.forNameOnly("editor_timeline_gui"), obj);
			return info == null ? 0 : info.value();
		} catch (Exception e) {
			return 0;
		}
	}

	/**
	 * 读取 options 计分板 editor_note_speed（**编辑器**音符流速，时间轴状态栏显示 "1.0x 16" 里的 16；
	 * 无分返回 16 默认）。
	 * ★ 2026-10-17：编辑器流速已与游玩流速（options.note_speed）分开，这里必须读编辑器那份。
	 */
	private static int readNoteSpeed(MinecraftServer server) {
		try {
			Objective obj = server.getScoreboard().getObjective("options");
			if (obj == null) {
				return 16;
			}
			ReadOnlyScoreInfo info = server.getScoreboard()
					.getPlayerScoreInfo(ScoreHolder.forNameOnly("editor_note_speed"), obj);
			if (info == null || info.value() <= 0) {
				return 16;
			}
			return info.value();
		} catch (Exception e) {
			return 16;
		}
	}

	/** 读取 options 计分板 editor_history_limit（撤销历史上限；无分返回 50 默认）。 */
	private static int readHistoryLimit(MinecraftServer server) {
		try {
			Objective obj = server.getScoreboard().getObjective("options");
			if (obj == null) {
				return 50;
			}
			ReadOnlyScoreInfo info = server.getScoreboard()
					.getPlayerScoreInfo(ScoreHolder.forNameOnly("editor_history_limit"), obj);
			if (info == null || info.value() <= 0) {
				return 50;
			}
			return info.value();
		} catch (Exception e) {
			return 50;
		}
	}

	/** NBT float 安全读取（26.x getFloat 返回 Optional<Float>）。 */
	private static float f(CompoundTag tag, String key, float def) {
		return tag.getFloat(key).orElse(def);
	}

	/**
	 * 把谱面 title 解析成纯文本，支持三种存储形态（与数据包 utilization/title_comp 一致）：
	 *  - JSON 文本组件字符串：{"text":"A"} / [{"text":"A"},{"text":"B"}] / "新手教程"
	 *  - 裸纯文本：如 测试谱面
	 *  - 复合/列表 NBT：如逐字渐变标题 {text:"G",extra:[{text:"O"},...]}
	 * 复合/列表一律交给原版组件解析器，能完整拼出 extra；旧实现只取 text，渐变标题只会显示第一个字。
	 */
	private static String resolveTitle(CompoundTag snapshot) {
		if (!snapshot.contains("title")) {
			return "";
		}
		// 1) 字符串：JSON 组件串走 JSON 解析；裸纯文本原样返回
		String raw = snapshot.getStringOr("title", "");
		if (!raw.isEmpty()) {
			return resolveTextString(raw);
		}
		// 2) 复合/列表 NBT → 原版组件解析（失败退回手工拼接）
		net.minecraft.nbt.Tag tag = snapshot.get("title");
		if (tag == null) {
			return "";
		}
		try {
			Component comp = ComponentSerialization.CODEC.parse(NbtOps.INSTANCE, tag).result().orElse(null);
			if (comp != null) {
				return comp.getString();
			}
		} catch (Exception ignored) {
		}
		return plainText(tag);
	}

	/** JSON 文本组件字符串 → 纯文本；解析不出来或本来就是裸纯文本则原样返回。 */
	private static String resolveTextString(String raw) {
		String t = raw.trim();
		if (t.isEmpty()) {
			return "";
		}
		char c0 = t.charAt(0);
		if (c0 == '{' || c0 == '[' || c0 == '"') {
			try {
				JsonElement json = JsonParser.parseString(t);
				Component comp = ComponentSerialization.CODEC.parse(JsonOps.INSTANCE, json).result().orElse(null);
				if (comp != null) {
					return comp.getString();
				}
			} catch (Exception ignored) {
				// 非法 JSON → 按纯文本处理
			}
			if (c0 == '"') {
				return unquote(t);
			}
		}
		return t;
	}

	/** 兜底：手工从复合/列表 NBT 拼纯文本（text + extra），仅在原版组件解析不可用时使用。 */
	private static String plainText(net.minecraft.nbt.Tag tag) {
		if (tag instanceof CompoundTag ct) {
			StringBuilder sb = new StringBuilder(ct.getStringOr("text", ""));
			net.minecraft.nbt.Tag extra = ct.get("extra");
			if (extra != null) {
				sb.append(plainText(extra));
			}
			return sb.toString();
		}
		if (tag instanceof ListTag lt) {
			StringBuilder sb = new StringBuilder();
			for (net.minecraft.nbt.Tag el : lt) {
				sb.append(plainText(el));
			}
			return sb.toString();
		}
		return "";
	}

	/** 去除 JSON 字符串两端引号并反转义（\n \t \" \\ 等）。 */
	private static String unquote(String s) {
		StringBuilder sb = new StringBuilder();
		int i = 1;
		int end = s.length() - 1;
		while (i < end) {
			char c = s.charAt(i);
			if (c == '\\' && i + 1 < end) {
				char n = s.charAt(i + 1);
				switch (n) {
					case 'n' -> sb.append('\n');
					case 't' -> sb.append('\t');
					case 'r' -> sb.append('\r');
					case '\\' -> sb.append('\\');
					default -> sb.append(n);
				}
				i += 2;
			} else {
				sb.append(c);
				i++;
			}
		}
		return sb.toString();
	}

	/** 毫秒 → int（负数/超范围钳制）。 */
	private static int msToInt(double ms) {
		return (int) Math.min(Math.max(ms, 0), Integer.MAX_VALUE);
	}

	/** 把「刻→毫秒」结果写进 {@link #TIME_STORAGE}，供数据包侧主菜单显示音乐进度。 */
	private static void writeRuntime(CommandStorage storage, int headMs, int endMs) {
		try {
			CompoundTag tag = new CompoundTag();
			tag.putInt("head_ms", headMs);
			tag.putInt("end_ms", endMs);
			storage.set(TIME_STORAGE, tag);
		} catch (Exception ignored) {
		}
	}

	/** 从 maps.editor 构造窗口 ShowPayload。异常一律返回最小空数据，保证不崩。 */
	private static ShowPayload buildPayload(CompoundTag editor, int noteSpeed, int unsavedDisplay, boolean unsavedCapped,
			int headMs, int endMs) {
		try {
			CompoundTag snapshot = currentSnapshot(editor);
			int playhead = editor.getIntOr("playhead", 0);
			boolean playing = editor.getBooleanOr("playing", false);
			float playSpeed = f(editor, "play_speed", 1.0f);

			// 窗口长度 = 客户端上报的显示区间；播放头固定前 1/3，内容向右滚动 → [playhead - len/3, playhead + 2len/3]
			int windowStart = playhead - windowLen / 3;
			int windowEnd = windowStart + windowLen;

			List<NoteEntry> notes = collectNotes(snapshot, windowStart, windowEnd, collectSelectedIds(editor));
			TimingBundle timing = collectTimings(snapshot, windowStart, windowEnd, playhead);
			List<EventEntry> events = collectEvents(snapshot, windowStart, windowEnd);

			// 时间范围选择（选择工具 + 蹲下右键设的入点/出点，`NO_TIME` = 未设）
			int rangeIn = timeRangeValue(editor, "in");
			int rangeOut = timeRangeValue(editor, "out");
			// 记录点（蹲下点击播放/暂停工具设置；暂停会跳回这里）——键存在即“已设”
			boolean recordSet = editor.contains("record_head");
			int recordHead = editor.getIntOr("record_head", 0);

			var grid = MusicTime.timeline(snapshot.getList("timing_points").orElse(null), snapshot.getIntOr("music_offset", 0));
            float step = grid == null ? 60000f / (timing.bpm * timing.tpb) : (float) grid.mspt(playhead);
            return new ShowPayload(
					playhead, playing,
					rangeIn != NO_TIME, rangeIn, rangeOut != NO_TIME, rangeOut,
					recordSet, recordHead,
					windowLen,
					timing.bpm, timing.bpb, timing.tpb, step,
					playSpeed, noteSpeed, unsavedDisplay, unsavedCapped,
					snapshot.contains("end_time"), snapshot.getIntOr("end_time", 0),
					headMs, endMs,
					resolveTitle(snapshot), snapshot.getStringOr("artist", ""),
					notes, timing.list, events);
		} catch (Exception e) {
			// 任何存储异常 → 返回一个最小可渲染包（仅显示信息，无物件），不输出日志噪音
			return new ShowPayload(
					editor.getIntOr("playhead", 0), editor.getBooleanOr("playing", false),
					false, NO_TIME, false, NO_TIME,
					false, 0,
					windowLen,
					150.0f, 4, 8, 50f, 1.0f, noteSpeed, unsavedDisplay, unsavedCapped,
					false, 0, headMs, endMs, "", "",
					List.of(), List.of(), List.of());
		}
	}

	/** 工作副本：history[history_cursor]；取不到则回退编辑器根（新谱面未建正式存储等）。 */
	private static CompoundTag currentSnapshot(CompoundTag editor) {
		Optional<ListTag> history = editor.getList("history");
		if (history.isPresent()) {
			ListTag list = history.get();
			int cursor = editor.getIntOr("history_cursor", 0);
			if (cursor >= 0 && cursor < list.size()) {
				return list.getCompoundOrEmpty(cursor);
			}
		}
		return editor;
	}

	private static List<NoteEntry> collectNotes(CompoundTag snap, int start, int end, Set<Integer> selected) {
		List<NoteEntry> out = new ArrayList<>();
		Optional<ListTag> notes = snap.getList("notes");
		if (notes.isEmpty()) {
			return out;
		}
		for (net.minecraft.nbt.Tag t : notes.get()) {
			CompoundTag n = (CompoundTag) t;
			int time = n.getIntOr("time", 0);
			int type = n.getIntOr("type", 0);
			int dur = n.getIntOr("duration", 8);
			// 混凝土(type 3)是长条：头已出窗但尾部仍在窗口内时也保留，让客户端绘制可见部分；
			// 其余音符仅当头落在窗口内才显示。
			boolean inWindow = (type == 3)
					? (time <= end && time + dur >= start)
					: (time >= start && time <= end);
			if (!inWindow) {
				continue;
			}
			// 颜色缺省：混凝土默认 9、染色玻璃默认 6（与其他逻辑一致）
			int color = n.getIntOr("color", 0);
			if (color <= 0) {
				color = (type == 3) ? 9 : (type == 4) ? 6 : 0;
			}
			int id = n.getIntOr("id", -1);
			out.add(new NoteEntry(
					id,
					time,
					type,
					n.getIntOr("duration", 8),
					color,
					(float) n.getDoubleOr("size", 1.0),
					// 数据包编辑器侧：following_point 缺省 0（关闭），关闭时字段被移除（缺席=禁用）
					n.getBooleanOr("following_point", false),
					selected.contains(id)));
		}
		return out;
	}

	/** 读取编辑器选中音符 id 集合（maps.editor.selection，列表存音符 id 整数）。 */
	private static Set<Integer> collectSelectedIds(CompoundTag editor) {
		Set<Integer> ids = new HashSet<>();
		Optional<ListTag> sel = editor.getList("selection");
		if (sel.isPresent()) {
			for (net.minecraft.nbt.Tag t : sel.get()) {
				// selection 列表存的是音符 id（整数），由数据包 `store result ... int 1` 写入 → IntTag。
				// 本版本 NBT 用 asInt()（返回 Optional<Integer>）读取数值，而非 getAsInt()/getAsString()。
				t.asInt().ifPresent(ids::add);
			}
		}
		return ids;
	}

	/** 选中 id 集合的稳定指纹（排序后 join），用于检测选中变化。 */
	private static String selectionFingerprint(Set<Integer> ids) {
		List<Integer> sorted = new ArrayList<>(ids);
		Collections.sort(sorted);
		return sorted.toString();
	}

	/** 未设时间（入点/出点）哨兵值：刻数非负，故用 MIN_VALUE 表示“未设”。 */
	private static final int NO_TIME = Integer.MIN_VALUE;

	/** 读取 maps.editor.time_select.<key>（选择工具 + 蹲下右键设的入点/出点）；不存在返回 NO_TIME。 */
	private static int timeRangeValue(CompoundTag editor, String key) {
		Optional<CompoundTag> ts = editor.getCompound("time_select");
		if (ts.isEmpty() || !ts.get().contains(key)) {
			return NO_TIME;
		}
		return ts.get().getIntOr(key, NO_TIME);
	}

	/** 时间范围（入点/出点）指纹，用于检测范围变化（设点/清除时立即推一次）。 */
	private static String rangeFingerprint(CompoundTag editor) {
		return timeRangeValue(editor, "in") + ":" + timeRangeValue(editor, "out");
	}

	/** 收集时间点（含 red 判定），并算出播放头所在时间点参数。
	 *  发送列表从「窗口起点所在段」开始（含该段，供客户端画小节线），到窗口末尾的时间点为止；
	 *  这样客户端能按每个时间点分段绘制，而不是全窗口用同一段样式。 */
	private static TimingBundle collectTimings(CompoundTag snap, int start, int end, int playhead) {
		List<TimingEntry> list = new ArrayList<>();
		Optional<ListTag> tps = snap.getList("timing_points");
		if (tps.isEmpty()) {
			return new TimingBundle(150.0f, 4, 8, list);
		}
		ListTag arr = tps.get();
		CompoundTag cur = arr.getCompoundOrEmpty(0);
		int prevTpsKey = Integer.MIN_VALUE;
		int beginIdx = 0; // 最后一个 time <= start 的时间点（窗口起点所在段），没有则为 0
		for (int i = 0; i < arr.size(); i++) {
			CompoundTag tp = arr.getCompoundOrEmpty(i);
			int time = tp.getIntOr("time", 0);
			float bpm = f(tp, "bpm", 150.0f);
			int tpb = tp.getIntOr("tpb", 8);
			int bpb = tp.getIntOr("bpb", 4);
			int key = Math.round(bpm * tpb * 1000.0f);
			// 谱面第一个时间点恒为红色（起点），后续按 BPM 是否变化判定红/绿
			boolean red = tp.contains("music_time") || tp.getDoubleOr("remainder_ms",0) > 0 || tp.contains("duration_ms") || (i == 0) || (prevTpsKey != Integer.MIN_VALUE && key != prevTpsKey);
			prevTpsKey = key;
			if (time <= playhead) {
				cur = tp; // 播放头所在时间点
			}
			if (time <= start) {
				beginIdx = i; // 记录窗口起点所在段
			}
			if (time > end) {
				break; // 已排序：超出窗口即止
			}
			if (i >= beginIdx) {
				list.add(new TimingEntry(time, bpm, tpb, bpb, red, tp.getBooleanOr("skip_bar", false)));
			}
		}
		return new TimingBundle(
				f(cur, "bpm", 150.0f),
				cur.getIntOr("bpb", 4),
				cur.getIntOr("tpb", 8),
				list);
	}

	private static List<EventEntry> collectEvents(CompoundTag snap, int start, int end) {
		List<EventEntry> out = new ArrayList<>();
		Optional<ListTag> events = snap.getList("events");
		if (events.isEmpty()) {
			return out;
		}
		for (net.minecraft.nbt.Tag t : events.get()) {
			CompoundTag e = (CompoundTag) t;
			int time = e.getIntOr("time", 0);
			if (time < start || time > end) {
				continue;
			}
			Optional<ListTag> cmds = e.getList("commands");
			int count = cmds.isPresent() ? cmds.get().size() : 0;
			out.add(new EventEntry(time, count));
		}
		return out;
	}

	/**
	 * 推给**所有编辑者**（带 {@link #EDITOR_TAG} 的人），而不是只推 maps.editor.player 那一个人：
	 * 多人协作下（见编辑器.md《多人协作》）每个协作成员都要看到同一个时间轴。
	 * 没有任何人带 tag 时（老数据包 / tag 丢失）退回「按 maps.editor.player 单人推送」，保持兼容。
	 */
	private static void sendShow(MinecraftServer server, ShowPayload payload) {
		boolean any = false;
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if (player.entityTags().contains(EDITOR_TAG)) {
				ServerPlayNetworking.send(player, payload);
				any = true;
			}
		}
		if (!any) {
			ServerPlayer fallback = editorPlayer(server);
			if (fallback != null) {
				ServerPlayNetworking.send(fallback, payload);
			}
		}
	}

	/** 编辑玩家 = maps.editor.player 的 UUID；解析失败返回 null（不推）。 */
	private static ServerPlayer editorPlayer(MinecraftServer server) {
		try {
			CommandStorage storage = server.getCommandStorage();
			CompoundTag editor = storage.get(EDITOR_STORAGE);
			if (editor == null || !editor.contains("player")) {
				return null;
			}
			// 数据包 `data modify ... player set from entity @s UUID` 存的是 UUID 的 int-array [I;...]，
			// 不是字符串！必须用 getIntArray 读四个 int，再拼成 UUID（26.x 返回 Optional<int[]>）。
			int[] id = editor.getIntArray("player").orElse(new int[0]);
			if (id.length != 4) {
				return null;
			}
			UUID uuid = new UUID(
					((long) id[0] << 32) | (id[1] & 0xFFFFFFFFL),
					((long) id[2] << 32) | (id[3] & 0xFFFFFFFFL));
			return server.getPlayerList().getPlayer(uuid);
		} catch (Exception e) {
			return null;
		}
	}

	private record TimingBundle(float bpm, int bpb, int tpb, List<TimingEntry> list) {
	}
}
