# Rhythm Axe Mod

节奏地图的必备前置模组，**并非数据包的一部分**
> 本模组由AI编写

/rhythm_axe_mod 游戏内帮助指令

### 功能

#### 增强 /tick rate 指令

原版 `/tick rate` 支持多种灵活的速率输入格式：

| 格式 | 示例 | 说明 | 范围 |
| --- | --- | --- | --- |
| 纯数字 | `/tick rate 20` | 每秒刻数 | 1 ~ 1000 |
| `数字t` | `/tick rate 30t` | 每秒刻数，带单位 | 1 ~ 1000 |
| `数字ms` | `/tick rate 50ms` | 每刻毫秒数 | 1 ~ 1000 |
| `数字bpm 数字tpb` | `/tick rate 150bpm 8` | 拍每分钟 × 每拍刻数（节奏地图专用） | 最终速率 ≤ 1000 |

##### 示例详解

| 输入 | 实际设置 | 说明 |
| --- | --- | --- |
| `/tick rate 30` | 30 tps | 每秒 30 刻，比原版快 50% |
| `/tick rate 50ms` | 20 tps | 每刻 50 毫秒（原版默认值） |
| `/tick rate 1ms` | 1000 tps | 最快速度 |
| `/tick rate 150bpm 8` | 20 tps | 适合音乐同步的常用节奏 |

##### 权限降级

原版 `/tick` 指令需要 OP 权限等级 **4**，本模组将其降为等级 **2**，使之**可被命令方块执行**。

##### 可选同步控制

在指令末尾添加 `true` 或 `false`，控制客户端是否同步服务端速率（默认为 `true`）：

| 指令 | 效果 |
| --- | --- |
| `/tick rate 30t` | 默认：客户端同步 |
| `/tick rate 30t true` | 客户端同步 |
| `/tick rate 30t false` | **客户端不同步**（仅服务端加速，客户端重置为20tps） |

##### 客户端速率同步

服务端速率超过 **20 tps** 时自动加速渲染，切换世界/离开服务器时自动重置为 20 tps。

#### Gamerule 控制 run_command 确认弹窗

自 Minecraft 25w20a 起，点击聊天/书本中的 `run_command` 会弹出确认屏幕。本模组添加了自定义 gamerule `rhythm_axe_mod:confirm_command`：

| 值 | 效果 |
| --- | --- |
| `true`（默认） | 原版行为，弹出确认屏幕 |
| `false` | 跳过确认，直接执行命令 |

```plain
/gamerule rhythm_axe_mod:confirm_command false   # 禁用确认弹窗
```

#### 音频播放控件

> /playmusic <音频路径> [起始时间] [播放速率] [目标] [音量]

|     参数     |      类型      |                 介绍                 |
|    ---      |     ---       |                 ---                  |
| `<音频路径>` |   `string`    | 和 `playsound` 一样，使用 `sounds.json` 文件内定义的声音事件 |
| `[起始时间]` | `int` @ 0..   | 从第 `<起始时间>` 刻开始播放，**单位 tick**；模组按当前服务器 tick 速率自动换算成毫秒（未编辑谱面时 20tps → 1tick=50ms），默认 0 |
| `[播放速率]` | `float` @ 0.1..8 | 音频的播放速率，**不更改音高**（保调重采样），默认 1 |
| `[目标]` |  `目标选择器`  | 要播放给的玩家，默认 `@s`（执行者） |
| `[音量]`     | `float` @ 0..1 | 本次播放的音量系数，默认 1；**实际音量 = 本参数 × 游戏内音量设置**（见下） |

- 如果目标对象已经有一个通过 playmusic 播放的音乐，那么新的播放任务会覆盖旧的播放任务
- 可被数据包函数直接调用（如 `playmusic rhythm_axe:rhythm_axe.audio 100 1 @s 1`）
- **音量跟随游戏设置**：实际音量 = 本参数 × 「唱片机/音符盒」滑块 × 「主音量」滑块（与原版声音同一套算法 `Options.getFinalSoundSourceVolume`），**拖动滑块即时生效**
  - 用「唱片机/音符盒」而不是「音乐」：谱面音乐是玩法必需音频，而玩家常会把「音乐」关掉只为屏蔽原版背景音乐——跟「音乐」会让谱面音乐一起消失（已踩）；且 playmusic 本就归属 record 通道，语义一致
  - 任意一项为 0 时**只静音、不停播**：音乐仍在原位置推进，调回音量即可接着听，不会打乱与播放头的对齐
  - 播放器直接走 OpenAL（不经原版 SoundEngine），所以这层音量由 mod 自己乘；默认「唱片机/音符盒」与「主音量」都是 100%
- 执行指令时，如果没有正在编辑的谱面或者虽然有正在编辑的谱面但是谱面的BPMlist不存在，那么读取当前的服务端的mspt再换算起始时间;
- 如果有正在编辑的谱面并且谱面至少存在一个时间点，那么通过谱面的时间点信息来换算tick→起始时间
- 实现契约：模组读取 `storage rhythm_axe:maps.editor`（`{active:1b, mapid:"xx"}`）与 `storage rhythm_axe:maps.<mapid>` 的 `timing_points`（`{time,bpm,tpb,...}`）；未就绪/无时间点/数据异常时自动回退 mspt 换算

---

> /preloadmusic <音频路径>

|     参数     |      类型      |                 介绍                 |
|    ---      |     ---       |                 ---                  |
| `<音频路径>` |   `string`    | 和 `playsound` 一样，使用 `sounds.json` 文件内定义的声音事件 |

> 后台预解码整首音频并缓存（消除 playmusic 的首播解码延迟）

- 把音频**全量解码**进客户端内存缓存，之后的 `/playmusic` 直接用缓存，启动零延迟
- 发给**所有在线玩家**；不开始播放、不打断当前播放；重复预加载刷新缓存
- 编辑器打开谱面时自动执行（预热该谱面的音乐）；也可被数据包函数直接调用（如 `preloadmusic rhythm_axe:rhythm_axe.audio`）

---

> /pausemusic <目标>
> /resumemusic <目标>
> /stopmusic <目标>

| `<目标>` |  `目标选择器`  | 要播放给的玩家 |

> 暂停播放音乐
> 继续播放音乐
> 取消播放音乐

- 如果目标对象没有通过`/playmusic`播放的音乐，那么什么也不会发生
- playmusic 的音乐归属 **record 通道**：原版 `/stopsound <目标>`（全停）或 `/stopsound <目标> record [音效id]` 也会把它一并停掉
  - 「通道」在这里只修饰**停止联动**；而**音量**也跟 record 通道（「唱片机/音符盒」×「主音量」，见上）—— 两者恰好同源

---

#### 📶 玩家 RTT 计分板（多人判定延迟补偿用）—— **已搁置/回退（2026-09-26）**

- 原先：每 20 刻把每位在线玩家的 RTT（毫秒）写进计分板 `net`，供数据包把判定箱回退到这个玩家「眼睛看到的位置」。
- **为什么搁置**：实测（拿编辑器无补偿当对照）结论是「**没什么用，手感还更差**」——
  - RTT 只有 20~50ms（≈0.4~1 刻），而实际感知滞后是「**几刻**」量级 ⇒ 滞后的大头是与 ping 无关的**稳定**成分（客户端渲染/插值节奏）；
  - 按 RTT 补的那一点点还在 **1↔2 刻之间飘**（keep-alive 采样抖动 × 整刻量化）⇒ 恒定偏差玩家能适应、飘的不能。
- **现状**：mod 不再写 `net`（`PlayerPingSync` 已删）；数据包侧补偿代码保留但**恒等于不补偿**（读不到 `net` ⇒ `#st_lag = 0`），总开关 `judge_lag_comp` 默认改为 **0**。
- 待办与完整结论：数据包文档 `节奏地图开发文档/todo.md`。

---

#### �💬 帮助指令

在游戏中输入 `/rhythm_axe_mod` 可查看详细帮助。

#### 时间点指令（`/rhythm_axe_mod timing`）

编辑器专用的内部命令（权限 2），由数据包函数调用，正常不手敲；都读写 `storage rhythm_axe:maps.editor` 的当前工作副本，成功返回 1，校验失败时聊天回 `[时间点] …` 并返回 0。

```plain
/rhythm_axe_mod timing prepare   # 校验草稿和相邻边界并规范化定位字段
/rhythm_axe_mod timing migrate   # 在编辑工作副本中把旧余数或旧锚点还原为右端绝对时间
/rhythm_axe_mod timing shift     # 在提交快照前重新求解锚点、音符、事件和结束刻
/rhythm_axe_mod timing abs       # 预览求解后的刻和音频时间，写入 editing.abs_ms 与 editing.abs_text
```

规则见数据包文档 `节奏地图开发文档/时间点.md`，调用位置见 `工具组件.md`。
#### 管理员判定（`/rhythm_axe_mod admin`）

数据包需要「玩家是否 OP」时用的内部命令，无权限门槛、不输出聊天，返回 `1` = 管理员（权限等级 ≥ 3，即 `/op` 级；单人开作弊的存档主也算）/ `0` = 普通玩家。

```mcfunction
scoreboard players set #is_admin menu 0
execute store result score #is_admin menu run rhythm_axe_mod admin
```

用在【＋新建谱面】与【💾导入成绩】的守卫上（见数据包 `utilization/check_admin`）。

#### 🎮 可视化时间轴（编辑器 HUD 覆盖层）

编辑器打开时，屏幕顶部居中会叠加一个**黑色半透明矩形时间轴**（由 mod 的客户端 HUD 渲染，非世界内实体）。纯显示、无交互，用于直观查看谱面节奏与物件分布。

- **开关**：`options` 计分板 `editor_timeline_gui`（进编辑器时 `init_state` 置 1、退出时清 0）。1=显示，0=隐藏。
- **渲染**：`rhythm_axe_mod` 客户端 `TimelineGui`（HudElement `extractRenderState`）。横向占屏幕 70%、居中；顶部信息行 + 下方 7 条轨道行（时间点 / 事件 / 音符盒 / 木板 / 唱片机 / 混凝土 / 染色玻璃）。
- **状态栏（顶部信息行）**：一行内左/中/右三段展示，供快速查看当前曲目与节奏/速度状态：
  - **左**：`曲名 - 歌手`（`title` - `artist`）
  - **中**：`xx.xbpm 拍/每拍`（播放头所在时间点参数 `bpm`/`bpb`/`tpb`）
  - **右**：`播放速度 x 流速  播放头/结尾`（`playSpeed` + `noteSpeed`（音符流速 `note_speed`）+ `playhead/endTime`），如 `1.00x 16  500/1000`
- **格子**：固定每格 8px（不随界面尺寸变化），窗口格数 `len = 面板宽 / 8`（最小 8）。
- **播放头**：固定于窗口前 1/3 处，播放头不动、内容随谱面滚动（剪辑软件风格）。
- **平滑运动**：客户端对播放头做插值（`displayPlayhead += (playhead - displayPlayhead) * 0.15`），切换/暂停也平滑过渡，不跳变。
- **闲置淡出**：10 秒无数据变化 → 整体透明度逐渐降到 0.5（缓慢过渡）。
- **节奏刻度（节奏染色）**：按播放头所在时间点参数（`bpm`/`tpb`/`bpb`/`offset`）在上部画刻度线。染色逻辑在 `TimelineGui.rhythmColor`，**重拍优先、从粗到细**：
  - **每小节**（`(t-offset) % (tpb×bpb) == 0`）：**最粗**（`fill` 3px 宽）纯白 `0xFFFFFFFF`（小节加粗）
  - **每拍头**（拍内偏移 `r == 0`）：1px 白 `0xE0FFFFFF`
  - **细分刻**（按拍内偏移 `r = ((t-offset) % tpb + tpb) % tpb` 与 `tpb` 匹配）：

    | 段 | tpb 条件 | 命中条件 | 颜色 |
    | --- | --- | --- | --- |
    | 半拍 | `tpb % 2 == 0` | `r == tpb/2` | 红 `0xFFFF4D4D` |
    | 三连 | `tpb % 3 == 0` | `r == tpb/3` 或 `2*tpb/3` | 品红 `0xFFFF66CC` |
    | 四连 | `tpb % 4 == 0` | `r == tpb/4` 或 `3*tpb/4` | 蓝 `0xFF4DA6FF` |
    | 六连 | `tpb % 6 == 0` | `r % (tpb/6) == 0` | 紫 `0xFFB36BFF` |
    | 八连 | `tpb % 8 == 0` | `r % (tpb/8) == 0` | 黄 `0xFFFFD33D` |
    | 十二连 | `tpb % 12 == 0` | `r % (tpb/12) == 0` | 淡灰 `0xFF9E9E9E` |
    | 默认刻 | — | 其余 | 更亮灰 `0xFF8A8A8A` |

  - 匹配按 **2→3→4→6→8→12** 顺序**先命中优先**（如 `tpb=6` 时半拍的红优先于三连/六连）；所有线条随整体透明度 `alpha` 缩放（`withAlpha`），配合闲置淡出。
- **物件的显示**（来自服务端推送窗口）：
  - 时间点：红/绿混凝土（首个恒红、之后 bpm 变化为红）
  - 事件：淡蓝混凝土；**指令数 ≥2 时在格子右下角显示数量**（物品栏小数字样式）
  - 音符：按类型显示对应方块；**同一行同一刻覆盖数 ≥2 时在格子右下角显示数量**；混凝土按 `[time, time+duration]` 覆盖每格并分别统计数量
- **数据流**：服务端 `TimelineSync` 每 tick 读取工作副本 `maps.editor.history[history_cursor]`，裁剪出**窗口** `[播放头 - windowLen/3, 播放头 + 2windowLen/3]` 打包 `ShowPayload`；客户端上报当前显示长度 `ClientWindowPayload(len)`（`setWindowLen`），服务端据此设 `windowLen`。开关关闭/退出时发 `HidePayload` 清客户端。
- **逻辑判断**：播放中每 tick 推（playhead 变化）；暂停时仅在快进/快退/编辑（playhead/history_cursor 变化）时推。

#### 📥 旧存档数据导入（跨整合包更新保留成绩）

整合包更新会整体替换存档，玩家成绩随之丢失。本模组可从旧存档把成绩搬过来。

```plain
/rhythm_axe_mod import              # 打开导入界面（数据包按钮也走这条）
/rhythm_axe_import                  # 客户端命令：同上，不经过服务端
/rhythm_axe_mod import <路径>       # 命令行兜底：只读指定世界文件夹 / command_storage.dat
/rhythm_axe_mod import scan others  # 命令行兜底：按范围重扫
/rhythm_axe_mod import mode [others] [selection]
/rhythm_axe_mod import apply merge|overwrite [others] [selection]
```

游戏内主入口是**谱面总表操作行的【💾导入成绩】**（`menu_click 11906`），仅管理员（权限等级 ≥ 3）可用。

**界面**（mod 自绘，仿 osu!lazer 的导入文件界面；不用原版 dialog —— 原版正文不能滚动、
没有真正的复选框组、没有输入框）：

```
导入旧存档成绩
当前存档已有 P 名玩家 / K 条成绩 · 已勾选 N 项
[ 路径（可粘贴绝对路径）                              ] [转到]
浏览（点文件夹进入，勾选要导入的存档）        详情
┌──────────────────────────────┐ ┌───────────────────────┐
│ ↑ （上层目录）                │ │（上层目录）            │
│ 📁 1.12.2节奏地图             │ │ 双击返回上级目录        │
│ 📁 26.3 Rhythm_Axe ...       │ │ ┌─[●取最高][○完全覆盖]─│
│ ☑ 节奏地图2026 - 高版本重置版 3条│ ├───────────────────────┤
│ ☑ ZZ测试1                2条  │ │ 已勾选（将要导入）      │
└──────────────────────────────┘ │ ✓ 世界名          实例  │
                             [下一步] [取消]  └───────────────┘
```

| 项 | 说明 |
| --- | --- |
| 浏览 | 左侧列出文件夹（📁 黄）+ 可导入存档（☑ 白，右侧显示成绩条数）；双击文件夹进入，`↑（上层目录）` 或 `Backspace` 返回 |
| 默认根 | `versions/`（**所有实例**），一进来就能看到全部版本，无需「扫描其他版本」开关 |
| 路径框 | 显示当前目录，也可粘贴任意绝对路径后点【转到】 |
| 名字颜色 | 剥掉文件夹名里的 `§x` 颜色代码；存档白 / 文件夹黄 / 上层目录淡蓝灰，三类可分 |
| 右侧上半 | 选中项详情（最后打开时间 / 玩家数 × 谱面数 / 条数） |
| 右侧下半 | **已勾选的存档**（超出时有独立滚动条）；合并方式按钮夹在两块之间 |
| 【下一步】 | **执行导入**（合并方式已在右侧选好），底部显示「已导入：新增 A · 刷新 B · 当前共 T」 |
| 勾选 | 默认全选；主动取消的会被记住（跨目录切换不丢） |
| 合并语义 | **取最高**：同键保留更高分，永不降分，重复导入幂等；**完全覆盖**：同键以旧存档为准 |
| 保留 | 两种方式都只处理旧存档已有的条目，当前存档独有成绩不会被删 |
| 多个源 | 先内部取最高再合并 |

> 权限：**仅管理员**（`permissions().hasPermission(Permissions.COMMANDS_ADMIN)`，权限等级 ≥ 3；单人开作弊的存档主也算）。命令节点本身不设门槛，由 `AdminCheck` 在每个入口（`openUi` / `runPreview` / `runModeChoice` / `runApply`）与界面网络包（`ImportServerHandler.handleBrowse` / `handleApply`）里判定，非管理员提示「只有管理员可以导入存档」并拒绝。
> 风险可控：只读存档文件 + 写 `scores`，有并发槽位。
>
> 扩展：mod 侧按 `ImportSection` 注册数据类型；将来的货币 / 藏品 / 自制谱各注册一个即可，界面与流程零改动。

#### 📥 osu! 内容导入（★ 2026-12-25）

在本地单人世界运行客户端命令 `/osu_import`，打开自绘界面导入 osu! 谱面（`.osz` 或 `.osu`）：

- 拖入文件或粘贴路径 →【读取】；用【上个】【下个】切换难度；确认 ID 与是否导入音频后点【确认导入】。
- 只写入时间点与谱面元数据（标题、曲师、原作者 `osu_creator`、难度 `osu_version`、音乐文件、`music_offset`、预览、结束刻），不写音符、事件和成绩。
- 默认 TPB 0 逐段自动。只在选档时归一化 BPM，存档保留原 BPM 和 BPB。舒适区 18～32 TPS，理想 24，警戒 40，实际 6 TPB 加 4 分。预览中可逐行加减、跨页多选、扩选同 BPM、批量指定或恢复推荐。补偿 -2，容差 2 ms。
- 音频：Vorbis OGG 直接复制，其他格式用 FFmpeg 转码（`config/rhythm_axe_mod/ffmpeg.exe` → `%APPDATA%` 下 imageio_ffmpeg → PATH 的 `ffmpeg`），写入资源包 `rhythm_axe 节奏地图资源包` 的 `assets/rhythm_axe/sounds/<id>.ogg` 并在 `sounds.json` 登记。
- ID 占用判据 = `rhythm_axe:maps.<id>` 含 `id` 键（与数据包 `editor/open` / `start_of_game` / `index_sync` 一致）；删进回收站后同 ID 可重新导入，残留的同名音频文件（删谱面不删音频）在导入时直接覆盖。

普通点以游戏刻定位。锚点写 music_time 与 compensation，导入时容差内按自然刻接续。服务端和客户端需同步更新。

完整规则（osu 读取口径、TPB/补偿计算公式、换算公式、兜底与示例）见数据包文档 `节奏地图开发文档/osu导入与时间锚点.md`。

### 📦 需求

1. Minecraft 26.3
2. 安装 [Fabric Loader](https://fabricmc.net/use/) ≥ 0.20.1
3. 需要 [Fabric API](https://modrinth.com/mod/fabric-api) ≥ 0.166.2+26.3
4. 需要 Java 25 或更高版本
