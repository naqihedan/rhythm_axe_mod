package name.rhythm_axe_mod.playerdata;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

import name.rhythm_axe_mod.RhythmAxeMod;
import name.rhythm_axe_mod.networking.ImportPayloads;

/**
 * 导入界面的服务端处理：目录浏览 + 写回。
 *
 * <p>文件系统访问全在服务端（客户端不需要也不该能读存档外目录）；客户端只做展示与勾选。
 * 勾选按**世界路径**回传，服务端按路径重新定位，目录顺序变化不会错配。
 *
 * <p>默认浏览根 = {@code versions/}（即「所有实例」）。这样玩家一进来就能看到全部版本下的
 * 存档，不需要「扫描其他版本」那种两级开关。
 */
public final class ImportServerHandler {
	private static final String OWNER_KEY = "import_owner";

	private ImportServerHandler() {
	}

	public static void register() {
		ServerPlayNetworking.registerGlobalReceiver(ImportPayloads.BrowsePayload.TYPE,
				(payload, context) -> context.server().execute(() ->
						handleBrowse(context.player(), payload.path())));

		ServerPlayNetworking.registerGlobalReceiver(ImportPayloads.ApplyPayload.TYPE,
				(payload, context) -> context.server().execute(() ->
						handleApply(context.player(), payload.worldPaths(), payload.mode())));
	}

	// ── 浏览 ──

	private static void handleBrowse(ServerPlayer player, String path) {
		MinecraftServer server = player.level().getServer();
		if (server == null) {
			return;
		}
		if (!name.rhythm_axe_mod.AdminCheck.isAdmin(player)) {
			sendResult(player, new ImportPayloads.ResultPayload(false, 0, 0, 0,
					"只有管理员可以导入存档", 0, 0));
			return;
		}
		acquire(player);
		try {
				// ⚠️ 默认根必须是 versions/（所有实例），不能是 gameDir/saves——
				//    save 目录只是当前实例的，玩家要的是「所有版本下的存档」。
				Path current;
				Path currentWorld = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
				if (path == null || path.trim().isEmpty()) {
					current = defaultRoot(server, currentWorld);
				} else {
					current = Path.of(path.trim()).toAbsolutePath().normalize();
				}

			if (!Files.isDirectory(current)) {
				sendList(player, path, "", List.of(), "", server);
				return;
			}

			List<ImportPayloads.ItemPayload> items = new ArrayList<>();

			List<Path> dirs = new ArrayList<>();
			List<Path> worlds = new ArrayList<>();
			try (DirectoryStream<Path> children = Files.newDirectoryStream(current)) {
				for (Path child : children) {
					if (!Files.isDirectory(child)) {
						continue;
					}
					Path norm = child.toAbsolutePath().normalize();
					// 当前世界不列出来（不能从自己导入）
					if (norm.equals(currentWorld)) {
						continue;
					}
					if (Files.isRegularFile(norm.resolve("data/rhythm_axe/command_storage.dat"))) {
						worlds.add(norm);
					} else {
						dirs.add(norm);
					}
				}
			}

			// 文件夹排序（名字），存档按最后打开时间倒序
			dirs.sort(Comparator.comparing(p -> nameOf(p).toLowerCase()));
			worlds.sort(Comparator.comparingLong(SaveScanner::lastOpenedAtOf).reversed());

			// ".." 行（有上级时）
			Path parent = current.getParent();
			if (parent != null) {
				items.add(new ImportPayloads.ItemPayload("..", parent.toString(), false, 0, 0, 0, 0));
			}
			for (Path d : dirs) {
				items.add(new ImportPayloads.ItemPayload(nameOf(d), d.toString(), false, 0, 0, 0, 0));
			}
			for (Path w : worlds) {
				CompoundTag contents = readContents(w);
				ScoresSection.Stats st = contents == null ? ScoresSection.Stats.EMPTY
						: ScoresSection.statsOfExtracted(new ScoresSection().extract(contents));
				if (st.entries() == 0) {
					// 没有成绩的世界不列（避免噪音）；但仍作为不可导入项？→ 直接跳过
					continue;
				}
				items.add(new ImportPayloads.ItemPayload(
						nameOf(w), w.toString(), true,
						SaveScanner.lastOpenedAtOf(w), st.entries(), st.players(), st.maps()));
			}

			sendList(player, current.toString(), parent == null ? "" : parent.toString(), items, "", server);
			RhythmAxeMod.LOGGER.info("[Import] 浏览 {} → {} 个文件夹 / {} 个存档",
					current, dirs.size(), items.stream().filter(ImportPayloads.ItemPayload::isWorld).count());
		} catch (Throwable t) {
			RhythmAxeMod.LOGGER.warn("[Import] 浏览失败 {}: {}", path, t.toString());
			sendList(player, path == null ? "" : path, "", List.of(), "读取失败：" + t.getMessage(), server);
		}
	}

	/**
		 * 默认根：含 {@code versions/} 的那一层（即 {@code .minecraft}）。
		 *
		 * <p>从「当前世界」反推：{@code <root>/versions/<实例>/saves/<世界>}。
		 * 逐级上溯，找到第一个**含有 versions 子目录**的目录就返回它；找不到则用
		 * {@code world/saves} 的上一级。
		 */
		private static Path defaultRoot(MinecraftServer server, Path currentWorld) {
			Path p = currentWorld;
			for (int i = 0; i < 5 && p != null; i++) {
				if (Files.isDirectory(p.resolve("versions"))) {
					return p.resolve("versions");      // 直接给 versions/，列表里就是各实例
				}
				p = p.getParent();
		}
			// 兜底：当前实例的 saves 目录
			Path saves = currentWorld.getParent();
			return saves != null ? saves : currentWorld;
	}

	private static void sendList(ServerPlayer player, String path, String parent,
			List<ImportPayloads.ItemPayload> items, String message, MinecraftServer server) {
		CompoundTag current = new ScoresSection().readCurrent(server);
		ScoresSection.Stats cur = ScoresSection.statsOfExtracted(current);
		ServerPlayNetworking.send(player, new ImportPayloads.ListPayload(
				path == null ? "" : path, parent == null ? "" : parent, items,
				cur.players(), cur.entries()));
		if (message != null && !message.isEmpty()) {
					RhythmAxeMod.LOGGER.warn("[Import] {}", message);
		}
	}

	private static CompoundTag readContents(Path worldRoot) {
		try {
			Path f = worldRoot.resolve("data/rhythm_axe/command_storage.dat");
			if (!Files.isRegularFile(f)) {
				return null;
			}
			CompoundTag root = net.minecraft.nbt.NbtIo.readCompressed(f,
					net.minecraft.nbt.NbtAccounter.unlimitedHeap());
			CompoundTag data = root.getCompoundOrEmpty("data");
			CompoundTag contents = data.getCompoundOrEmpty("contents");
			return contents.isEmpty() ? null : contents;
		} catch (IOException e) {
			return null;
		}
	}

	// ── 写回 ──

	private static void handleApply(ServerPlayer player, List<String> worldPaths, int mode) {
		MinecraftServer server = player.level().getServer();
		if (server == null) {
			return;
		}
		if (!name.rhythm_axe_mod.AdminCheck.isAdmin(player)) {
			sendResult(player, new ImportPayloads.ResultPayload(false, 0, 0, 0,
					"只有管理员可以导入存档", 0, 0));
			return;
		}
		if (!isOwner(player)) {
			sendResult(player, new ImportPayloads.ResultPayload(false, 0, 0, 0,
					"这次导入由另一位玩家发起，请自己重新打开界面", 0, 0));
			return;
		}
		try {
			Set<Path> keep = new LinkedHashSet<>();
			for (String p : worldPaths) {
				Path abs;
				try {
					abs = Path.of(p).toAbsolutePath().normalize();
				} catch (Throwable t) {
					continue;
				}
				if (Files.isRegularFile(abs.resolve("data/rhythm_axe/command_storage.dat"))) {
					keep.add(abs);
				}
			}
			if (keep.isEmpty()) {
				sendResult(player, new ImportPayloads.ResultPayload(false, 0, 0, 0,
						"勾选的存档已不可用（可能被移动或删除）", 0, 0));
				release(player);
				return;
			}

			ImportSection.MergeMode m = mode == 1
					? ImportSection.MergeMode.OVERWRITE : ImportSection.MergeMode.MERGE;
			List<ImportSection.Result> reports = new ArrayList<>();
			PlayerDataImport.apply(server, null, SaveScanner.Scope.OTHER_VERSIONS, keep, m, reports);

			int added = 0;
			int refreshed = 0;
			int total = 0;
			for (ImportSection.Result r : reports) {
				added += r.added();
				refreshed += r.refreshed();
				total += r.total();
			}

			// 写回会改变当前存档的玩家数/条数，随结果一起回传，界面顶部状态即刻刷新
			ScoresSection.Stats cur = ScoresSection.statsOfExtracted(
					new ScoresSection().readCurrent(server));
			sendResult(player, new ImportPayloads.ResultPayload(true, added, refreshed, total, m.label(),
					cur.players(), cur.entries()));
			RhythmAxeMod.LOGGER.info("[Import] UI 写回完成 by={} mode={} keep={} added={} refreshed={} total={}",
					player.getGameProfile().name(), m, keep.size(), added, refreshed, total);
			release(player);
		} catch (Throwable t) {
			RhythmAxeMod.LOGGER.warn("[Import] UI 写回失败: {}", t.toString());
			sendResult(player, new ImportPayloads.ResultPayload(false, 0, 0, 0,
					"写入失败：" + t.getMessage(), 0, 0));
			release(player);
		}
	}

	// ── 并发槽位 ──

	private static void acquire(ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		if (server == null) {
			return;
		}
		var id = net.minecraft.resources.Identifier.parse("rhythm_axe:map_list");
		CompoundTag tag = server.getCommandStorage().get(id).copy();
		tag.putString(OWNER_KEY, ownerKey(player));
		server.getCommandStorage().set(id, tag);
	}

	private static boolean isOwner(ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		if (server == null) {
			return false;
		}
		CompoundTag tag = server.getCommandStorage()
				.get(net.minecraft.resources.Identifier.parse("rhythm_axe:map_list"));
		if (!tag.contains(OWNER_KEY)) {
			return true;
		}
		String owner = tag.getStringOr(OWNER_KEY, "");
		return owner.isEmpty() || owner.equals(ownerKey(player));
	}

	private static void release(ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		if (server == null) {
			return;
		}
		var id = net.minecraft.resources.Identifier.parse("rhythm_axe:map_list");
		CompoundTag tag = server.getCommandStorage().get(id).copy();
		tag.remove(OWNER_KEY);
		server.getCommandStorage().set(id, tag);
	}

	private static String ownerKey(ServerPlayer player) {
		java.util.UUID uuid = player.getUUID();
		long msb = uuid.getMostSignificantBits();
		long lsb = uuid.getLeastSignificantBits();
		return (int) (msb >> 32) + "-" + (int) msb + "-" + (int) (lsb >> 32) + "-" + (int) lsb;
	}

	private static String nameOf(Path p) {
		Path n = p.getFileName();
		return n == null ? p.toString() : n.toString();
	}

	private static void sendResult(ServerPlayer player, ImportPayloads.ResultPayload payload) {
		ServerPlayNetworking.send(player, payload);
	}
}