package name.rhythm_axe_mod.playerdata;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import name.rhythm_axe_mod.RhythmAxeMod;
import name.rhythm_axe_mod.networking.ImportPayloads;

/**
 * {@code /rhythm_axe_mod import ...}：旧存档成绩导入。
 *
 * <p><b>主入口是 mod 自绘的界面</b>（{@code /rhythm_axe_mod import} 或数据包按钮）：
 * 原版 dialog 限制太多（正文不能滚动、无复选框组、无输入框），所以在 client 侧写了
 * {@code ImportScreen}，与这里通过 {@link ImportPayloads} 通信。
 *
 * <p>下面保留的命令行子命令是**无界面时的兜底**（专用服务器 / 脚本调用）。
 */
public final class ImportCommands {
	private static final SimpleCommandExceptionType ERROR_NOT_PLAYER =
			new SimpleCommandExceptionType(Component.literal("该操作只能由玩家执行（对话框只会显示给玩家）"));

	private ImportCommands() {
	}

	/** 把 {@code import} 子树挂到已有的 {@code /rhythm_axe_mod} 根节点上。 */
	public static void attach(LiteralArgumentBuilder<CommandSourceStack> root) {
		root.then(importSubcommand());
	}

	/**
	 * <pre>
	 * import                                扫描当前实例 → 预览
	 * import &lt;路径&gt;                        只读指定世界文件夹 / command_storage.dat
	 * import scan [others]                  按范围重扫（【扫描其他版本中的存档】用）
	 * import mode [others] [selection]      弹「选择合并方式」对话框
	 * import apply [merge|overwrite] [others] [selection]
	 * </pre>
	 *
	 * {@code selection} = 逗号分隔的源下标（如 {@code 0,2}）；省略 = 全部。
	 */
	private static LiteralArgumentBuilder<CommandSourceStack> importSubcommand() {
			// selection 参数用 greedyString（形如 "0,2"），省略 = 全部
		var apply = Commands.literal("apply")
				.executes(ctx -> runApply(ctx, ImportSection.MergeMode.MERGE, SaveScanner.Scope.SAME_INSTANCE, null))
					.then(Commands.literal("merge")
							.executes(ctx -> runApply(ctx, ImportSection.MergeMode.MERGE, SaveScanner.Scope.SAME_INSTANCE, null))
							.then(Commands.literal("others")
									.executes(ctx -> runApply(ctx, ImportSection.MergeMode.MERGE,
											SaveScanner.Scope.OTHER_VERSIONS, null))
									.then(Commands.argument("selection", StringArgumentType.greedyString())
											.executes(ctx -> runApply(ctx, ImportSection.MergeMode.MERGE,
													SaveScanner.Scope.OTHER_VERSIONS,
													StringArgumentType.getString(ctx, "selection")))))
							.then(Commands.argument("selection", StringArgumentType.greedyString())
									.executes(ctx -> runApply(ctx, ImportSection.MergeMode.MERGE,
											SaveScanner.Scope.SAME_INSTANCE,
											StringArgumentType.getString(ctx, "selection")))))
					.then(Commands.literal("overwrite")
							.executes(ctx -> runApply(ctx, ImportSection.MergeMode.OVERWRITE, SaveScanner.Scope.SAME_INSTANCE, null))
							.then(Commands.literal("others")
									.executes(ctx -> runApply(ctx, ImportSection.MergeMode.OVERWRITE,
											SaveScanner.Scope.OTHER_VERSIONS, null))
									.then(Commands.argument("selection", StringArgumentType.greedyString())
											.executes(ctx -> runApply(ctx, ImportSection.MergeMode.OVERWRITE,
													SaveScanner.Scope.OTHER_VERSIONS,
													StringArgumentType.getString(ctx, "selection")))))
							.then(Commands.argument("selection", StringArgumentType.greedyString())
									.executes(ctx -> runApply(ctx, ImportSection.MergeMode.OVERWRITE,
											SaveScanner.Scope.SAME_INSTANCE,
											StringArgumentType.getString(ctx, "selection")))));

		var scan = Commands.literal("scan")
				.executes(ctx -> runPreview(ctx, null, SaveScanner.Scope.SAME_INSTANCE, null))
				.then(Commands.literal("others")
						.executes(ctx -> runPreview(ctx, null, SaveScanner.Scope.OTHER_VERSIONS, null)));

		var mode = Commands.literal("mode")
				.executes(ctx -> runModeChoice(ctx, SaveScanner.Scope.SAME_INSTANCE, null))
					.then(Commands.literal("others")
							.executes(ctx -> runModeChoice(ctx, SaveScanner.Scope.OTHER_VERSIONS, null))
							.then(Commands.argument("selection", StringArgumentType.greedyString())
									.executes(ctx -> runModeChoice(ctx, SaveScanner.Scope.OTHER_VERSIONS,
											StringArgumentType.getString(ctx, "selection")))))
					.then(Commands.argument("selection", StringArgumentType.greedyString())
							.executes(ctx -> runModeChoice(ctx, SaveScanner.Scope.SAME_INSTANCE,
									StringArgumentType.getString(ctx, "selection"))));

		return Commands.literal("import")
						// 权限 0：命令节点不设门槛，改由 openUi / runPreview 里 AdminCheck 判管理员
						// （这样普通玩家点按钮能得到「只有管理员可以导入存档」的明确提示，而不是「未知命令」）。
						.requires(Commands.hasPermission(Commands.LEVEL_ALL))
						// 不带参数 = 打开图形界面（推荐）
						.executes(ctx -> openUi(ctx, 0))
						.then(Commands.literal("ui")
								.executes(ctx -> openUi(ctx, 0))
								.then(Commands.literal("others").executes(ctx -> openUi(ctx, 1))))
				.then(Commands.argument("path", StringArgumentType.greedyString())
						.executes(ctx -> runPreview(ctx, StringArgumentType.getString(ctx, "path"), null, null)))
				.then(scan)
				.then(mode)
				.then(apply);
	}

			/**
			 * 打开 mod 自绘的导入界面。
			 *
			 * <p>为什么不用原版 dialog：正文不能滚动 / 没有复选框组 / 没有输入框 / 按钮数量受限，
			 * 撑不起「目录浏览 + 多选 + 粘贴路径」。{@code ImportScreen} 通过
			 * {@link ImportPayloads} 与服务端通信，文件系统访问仍全在服务端。
			 */
			private static int openUi(CommandContext<CommandSourceStack> ctx, int scope) throws CommandSyntaxException {
				ServerPlayer player = requirePlayer(ctx.getSource());
				MinecraftServer server = ctx.getSource().getServer();

				if (!name.rhythm_axe_mod.AdminCheck.isAdmin(player)) {
					tell(player, "只有管理员可以导入存档", 0xFF5555);
					return 0;
				}

				// 并发槽位：同一时间只允许一位玩家导入
				String holder = currentOwner(server);
				if (holder != null && !holder.equals(ownerKey(player))) {
					tell(player, "另一位玩家正在导入存档，请稍后再试", 0xFFAA00);
					return 0;
				}

				// 记下发起者（界面里后续请求据此校验）
				writeScope(server, player, scope == 1 ? SaveScanner.Scope.OTHER_VERSIONS : SaveScanner.Scope.SAME_INSTANCE);

				// 服务端→客户端：请客户端打开界面并立刻发一次扫描请求
				ServerPlayNetworking.send(player, new ImportPayloads.OpenPayload());
				RhythmAxeMod.LOGGER.info("[Import] 打开界面 by={} scope={}", player.getGameProfile().name(), scope);
				return 1;
			}

	/** 扫描 + 弹预览对话框。 */
	private static int runPreview(CommandContext<CommandSourceStack> ctx, String pathArg, SaveScanner.Scope scope,
			String selection) throws CommandSyntaxException {
		CommandSourceStack source = ctx.getSource();
		ServerPlayer player = requirePlayer(source);
		if (!name.rhythm_axe_mod.AdminCheck.isAdmin(player)) {
			tell(player, "只有管理员可以导入存档", 0xFF5555);
			return 0;
		}
		MinecraftServer server = source.getServer();
		Path only = pathArg == null ? null : Path.of(pathArg);

		// 并发保护：import_scope/import_owner 是全局单槽位
		String holder = currentOwner(server);
		if (holder != null && !holder.equals(ownerKey(player))) {
			tell(player, "另一位玩家正在导入存档，请稍后再试", 0xFFAA00);
			return 0;
		}

		PlayerDataImport.Plan plan = PlayerDataImport.plan(server, only, scope);
		List<Path> dirs = only != null ? List.of(only) : SaveScanner.readableDirs(server, scope);
		boolean broader = scope != SaveScanner.Scope.OTHER_VERSIONS;

		writeScope(server, player, scope);

		CompoundTag dialog = ImportDialogs.preview(plan, dirs, broader);
		showDialog(server, player, dialog);
		RhythmAxeMod.LOGGER.info("[Import] 预览 scope={} 有效源={} 扫到={} 数据类型={} 玩家={}",
				scope, plan.contributors().size(), plan.sources().size(), plan.sections().size(),
				player.getGameProfile().name());
		return plan.contributors().size();
	}

	/** 弹「选择合并方式」对话框。 */
	private static int runModeChoice(CommandContext<CommandSourceStack> ctx, SaveScanner.Scope scope,
			String selection) throws CommandSyntaxException {
		CommandSourceStack source = ctx.getSource();
		ServerPlayer player = requirePlayer(source);
		MinecraftServer server = source.getServer();

		if (!name.rhythm_axe_mod.AdminCheck.isAdmin(player)) {
			tell(player, "只有管理员可以导入存档", 0xFF5555);
			return 0;
		}
		if (!isOwner(server, player)) {
			tell(player, "这次导入是由另一位玩家发起的，请自己点【💾导入成绩】重新开始", 0xFFAA00);
			return 0;
		}

		Set<Path> keep = resolveSelection(server, scope, selection);
		PlayerDataImport.Plan plan = PlayerDataImport.plan(server, null, scope, keep);
		if (plan.isEmpty()) {
			return runPreview(ctx, null, scope, selection);
		}
		showDialog(server, player, ImportDialogs.modeChoice(plan,
						selection == null ? "" : selection,
						scope == SaveScanner.Scope.OTHER_VERSIONS));
		return 1;
	}

	/** 写回（重新扫描，不依赖预览状态）。 */
	private static int runApply(CommandContext<CommandSourceStack> ctx, ImportSection.MergeMode mode,
			SaveScanner.Scope scope, String selection) throws CommandSyntaxException {
		CommandSourceStack source = ctx.getSource();
		ServerPlayer player = requirePlayer(source);
		MinecraftServer server = source.getServer();

		if (!name.rhythm_axe_mod.AdminCheck.isAdmin(player)) {
			tell(player, "只有管理员可以导入存档", 0xFF5555);
			return 0;
		}
		if (!isOwner(server, player)) {
			tell(player, "这次导入是由另一位玩家发起的，请自己点【💾导入成绩】重新开始", 0xFFAA00);
			return 0;
		}

		Set<Path> keep = resolveSelection(server, scope, selection);
		List<ImportSection.Result> reports = new ArrayList<>();
		PlayerDataImport.apply(server, null, scope, keep, mode, reports);

		releaseImport(server);

		if (reports.isEmpty()) {
			tell(player, "没有可写入的数据（可能旧存档已被移除）", 0xFFAA00);
			return 0;
		}

		int added = 0;
		int refreshed = 0;
		int total = 0;
		for (ImportSection.Result r : reports) {
			added += r.added();
			refreshed += r.refreshed();
			total += r.total();
		}
		String verb = mode == ImportSection.MergeMode.OVERWRITE ? "覆盖写入" : "刷新";
		tell(player, "已导入（" + mode.label() + "）：新增 " + added + " 条 · " + verb + " " + refreshed
				+ " 条 · 当前共 " + total + " 条成绩", 0x55FF55);
		RhythmAxeMod.LOGGER.info("[Import] 写回完成 scope={} mode={} selection={} added={} refreshed={} total={}",
				scope, mode, selection, added, refreshed, total);
		tell(player, "如正打开排行榜，点【返回总表】再进一次即可看到新数据", 0xAAAAAA);
		return added + refreshed;
	}

	/**
	 * 把 {@code 0,2,3} 解析成「这些下标的源目录集合」。
	 *
	 * <p>null / 空 = 不筛（全部源）。重新扫描后按下标取当前目录 ⇒ 即使对话框开着期间
	 * 目录顺序变了，也不会错配到别的存档。
	 */
	private static Set<Path> resolveSelection(MinecraftServer server, SaveScanner.Scope scope, String selection) {
		if (selection == null) {
			return null;
		}
		Set<Integer> indices = new LinkedHashSet<>();
		for (String part : selection.split(",")) {
			String t = part.trim();
			if (t.isEmpty()) {
				continue;
			}
			try {
				indices.add(Integer.parseInt(t));
			} catch (NumberFormatException ignored) {
				// 脏数据跳过
			}
		}
		if (indices.isEmpty()) {
			return null;   // 解析不出任何下标 → 视为「全部」（对话框未提供选择时）
		}
		List<SaveScanner.Source> all = PlayerDataImport.scanSources(server, null, scope);
		Set<Path> keep = new LinkedHashSet<>();
		for (int i : indices) {
			if (i >= 0 && i < all.size()) {
				keep.add(all.get(i).worldRoot());
			}
		}
		return keep;
	}

	/** 把本次扫描范围 + 发起者写进 {@code rhythm_axe:map_list}。 */
	private static void writeScope(MinecraftServer server, ServerPlayer player, SaveScanner.Scope scope) {
		try {
			var id = net.minecraft.resources.Identifier.parse("rhythm_axe:map_list");
			var storage = server.getCommandStorage();
			CompoundTag tag = storage.get(id).copy();
			tag.putInt("import_scope", scope == SaveScanner.Scope.OTHER_VERSIONS ? 1 : 0);
			tag.putString("import_owner", ownerKey(player));
			storage.set(id, tag);
		} catch (Throwable t) {
			RhythmAxeMod.LOGGER.warn("[Import] 记录扫描范围失败: {}", t.toString());
		}
	}

	/**
	 * 当前导入的发起者 key；没有进行中的导入返回 null。
	 *
	 * <p>判据是 {@code import_owner} 存在（不是 import_scope）：scope 可能因历史原因残留，
	 * 但只有弹过预览才会写 owner ⇒ 旧残留不会把人永久挡住。
	 */
	private static String currentOwner(MinecraftServer server) {
		try {
			CompoundTag tag = server.getCommandStorage()
					.get(net.minecraft.resources.Identifier.parse("rhythm_axe:map_list"));
			if (!tag.contains("import_owner")) {
				return null;
			}
			String owner = tag.getStringOr("import_owner", "");
			return owner.isEmpty() ? null : owner;
		} catch (Throwable t) {
			return null;
		}
	}

	private static boolean isOwner(MinecraftServer server, ServerPlayer player) {
		String holder = currentOwner(server);
		return holder == null || holder.equals(ownerKey(player));
	}

	private static void releaseImport(MinecraftServer server) {
		try {
			var id = net.minecraft.resources.Identifier.parse("rhythm_axe:map_list");
			var storage = server.getCommandStorage();
			CompoundTag tag = storage.get(id).copy();
			tag.remove("import_scope");
			tag.remove("import_owner");
			storage.set(id, tag);
		} catch (Throwable t) {
			RhythmAxeMod.LOGGER.warn("[Import] 释放导入槽位失败: {}", t.toString());
		}
	}

	/**
	 * 玩家身份 key（{@code u0-u1-u2-u3}，UUID 四个 int 拼串）。
	 *
	 * <p>与 {@code scores} 里的玩家 key **完全同格式**。
	 *
	 * <p>⚠️ 别用 {@code getMostSignificantBits()}：那是两个 long，和存档里的 {@code [I;a,b,c,d]}
	 * 是两种格式，互相对不上（2026-11-18 踩坑）。
	 */
	private static String ownerKey(ServerPlayer player) {
		UUID uuid = player.getUUID();
		long msb = uuid.getMostSignificantBits();
		long lsb = uuid.getLeastSignificantBits();
		return (int) (msb >> 32) + "-" + (int) msb + "-" + (int) (lsb >> 32) + "-" + (int) lsb;
	}

	/**
	 * 把对话框 NBT 显示给指定玩家。
	 *
	 * <p>走直接发包而不是 {@code /dialog show}：后者需要权限 2，玩家的命令源可能是非 OP。
	 */
	private static void showDialog(MinecraftServer server, ServerPlayer player, CompoundTag dialogNbt) {
		try {
			var ops = net.minecraft.resources.RegistryOps.create(
					net.minecraft.nbt.NbtOps.INSTANCE, server.registryAccess());
			var dialog = net.minecraft.server.dialog.Dialog.DIRECT_CODEC
					.parse(ops, dialogNbt)
					.resultOrPartial(err -> RhythmAxeMod.LOGGER.warn("[Import] 对话框解析失败: {}", err))
					.orElse(null);
			if (dialog == null) {
				tell(player, "对话框生成失败（详见日志）", 0xFF5555);
				return;
			}
			player.connection.send(new net.minecraft.network.protocol.common.ClientboundShowDialogPacket(
					net.minecraft.core.Holder.direct(dialog)));
		} catch (Throwable t) {
			RhythmAxeMod.LOGGER.warn("[Import] 显示对话框失败: {}", t.toString());
			tell(player, "对话框显示失败：" + t.getMessage(), 0xFF5555);
		}
	}

	private static ServerPlayer requirePlayer(CommandSourceStack source) throws CommandSyntaxException {
		if (source.getEntity() instanceof ServerPlayer player) {
			return player;
		}
		throw ERROR_NOT_PLAYER.create();
	}

	private static void tell(ServerPlayer player, String text, int rgb) {
		player.sendSystemMessage(Component.literal("[导入成绩] ").withStyle(s -> s.withColor(0xFFD700))
				.append(Component.literal(text).withStyle(s -> s.withColor(rgb))));
	}
}