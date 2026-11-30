package name.rhythm_axe_mod.client;

import name.rhythm_axe_mod.TickrateState;
import name.rhythm_axe_mod.networking.MusicPayloads;
import name.rhythm_axe_mod.networking.TickratePayloads;
import name.rhythm_axe_mod.networking.TimelinePayloads;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.resources.Identifier;

public class RhythmAxeModClient implements ClientModInitializer {
	private static int clientTickCounter;   // 位置上报节流（每 5 刻一次 ≈ 4 次/秒）

	@Override
	public void onInitializeClient() {
		// 每游戏刻兜底：退出世界时停止音乐；顺便节流上报音乐位置（诊断 + 后续「音乐驱动播放头」用）
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			RhythmAxeMusic.tick();
			// 每刻一次：资源包重载处理（含后台重新预热曲目）+ 挂起起播 + 「音乐对齐游戏」
			RhythmAxeMusic.onClientTick();
			// 音乐续播：跟着音频刷新进度（播放中定期落盘；被停/播完则作废）
			MusicResume.tick();
			if (client.player != null && client.level != null && RhythmAxeMusic.isPlaying()
					&& (clientTickCounter++ % 5 == 0)) {
				ClientPlayNetworking.send(new MusicPayloads.MusicPosPayload(
						RhythmAxeMusic.audibleMs(), RhythmAxeMusic.queuedMs(),
						RhythmAxeMusic.currentSpeed(), true));
			}
		});
		// 每渲染帧补充音乐缓冲：慢速播放时数据包会把 tick rate 拉到极低（如 2tps），
		// 按游戏刻补充会跟不上声卡消耗导致断流；渲染帧率不受 tick rate 影响。
		LevelRenderEvents.END_MAIN.register(context -> RhythmAxeMusic.tick());

		// 关游戏时兜底再落一次音乐进度（正常「退出到标题」走 setLevel(null)，这条防漏）
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> MusicResume.save());

		// 接收服务端音乐控制包（playmusic/pausemusic/resumemusic/stopmusic/preloadmusic）
		ClientPlayNetworking.registerGlobalReceiver(MusicPayloads.PlayPayload.TYPE, (payload, context) ->
				context.client().execute(() -> {
					// ★ 先记下「全局音乐偏移」与「谱面音乐偏移」（服务端随包下发）再起播：play() 内部会用它们做起播锚点，
					//   alignTick() 也用来做对齐目标。退出续播（MusicResume）走 play() 时沿用上次记下的值。
					RhythmAxeMusic.setGlobalOffsetMs(payload.offsetMs());
					RhythmAxeMusic.setMapOffsetMs(payload.mapOffsetMs());
					RhythmAxeMusic.play(payload.soundId(), payload.startMs(), payload.speed(), payload.volume());
				}));
		// 预加载：解析路径+读字节在渲染线程（毫秒级），解码在后台线程（preload 内部去重）
		ClientPlayNetworking.registerGlobalReceiver(MusicPayloads.PreloadPayload.TYPE, (payload, context) ->
				context.client().execute(() -> RhythmAxeMusic.preload(payload.soundId())));
		ClientPlayNetworking.registerGlobalReceiver(MusicPayloads.PausePayload.TYPE, (payload, context) ->
				context.client().execute(RhythmAxeMusic::pause));
		ClientPlayNetworking.registerGlobalReceiver(MusicPayloads.ResumePayload.TYPE, (payload, context) ->
				context.client().execute(RhythmAxeMusic::resume));
		ClientPlayNetworking.registerGlobalReceiver(MusicPayloads.StopPayload.TYPE, (payload, context) ->
				context.client().execute(RhythmAxeMusic::stop));
		// 服务端推送的游戏播放头（每刻一个）：多人下「音乐对齐游戏」的目标位置
		ClientPlayNetworking.registerGlobalReceiver(MusicPayloads.HeadPayload.TYPE, (payload, context) ->
				context.client().execute(() ->
						RhythmAxeMusic.setPushedPlayhead(payload.playheadMs(), payload.valid(), payload.offsetMs(), payload.mapOffsetMs())));

		// 编辑器可视化时间轴：接收窗口数据 → 更新 HUD 覆盖层；开关关闭/退出编辑器时隐藏
		ClientPlayNetworking.registerGlobalReceiver(TimelinePayloads.ShowPayload.TYPE, (payload, context) ->
				context.client().execute(() -> TimelineGui.show(payload)));
		ClientPlayNetworking.registerGlobalReceiver(TimelinePayloads.HidePayload.TYPE, (payload, context) ->
				context.client().execute(TimelineGui::hide));
				// 旧存档导入界面（mod 自绘 Screen）：接收扫描结果 / 写回结果
				ImportClient.register();
		// 客户端 tick rate（多人）：服务端下发「本客户端应使用的速率」→ 驱动 DeltaTrackerTimerMixin 变速
		ClientPlayNetworking.registerGlobalReceiver(TickratePayloads.TickratePayload.TYPE, (payload, context) ->
				context.client().execute(() -> TickrateState.setClientTickRate(payload.clientRate())));
		HudElementRegistry.attachElementAfter(VanillaHudElements.BOSS_BAR,
				Identifier.parse("rhythm_axe_mod:editor_timeline"), new TimelineGui());
	}
}
