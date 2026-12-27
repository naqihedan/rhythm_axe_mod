package name.rhythm_axe_mod.client;

import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;

import name.rhythm_axe_mod.client.screen.ImportScreen;
import name.rhythm_axe_mod.networking.ImportPayloads;

/**
 * 旧存档导入界面的客户端侧：注册网络接收器、客户端命令，并提供打开界面。
 *
 * <p><b>为什么 OpenPayload 要在 JOIN 之后注册</b>：Play 阶段的 payload 类型由服务端在
 * 连接建立时才注册，客户端 entrypoint 阶段注册会抛
 * 「no payload type has been registered with name ...」并**导致游戏启动崩溃**（已踩）。
 */
public final class ImportClient {
	private ImportClient() {
	}

	public static void register() {
		// 服务端→客户端：目录内容 / 写回结果（这两个类型在 clientboundPlay 注册，安全）
		ClientPlayNetworking.registerGlobalReceiver(ImportPayloads.ListPayload.TYPE,
				(payload, context) -> context.client().execute(() -> {
					if (context.client().gui.screen() instanceof ImportScreen screen) {
						screen.acceptList(payload);
					}
				}));
		ClientPlayNetworking.registerGlobalReceiver(ImportPayloads.ResultPayload.TYPE,
				(payload, context) -> context.client().execute(() -> {
					if (context.client().gui.screen() instanceof ImportScreen screen) {
						screen.acceptResult(payload);
					}
				}));

		// 服务端要求打开界面（数据包按钮 / 服务端命令）
		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) ->
				ClientPlayNetworking.registerGlobalReceiver(ImportPayloads.OpenPayload.TYPE,
						(payload, context) -> context.client().execute(() ->
								open())));

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) ->
                dispatcher.register(ClientCommands.literal("osu_import").executes(ctx -> {
                    Minecraft.getInstance().setScreenAndShow(new name.rhythm_axe_mod.client.screen.OsuScreen());
                    return 1;
                })));

        // 客户端命令：/rhythm_axe_import
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) ->
				dispatcher.register(ClientCommands.literal("rhythm_axe_import")
						.executes(ctx -> {
							open();
							return 1;
						})));
	}

	/** 打开界面（已打开则复用）。 */
	public static void open() {
		Minecraft mc = Minecraft.getInstance();
		if (!(mc.gui.screen() instanceof ImportScreen)) {
			mc.setScreenAndShow(new ImportScreen());
		}
	}

	public static void sendBrowse(ImportPayloads.BrowsePayload payload) {
		if (ClientPlayNetworking.canSend(payload.TYPE)) {
			ClientPlayNetworking.send(payload);
		}
	}

	public static void sendApply(ImportPayloads.ApplyPayload payload) {
		if (ClientPlayNetworking.canSend(payload.TYPE)) {
			ClientPlayNetworking.send(payload);
		}
	}
}