package name.rhythm_axe_mod.playerdata;

import java.util.List;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;

/**
 * 一类「玩家进度数据」的导入策略。
 *
 * <p>为什么是接口 + 注册：整合包更新会整体替换存档，玩家成绩必须能搬过去；将来货币 / 藏品 /
 * 解锁 / 自制谱也要搬，但各自「怎么对比、怎么合并」不同。把它拆成 section，导入流程
 * （扫描旧存档 → 预览 → 确认 → 写回）只写一次，新数据类型只需注册一个实现。
 *
 * <p>数据来源：旧存档的 {@code data/<namespace>/command_storage.dat}（gzip NBT，
 * 结构为 {@code root.data.contents.<键>}，键**不含** namespace —— namespace 由目录名决定）。
 */
public interface ImportSection {
	/** 该 section 的稳定标识（用于日志 / 预览文案 / 未来按名开关）。 */
	String id();

	/** 人可读的中文名（预览摘要里用）。 */
	String displayName();

	/**
	 * 从旧存档的 storage 内容里抽出本 section 的数据。
	 *
	 * @param contents 旧存档 {@code root.data.contents} 复合标签（键不含 namespace）
	 * @return 抽出的数据；没有数据时返回 null
	 */
	CompoundTag extract(CompoundTag contents);

	/**
		 * 把来自多个旧存档的同类数据合成一份（先内部取最高，再与当前存档比较 / 合并）。
		 *
		 * <p>默认只取第一个非空源 —— 大多数玩家只有一个可用的旧存档。若某类数据在多个源间
		 * 需要「取并集」而不是「取一个」，实现类覆盖本方法。
		 *
		 * @param parts 各旧存档抽出的数据（已剔除 null）
		 * @return 合成后的数据；parts 为空时返回 null
		 */
		default CompoundTag mergeIncoming(List<CompoundTag> parts) {
			return parts.isEmpty() ? null : parts.get(0);
		}

		/**
			 * 读当前存档里本 section 的数据（给 {@link #summarize} 用）。
			 *
			 * @return 当前数据；没有时返回 null
			 */
			CompoundTag readCurrent(MinecraftServer server);

			/**
	 * 把「旧存档数据」与「当前存档数据」对比，生成人类可读的差异行。
	 *
	 * @param incoming 旧存档数据（{@link #extract} 的返回值）
	 * @param current  当前存档数据；不存在时传 null
	 * @return 差异描述行（每行一句，中文）；空列表表示无差异
	 */
	List<String> summarize(CompoundTag incoming, CompoundTag current);

	/**
	 * 合并写回。
	 *
	 * @param server   服务端（写回用 {@code getCommandStorage()}）
	 * @param incoming 旧存档数据
	 * @param mode     合并模式（{@link MergeMode}）
	 * @return 写入结果计数
	 */
	Result apply(MinecraftServer server, CompoundTag incoming, MergeMode mode);

	/** 合并模式。 */
	enum MergeMode {
		/** 取最高：同键取 max(score)，永不降分。 */
		MERGE("取最高合并"),
		/** 覆盖：同键以旧存档为准（分数可能变低）；新存档独有条目保留。 */
		OVERWRITE("完全覆盖");

		private final String label;

		MergeMode(String label) {
			this.label = label;
		}

		public String label() {
			return label;
		}

		public static MergeMode byName(String name) {
			return "overwrite".equalsIgnoreCase(name) ? OVERWRITE : MERGE;
		}
	}

	/** 写回结果（供聊天反馈）。 */
	record Result(int added, int refreshed, int kept, int total) {
	}
}