package name.rhythm_axe_mod.playerdata;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * 在磁盘上找「旧存档」并读它们的 {@code rhythm_axe} 命令存储。
 *
 * <p><b>隐私原则</b>：默认**只扫当前实例自己的 {@code saves/}**。
 * 读实例外（相邻实例、{@code .minecraft/saves}）的存档必须由玩家显式选择
 * （见 {@link Scope}）——未经同意去翻别的目录不合适，而且启动器/隔离方式各不相同，
 * 猜错还会扫出无关内容。
 *
 * <p>启动器差异：{@code gameDir} 不一定是 {@code versions/<实例>}（PCL 隔离时才是），
 * 也可能就等于 {@code .minecraft}（未开隔离，或原版启动器）。所以「上一个目录叫什么」
 * 只能当**线索**，不能当前提：{@link Scope} 里除默认级外，都要先定位根目录再决定扫哪。
 */
public final class SaveScanner {
	/** 每个世界里的存储文件（相对世界根目录）。 */
	private static final String STORAGE_RELATIVE = "data/rhythm_axe/command_storage.dat";

	private SaveScanner() {
	}

	/** 扫描范围（逐级扩大 = 逐级「更越界」，所以每一级都得玩家点头）。 */
	public enum Scope {
		/** 只扫当前实例的 {@code saves/}（默认，不越界）。 */
			SAME_INSTANCE("当前实例", "只读当前实例 saves/ 下的其它世界"),
			/** 当前实例 + {@code versions/} 下其它实例 + {@code .minecraft/saves/}（一次到顶）。 */
			OTHER_VERSIONS("其他版本", "还会读 versions/ 下其它版本实例的 saves/，以及 .minecraft/saves/（未开版本隔离时的位置）");

		private final String label;
		private final String detail;

		Scope(String label, String detail) {
			this.label = label;
			this.detail = detail;
		}

		public String label() {
			return label;
		}

		/** 一句话说明「这一级会多读什么」。 */
		public String detail() {
			return detail;
		}

		/** 解析命令参数；未知一律回落到默认级（不越界）。 */
		public static Scope byName(String name) {
				return "others".equalsIgnoreCase(name) || "wide".equalsIgnoreCase(name)
						? OTHER_VERSIONS : SAME_INSTANCE;
		}
	}

		/**
		 * 一个可导入的旧存档。
		 *
		 * @param worldRoot 世界文件夹
		 * @param label     展示名（{@code 实例名/世界名}）
		 * @param contents  {@code data.contents} 内容
		 * @param openedAt  最后打开时间（{@code level.dat} 修改时间；0 = 读不到）
		 */
		public record Source(Path worldRoot, String label, CompoundTag contents, long openedAt) {
	}

	/**
	 * 扫描指定范围内的旧存档。
	 *
		 * <p>结果按**最后打开时间倒序**（最近的在前）：玩家最想恢复的几乎总是最近那个存档。
		 *
	 * @param server 当前服务端（用它的世界路径反推目录）
	 * @param scope  扫描范围
	 * @return 含数据内容的旧存档（不含当前世界）
	 */
	public static List<Source> scan(MinecraftServer server, Scope scope) {
		List<Source> out = new ArrayList<>();
		Path current = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
		for (Path dir : candidateSaveDirs(server, scope)) {
			if (Files.isDirectory(dir)) {
				collectFromSaveDir(dir, current, out);
			}
		}
			out.sort((a, b) -> Long.compare(b.openedAt(), a.openedAt()));
		return out;
	}

		/**
		 * 世界的「最后打开时间」（epoch ms）；读不到返回 0。
		 *
		 * <p>取 {@code level.dat} 的修改时间：原版每次进世界存档都会重写它，所以它比
		 * 世界文件夹 mtime 更贴近「最后一次玩」；{@code session.lock} 也在这个位置但会被
		 * 运行中的进程占用，读它的 mtime 更可靠、但会因「正好在玩」而偏新，这里优先
		 * {@code level.dat}，退而求其次用文件夹 mtime。
		 */
		/**
	 * 世界的「最后打开时间」（epoch ms）；读不到返回 0。
	 *
	 * <p>取 {@code level.dat} 的修改时间：原版每次进世界存档都会重写它，所以它比
	 * 世界文件夹 mtime 更贴近「最后一次玩」。
	 */
	public static long lastOpenedAtOf(Path worldRoot) {
		return lastOpenedAt(worldRoot);
	}

	private static long lastOpenedAt(Path worldRoot) {
			for (String candidate : new String[] { "level.dat", "level.dat_old" }) {
				Path p = worldRoot.resolve(candidate);
				if (Files.isRegularFile(p)) {
					try {
						return Files.getLastModifiedTime(p).toMillis();
					} catch (IOException ignored) {
						// 继续尝试下一个
					}
				}
			}
			try {
				return Files.getLastModifiedTime(worldRoot).toMillis();
			} catch (IOException e) {
				return 0L;
			}
		}

	/**
	 * 列出该范围会读的所有目录（给对话框做「将要读取」的透明展示）。
	 *
	 * @return 实际存在的目录；顺序 = 读取顺序
	 */
	public static List<Path> readableDirs(MinecraftServer server, Scope scope) {
		List<Path> out = new ArrayList<>();
		for (Path dir : candidateSaveDirs(server, scope)) {
			if (Files.isDirectory(dir)) {
				out.add(dir);
			}
		}
		return out;
	}

	/**
		 * 只读指定路径（世界文件夹 / {@code saves} 目录 / 直接给 {@code command_storage.dat}）。
		 *
		 * <p>支持三种形态，因为玩家粘贴的路径五花八门：
		 * <ol>
		 *   <li>{@code .../command_storage.dat} → 直接读这一个文件；</li>
		 *   <li>{@code .../saves/<世界>}（含 {@code level.dat}）→ 读该世界；</li>
		 *   <li>{@code .../saves}（本身不是世界，但子目录里有）→ <b>扫描其下所有世界</b>，
		 *       并**跳过当前世界**。</li>
		 * </ol>
	 *
		 * @param path     要读的路径
		 * @param skipPath 要跳过的世界根（通常是当前世界）；null = 不跳过
	 */
		public static List<Source> readPath(Path path, Path skipPath) throws IOException {
		Path abs = path.toAbsolutePath().normalize();
				Path skip = skipPath == null ? null : skipPath.toAbsolutePath().normalize();
				if (!Files.exists(abs)) {
					throw new IOException("路径不存在：" + abs);
				}

				// ① 直接给了存储文件
		if (Files.isRegularFile(abs)) {
					Path worldRoot = abs.getParent() == null ? abs
							: abs.getParent().getParent() == null ? abs
							: abs.getParent().getParent().getParent();
					if (skip != null && worldRoot.equals(skip)) {
						throw new IOException("这是当前世界，不能从它自己导入：" + worldRoot);
					}
					Source one = readWorld(worldRoot);
					if (one == null) {
						throw new IOException("该文件不是有效的节奏地图存储：" + abs);
					}
					return List.of(one);
				}

				// ② 世界文件夹（自己就有 storage）
				if (Files.isRegularFile(abs.resolve(STORAGE_RELATIVE))) {
					if (skip != null && abs.equals(skip)) {
						throw new IOException("这是当前世界，不能从它自己导入：" + abs);
					}
					Source one = readWorld(abs);
					return one == null ? List.of() : List.of(one);
				}

				// ③ 当作「一组世界的父目录」：遍历子目录（跳过当前世界）
				List<Source> out = new ArrayList<>();
				try (DirectoryStream<Path> children = Files.newDirectoryStream(abs)) {
					for (Path child : children) {
						if (!Files.isDirectory(child)) {
							continue;
						}
						Path normalized = child.toAbsolutePath().normalize();
						if (skip != null && normalized.equals(skip)) {
							continue;
						}
						if (Files.isRegularFile(child.resolve(STORAGE_RELATIVE))) {
							Source one = readWorld(child);
							if (one != null) {
								out.add(one);
							}
						}
					}
				}
				if (out.isEmpty()) {
					throw new IOException("该目录及其子目录都没有可导入的节奏地图存档：" + abs);
		}
				out.sort((a, b) -> Long.compare(b.openedAt(), a.openedAt()));
				return out;
		}

		/**
		 * 兼容旧接口：不跳过当前世界。
		 *
		 * @see #readPath(Path, Path)
		 */
		public static List<Source> readPath(Path path) throws IOException {
				return readPath(path, null);
		}

		/**
		 * 兼容旧接口：只读一个世界（返回第一个命中的源）。
		 *
		 * @deprecated 用 {@link #readPath(Path)}，它支持 saves 目录并返回多个。
		 */
		@Deprecated
		public static Source readOne(Path path) throws IOException {
				List<Source> all = readPath(path);
				return all.isEmpty() ? null : all.get(0);
		}

		/** 读单个世界；没有数据返回 null。 */
		private static Source readWorld(Path worldRoot) {
				Path file = worldRoot.resolve(STORAGE_RELATIVE);
		if (!Files.isRegularFile(file)) {
					return null;
		}
				try {
					CompoundTag root = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
					CompoundTag contents = extractContents(root);
					if (contents == null) {
						return null;
					}
					Path parent = worldRoot.getParent();
					String instance = parent == null || parent.getParent() == null ? ""
							: (parent.getFileName() == null ? "" : parent.getFileName().toString());
					String label = labelOf(parent, worldRoot);
					return new Source(worldRoot, label, contents, lastOpenedAt(worldRoot));
				} catch (IOException e) {
					return null;
		}
	}

	// ── 内部 ──

	/** 该范围要扫的 saves 目录（去重、按「越界程度」排序）。 */
	private static List<Path> candidateSaveDirs(MinecraftServer server, Scope scope) {
		Set<Path> dirs = new LinkedHashSet<>();
		Path currentWorld = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
		Path savesDir = currentWorld.getParent();          // <gameDir>/saves
		if (savesDir == null) {
			return List.of();
		}
		dirs.add(savesDir);                                // ① 任何范围都包含自己
		if (scope == Scope.SAME_INSTANCE) {
			return new ArrayList<>(dirs);
		}

				// ② 一次到顶：其它版本实例 + .minecraft/saves。
				//    「相邻实例」与「整个 .minecraft」合并为一级，理由：两者对玩家的意义相同
				//    （都是「本实例之外」），分两级只会多一次点击、少一层清晰度。
		Path gameDir = savesDir.getParent();
		if (gameDir == null) {
			return new ArrayList<>(dirs);
		}
				// 兄弟实例在**实例目录的父目录**（PCL 隔离时是 versions/）下面，不是 gameDir 里面。
				addSiblingInstances(dirs, gameDir.getParent());
				Path root = minecraftRoot(gameDir);
		if (root != null) {
					dirs.add(root.resolve("saves"));               // 未开隔离时 .minecraft/saves
		}
		return new ArrayList<>(dirs);
	}

	/** 把 {@code <parent>/versions/<实例>/saves} 全部加进来（parent 本身就是 versions 时直接用）。 */
	private static void addSiblingInstances(Set<Path> dirs, Path parent) {
		Path versionsDir = "versions".equalsIgnoreCase(nameOf(parent)) ? parent : parent.resolve("versions");
		if (!Files.isDirectory(versionsDir)) {
			return;
		}
		try (DirectoryStream<Path> stream = Files.newDirectoryStream(versionsDir)) {
			for (Path instance : stream) {
				if (Files.isDirectory(instance)) {
					dirs.add(instance.resolve("saves"));
				}
			}
		} catch (IOException ignored) {
			// 读不动就跳过
		}
	}

	/**
	 * 定位「minecraft 根目录」（含 {@code versions/} 或 {@code saves/} 的那一层）。
	 *
	 * <p>不假设启动器：<ul>
	 *   <li>PCL / HMCL 隔离：{@code <root>/versions/<实例>} ⇒ 上溯两级；</li>
	 *   <li>未开隔离 / 原版启动器：{@code gameDir} 就是 {@code <root>}（其下有 saves）；</li>
	 *   <li>都不像 ⇒ 退回 {@code gameDir.getParent()}（尽力而为，最多扫不到）。</li>
	 * </ul>
	 */
	private static Path minecraftRoot(Path gameDir) {
		Path parent = gameDir.getParent();
		if (parent != null && "versions".equalsIgnoreCase(nameOf(parent))) {
			Path root = parent.getParent();
			return root != null ? root : parent;
		}
		if (Files.isDirectory(gameDir.resolve("saves")) || Files.isDirectory(gameDir.resolve("versions"))) {
			return gameDir;
		}
		return parent;
	}

	private static void collectFromSaveDir(Path saveDir, Path currentWorld, List<Source> out) {
		Path instanceDir = saveDir.getParent();
		try (DirectoryStream<Path> worlds = Files.newDirectoryStream(saveDir)) {
			for (Path world : worlds) {
				if (!Files.isDirectory(world)) {
					continue;
				}
				Path normalized = world.toAbsolutePath().normalize();
				if (normalized.equals(currentWorld)) {
					continue;   // 当前世界：没必要跟自己合并
				}
				Path file = normalized.resolve(STORAGE_RELATIVE);
				if (!Files.isRegularFile(file)) {
					continue;
				}
				try {
					CompoundTag root = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
					CompoundTag contents = extractContents(root);
					if (contents != null) {
										out.add(new Source(normalized, labelOf(instanceDir, normalized), contents,
												lastOpenedAt(normalized)));
					}
				} catch (IOException e) {
					// 单个存档读坏了不影响其它源
					name.rhythm_axe_mod.RhythmAxeMod.LOGGER.warn("[Import] 读取旧存档失败 {}: {}", file, e.toString());
				}
			}
		} catch (IOException ignored) {
			// 目录读不了就跳过
		}
	}

	/** 展示名：{@code <实例名>/<世界名>}（不同实例可能重名，只给世界名分不清）。 */
	private static String labelOf(Path instanceDir, Path world) {
		String worldName = nameOf(world);
		if (instanceDir == null) {
			return worldName;
		}
		String instanceName = nameOf(instanceDir);
		if ("saves".equals(instanceName)) {
			return worldName;
		}
		return instanceName + "/" + worldName;
	}

	/**
	 * 从 {@code root} 里取出 {@code data.contents}。
	 *
	 * <p>存档结构：{@code {DataVersion:.., data:{contents:{<键>:<复合>}}}}，键**不含** namespace
	 * （namespace 由 {@code data/<namespace>/} 目录决定）。
	 */
	private static CompoundTag extractContents(CompoundTag root) {
		CompoundTag data = root.getCompoundOrEmpty("data");
		if (data.isEmpty()) {
			return null;
		}
		CompoundTag contents = data.getCompoundOrEmpty("contents");
		return contents.isEmpty() ? null : contents;
	}

	private static String nameOf(Path path) {
		Path name = path.getFileName();
		return name == null ? path.toString() : name.toString();
	}
}