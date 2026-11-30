package name.rhythm_axe_mod.client.screen;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import name.rhythm_axe_mod.client.ImportClient;
import name.rhythm_axe_mod.networking.ImportPayloads;

/**
 * 旧存档导入界面（mod 自绘，仿 osu!lazer 的导入文件界面）。
 *
 * <p>布局：
 * <pre>
 *  标题 / 路径面包屑
 *  [ 路径输入框 ] [转到]
 *  ┌─ 左：文件浏览（文件夹 + 可导入存档） ─┬─ 右：详情 ────────────┐
 *  │ ..                                    │ 选中项详情           │
 *  │ 📁 1.12.2节奏地图                      │ 已勾选 N 项（列表， │
 *  │ 📁 26.2-Fabric 0.19.5 Rhythm_Axe       │  超出滚动）         │
 *  │ ☑ 节奏地图2026 - 高版本重置版    3条   │ [● 取最高][○ 覆盖]  │
 *  └───────────────────────────────────────┴──────────────────────┘
 *  [下一步] [取消]
 * </pre>
 *
 * <p>「下一步」是真正的下一步（因为有合并按钮在右侧，它执行导入并显示结果）。
 */
public final class ImportScreen extends Screen {
	private static final DateTimeFormatter TIME_FMT =
			DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

	private static final int MARGIN = 20;
	private static final int ROW_H = 20;
	private static final int LINE_H = 10;
	private static final int LIST_ROW_H = 20;
	private static final int PANEL_BG = 0xE6202020;
	private static final int PANEL_BORDER = 0xFF3A3A3A;
	private static final int TITLE_COLOR = 0xFFFFFFFF;
	private static final int MUTED = 0xFFAAAAAA;
	private static final int DIM = 0xFF666666;
	private static final int SELECT_BG = 0x40FFFFFF;
	private static final int CHECK_ON = 0xFF55FF55;
	private static final int FOLDER_COLOR = 0xFFFFD34D;
	/** 可导入存档的名字颜色：白色（与黄色文件夹区分）。 */
	private static final int WORLD_COLOR = 0xFFFFFFFF;
	/** 「返回上级」行的颜色：淡蓝灰（与文件夹/存档都不同）。 */
	private static final int UP_COLOR = 0xFF9AB8D8;
	private static final int SB_W = 4;

	/** 列表里的一项（文件夹或存档）。 */
	private static final class Row {
		final String name;
		final String path;
		final boolean isWorld;
		final long openedAt;
		final int entries;
		final int players;
		final int maps;
		boolean checked = true;

		Row(ImportPayloads.ItemPayload p) {
			this.name = p.name();
			this.path = p.path();
			this.isWorld = p.isWorld();
			this.openedAt = p.openedAt();
			this.entries = p.entries();
			this.players = p.players();
			this.maps = p.maps();
		}

			/** 是否为「返回上级」行（服务端用 {@link #UP_NAME} 标记）。 */
			boolean isUp() {
				return UP_NAME.equals(name);
			}

			/**
			 * 显示名：**去掉 § 颜色代码**。
			 *
			 * <p>存档/实例文件夹的实际名字里可能带 {@code §a}/{@code §b} 这类颜色代码
			 * （如 {@code §aMosslorn}、{@code §bTideworn}），直接交给 {@code g.text} 会被渲染成
			 * 彩色（同一列表里颜色不一致）。列表里统一用普通颜色显示。
			 */
			String displayName() {
				if (isUp()) {
					return "（上层目录）";
				}
				return stripFormatting(name);
			}
		}

		/** 「返回上级」行的名字（服务端下发时用这个占位，客户端渲染成中文字样）。 */
		public static final String UP_NAME = "..";

		/** 去掉 Minecraft 的 {@code §x} 格式化代码。 */
		private static String stripFormatting(String s) {
			if (s == null || s.indexOf('§') < 0) {
				return s == null ? "" : s;
			}
			StringBuilder sb = new StringBuilder(s.length());
			for (int i = 0; i < s.length(); i++) {
				char c = s.charAt(i);
				if (c == '§') {
					i++;                       // 跳过格式码
					continue;
				}
				sb.append(c);
			}
			return sb.toString();
	}

	// ── 状态 ──
	private final List<Row> rows = new ArrayList<>();
	private String curPath = "";
	private String parentPath = "";
	private int currentPlayers;
	private int currentEntries;

	/** 勾选的存档路径（跨目录切换保持）。 */
	private final Set<String> checkedPaths = new LinkedHashSet<>();
		/** 用户主动**取消**勾选的路径（新目录里的存档默认全选，只记住取消过的）。 */
		private final Set<String> uncheckedPaths = new LinkedHashSet<>();

	private String status = "";
	private long statusTime;
	private boolean busy;

	private int listScroll;
	private int checkedScroll;
	private int selectedIndex = -1;
	private int mergeMode;
	private boolean draggingListScroll;
	private boolean draggingCheckedScroll;

	// ── 控件 ──
	private EditBox pathBox;
	private Button goButton;
	private Button nextButton;
	private Button cancelButton;
	private Button modeKeepButton;
	private Button modeOverwriteButton;

	// ── 几何 ──
	private int panelLeft;
	private int panelRight;
	private int listTop;
	private int listBottom;
	private int listRight;
	private int detailLeft;
	private int detailRight;
	private int checkedTop;
	private int checkedBottom;
		/** 详情面板底边（合并按钮要塞在它上面）。 */
		private int detailBottomY;

	public ImportScreen() {
		super(Component.literal("导入旧存档成绩"));
	}

	@Override
	protected void init() {
		panelLeft = MARGIN;
		panelRight = width - MARGIN;

		int row1 = 40;

		pathBox = new EditBox(font, panelLeft, row1, panelRight - panelLeft - 64, ROW_H,
				Component.literal("路径（可粘贴绝对路径）"));
		pathBox.setMaxLength(512);
		pathBox.setValue(curPath);
		pathBox.moveCursorToEnd(false);
		addRenderableWidget(pathBox);

		goButton = Button.builder(Component.literal("转到"), btn -> doBrowsePath())
				.bounds(panelRight - 60, row1, 60, ROW_H).build();
		addRenderableWidget(goButton);

		// 主布局：左侧 58% 文件浏览，右侧 42% 上下分（详情 / 已勾选）
				int footerH = 60;
				listTop = row1 + ROW_H + 24;
		listBottom = height - footerH;
				detailLeft = panelLeft + (panelRight - panelLeft) * 58 / 100;
		detailRight = panelRight;
		listRight = detailLeft - 10;

				// 右侧：上下各半（详情 / 已勾选）。合并按钮放在详情面板内部右下角，
				// 不再单独占一行 —— 854×480 下右侧只有 ~200px 高，三样分层太挤。
				int rightHeight = listBottom - listTop;
				int midY = listTop + rightHeight / 2;
				detailBottomY = midY - 2;
				// 合并按钮：详情面板底部（贴着右半区底边上方）
				int modeRow = detailBottomY - ROW_H - 2;
				checkedTop = midY + 14;
		checkedBottom = listBottom;

		int modeW = (detailRight - detailLeft - 6) / 2;
		modeKeepButton = Button.builder(Component.literal("● 取最高"),
						btn -> setMode(0)).bounds(detailLeft + 2, modeRow, modeW - 2, ROW_H).build();
		addRenderableWidget(modeKeepButton);
		modeOverwriteButton = Button.builder(Component.literal("○ 完全覆盖"),
						btn -> setMode(1)).bounds(detailLeft + modeW + 4, modeRow,
				detailRight - detailLeft - modeW - 6, ROW_H).build();
		addRenderableWidget(modeOverwriteButton);

				// 底部按钮：右下角
				int btnRow = listBottom + 10;
		nextButton = Button.builder(Component.literal("下一步"), btn -> doApply())
						.bounds(panelRight - 200, btnRow, 96, ROW_H).build();
		addRenderableWidget(nextButton);
		cancelButton = Button.builder(Component.literal("取消"), btn -> onClose())
						.bounds(panelRight - 100, btnRow, 100, ROW_H).build();
		addRenderableWidget(cancelButton);

		updateButtonStates();

		if (rows.isEmpty() && curPath.isEmpty()) {
			ImportClient.sendBrowse(new ImportPayloads.BrowsePayload(""));
		}
	}

	// ── 网络回调 ──

	/** 服务端送回目录内容。 */
	public void acceptList(ImportPayloads.ListPayload payload) {
		curPath = payload.path() == null ? "" : payload.path();
		parentPath = payload.parent() == null ? "" : payload.parent();
		currentPlayers = payload.currentPlayers();
		currentEntries = payload.currentEntries();

		rows.clear();
		for (var p : payload.items()) {
			Row r = new Row(p);
					// 存档默认勾选；只有用户**主动取消过**的才不勾（跨目录记忆取消状态）
					r.checked = !r.isWorld || !uncheckedPaths.contains(r.path);
			rows.add(r);
		}
				// 同步勾选集合
				checkedPaths.clear();
		for (Row r : rows) {
			if (r.isWorld && r.checked) {
				checkedPaths.add(r.path);
			}
		}

		listScroll = 0;
		checkedScroll = 0;
		selectedIndex = rows.isEmpty() ? -1 : 0;
		busy = false;
		if (pathBox != null) {
			pathBox.setValue(curPath);
			pathBox.moveCursorToEnd(false);
		}
		updateButtonStates();
		int dirs = 0;
		int worlds = 0;
		for (Row r : rows) {
			if (r.isWorld) {
				worlds++;
					} else if (!r.isUp()) {
						// 不计「（上层目录）」——它不是真实文件夹（否则会多 1）
				dirs++;
			}
		}
		setStatus(dirs + " 个文件夹 · " + worlds + " 个可导入存档");
	}

	/** 服务端送回写回结果。 */
	public void acceptResult(ImportPayloads.ResultPayload payload) {
		busy = false;
		updateButtonStates();
		if (!payload.ok()) {
			setStatus("导入失败：" + payload.message());
			return;
		}
		// 顶部「当前存档已有 X 名玩家 / Y 条成绩」也要跟着刷新，否则导入后仍显示旧值
		currentPlayers = payload.currentPlayers();
		currentEntries = payload.currentEntries();
		setStatus("已导入：新增 " + payload.added() + " 条 · 刷新 " + payload.refreshed()
				+ " 条 · 当前共 " + payload.total() + " 条");
	}

	// ── 动作 ──

	private void doBrowsePath() {
		String p = pathBox == null ? "" : pathBox.getValue().trim();
		browse(p);
	}

	private void browse(String path) {
		busy = true;
		updateButtonStates();
		setStatus("正在读取 " + (path.isEmpty() ? "默认目录" : path) + " …");
		ImportClient.sendBrowse(new ImportPayloads.BrowsePayload(path == null ? "" : path));
	}

	private void enterDir(int idx) {
		Row r = rows.get(idx);
		if (r.isWorld) {
			return;
		}
		// ".." 行：返回上级
			if (r.isUp() && !parentPath.isEmpty()) {
			browse(parentPath);
		} else {
			browse(r.path);
		}
	}

	private void doApply() {
		List<String> paths = checkedWorlds();
		if (paths.isEmpty()) {
			setStatus("请至少勾选一个存档");
			return;
		}
		busy = true;
		updateButtonStates();
		setStatus("正在写入…");
		ImportClient.sendApply(new ImportPayloads.ApplyPayload(paths, mergeMode));
	}

	/**
		 * 已勾选的存档（当前目录勾上的 + 其他目录勾上的，去重）。
		 *
		 * <p>{@code checkedPaths} 只记录**本页出现过且勾上**的；跨目录的勾选需要在切换目录时
		 * 保留。所以这里合并两处：当前行状态 + 历史勾选集合（排除已取消的）。
		 */
	private List<String> checkedWorlds() {
			LinkedHashSet<String> out = new LinkedHashSet<>();
		for (Row r : rows) {
			if (r.isWorld && r.checked) {
				out.add(r.path);
			}
		}
		for (String p : checkedPaths) {
				if (!uncheckedPaths.contains(p)) {
				out.add(p);
			}
		}
			return new ArrayList<>(out);
	}

	private void setMode(int mode) {
		mergeMode = mode;
		updateButtonStates();
	}

	private void setStatus(String text) {
		status = text == null ? "" : text;
		statusTime = System.currentTimeMillis();
	}

	private void updateButtonStates() {
		if (nextButton != null) {
			nextButton.active = !busy && !checkedWorlds().isEmpty();
		}
		if (goButton != null) {
			goButton.active = !busy;
		}
		if (modeKeepButton != null) {
			modeKeepButton.setMessage(Component.literal((mergeMode == 0 ? "● " : "○ ") + "取最高"));
			modeKeepButton.active = mergeMode != 0 || !busy;
		}
		if (modeOverwriteButton != null) {
			modeOverwriteButton.setMessage(Component.literal((mergeMode == 1 ? "● " : "○ ") + "完全覆盖"));
			modeOverwriteButton.active = mergeMode != 1 || !busy;
		}
	}

	// ── 渲染 ──

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float tickDelta) {
		g.fill(0, 0, width, height, 0xC0000000);
				g.text(font, title, panelLeft, 12, TITLE_COLOR);
				g.text(font, "当前存档已有 " + currentPlayers + " 名玩家 / " + currentEntries + " 条成绩"
						+ "　·　已勾选 " + checkedWorlds().size() + " 项",
						panelLeft, 26, MUTED);

		drawList(g);
		drawDetail(g);
		drawChecked(g);

		super.extractRenderState(g, mouseX, mouseY, tickDelta);

		boolean fresh = !status.isEmpty() && System.currentTimeMillis() - statusTime < 8000;
				g.text(font, status, panelLeft, listBottom + 12, fresh ? 0xFF7CFC7C : DIM);
	}

	private void drawList(GuiGraphicsExtractor g) {
		g.fill(panelLeft - 2, listTop - 2, listRight + 2, listBottom + 2, PANEL_BG);
		g.outline(panelLeft - 2, listTop - 2, listRight + 2, listBottom + 2, PANEL_BORDER);
				g.text(font, "浏览（点文件夹进入，勾选要导入的存档）", panelLeft + 2, listTop - 12, MUTED);

		int visible = listVisibleRows();
		int start = clampStart(listScroll, rows.size(), visible);

		g.enableScissor(panelLeft, listTop, listRight, listBottom);
		int y = listTop + 1;
		for (int i = start; i < rows.size() && i < start + visible; i++) {
			Row r = rows.get(i);
			boolean sel = i == selectedIndex;
			if (sel) {
				g.fill(panelLeft, y - 1, listRight, y + LIST_ROW_H - 1, SELECT_BG);
			}

			int iconX = panelLeft + 4;
			if (r.isWorld) {
				drawCheckbox(g, iconX, y + 4, r.checked);
							// 存档名：勾选时白色、未勾选时灰（与其他文件夹区分）
							g.text(font, r.displayName(), iconX + 16, y, r.checked ? WORLD_COLOR : MUTED);
				String meta = r.entries + " 条";
				g.text(font, meta, listRight - font.width(meta) - 6, y, MUTED);
						} else if (r.isUp()) {
							// 「返回上级」：用略微不同的颜色 + 箭头图标，避免和普通文件夹混淆
							g.text(font, "↑", iconX + 2, y, UP_COLOR);
							g.text(font, r.displayName(), iconX + 16, y, UP_COLOR);
			} else {
				// 文件夹图标（矩形 + 小舌）
				g.fill(iconX, y + 4, iconX + 11, y + 13, FOLDER_COLOR);
				g.fill(iconX, y + 2, iconX + 6, y + 5, FOLDER_COLOR);
							g.text(font, r.displayName(), iconX + 16, y, FOLDER_COLOR);
			}
			y += LIST_ROW_H;
		}
		g.disableScissor();

		drawScrollbar(g, listRight + 4, listTop, listBottom, listScroll, rows.size(), visible,
				draggingListScroll);
	}

	private void drawScrollbar(GuiGraphicsExtractor g, int x, int top, int bottom, int scroll,
			int total, int visible, boolean dragging) {
		if (total <= visible) {
			return;
		}
		g.fill(x, top, x + SB_W, bottom, 0x40000000);
		int h = Math.max(12, (int) ((long) (bottom - top) * visible / total));
		int ty = top + (int) ((long) (bottom - top - h)
				* clampStart(scroll, total, visible) / Math.max(1, total - visible));
		g.fill(x, ty, x + SB_W, ty + h, dragging ? 0xFFE0E0E0 : 0xAAFFFFFF);
	}

	private void drawCheckbox(GuiGraphicsExtractor g, int x, int y, boolean on) {
		g.fill(x, y, x + 10, y + 10, 0xFF000000);
		int bc = on ? CHECK_ON : 0xFF555555;
		g.fill(x, y, x + 10, y + 1, bc);
		g.fill(x, y + 9, x + 10, y + 10, bc);
		g.fill(x, y, x + 1, y + 10, bc);
		g.fill(x + 9, y, x + 10, y + 10, bc);
		if (on) {
			g.fill(x + 1, y + 5, x + 2, y + 6, CHECK_ON);
			g.fill(x + 2, y + 6, x + 3, y + 7, CHECK_ON);
			g.fill(x + 3, y + 5, x + 4, y + 6, CHECK_ON);
			g.fill(x + 4, y + 4, x + 5, y + 5, CHECK_ON);
			g.fill(x + 5, y + 3, x + 6, y + 4, CHECK_ON);
			g.fill(x + 6, y + 2, x + 8, y + 3, CHECK_ON);
		}
	}

	private void drawDetail(GuiGraphicsExtractor g) {
			// 详情面板：从 listTop 到合并按钮上沿（按钮在面板底部内侧）
			int panelBottom = (modeKeepButton != null ? modeKeepButton.getY() : detailBottomY) - 2;
			g.fill(detailLeft - 2, listTop - 2, detailRight + 2, panelBottom, PANEL_BG);
			g.outline(detailLeft - 2, listTop - 2, detailRight + 2, panelBottom, PANEL_BORDER);
			g.text(font, "详情", detailLeft + 2, listTop - 12, MUTED);

			g.enableScissor(detailLeft, listTop, detailRight, panelBottom);
		int x = detailLeft + 6;
		int y = listTop + 4;

			if (selectedIndex < 0 || selectedIndex >= rows.size()) {
				g.text(font, "（选择一项查看详情）", x, y, DIM);
			} else {
				Row r = rows.get(selectedIndex);
							if (r.isUp()) {
								g.text(font, "（上层目录）", x, y, UP_COLOR);
								y += LINE_H + 2;
								g.text(font, "双击返回上级目录", x, y, DIM);
							} else if (!r.isWorld) {
								g.text(font, "文件夹：" + r.displayName(), x, y, FOLDER_COLOR);
								y += LINE_H + 2;
					g.text(font, "双击进入", x, y, DIM);
							} else {
								g.text(font, r.displayName(), x, y, WORLD_COLOR);
					y += LINE_H + 4;
					g.text(font, "最后打开：" + formatTime(r.openedAt), x, y, MUTED);
					y += LINE_H + 2;
					g.text(font, "成绩：" + r.players + " 名 × " + r.maps + " 张谱面", x, y, 0xFFDDFFFF);
					y += LINE_H + 2;
					g.text(font, "共 " + r.entries + " 条", x, y, 0xFFDDFFFF);
							}
			}
		g.disableScissor();
	}

	private void drawChecked(GuiGraphicsExtractor g) {
		// 已勾选面板：标题在面板内第一行，列表在其下
		g.fill(detailLeft - 2, checkedTop - 4, detailRight + 2, checkedBottom + 2, PANEL_BG);
		g.outline(detailLeft - 2, checkedTop - 4, detailRight + 2, checkedBottom + 2, PANEL_BORDER);
		g.text(font, "已勾选（将要导入）", detailLeft + 4, checkedTop, MUTED);
		int listTop = checkedTop + LINE_H + 4;

		List<String> checked = checkedWorlds();
		if (checked.isEmpty()) {
			g.text(font, "（还没有勾选任何存档）", detailLeft + 6, listTop, DIM);
			return;
		}

		int visible = Math.max(1, (checkedBottom - listTop) / LIST_ROW_H);
		int start = clampStart(checkedScroll, checked.size(), visible);
		g.enableScissor(detailLeft, listTop, detailRight, checkedBottom);
		int y = listTop;
		for (int i = start; i < checked.size() && i < start + visible; i++) {
			String p = checked.get(i);
			String name = fileName(p);
			String inst = instanceOf(p);
			int maxNameW = detailRight - detailLeft - 26 - font.width(inst) - 6;
			while (font.width(name) > maxNameW && name.length() > 4) {
				name = name.substring(0, name.length() - 2) + "…";
			}
			g.text(font, "✓ " + name, detailLeft + 6, y + 5, CHECK_ON);
			if (!inst.isEmpty()) {
				g.text(font, inst, detailRight - font.width(inst) - 8, y + 5, DIM);
			}
			y += LIST_ROW_H;
		}
		g.disableScissor();

		drawScrollbar(g, detailRight - 6, listTop, checkedBottom, checkedScroll,
				checked.size(), visible, draggingCheckedScroll);
	}
	private static String fileName(String path) {
		int i = Math.max(path.lastIndexOf('\\'), path.lastIndexOf('/'));
			return stripFormatting(i >= 0 ? path.substring(i + 1) : path);
	}

	private static String shortTail(String path) {
		int i = path.lastIndexOf('\\');
		int j = path.lastIndexOf('\\', i - 1);
		return j >= 0 ? "…" + path.substring(j) : path;
	}

		/** 从 {@code .../<实例>/saves/<世界>} 取实例名。 */
		private static String instanceOf(String path) {
			int w = path.lastIndexOf('\\');
			if (w <= 0) {
				return "";
			}
			int saves = path.lastIndexOf('\\', w - 1);
			if (saves <= 0) {
				return "";
			}
			if (!"saves".equals(path.substring(saves + 1, w))) {
				return "";
			}
			int inst = path.lastIndexOf('\\', saves - 1);
			String name = inst >= 0 ? path.substring(inst + 1, saves) : path.substring(0, saves);
			return stripFormatting(name);
		}

	private static String formatTime(long epochMs) {
		if (epochMs <= 0) {
			return "未知";
		}
		return TIME_FMT.format(Instant.ofEpochMilli(epochMs));
	}

	private int listVisibleRows() {
		return Math.max(1, (listBottom - listTop - 2) / LIST_ROW_H);
	}

	private int checkedListTop() {
			return checkedTop + LINE_H + 4;
		}

		private int checkedVisibleRows() {
			return Math.max(1, (checkedBottom - checkedListTop()) / LIST_ROW_H);
	}

	private static int clampStart(int scroll, int total, int visible) {
		return Math.max(0, Math.min(scroll, Math.max(0, total - visible)));
	}

	private int rowAt(double my) {
		if (my < listTop || my > listBottom) {
			return -1;
		}
		int visible = listVisibleRows();
		int start = clampStart(listScroll, rows.size(), visible);
		int idx = start + (int) ((my - listTop) / LIST_ROW_H);
		return idx >= 0 && idx < rows.size() ? idx : -1;
	}

	// ── 输入 ──

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (super.mouseClicked(event, doubleClick)) {
			return true;
		}
		double mx = event.x();
		double my = event.y();

		// 左侧滚动条
		if (mx >= listRight + 2 && mx <= listRight + 2 + SB_W + 2
				&& my >= listTop && my <= listBottom) {
			draggingListScroll = true;
			dragListScroll(my);
			return true;
		}
		// 右侧已勾选滚动条
		if (mx >= detailRight - 8 && mx <= detailRight
				&& my >= checkedTop && my <= checkedBottom) {
			draggingCheckedScroll = true;
			dragCheckedScroll(my);
			return true;
		}

		int idx = rowAt(my);
		if (idx >= 0) {
			selectedIndex = idx;
			Row r = rows.get(idx);
			// 点复选框区域切换勾选；双击文件夹进入
			boolean onBox = mx <= panelLeft + 4 + 10 + 4;
			if (r.isWorld && (onBox || doubleClick)) {
				toggle(idx);
			} else if (!r.isWorld && doubleClick) {
				enterDir(idx);
			}
			return true;
		}
		return false;
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
		if (draggingListScroll) {
			dragListScroll(event.y());
			return true;
		}
		if (draggingCheckedScroll) {
			dragCheckedScroll(event.y());
			return true;
		}
		return super.mouseDragged(event, dragX, dragY);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		draggingListScroll = false;
		draggingCheckedScroll = false;
		return super.mouseReleased(event);
	}

	private void toggle(int idx) {
		Row r = rows.get(idx);
		if (!r.isWorld) {
			return;
		}
		r.checked = !r.checked;
		if (r.checked) {
			checkedPaths.add(r.path);
				uncheckedPaths.remove(r.path);
		} else {
			checkedPaths.remove(r.path);
				uncheckedPaths.add(r.path);
		}
		updateButtonStates();
	}

	private void dragListScroll(double my) {
		int visible = listVisibleRows();
		if (rows.size() <= visible) {
			return;
		}
		double frac = (my - listTop) / Math.max(1.0, (double) (listBottom - listTop));
		listScroll = (int) Math.round(Math.max(0, Math.min(1, frac)) * (rows.size() - visible));
	}

	private void dragCheckedScroll(double my) {
		List<String> checked = checkedWorlds();
		int visible = checkedVisibleRows();
		if (checked.size() <= visible) {
			return;
		}
		double frac = (my - checkedTop) / Math.max(1.0, (double) (checkedBottom - checkedTop));
		checkedScroll = (int) Math.round(Math.max(0, Math.min(1, frac)) * (checked.size() - visible));
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
		if (mouseX >= panelLeft && mouseX <= listRight && mouseY >= listTop && mouseY <= listBottom) {
			int max = Math.max(0, rows.size() - listVisibleRows());
			listScroll = (int) Math.max(0, Math.min(max, listScroll - vertical * 2));
			return true;
		}
		if (mouseX >= detailLeft && mouseX <= detailRight && mouseY >= checkedTop && mouseY <= checkedBottom) {
			int max = Math.max(0, checkedWorlds().size() - checkedVisibleRows());
			checkedScroll = (int) Math.max(0, Math.min(max, checkedScroll - vertical * 2));
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (pathBox != null && pathBox.isFocused()) {
			return super.keyPressed(event);
		}
		switch (event.key()) {
			case 265 -> {          // UP
				if (selectedIndex > 0) {
					selectedIndex--;
					ensureVisible();
				}
				return true;
			}
			case 264 -> {          // DOWN
				if (selectedIndex < rows.size() - 1) {
					selectedIndex++;
					ensureVisible();
				}
				return true;
			}
			case 32 -> {           // SPACE
				if (selectedIndex >= 0 && selectedIndex < rows.size()) {
					toggle(selectedIndex);
				}
				return true;
			}
			case 257 -> {          // ENTER
				if (selectedIndex >= 0 && selectedIndex < rows.size() && !rows.get(selectedIndex).isWorld) {
					enterDir(selectedIndex);
				} else if (nextButton != null && nextButton.active) {
					doApply();
				}
				return true;
			}
			case 259 -> {          // BACKSPACE：返回上级
				if (!parentPath.isEmpty()) {
					browse(parentPath);
					return true;
				}
				return false;
			}
			default -> {
			}
		}
		return super.keyPressed(event);
	}

	private void ensureVisible() {
		int visible = listVisibleRows();
		if (selectedIndex < listScroll) {
			listScroll = selectedIndex;
		} else if (selectedIndex >= listScroll + visible) {
			listScroll = selectedIndex - visible + 1;
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
