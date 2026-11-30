package name.rhythm_axe_mod.playerdata;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;

/**
 * 把 {@link PlayerDataImport.Plan} 渲染成原版对话框 NBT。
 *
 * <p>为什么用 NBT 而不是构造 {@code Dialog} 对象：数据包侧本来就靠 {@code $dialog show}
 * 显示内联 NBT 对话框（《编辑器实现.md》），同一套写法在 mod 里拼字面量最省事。
 *
 * <p>按钮为什么走 {@code /trigger}：对话框按钮以**玩家权限**执行，而 {@code /function}
 * 需要权限 2。走 {@code menu_click} trigger（数据包每刻 {@code enable @a}）非 OP 也能点。
 *
 * <p><b>复选框怎么把「选中的源」传出去</b>：原版只有 {@code boolean} 输入控件（没有真正的
 * 复选框组），它的 {@code on_true/on_false} 值会被替换进 {@code dynamic/run_command} 的
 * {@code $(key)} 占位符。所以每个源一个 boolean，把选中源的**下标**拼成一串
 * （如 {@code 0,2,3}）传给 mod；mod 按列表重新扫描后只保留这些下标，天然防止
 * 「对话框开着的时候存档被挪走/换序」导致的错配。
 */
public final class ImportDialogs {
	/** 预览确认 → 数据包（弹第二个对话框选模式）。带 $(sel) = 选中源下标列表。 */
	public static final String CMD_PREVIEW_OK =
			"/trigger menu_click set 11991";
	/** 取消 / 好 → 关闭并释放槽位。 */
	public static final String CMD_CANCEL = "/trigger menu_click set 11994";
	/** 扫描其他版本。 */
	public static final String CMD_SCAN_OTHERS = "/trigger menu_click set 11995";

	/** 对话框里最多列几个可勾选的源（原版对话框高度有限，超出的不列、不参与选择）。 */
		private static final int MAX_SELECTABLE = 5;

	private static final DateTimeFormatter TIME_FMT =
			DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

	private ImportDialogs() {
	}

	/**
	 * 预览对话框：扫描范围 + 将要读取的目录 + 来源（含最后打开时间）+ 差异 + 操作按钮。
	 *
	 * @param plan    扫描结果
	 * @param dirs    本范围实际会读的目录（{@link SaveScanner#readableDirs}）
	 * @param broader 是否还能「扫描其他版本」
	 */
	public static CompoundTag preview(PlayerDataImport.Plan plan, List<Path> dirs, boolean broader) {
		List<Component> lines = new ArrayList<>();

			// ⚠️ 内容必须**矮**：对话框正文不可滚动，超出部分会被裁掉（实测 854×480 下
			//    15 行就溢出、按钮看不见）。策略：一行范围 + 一行统计，源清单交给 checkbox 的
			//    标签本身承载（已含序号 + 世界名 + 时间），正文不再重复列。
		SaveScanner.Scope scope = plan.scope();
			lines.add(Component.literal("扫描：" + scope.label() + "（" + dirs.size() + " 个 saves/ 目录）")
				.withStyle(s -> s.withColor(0xAAAAAA)));

		List<SaveScanner.Source> contributors = plan.contributors();
		List<SaveScanner.Source> selectable = contributors.size() > MAX_SELECTABLE
				? contributors.subList(0, MAX_SELECTABLE) : contributors;

		for (PlayerDataImport.SectionPlan sp : plan.sections()) {
			for (String line : sp.lines()) {
				lines.add(Component.literal(line).withStyle(s -> s.withColor(0xDDFFFF)));
			}
		}
			lines.add(Component.literal("确认后可选择合并方式；取最高不会让成绩变低。")
				.withStyle(s -> s.withColor(0x888888)));

		// —— 输入：每个源一个 boolean（默认全选）——
		List<CompoundTag> inputs = new ArrayList<>();
		for (int i = 0; i < selectable.size(); i++) {
					SaveScanner.Source src = selectable.get(i);
					inputs.add(booleanInput("s" + i,
							"#" + i + " " + shortLabel(src.label()) + " (" + formatTime(src.openedAt()) + ")",
					true, String.valueOf(i), ""));
		}
		// 拼选中下标：$(s0),$(s1),...（未勾选的源 on_false 为空串，会留下逗号，mod 侧忽略空项）
				// ⚠️ 不能拼到 /trigger 上（trigger 只收一个数字），所以直接调 mod 命令
				//    （该命令已降为权限 0，见 ImportCommands）。
				// broader=true ⇒ 当前范围是「当前实例」；false ⇒ 已经是「其他版本」。
				String scopeWord = broader ? "" : " others";
				StringBuilder template = new StringBuilder("/rhythm_axe_mod import mode" + scopeWord);
		if (!inputs.isEmpty()) {
					template.append(' ');
			for (int i = 0; i < inputs.size(); i++) {
				if (i > 0) {
							template.append(',');
				}
						template.append("$(s").append(i).append(')');
			}
		}

		// —— 按钮 ——
		if (plan.sections().isEmpty()) {
			// 没数据：只给「扫描其他版本」（还能扩）或关闭
			if (broader) {
				return multiAction("没有找到可导入的数据", lines, 2, List.of(
						button("扫描其他版本中的存档", SaveScanner.Scope.OTHER_VERSIONS.detail(), CMD_SCAN_OTHERS),
						button("关闭", "", CMD_CANCEL)), null, inputs);
			}
			return multiAction("没有找到可导入的数据", lines, 1,
					List.of(button("关闭", "", CMD_CANCEL)), null, inputs);
		}

		var confirmBtn = inputs.isEmpty()
				? button("确认导入", "选择合并方式", CMD_PREVIEW_OK)
				: dynamicButton("确认导入", "导入勾选的旧存档", template.toString());

		if (!broader) {
			return multiAction("导入旧存档成绩？", lines, 2,
					List.of(confirmBtn, button("取消", "不导入，关闭对话框", CMD_CANCEL)), null, inputs);
		}
		return multiAction("导入旧存档成绩？", lines, 3, List.of(
				confirmBtn,
				button("扫描其他版本中的存档", SaveScanner.Scope.OTHER_VERSIONS.detail(), CMD_SCAN_OTHERS),
				button("取消", "不导入，关闭对话框", CMD_CANCEL)), null, inputs);
	}

	/** 模式选择对话框：【取最高合并】/【完全覆盖】/【取消】。 */
		public static CompoundTag modeChoice(PlayerDataImport.Plan plan, String selection, boolean othersScope) {
		List<Component> lines = new ArrayList<>();
			// 内容也要矮（同 preview 的理由：正文不可滚动）
			lines.add(Component.literal("取最高：保留更高分，重复导入无副作用（推荐）")
				.withStyle(s -> s.withColor(0x55FF55)));
			lines.add(Component.literal("完全覆盖：以旧存档为准，当前更高的分会被替换")
				.withStyle(s -> s.withColor(0xFFAA55)));
			lines.add(Component.literal("两种方式都保留当前存档独有的成绩")
				.withStyle(s -> s.withColor(0x888888)));
			lines.add(Component.literal("将导入 " + plan.contributors().size() + " 个旧存档")
				.withStyle(s -> s.withColor(0xAAAAAA)));

		// 把「选中的源」一路带到写回：拼进按钮命令，避免再依赖全局状态
		String arg = sanitizeSelection(selection);
		String suffix = arg.isEmpty() ? "" : " " + arg;
				String scopeWord = othersScope ? " others" : "";
		return multiAction("选择合并方式", lines, 2, List.of(
						button("取最高合并", "保留更高的分数（推荐）",
								"/rhythm_axe_mod import apply merge" + scopeWord + suffix),
						button("完全覆盖", "以旧存档为准，分数可能变低",
								"/rhythm_axe_mod import apply overwrite" + scopeWord + suffix)),
				button("取消", "什么都不做", CMD_CANCEL), List.of());
	}

	/** 结果提示（notice 对话框，一个【好】按钮）。 */
	public static CompoundTag result(String title, List<Component> lines) {
		CompoundTag dialog = commonHead(title, lines, true, List.of());
		dialog.putString("type", "minecraft:notice");
		dialog.put("action", button("好", "", CMD_CANCEL));
		return dialog;
	}

	/** 时间格式；0 = 读不到。 */
	private static String formatTime(long epochMs) {
		if (epochMs <= 0) {
				return "未知时间";
		}
		return TIME_FMT.format(Instant.ofEpochMilli(epochMs));
	}

		/**
		 * 缩短来源标签：{@code 实例名/世界名} 太长会把 checkbox 撑得很宽。
		 *
		 * <p>只保留世界名（实例名在对话框正文里已经列了）；超长再截断。
		 */
		private static String shortLabel(String label) {
			int slash = label.indexOf('/');
			String s = slash >= 0 ? label.substring(slash + 1) : label;
			return s.length() > 28 ? s.substring(0, 26) + "…" : s;
		}

	/** 只保留数字与逗号（防注入到命令里）。 */
	private static String sanitizeSelection(String raw) {
		if (raw == null) {
			return "";
		}
		StringBuilder sb = new StringBuilder();
		for (char c : raw.toCharArray()) {
			if ((c >= '0' && c <= '9') || c == ',') {
				sb.append(c);
			}
		}
		return sb.toString().replaceAll(",{2,}", ",").replaceAll("^,|,$", "");
	}

	// ── NBT 拼装 ──

	private static CompoundTag commonHead(String title, List<Component> lines, boolean canClose,
			List<CompoundTag> inputs) {
		CompoundTag dialog = new CompoundTag();
		putComponent(dialog, "title", Component.literal(title));
		dialog.putBoolean("can_close_with_escape", canClose);
		dialog.putBoolean("pause", false);
		List<CompoundTag> bodyList = new ArrayList<>();
		for (Component line : lines) {
			CompoundTag plain = new CompoundTag();
			plain.putString("type", "minecraft:plain_message");
			putComponent(plain, "contents", line);
			plain.putInt("width", 380);
			bodyList.add(plain);
		}
		putList(dialog, "body", bodyList);
		if (!inputs.isEmpty()) {
			putList(dialog, "inputs", inputs);
		}
		return dialog;
	}

	private static CompoundTag multiAction(String title, List<Component> lines, int columns,
			List<CompoundTag> actions, CompoundTag exit, List<CompoundTag> inputs) {
		CompoundTag dialog = commonHead(title, lines, true, inputs);
		dialog.putString("type", "minecraft:multi_action");
		putList(dialog, "actions", actions);
		if (exit != null) {
			dialog.put("exit_action", exit);
		}
		dialog.putInt("columns", columns);
		return dialog;
	}

	/**
	 * boolean 输入控件（复选框）。
	 *
	 * <p>⚠️ {@code type} 必须写在**输入项这一层**（与 {@code key} 平级），不能包成
	 * {@code {key, control:{type,...}}} —— 后者会报 {@code No key type in MapLike}。
	 * 因为 {@code Input} 用的是 RecordCodecBuilder + InputControl 的 flatten codec。
	 *
	 * @param onTrue  勾选时传给 $(key) 的值（空串 = 不产生任何字符）
	 * @param onFalse 未勾选时传的值
	 */
	private static CompoundTag booleanInput(String key, String label, boolean initial,
			String onTrue, String onFalse) {
		CompoundTag in = new CompoundTag();
		in.putString("key", key);
		in.putString("type", "minecraft:boolean");
		putComponent(in, "label", Component.literal(label));
		in.putBoolean("initial", initial);
		in.putString("on_true", onTrue);
		in.putString("on_false", onFalse);
		return in;
	}

	private static CompoundTag button(String label, String tooltip, String command) {
		return buttonWithAction(label, tooltip, staticAction(command));
	}

	/** 带 $(key) 占位符的按钮（{@code dynamic/run_command} + template）。 */
	private static CompoundTag dynamicButton(String label, String tooltip, String template) {
		CompoundTag btn = new CompoundTag();
		putComponent(btn, "label", Component.literal(label));
		if (tooltip != null && !tooltip.isEmpty()) {
			putComponent(btn, "tooltip", Component.literal(tooltip));
		}
		btn.putInt("width", 150);
		CompoundTag action = new CompoundTag();
		// 原版 action 有两种，选错会静默无响应：
		//   run_command          = StaticAction（字段 command，纯命令）
		//   dynamic/run_command  = CommandTemplate（字段 template，**必须含 $(变量)**）
		action.putString("type", "minecraft:dynamic/run_command");
		action.putString("template", template);
		btn.put("action", action);
		return btn;
	}

	private static CompoundTag staticAction(String command) {
		CompoundTag action = new CompoundTag();
		action.putString("type", "minecraft:run_command");
		action.putString("command", command);
		return action;
	}

	private static CompoundTag buttonWithAction(String label, String tooltip, CompoundTag action) {
		CompoundTag btn = new CompoundTag();
		putComponent(btn, "label", Component.literal(label));
		if (tooltip != null && !tooltip.isEmpty()) {
			putComponent(btn, "tooltip", Component.literal(tooltip));
		}
		btn.putInt("width", 150);
		btn.put("action", action);
		return btn;
	}

	private static void putList(CompoundTag parent, String key, List<CompoundTag> items) {
		ListTag list = new ListTag();
		for (CompoundTag item : items) {
			list.add(item);
		}
		parent.put(key, list);
	}

	/**
	 * Component → NBT。
	 *
	 * <p>⚠️ 原版 codec 编码出来是**字符串**或**列表**，不是复合标签；强行塞进 CompoundTag
	 * 会变成 {@code {}}（正文整段空白）。
	 */
	private static Tag componentTag(Component component) {
		return ComponentSerialization.CODEC
				.encodeStart(NbtOps.INSTANCE, component)
				.result()
				.orElseGet(() -> StringTag.valueOf(component.getString()));
	}

	private static void putComponent(CompoundTag parent, String key, Component component) {
		parent.put(key, componentTag(component));
	}
}