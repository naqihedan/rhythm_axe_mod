package name.rhythm_axe_mod.playerdata;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;

import name.rhythm_axe_mod.RhythmAxeMod;

/**
 * 旧存档数据导入的编排层：扫描 → 预览 → 写回。
 *
 * <p>与 {@link ImportSection} 的分工：本类管「找源、筛源、合并多源、拼预览、串流程」，
 * section 只管「某类数据怎么抽 / 怎么比 / 怎么写」。将来加货币 / 藏品 / 自制谱，
 * 只需在 {@link #sections()} 注册，命令与对话框零改动。
 *
 * <p>无状态：预览结果不入 storage，确认时**重新扫描 + 重读**再写回 ⇒ 幂等，
 * 重复确认 / 过期对话框都只会得到「0 条更新」，不会写坏数据。
 */
public final class PlayerDataImport {
	private PlayerDataImport() {
	}

	/** 已注册的数据类型（顺序 = 预览中的显示顺序）。 */
	private static List<ImportSection> sections() {
		return List.of(new ScoresSection());
	}

	/** 一次导入的扫描结果。 */
	public record Plan(List<SaveScanner.Source> sources, List<SectionPlan> sections,
			List<SaveScanner.Source> contributors, SaveScanner.Scope scope) {
		public boolean isEmpty() {
			return sections.isEmpty();
		}
	}

	/** 单个 section 的预览结果。 */
	public record SectionPlan(ImportSection section, CompoundTag incoming, List<String> lines) {
	}

	/**
	 * 扫描并生成预览计划（全部源）。
	 *
	 * @param server 服务端
	 * @param only   只读这个路径（非 null 时忽略 scope）
	 * @param scope  扫描范围
	 */
	public static Plan plan(MinecraftServer server, Path only, SaveScanner.Scope scope) {
		return plan(server, only, scope, null);
	}

	/**
	 * 扫描并生成预览计划。
	 *
	 * @param server 服务端
	 * @param only   只读这个路径（非 null 时忽略 scope）
	 * @param scope  扫描范围
	 * @param keep   只保留这些源的 {@code worldRoot}（null = 全部）；用于「玩家勾选了部分旧存档」
	 */
	public static Plan plan(MinecraftServer server, Path only, SaveScanner.Scope scope, Set<Path> keep) {
		List<SaveScanner.Source> sources = scanSources(server, only, scope);
		if (keep != null) {
			List<SaveScanner.Source> filtered = new ArrayList<>();
			for (SaveScanner.Source src : sources) {
				if (keep.contains(src.worldRoot())) {
					filtered.add(src);
				}
			}
			sources = filtered;
		}

		List<SectionPlan> plans = new ArrayList<>();
		// 真正「有数据可导入」的源（扫到的存档可能一个成绩都没有；对话框不该把它们报成来源）
		Map<SaveScanner.Source, Boolean> hits = new LinkedHashMap<>();
		for (ImportSection section : sections()) {
			List<CompoundTag> parts = new ArrayList<>();
			for (SaveScanner.Source src : sources) {
				CompoundTag part = section.extract(src.contents());
				if (part != null) {
					parts.add(part);
					hits.put(src, Boolean.TRUE);
				}
			}
			if (parts.isEmpty()) {
				continue;
			}
			CompoundTag incoming = section.mergeIncoming(parts);
			plans.add(new SectionPlan(section, incoming, section.summarize(incoming, section.readCurrent(server))));
		}
		return new Plan(sources, plans, List.copyOf(hits.keySet()), scope);
	}

	/**
	 * 执行写回（重新扫描，不依赖之前的预览）。
	 *
	 * @param server  服务端
	 * @param only    只读这个路径（null = 按 scope 扫描）
	 * @param scope   扫描范围
	 * @param keep    只保留这些源的 {@code worldRoot}（null = 全部）
	 * @param mode    合并模式
	 * @param reports 每个 section 的写回结果（按顺序 append）
	 */
	public static void apply(MinecraftServer server, Path only, SaveScanner.Scope scope, Set<Path> keep,
			ImportSection.MergeMode mode, List<ImportSection.Result> reports) {
		Plan plan = plan(server, only, scope, keep);
		for (SectionPlan sp : plan.sections()) {
			reports.add(sp.section().apply(server, sp.incoming(), mode));
		}
	}

	/** 按范围（或指定路径）取全部源，不筛。 */
	public static List<SaveScanner.Source> scanSources(MinecraftServer server, Path only, SaveScanner.Scope scope) {
		if (only != null) {
			try {
					return SaveScanner.readPath(only);
			} catch (IOException e) {
				RhythmAxeMod.LOGGER.warn("[Import] 指定路径不可用 {}: {}", only, e.toString());
				return List.of();
			}
		}
		return SaveScanner.scan(server, scope);
	}
}