package name.rhythm_axe_mod.networking;

import java.util.ArrayList;
import java.util.List;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * 旧存档导入界面的网络包（服务端 ⇄ 客户端）。
 *
 * <p>界面是 mod 自绘的 {@code ImportScreen}（原版 dialog 正文不能滚动、无复选框组、
 * 无输入框，撑不起「目录浏览 + 多选」）。文件系统访问全在服务端，客户端只做展示。
 *
 * <p>数据流：
 * <ol>
 *   <li>客户端发 {@link BrowsePayload}（要浏览哪个目录；空 = 默认全部版本）</li>
 *   <li>服务端回 {@link ListPayload}（该目录的子目录 + 可导入存档）</li>
 *   <li>客户端按【下一步】发 {@link ApplyPayload}（勾选的存档路径 + 合并模式）</li>
 *   <li>服务端写回后回 {@link ResultPayload}</li>
 * </ol>
 */
public final class ImportPayloads {
	private ImportPayloads() {
	}

	/** 变长 List 编码（26.x 的 ByteBufCodecs 没有 list(StreamCodec)，手写：先长度后元素）。 */
	public static <T> StreamCodec<ByteBuf, List<T>> listOf(StreamCodec<ByteBuf, T> element) {
		return StreamCodec.of(
				(buf, list) -> {
					buf.writeInt(list.size());
					for (T t : list) {
						element.encode(buf, t);
					}
				},
				buf -> {
					int n = buf.readInt();
					List<T> out = new ArrayList<>(Math.max(0, Math.min(n, 4096)));
					for (int i = 0; i < n; i++) {
						out.add(element.decode(buf));
					}
					return out;
				});
	}

	/** 客户端→服务端：浏览某个目录（path 为空 = 默认「全部版本」根目录）。 */
	public record BrowsePayload(String path) implements CustomPacketPayload {
		public static final Type<BrowsePayload> TYPE = new Type<>(Identifier.parse("rhythm_axe_mod:import_browse"));
		public static final StreamCodec<ByteBuf, BrowsePayload> STREAM_CODEC = StreamCodec.composite(
				ByteBufCodecs.STRING_UTF8, BrowsePayload::path,
				BrowsePayload::new);

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

		/** 服务端→客户端：请客户端打开导入界面。 */
		public record OpenPayload() implements CustomPacketPayload {
			public static final Type<OpenPayload> TYPE = new Type<>(Identifier.parse("rhythm_axe_mod:import_open"));
			public static final StreamCodec<ByteBuf, OpenPayload> STREAM_CODEC = StreamCodec.unit(new OpenPayload());

			@Override
			public Type<? extends CustomPacketPayload> type() {
				return TYPE;
			}
		}

	/** 客户端→服务端：执行导入（worldPaths = 勾选的存档目录；mode 0=取最高，1=完全覆盖）。 */
	public record ApplyPayload(List<String> worldPaths, int mode) implements CustomPacketPayload {
		public static final Type<ApplyPayload> TYPE = new Type<>(Identifier.parse("rhythm_axe_mod:import_apply"));
		public static final StreamCodec<ByteBuf, ApplyPayload> STREAM_CODEC = StreamCodec.composite(
				listOf(ByteBufCodecs.STRING_UTF8), ApplyPayload::worldPaths,
				ByteBufCodecs.VAR_INT, ApplyPayload::mode,
				ApplyPayload::new);

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/**
	 * 服务端→客户端：目录里的一项。
	 *
	 * @param name     显示名（文件夹名 / 世界名）
	 * @param path     绝对路径
	 * @param isWorld  true = 可导入的存档（左侧带勾选框），false = 可进入的文件夹
	 * @param openedAt 最后打开时间（epoch ms；仅存档有意义，0 = 未知）
	 * @param entries  成绩条数（仅存档有意义）
	 * @param players  玩家数
	 * @param maps     谱面数
	 */
	public record ItemPayload(String name, String path, boolean isWorld,
			long openedAt, int entries, int players, int maps) {
		public static final StreamCodec<ByteBuf, ItemPayload> CODEC = StreamCodec.composite(
				ByteBufCodecs.STRING_UTF8, ItemPayload::name,
				ByteBufCodecs.STRING_UTF8, ItemPayload::path,
				ByteBufCodecs.BOOL, ItemPayload::isWorld,
				ByteBufCodecs.VAR_LONG, ItemPayload::openedAt,
				ByteBufCodecs.VAR_INT, ItemPayload::entries,
				ByteBufCodecs.VAR_INT, ItemPayload::players,
				ByteBufCodecs.VAR_INT, ItemPayload::maps,
				ItemPayload::new);
	}

	/**
	 * 服务端→客户端：当前目录的内容。
	 *
	 * @param path         当前目录绝对路径
	 * @param parent       上级目录（空 = 无上级）
	 * @param items        子项（文件夹 + 存档，文件夹在前）
	 * @param currentPlayers 当前存档玩家数
	 * @param currentEntries 当前存档成绩条数
	 */
	public record ListPayload(String path, String parent, List<ItemPayload> items,
			int currentPlayers, int currentEntries) implements CustomPacketPayload {
		public static final Type<ListPayload> TYPE = new Type<>(Identifier.parse("rhythm_axe_mod:import_list"));
		public static final StreamCodec<ByteBuf, ListPayload> STREAM_CODEC = StreamCodec.composite(
				ByteBufCodecs.STRING_UTF8, ListPayload::path,
				ByteBufCodecs.STRING_UTF8, ListPayload::parent,
				listOf(ItemPayload.CODEC), ListPayload::items,
				ByteBufCodecs.VAR_INT, ListPayload::currentPlayers,
				ByteBufCodecs.VAR_INT, ListPayload::currentEntries,
				ListPayload::new);

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/**
	 * 服务端→客户端：写回结果。
	 *
	 * @param currentPlayers 写回后当前存档的玩家数（用于刷新顶部状态，不必再发一次浏览器请求）
	 * @param currentEntries 写回后当前存档的成绩条数
	 */
	public record ResultPayload(boolean ok, int added, int refreshed, int total, String message,
			int currentPlayers, int currentEntries) implements CustomPacketPayload {
		public static final Type<ResultPayload> TYPE = new Type<>(Identifier.parse("rhythm_axe_mod:import_result"));
		public static final StreamCodec<ByteBuf, ResultPayload> STREAM_CODEC = StreamCodec.composite(
				ByteBufCodecs.BOOL, ResultPayload::ok,
				ByteBufCodecs.VAR_INT, ResultPayload::added,
				ByteBufCodecs.VAR_INT, ResultPayload::refreshed,
				ByteBufCodecs.VAR_INT, ResultPayload::total,
				ByteBufCodecs.STRING_UTF8, ResultPayload::message,
				ByteBufCodecs.VAR_INT, ResultPayload::currentPlayers,
				ByteBufCodecs.VAR_INT, ResultPayload::currentEntries,
				ResultPayload::new);

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}
}