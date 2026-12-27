package name.rhythm_axe_mod;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;

import name.rhythm_axe_mod.music.MusicTime;
import name.rhythm_axe_mod.networking.ImportPayloads;
import name.rhythm_axe_mod.networking.MusicPayloads;
import name.rhythm_axe_mod.playerdata.ImportServerHandler;
import name.rhythm_axe_mod.networking.TickratePayloads;
import name.rhythm_axe_mod.networking.TimelinePayloads;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.commands.synchronization.SuggestionProviders;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class RhythmAxeMod implements ModInitializer {
	public static final String MOD_ID = "rhythm_axe_mod";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private static final SimpleCommandExceptionType ERROR_NO_TARGET =
			new SimpleCommandExceptionType(Component.literal("必须指定目标玩家"));

	/** 音乐位置诊断日志节流（每秒最多一行）+ 只在偏差超阈/刚开始播放时打印 */
	private static long lastMusicPosLogMs;
	private static boolean lastMusicPosPlaying;

	@Override
	public void onInitialize() {
		LOGGER.info("Rhythm Axe Mod 已加载！版本 {}（= 编译日期）", version());

		// 注册自定义 gamerule（buildAndRegister 在静态初始化时自动注册）
		ModGameRules.CONFIRM_COMMAND.getClass();

		// 注册音乐网络包编解码器（服务端→客户端）
		PayloadTypeRegistry.clientboundPlay().register(MusicPayloads.PlayPayload.TYPE, MusicPayloads.PlayPayload.STREAM_CODEC);
		PayloadTypeRegistry.clientboundPlay().register(MusicPayloads.PreloadPayload.TYPE, MusicPayloads.PreloadPayload.STREAM_CODEC);
		PayloadTypeRegistry.clientboundPlay().register(MusicPayloads.PausePayload.TYPE, MusicPayloads.PausePayload.STREAM_CODEC);
		PayloadTypeRegistry.clientboundPlay().register(MusicPayloads.ResumePayload.TYPE, MusicPayloads.ResumePayload.STREAM_CODEC);
		PayloadTypeRegistry.clientboundPlay().register(MusicPayloads.StopPayload.TYPE, MusicPayloads.StopPayload.STREAM_CODEC);
		PayloadTypeRegistry.clientboundPlay().register(MusicPayloads.HeadPayload.TYPE, MusicPayloads.HeadPayload.STREAM_CODEC);
		PayloadTypeRegistry.clientboundPlay().register(TimelinePayloads.ShowPayload.TYPE, TimelinePayloads.ShowPayload.STREAM_CODEC);
		PayloadTypeRegistry.clientboundPlay().register(TimelinePayloads.HidePayload.TYPE, TimelinePayloads.HidePayload.STREAM_CODEC);
		// 客户端 tick rate 同步（多人）：原版只同步「变慢」，加速靠本 mod 客户端侧，必须自行下发
		PayloadTypeRegistry.clientboundPlay().register(TickratePayloads.TickratePayload.TYPE, TickratePayloads.TickratePayload.STREAM_CODEC);
		// 客户端→服务端：上报时间轴显示区间长度（服务端按此窗口裁剪推送数据）
		PayloadTypeRegistry.serverboundPlay().register(TimelinePayloads.ClientWindowPayload.TYPE, TimelinePayloads.ClientWindowPayload.STREAM_CODEC);
		ServerPlayNetworking.registerGlobalReceiver(TimelinePayloads.ClientWindowPayload.TYPE, (payload, context) ->
				TimelineSync.setWindowLen(payload.windowLen()));
				// 旧存档导入界面（mod 自绘 Screen）：客户端→服务端请求 + 结果回传
						PayloadTypeRegistry.serverboundPlay().register(ImportPayloads.BrowsePayload.TYPE, ImportPayloads.BrowsePayload.STREAM_CODEC);
						PayloadTypeRegistry.serverboundPlay().register(ImportPayloads.ApplyPayload.TYPE, ImportPayloads.ApplyPayload.STREAM_CODEC);
						// ⚠️ OpenPayload 是**服务端→客户端**（通知客户端打开界面），必须注册在 clientbound！
						PayloadTypeRegistry.clientboundPlay().register(ImportPayloads.OpenPayload.TYPE, ImportPayloads.OpenPayload.STREAM_CODEC);
						PayloadTypeRegistry.clientboundPlay().register(ImportPayloads.ListPayload.TYPE, ImportPayloads.ListPayload.STREAM_CODEC);
						PayloadTypeRegistry.clientboundPlay().register(ImportPayloads.ResultPayload.TYPE, ImportPayloads.ResultPayload.STREAM_CODEC);
						ImportServerHandler.register();
		// 客户端→服务端：音乐实际播放位置（诊断「音乐/游戏不同步」；也为后续「音乐驱动播放头」预留）
		PayloadTypeRegistry.serverboundPlay().register(MusicPayloads.MusicPosPayload.TYPE, MusicPayloads.MusicPosPayload.STREAM_CODEC);
		ServerPlayNetworking.registerGlobalReceiver(MusicPayloads.MusicPosPayload.TYPE, (payload, context) -> {
			MinecraftServer server = context.player().level().getServer();
			if (server == null) {
				return;
			}
			boolean justStarted = payload.playing() && !lastMusicPosPlaying;
			lastMusicPosPlaying = payload.playing();
			int playhead = MusicTime.gamePlayhead(server);
			double playheadMs = playhead == Integer.MIN_VALUE ? -1 : MusicTime.headMs(server, playhead);
			double deltaMs = (playheadMs < 0 || payload.audibleMs() < 0)
					? Double.NaN : payload.audibleMs() - playheadMs;
			// ★★ 2026-11-04 **关键**：`delta` 里天然包含「全局偏移 + 谱面偏移」要求的延后，
			//   判异常必须扣掉它 —— 否则谱面偏移一设大（mobilys `music_offset=516`），
			//   `delta` 常年在 −480ms 左右，`|delta| > 150` 永远成立 ⇒ **每 5 秒刷一行**，
			//   看起来像"频繁同步"，其实完全正常（用户实际听到的是正常的）。
			int expectDefer = MusicTime.expectedDeferMs(server);
			double realErr = Double.isNaN(deltaMs) ? Double.NaN : deltaMs + expectDefer;
			boolean offSync = Double.isNaN(realErr) || Math.abs(realErr) > 150;
			if (!justStarted && !offSync) {
				return;
			}
			long now = System.currentTimeMillis();
			if (now - lastMusicPosLogMs < 5000) {
				return; // 每 5 秒最多一行（真异常时也别刷屏；客户端日志才是主战场）
			}
			lastMusicPosLogMs = now;
			double mspt = server.tickRateManager().millisecondsPerTick();
			// delta<0 ⇒ 音乐落后（画面先到）；delta>0 ⇒ 音乐超前。期望延后 >0 ⇒ 更新
			LOGGER.info("[MusicSync] {}tps(mspt={}) playhead={}t({}ms) 出声={}ms 已排队={}ms delta={}ms 期望延后={}ms 偏差={}ms speed={}",
					String.format("%.1f", mspt <= 0 ? 0 : 1000.0 / mspt), String.format("%.2f", mspt),
					playhead, playheadMs < 0 ? "n/a" : String.format("%.0f", playheadMs),
					payload.audibleMs(), payload.queuedMs(),
					Double.isNaN(deltaMs) ? "n/a" : String.format("%.0f", deltaMs),
					expectDefer,
					Double.isNaN(realErr) ? "n/a" : String.format("%.0f", realErr), payload.speed());
		});

		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
			registerMusicCommands(dispatcher);
					// /rhythm_axe_mod 根节点：帮助 + 旧存档导入（import 子树）
					var root = helpCommand();
					name.rhythm_axe_mod.playerdata.ImportCommands.attach(root);
					var timing = Commands.literal("timing").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS));
                    for (String op : java.util.List.of("migrate", "prepare", "shift", "abs")) {
                        timing.then(Commands.literal(op).executes(ctx ->
                            name.rhythm_axe_mod.music.TimingData.run(ctx.getSource(), op)));
                    }
                    root.then(timing);
                    // /rhythm_axe_mod admin：供数据包判定 @s 是否管理员（权限 ≥ ADMINS）；返回 1/0 不输出聊天
                    root.then(Commands.literal("admin").executes(ctx -> AdminCheck.isAdmin(ctx.getSource().getPlayer()) ? 1 : 0));
                    dispatcher.register(root);
		});

		// 编辑器可视化时间轴：每刻推送窗口数据（开关 = options 计分板 editor_timeline_gui）
		ServerTickEvents.END_SERVER_TICK.register(MusicTime::applyTiming);
		TimelineSync.register();

		// 「音乐对齐游戏」多人支持：每刻把游戏播放头推给收过 /playmusic 的玩家
		registerMusicHeadPush();

		// 「客户端 tick rate」多人支持：玩家加入时补发当前速率（速率变动时由 TickrateSync.broadcast 广播）
		TickrateSync.registerJoinSync();

		// 【已搁置 2026-09-26】「逐玩家判定延迟补偿」（PlayerPingSync → 计分板 net）：实测「无明显收益、
		//   手感反而更飘」⇒ 已回退（类已删）。要恢复：加回 PlayerPingSync.java + 这两行；详见数据包文档 todo.md。
	}

	// ── 音乐播放指令（文档《工具组件.md》：/playmusic /pausemusic /resumemusic） ──

	/** 仅当命令执行者是玩家时才发成功反馈；执行者为命令方块/非玩家实体时不刷聊天栏（同 data get 行为）。 */
	private static void feedbackIfPlayer(CommandSourceStack source, Component msg) {
		if (source.getEntity() instanceof ServerPlayer) {
			source.sendSuccess(() -> msg, false);
		}
	}

	private static void registerMusicCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("playmusic")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(Commands.argument("sound", IdentifierArgument.id())
						.suggests(SuggestionProviders.cast(SuggestionProviders.AVAILABLE_SOUNDS))
						.executes(ctx -> playMusic(ctx, 0, 1.0f, null, 1.0f))
						.then(Commands.argument("start", IntegerArgumentType.integer(0))
								.executes(ctx -> playMusic(ctx, IntegerArgumentType.getInteger(ctx, "start"), 1.0f, null, 1.0f))
								.then(Commands.argument("speed", FloatArgumentType.floatArg(0.1f, 8f))
										.executes(ctx -> playMusic(ctx, IntegerArgumentType.getInteger(ctx, "start"), FloatArgumentType.getFloat(ctx, "speed"), null, 1.0f))
										.then(Commands.argument("target", EntityArgument.players())
												.executes(ctx -> playMusic(ctx, IntegerArgumentType.getInteger(ctx, "start"), FloatArgumentType.getFloat(ctx, "speed"), EntityArgument.getPlayers(ctx, "target"), 1.0f))
												.then(Commands.argument("volume", FloatArgumentType.floatArg(0f, 1f))
														.executes(ctx -> playMusic(ctx, IntegerArgumentType.getInteger(ctx, "start"), FloatArgumentType.getFloat(ctx, "speed"), EntityArgument.getPlayers(ctx, "target"), FloatArgumentType.getFloat(ctx, "volume")))))))));

		dispatcher.register(Commands.literal("pausemusic")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(Commands.argument("target", EntityArgument.players())
						.executes(ctx -> simpleMusic(ctx, "pause"))));

		dispatcher.register(Commands.literal("preloadmusic")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(Commands.argument("sound", IdentifierArgument.id())
						.suggests(SuggestionProviders.cast(SuggestionProviders.AVAILABLE_SOUNDS))
						.executes(ctx -> {
							Identifier soundId = IdentifierArgument.getId(ctx, "sound");
							for (ServerPlayer player : ctx.getSource().getServer().getPlayerList().getPlayers()) {
								ServerPlayNetworking.send(player, new MusicPayloads.PreloadPayload(soundId.toString()));
							}
						feedbackIfPlayer(ctx.getSource(), Component.literal("已发送预加载：" + soundId));
							return 1;
						})));

		dispatcher.register(Commands.literal("resumemusic")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(Commands.argument("target", EntityArgument.players())
						.executes(ctx -> simpleMusic(ctx, "resume"))));

		dispatcher.register(Commands.literal("stopmusic")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(Commands.argument("target", EntityArgument.players())
						.executes(ctx -> simpleMusic(ctx, "stop"))));
	}

	/**
	 * 播放音乐。起始时间单位=tick，换算规则见 MusicTime：
	 * 正在编辑谱面且有时间点 → 按谱面时间点分段换算；否则 tick×当前 mspt。
	 */
	private static int playMusic(CommandContext<CommandSourceStack> ctx, int startTick, float speed, Collection<ServerPlayer> targets, float volume) throws CommandSyntaxException {
		CommandSourceStack source = ctx.getSource();
		Identifier soundId = IdentifierArgument.getId(ctx, "sound");

		Collection<ServerPlayer> players = targets;
		if (players == null || players.isEmpty()) {
			if (source.getEntity() instanceof ServerPlayer player) {
				players = List.of(player);
			} else {
				throw ERROR_NO_TARGET.create();
			}
		}

		MusicTime.Result conv = MusicTime.convert(source, startTick);
		int startMs = conv.startMs();
		String convLabel = conv.fromTimingPoints() ? "谱面时间点换算" : "mspt换算";
		// ★ 「全局音乐偏移」（options 计分板 music_offset，毫秒）：服务端在执行命令时读取，
		//   随 PlayPayload 下发给每个客户端 ⇒ 单人/多人统一生效（客户端不自己去读计分板）。
		//   语义：正 = 音乐延后、负 = 音乐提前（2026-10-17 交换过符号）；作用于起播锚点与自动对齐目标。
		int offsetMs = readMusicOffset(source.getServer());
		// ★ 「谱面音乐偏移」（谱面根字段 music_offset，★ 2026-10-28）：同符号（正 = 音乐延后）、独立叠加。
		//   读取优先级见 MusicTime.mapMusicOffsetMs（编辑器暂存值 → 工作副本 → 游玩 runtime → 0）。
		int mapOffsetMs = MusicTime.mapMusicOffsetMs(source.getServer());

		for (ServerPlayer player : players) {
			ServerPlayNetworking.send(player, new MusicPayloads.PlayPayload(soundId.toString(), startMs, speed, volume, offsetMs, mapOffsetMs));
			musicHeadTargets.add(player.getUUID());   // 开始推送「游戏播放头」（多人对齐用）
		}
		int count = players.size();
		feedbackIfPlayer(source, Component.literal("已向 " + count + " 名玩家发送播放：" + soundId
				+ "（" + startTick + "tick → " + startMs + "ms，" + convLabel + "，速度×" + speed + "，音量" + volume
				+ (offsetMs != 0 ? "，偏移" + offsetMs + "ms" : "")
				+ (mapOffsetMs != 0 ? "，谱面偏移" + mapOffsetMs + "ms" : "") + "）"));
		return count;
	}

	/**
	 * 读「全局音乐偏移」：options 计分板假玩家 {@code music_offset}（毫秒，正=音乐延后）。
	 * 缺失 / 异常 → 0（不偏移）。数据包侧 load.mcfunction 会兜底建值，这里只是双保险。
	 */
	private static int readMusicOffset(MinecraftServer server) {
		try {
			var obj = server.getScoreboard().getObjective("options");
			if (obj == null) {
				return 0;
			}
			var info = server.getScoreboard()
					.getPlayerScoreInfo(net.minecraft.world.scores.ScoreHolder.forNameOnly("music_offset"), obj);
			return info == null ? 0 : (int) info.value();
		} catch (Throwable t) {
			return 0;
		}
	}

	private static int simpleMusic(CommandContext<CommandSourceStack> ctx, String action) throws CommandSyntaxException {
		Collection<ServerPlayer> players = EntityArgument.getPlayers(ctx, "target");
		for (ServerPlayer player : players) {
			switch (action) {
				case "pause" -> ServerPlayNetworking.send(player, new MusicPayloads.PausePayload());
				case "resume" -> ServerPlayNetworking.send(player, new MusicPayloads.ResumePayload());
				case "stop" -> {
					ServerPlayNetworking.send(player, new MusicPayloads.StopPayload());
					musicHeadTargets.remove(player.getUUID());   // 停了就不再推播放头
				}
				default -> throw new IllegalArgumentException("未知操作: " + action);
			}
		}
		String label = switch (action) {
			case "pause" -> "暂停";
			case "resume" -> "继续";
			default -> "停止";
		};
		feedbackIfPlayer(ctx.getSource(), Component.literal("已向 " + players.size() + " 名玩家发送" + label + "指令"));
		return players.size();
	}

	/** 本 mod 的版本号（= 编译日期 yy.M.d，见 build.gradle）。 */
	public static String version() {
		return net.fabricmc.loader.api.FabricLoader.getInstance()
				.getModContainer(MOD_ID)
				.map(c -> c.getMetadata().getVersion().getFriendlyString())
				.orElse("未知");
	}

	// ── 「音乐对齐游戏」多人支持：每刻推送游戏播放头 ──

	/**
	 * 收过 `/playmusic` 的玩家（UUID）—— 服务端每刻给他们推 {@link MusicPayloads.HeadPayload}。
	 * 单人客户端本来就能直接读集成服务端（零延迟），推送只是让**多人**（含 LAN 里的其他玩家）也能对齐；
	 * 不在编辑/游玩中 → 推 valid=false；`/stopmusic` 直接把玩家移出名单。
	 */
	private static final Set<UUID> musicHeadTargets = ConcurrentHashMap.newKeySet();

	/** 每刻推送播放头。每刻只算一次（全局同一个值：编辑器播放头 / 游玩歌曲时间轴）。 */
	private static void registerMusicHeadPush() {
		ServerTickEvents.END_SERVER_TICK.register(server -> {
			if (musicHeadTargets.isEmpty()) {
				return;
			}
			int headMs = MusicTime.gamePlayheadMs(server);   // 内含「编辑器 or 游玩」判定 + 对齐开关
			// ★ 2026-10-17：顺带推「全局音乐偏移」（每刻一个）⇒ 客户端能在**播放中**实时跟随设置变化，
			//   不必等下一次 /playmusic（单人客户端会优先直读计分板，这里主要是给多人用）
			int offsetMs = readMusicOffset(server);
			// ★ 2026-10-28：谱面音乐偏移同样每刻推（编辑器面板改值 ⇒ 多人也能实时听到）
			int mapOffsetMs = MusicTime.mapMusicOffsetMs(server);
			MusicPayloads.HeadPayload payload = new MusicPayloads.HeadPayload(Math.max(headMs, 0), headMs >= 0, offsetMs, mapOffsetMs);
			for (UUID id : musicHeadTargets) {
				ServerPlayer player = server.getPlayerList().getPlayer(id);
				if (player == null) {
					musicHeadTargets.remove(id);   // 已掉线 → 不再推
					continue;
				}
				ServerPlayNetworking.send(player, payload);
			}
		});
	}

	// ── 帮助指令 ──

	private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> helpCommand() {
			return Commands.literal("rhythm_axe_mod")
			.executes(ctx -> {
				CommandSourceStack source = ctx.getSource();
				source.sendSuccess(() -> Component.literal("§6=== 节奏地图 Mod 帮助 (Rhythm Axe Mod) ==="), false);
				source.sendSuccess(() -> Component.literal("§e版本：§f" + version() + "§7（= 编译日期 yy.M.d）"), false);
				source.sendSuccess(() -> Component.literal("§e简介：§f增强原版 /tick rate 指令 + 音乐播放"), false);
				source.sendSuccess(() -> Component.literal(""), false);
				source.sendSuccess(() -> Component.literal("§e指令格式："), false);
				source.sendSuccess(() -> Component.literal("  §a/tick rate <数字>§f  每秒刻数 (1~1000)"), false);
				source.sendSuccess(() -> Component.literal("  §a/tick rate <数字>t§f  每秒刻数，带单位"), false);
				source.sendSuccess(() -> Component.literal("  §a/tick rate <数字>ms§f 每刻毫秒数 (1~1000)"), false);
				source.sendSuccess(() -> Component.literal("  §a/tick rate <数字>bpm <tpb>§f  BPM节奏模式"), false);
				source.sendSuccess(() -> Component.literal(""), false);
				source.sendSuccess(() -> Component.literal("§e可选参数："), false);
				source.sendSuccess(() -> Component.literal("  §7末尾添加 true/false 控制客户端同步（默认true）§f"), false);
				source.sendSuccess(() -> Component.literal("  §7例: §f/tick rate 30t false §7(服务端加速，客户端重置为20tps)"), false);
				source.sendSuccess(() -> Component.literal(""), false);
				source.sendSuccess(() -> Component.literal("§e音乐播放："), false);
				source.sendSuccess(() -> Component.literal("  §a/playmusic <音效事件id> [起始tick] [速度] [目标] [音量]§f  播放"), false);
				source.sendSuccess(() -> Component.literal("  §a/pausemusic <目标>  §a/resumemusic <目标>  §a/stopmusic <目标>"), false);
				source.sendSuccess(() -> Component.literal("  §7起始tick 按当前 tick 速率自动换算毫秒（默认20tps→1tick=50ms）"), false);
				source.sendSuccess(() -> Component.literal("  §7速度=播放速率，保调不变音高（0.1~8，默认1）；音量 0~1（默认1）"), false);
				source.sendSuccess(() -> Component.literal("  §7例: §f/playmusic rhythm_axe:rhythm_axe.audio 100 1 @s 1"), false);
				source.sendSuccess(() -> Component.literal(""), false);
				source.sendSuccess(() -> Component.literal("§e编辑器可视化时间轴："), false);
				source.sendSuccess(() -> Component.literal("  §7进编辑器自动开启。顶部黑色半透明矩形，显示节奏刻度与物件（时间点/事件/音符）"), false);
				source.sendSuccess(() -> Component.literal("  §7开关 = options 计分板 §feditor_timeline_gui§7（1=显示，0=隐藏）"), false);
				source.sendSuccess(() -> Component.literal("  §7纯显示无交互；播放头固定前 1/3，内容随谱面滚动；闲置 10s 自动淡出"), false);
				source.sendSuccess(() -> Component.literal("  §7音符数/事件指令数 ≥2 时在格子右下角显示数量角标"), false);
				source.sendSuccess(() -> Component.literal(""), false);
				source.sendSuccess(() -> Component.literal("§e音乐自动对齐游戏："), false);
				source.sendSuccess(() -> Component.literal("  §7编辑器试玩对编辑器播放头、正式游玩对歌曲时间轴（play_state.time）：偏差出窗且已稳住 → 自动把音频挪过去（只动音频）"), false);
				source.sendSuccess(() -> Component.literal("  §7目标位置 = 刻内相位补偿 + 居中半刻 + §faudio_sync_offset§7（只动音频，不动播放头）"), false);
				source.sendSuccess(() -> Component.literal("  §7容差 = max(20 音乐ms, 每刻音乐ms/2+10)；单次最多挪 400ms×速度；对齐后冷却 20 刻"), false);
				source.sendSuccess(() -> Component.literal("  §7seek 落点残差自动学习（否则落点偏差会被当成新偏差 → “音乐一直在自动调整”）"), false);
				source.sendSuccess(() -> Component.literal("  §7开关 = options 计分板 §faudio_align§7（1=开，0=关；编辑器试玩与游玩共用）"), false);
				source.sendSuccess(() -> Component.literal("  §7标定 = options 计分板 §faudio_sync_offset§7（默认 §f-50§7 = 0.25x 下所需补偿；按 (1−速度)/0.75 缩放，1x 自动归零）"), false);
				source.sendSuccess(() -> Component.literal("  §7全局音乐偏移 = options 计分板 §fmusic_offset§7（默认 §f0§7；§f正=音乐延后§7、负=音乐提前，声音晚到的设备填负值；常数，不随速度缩放）"), false);
				source.sendSuccess(() -> Component.literal("  §7谱面音乐偏移 = 谱面根字段 §fmusic_offset§7（§f正=音乐延后§7，§f只有延后没有提前§7；§ftime=0 起先静音该毫秒再出声，与全局偏移独立叠加）"), false);
				source.sendSuccess(() -> Component.literal("  §7起播/快进快退/暂停→播放 都走同一条锚点路径，偏移同样生效"), false);
				source.sendSuccess(() -> Component.literal("  §7单人直接读服务端；多人由服务端每刻推送播放头（music_head 包）"), false);
				source.sendSuccess(() -> Component.literal(""), false);
				source.sendSuccess(() -> Component.literal("§e权限等级：§f/tick 已降为 2 级，音乐指令为 2 级"), false);
				source.sendSuccess(() -> Component.literal("§e客户端同步：§f速率 > 20 tps 时自动加速渲染（多人会下发给所有客户端，后进的也会补发）"), false);
				source.sendSuccess(() -> Component.literal("§e切换世界：§f客户端自动重置为 20 tps"), false);
				source.sendSuccess(() -> Component.literal("§e速率持久化：§f退出存档记录当前速率，重进自动恢复（无记录则 20 tps 兜底）"), false);
				source.sendSuccess(() -> Component.literal("§e音乐续播：§f退出存档时记住在播曲目与进度，重进同一存档从该进度接着播（客户端 config 里存）"), false);
				source.sendSuccess(() -> Component.literal("§e命令确认弹窗：§f由 gamerule rhythm_axe_mod:confirm_command 控制（默认true=原版确认，false=跳过）"), false);
				source.sendSuccess(() -> Component.literal("§e导入旧存档成绩："), false);
								source.sendSuccess(() -> Component.literal("  §a/rhythm_axe_mod import§f  打开导入界面（浏览所有版本的存档，勾选后导入）"), false);
								source.sendSuccess(() -> Component.literal("  §a/rhythm_axe_import§f  （客户端命令）同上，不用经过服务端"), false);
				source.sendSuccess(() -> Component.literal("  §7合并方式：取最高（推荐，永不降分）/ 完全覆盖（以旧存档为准）"), false);
				source.sendSuccess(() -> Component.literal("  §7只处理旧存档已有的成绩；当前存档独有的条目不会被删除"), false);
								source.sendSuccess(() -> Component.literal("  §7命令行兜底：import <路径> / import scan / import mode / import apply"), false);
				source.sendSuccess(() -> Component.literal(""), false);
				source.sendSuccess(() -> Component.literal("§e时间点指令（编辑器内部调用）："), false);
				source.sendSuccess(() -> Component.literal("  §a/rhythm_axe_mod timing prepare|migrate|shift|abs§f  校验 / 迁移旧锚点 / 额外刻平移 / 推算只读绝对时间"), false);
				source.sendSuccess(() -> Component.literal(""), false);
				source.sendSuccess(() -> Component.literal("§6========================================"), false);
				return 1;
							});
	}
}
