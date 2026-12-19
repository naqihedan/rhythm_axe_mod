package name.rhythm_axe_mod.playerdata;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.CommandStorage;

/**
 * 成绩（最高分 / 排行榜）导入。
 *
 * <p>存储格式（与数据包《谱面存储格式.md》一致）：
 * <pre>
 * rhythm_axe:scores.&lt;玩家key&gt;.&lt;mapid&gt; = {name:"..", score:N, health:P}
 * rhythm_axe:scores_index.&lt;mapid&gt;         = ["玩家key", ...]
 * </pre>
 * 玩家 key = 该玩家 UUID 四个 int 拼串（原版拿不到 UUID 字符串）。
 */
public final class ScoresSection implements ImportSection {
	public static final String ID = "scores";
	private static final Identifier SCORES = Identifier.parse("rhythm_axe:scores");
	private static final Identifier SCORES_INDEX = Identifier.parse("rhythm_axe:scores_index");

	@Override
	public String id() {
		return ID;
	}

	@Override
	public String displayName() {
		return "成绩（最高分 / 排行榜）";
	}

	/** 抽出的数据：{scores:<key>.<mapid>={...}, index:<mapid>:["key",...]}。 */
	@Override
	public CompoundTag extract(CompoundTag contents) {
		CompoundTag scores = contents.getCompoundOrEmpty("scores");
		CompoundTag index = contents.getCompoundOrEmpty("scores_index");
		if (scores.isEmpty() && index.isEmpty()) {
			return null;
		}
		CompoundTag out = new CompoundTag();
		out.put("scores", scores.copy());
		out.put("index", index.copy());
		return out;
	}

	/**
		 * 多源合成：同一 (玩家, 谱面) 取最高分。
		 *
		 * <p>玩家可能留着 2~3 个旧实例（每次更新都没删），各源里的成绩时间不同；取最高能让
		 * 「最近一次更新前的高分」不被更老的存档压掉。
		 */
		@Override
		public CompoundTag mergeIncoming(List<CompoundTag> parts) {
			if (parts.isEmpty()) {
				return null;
			}
			Map<String, Map<String, CompoundTag>> merged = new LinkedHashMap<>();
			Map<String, ListTag> indexMerged = new LinkedHashMap<>();
			for (CompoundTag part : parts) {
				CompoundTag scores = part.getCompoundOrEmpty("scores");
				for (String key : scores.keySet()) {
					Map<String, CompoundTag> dst = merged.computeIfAbsent(key, k -> new LinkedHashMap<>());
					CompoundTag maps = scores.getCompoundOrEmpty(key);
					for (String mapid : maps.keySet()) {
						CompoundTag entry = maps.getCompoundOrEmpty(mapid).copy();
						CompoundTag existing = dst.get(mapid);
						if (existing == null || entry.getIntOr("score", 0) > existing.getIntOr("score", 0)) {
							dst.put(mapid, entry);
						}
					}
				}
				CompoundTag index = part.getCompoundOrEmpty("index");
				for (String mapid : index.keySet()) {
					ListTag dst = indexMerged.computeIfAbsent(mapid, m -> new ListTag());
					Set<String> seen = new HashSet<>();
					for (int i = 0; i < dst.size(); i++) {
						dst.getString(i).ifPresent(seen::add);
					}
					ListTag src = index.getListOrEmpty(mapid);
					for (int i = 0; i < src.size(); i++) {
						String key = src.getStringOr(i, "");
						if (!key.isEmpty() && seen.add(key)) {
							dst.add(StringTag.valueOf(key));
						}
					}
				}
			}
			CompoundTag out = new CompoundTag();
			CompoundTag scoresOut = new CompoundTag();
			for (Map.Entry<String, Map<String, CompoundTag>> player : merged.entrySet()) {
				CompoundTag maps = new CompoundTag();
				for (Map.Entry<String, CompoundTag> map : player.getValue().entrySet()) {
					maps.put(map.getKey(), map.getValue());
				}
				scoresOut.put(player.getKey(), maps);
			}
			CompoundTag indexOut = new CompoundTag();
			for (Map.Entry<String, ListTag> e : indexMerged.entrySet()) {
				indexOut.put(e.getKey(), e.getValue());
			}
			out.put("scores", scoresOut);
			out.put("index", indexOut);
			return out;
		}

		@Override
			public CompoundTag readCurrent(MinecraftServer server) {
				CompoundTag scores = server.getCommandStorage().get(SCORES);
				CompoundTag index = server.getCommandStorage().get(SCORES_INDEX);
				if (scores.isEmpty() && index.isEmpty()) {
					return null;
				}
				CompoundTag out = new CompoundTag();
				out.put("scores", scores.copy());
				out.put("index", index.copy());
				return out;
			}

			@Override
	public List<String> summarize(CompoundTag incoming, CompoundTag current) {
		CompoundTag inScores = incoming.getCompoundOrEmpty("scores");
		CompoundTag curScores = current == null ? new CompoundTag() : current.getCompoundOrEmpty("scores");

		Map<String, Integer> curFlat = flatten(curScores);
		Map<String, Integer> inFlat = flatten(inScores);

		int added = 0;
		int higher = 0;
		int lower = 0;
		int same = 0;
		for (Map.Entry<String, Integer> e : inFlat.entrySet()) {
			Integer cur = curFlat.get(e.getKey());
			if (cur == null) {
				added++;
			} else if (e.getValue() > cur) {
				higher++;
			} else if (e.getValue() < cur) {
				lower++;
			} else {
				same++;
			}
		}
		int curOnly = 0;
		for (String k : curFlat.keySet()) {
			if (!inFlat.containsKey(k)) {
				curOnly++;
			}
		}

		List<String> lines = new ArrayList<>();
		lines.add("旧存档成绩：" + countPlayers(inScores) + " 名玩家 × " + countMaps(inScores)
				+ " 张谱面，共 " + inFlat.size() + " 条");
		if (curFlat.isEmpty()) {
			lines.add("当前存档还没有任何成绩");
		}
		StringBuilder sb = new StringBuilder("对比当前：");
		sb.append("新增 ").append(added).append(" 条");
		if (!curFlat.isEmpty()) {
			sb.append(" · 旧分更高 ").append(higher).append(" 条")
				.append(" · 当前更高 ").append(lower).append(" 条")
				.append(" · 相同 ").append(same).append(" 条");
		}
		lines.add(sb.toString());
		if (curOnly > 0) {
			lines.add("当前存档独有 " + curOnly + " 条（不会被删除）");
		}
		return lines;
	}

	@Override
	public Result apply(MinecraftServer server, CompoundTag incoming, MergeMode mode) {
		CommandStorage storage = server.getCommandStorage();
		CompoundTag curScores = storage.get(SCORES);
		CompoundTag curIndex = storage.get(SCORES_INDEX);
		CompoundTag inScores = incoming.getCompoundOrEmpty("scores");

		Map<String, Map<String, CompoundTag>> result = flattenTags(curScores);
		Map<String, Map<String, CompoundTag>> src = flattenTags(inScores);

		int added = 0;
		int refreshed = 0;
		int kept = 0;
		for (Map.Entry<String, Map<String, CompoundTag>> player : src.entrySet()) {
			String key = player.getKey();
			Map<String, CompoundTag> curMaps = result.computeIfAbsent(key, k -> new LinkedHashMap<>());
			for (Map.Entry<String, CompoundTag> map : player.getValue().entrySet()) {
				String mapid = map.getKey();
				CompoundTag old = map.getValue();
				int oldScore = old.getIntOr("score", 0);
				CompoundTag existing = curMaps.get(mapid);
				if (existing == null) {
					curMaps.put(mapid, old.copy());
					added++;
					continue;
				}
				int curScore = existing.getIntOr("score", 0);
				boolean write = mode == MergeMode.OVERWRITE || oldScore > curScore;
				if (write) {
					// 分数变低也算「刷新」——覆盖模式下这是预期行为，反馈里如实计数
					curMaps.put(mapid, old.copy());
					refreshed++;
				} else {
					kept++;
				}
			}
		}

		// 重新组装 scores 复合（保留 name / health 等原字段）
		CompoundTag newScores = new CompoundTag();
		for (Map.Entry<String, Map<String, CompoundTag>> player : result.entrySet()) {
			CompoundTag maps = new CompoundTag();
			for (Map.Entry<String, CompoundTag> map : player.getValue().entrySet()) {
				maps.put(map.getKey(), map.getValue());
			}
			newScores.put(player.getKey(), maps);
		}

		// scores_index：现有 ∪ 本次导入（去重，保持顺序）
		CompoundTag newIndex = curIndex.copy();
		CompoundTag inIndex = incoming.getCompoundOrEmpty("index");
		for (String mapid : inIndex.keySet()) {
			ListTag dst = newIndex.getListOrEmpty(mapid).copy();
			Set<String> seen = new HashSet<>();
			for (int i = 0; i < dst.size(); i++) {
				dst.getString(i).ifPresent(seen::add);
			}
			ListTag inList = inIndex.getListOrEmpty(mapid);
			for (int i = 0; i < inList.size(); i++) {
				String key = inList.getStringOr(i, "");
				if (!key.isEmpty() && seen.add(key)) {
					dst.add(StringTag.valueOf(key));
				}
			}
			newIndex.put(mapid, dst);
		}

		storage.set(SCORES, newScores);
		storage.set(SCORES_INDEX, newIndex);
		// 数据包在下一刻统一重建 Best 10。旧数据包没有 Rating 时无需通知。
		Identifier rating = Identifier.parse("rhythm_axe:rating");
		CompoundTag state = storage.get(rating);
		if (state.contains("migrated")) {
			CompoundTag pending = state.copy();
			pending.putBoolean("dirty", true);
			storage.set(rating, pending);
		}

		int total = 0;
		for (Map<String, CompoundTag> maps : result.values()) {
			total += maps.size();
		}
		return new Result(added, refreshed, kept, total);
	}

	// ── 内部工具 ──

	/** 摊平成 "key.mapid" → score（对比统计用）。 */
	private static Map<String, Integer> flatten(CompoundTag scores) {
		Map<String, Integer> out = new HashMap<>();
		for (String key : scores.keySet()) {
			CompoundTag maps = scores.getCompoundOrEmpty(key);
			for (String mapid : maps.keySet()) {
				out.put(key + "." + mapid, maps.getCompoundOrEmpty(mapid).getIntOr("score", 0));
			}
		}
		return out;
	}

	/** 摊平成 key → mapid → 条目（合并用，保留全部字段）。 */
	private static Map<String, Map<String, CompoundTag>> flattenTags(CompoundTag scores) {
		Map<String, Map<String, CompoundTag>> out = new LinkedHashMap<>();
		for (String key : scores.keySet()) {
			CompoundTag maps = scores.getCompoundOrEmpty(key);
			Map<String, CompoundTag> inner = new LinkedHashMap<>();
			for (String mapid : maps.keySet()) {
				inner.put(mapid, maps.getCompoundOrEmpty(mapid).copy());
			}
			if (!inner.isEmpty()) {
				out.put(key, inner);
			}
		}
		return out;
	}

	/** 一组成绩的统计（界面列表用：玩家数 × 谱面数 = 条目数）。 */
		public record Stats(int players, int maps, int entries) {
			public static final Stats EMPTY = new Stats(0, 0, 0);
		}

		/**
		 * 统计一组 {@code scores} 复合的规模（不改数据，纯读）。
		 *
		 * @param scores {@code scores} 根（{@code {<key>:{<mapid>:{...}}}}）
		 */
		public static Stats statsOf(CompoundTag scores) {
			if (scores == null || scores.isEmpty()) {
				return Stats.EMPTY;
			}
			int players = 0;
			int entries = 0;
			Set<String> maps = new HashSet<>();
		for (String key : scores.keySet()) {
				CompoundTag inner = scores.getCompoundOrEmpty(key);
				if (inner.isEmpty()) {
					continue;
			}
				players++;
				entries += inner.keySet().size();
				maps.addAll(inner.keySet());
		}
			return new Stats(players, maps.size(), entries);
		}

		/** 从 {@code extract()} 的结果里取统计。 */
		public static Stats statsOfExtracted(CompoundTag extracted) {
			return extracted == null ? Stats.EMPTY : statsOf(extracted.getCompoundOrEmpty("scores"));
		}

		private static int countPlayers(CompoundTag scores) {
			return statsOf(scores).players();
	}

	private static int countMaps(CompoundTag scores) {
			return statsOf(scores).maps();
	}
}
