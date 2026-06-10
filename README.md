# Kangaroo（IDEA Leap Jump）

在 IntelliJ IDEA / JetBrains 系列 IDE 中提供 **leap.nvim 风格**的快速跳转：通过两字符搜索 + 屏幕标签，在可见区域内用少量按键跳转到任意位置。可单独使用，也可配合 IdeaVim 获得 Vim 式按键映射。

---

## 适用条件

| 项目 | 要求 |
|------|------|
| **IDE** | IntelliJ IDEA / WebStorm / PyCharm 等基于 IntelliJ 平台的 IDE，版本 **2023.3 (233)** 及以上 |
| **Java（运行插件）** | 与 IDE 一致，无额外要求 |
| **IdeaVim** | **可选**。未安装时插件正常运行，通过菜单或 Keymap 使用；安装后可在 `.ideavimrc` 中映射 Vim 键位 |

插件不依赖 IdeaVim，未安装不会报错。

---

## 安装

### 方式一：从磁盘安装（推荐）

1. 在项目根目录执行：`./gradlew buildPlugin`
2. 在 `build/distributions/` 下得到 `kangaroo-<version>.zip`
3. 打开 IDE：**Settings → Plugins → 齿轮图标 → Install Plugin from Disk...**，选择该 zip
4. 重启 IDE

### 方式二：开发模式运行

1. 克隆本仓库，用 IntelliJ IDEA 打开
2. **Gradle JVM** 设为 **JDK 17 或 21**（Settings → Build, Execution, Deployment → Build Tools → Gradle）
3. 在 Gradle 工具窗口执行 **Tasks → intellij → runIde**
4. 在新启动的沙箱 IDE 中即可使用插件

---

## 使用方式

### 基本流程

1. **触发**：通过右键菜单（编辑区右键 → 对应 “Leap Jump ...” 项），或为 Action 设置快捷键，或在 IdeaVim 中映射键位。
2. **输入 pattern**：在可见区域内会先按方向变暗；输入 **2 个字符**（或单字符模式下 1 个字符）作为搜索内容。
3. **选择目标**：若有多处匹配，会显示标签（字母），**输入对应字母**即可跳转。
4. **重复上次**：在等待输入 pattern 时直接按 **Enter**，会使用上一次的 pattern 再搜一次。
5. **取消**：按 **Esc** 退出，恢复编辑区与状态栏。

状态栏在会话中会提示：`Kangaroo: 输入 2 个字符跳转 · Esc 取消`；若上次有过搜索则追加 ` · Enter 重复: "xy"`。

### 提供的 Action（可绑快捷键或 IdeaVim 映射）

| Action | 说明 |
|--------|------|
| **Leap Jump (Bidirectional)** | 当前编辑器内双向跳转（两字符 pattern） |
| **Leap Jump Forward** | 仅向光标后搜索 |
| **Leap Jump Backward** | 仅向光标前搜索 |
| **Leap Jump (Cross Window)** | 所有可见编辑器内一起打标签、可跨窗口跳转 |
| **Leap Jump (Single Char)** | 单字符 pattern，输入 1 个字符即出标签 |
| **Leap Delete to Target** | 跳转到目标后，删除「光标到目标」之间的文本，光标留在起点 |
| **Leap Change to Target** | 同上（便于在 IdeaVim 中映射为 c+motion） |
| **Leap Extend Selection to Target** | 将选区扩展到 Leap 选中的目标位置 |

### 配合 IdeaVim 的映射示例（.ideavimrc）

```vim
" 双向 / 向前 / 向后
nnoremap s  :action Kangaroo.Leap.Normal<CR>
nnoremap f  :action Kangaroo.Leap.Forward<CR>
nnoremap F  :action Kangaroo.Leap.Backward<CR>
" 跨窗口
nnoremap S  :action Kangaroo.Leap.CrossWindow<CR>
" 单字符
nnoremap gs :action Kangaroo.Leap.SingleChar<CR>
" 删除到目标 / 修改到目标 / 扩展选区
nnoremap ds :action Kangaroo.Leap.Delete<CR>
nnoremap cs :action Kangaroo.Leap.Change<CR>
nnoremap vs :action Kangaroo.Leap.ExtendSelection<CR>
```

- **键位冲突**：IdeaVim 中 `s` 可能已被占用（如 substitute 整行）。若冲突，可改用其他键，例如 `nnoremap <leader>s :action Kangaroo.Leap.Normal<CR>`（先按 leader 再按 s）。
- **扩展选区**：先确定选区起点（用 Visual 模式选中起点，或把光标放在起点），再触发 **Leap Extend Selection to Target**，用 Leap 选终点即可把选区扩展到该位置。

不安装 IdeaVim 时，可在 **Settings → Keymap** 中搜索 “Leap” 或 “Kangaroo”，为上述 Action 指定快捷键。

---

## 配置

**Settings → Tools → Kangaroo (Leap)** 中可设置：

- **标签字符集**：用于目标提示的字母（默认主键位），仅保留字母、数字与分号。
- **单次最大扫描目标数**：可见区域内最多收集多少个匹配（50–2000），避免大文件卡顿。
- **最多显示标签数**：最多为多少个目标分配可按键选择的标签（10–64）。

配置会持久化，重启 IDE 后仍生效。

---

## 项目背景与设计概要

- 灵感来自 Neovim 的 [leap.nvim](https://github.com/ggandor/leap.nvim)：在当前可见区域用两字符定位 + 标签选择，减少心智负担。
- 本插件在 IntelliJ 平台用 **LeapSessionManager** 管理会话（输入 pattern、收集目标、分配标签、执行跳转/删除/扩展选区），用 **LabelOverlayManager** 做按方向变暗与标签绘制，用 **TargetCollector** / **LabelAllocator** 做可见区扫描与标签分配；配置由 **KangarooSettings** 持久化。
- 不依赖 IdeaVim API，仅通过标准 Action 与 Keymap（以及用户自行在 IdeaVim 中的映射）集成，因此无 IdeaVim 时也可正常安装与使用。

---

## 开发与构建

- **JDK**：构建与 Gradle 建议使用 **JDK 17 或 21**（Gradle JVM 不要使用尚未被 IDE 支持的版本，如 JDK 25，以免出现兼容性错误）。
- **运行插件**：`./gradlew runIde`
- **打包**：`./gradlew buildPlugin`，产物在 `build/distributions/`。
