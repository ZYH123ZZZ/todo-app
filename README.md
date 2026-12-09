# Todo App（代办事项桌面悬浮球 + 控制台版）

纯 JDK 21 零第三方依赖实现的树形代办事项应用，支持「标题 / 代办 / 子代办 / 批注 / 附属」五类节点的层级管理、文本存盘读盘、完成校验与批注折叠，同时提供 **Swing 磨砂玻璃悬浮球界面** 与 **控制台命令行界面**，两者共用同一份 `todos.txt` 数据文件。

## 分工说明

- **后端（作者本人编写）**：核心数据模型、树形规则校验、文本存盘/读盘实现与控制台交互壳，位于 `src/todo/model/`、`src/todo/store/`、`src/todo/app/`，并制定了冻结的 `TodoService` 接口契约与测试用例（见 [docs/代办事项_实施指南与接口契约.md](docs/代办事项_实施指南与接口契约.md) 与 [自测记录_Step8.md](自测记录_Step8.md)）。
- **前端（AI 编写）**：Swing 磨砂玻璃悬浮球桌面界面（`src/todo/ui/`）及 Windows 单文件便携版打包方案。前端严格遵守后端冻结的 `TodoService` 接口，仅通过接口与 `Node` 只读访问数据，未修改后端核心逻辑。

---

## 项目结构

```text
todo-app/
├── src/todo/
│   ├── model/                      # 【后端 · 本人编写】Node、TodoService 接口、TodoTree 实现、TodoRuleException
│   ├── store/                      # 【后端 · 本人编写】Store 占位类（v1 读写在 TodoTree.save/load）
│   ├── app/                        # 【后端 · 本人编写】Main 控制台入口
│   └── ui/                         # 【前端 · AI 编写】Swing 磨砂玻璃悬浮球、列表窗口、自绘菜单/对话框/提示条
├── docs/
│   └── 代办事项_实施指南与接口契约.md  # 架构说明与接口契约文档
├── 自测记录_Step8.md                # 数据层 22 条用例验收记录
├── todo-ui.jar                     # 编译好的可执行 JAR（主类 todo.ui.TodoUi，内置控制台类）
└── README.md
```

- 运行环境：**JDK 21**（开发测试版本 `21.0.12`，零第三方库）
- 接口契约冻结日期：**2026-12-08**

---

## 一、快速运行

### 1. Windows 便携版（免安装 Java）

如果从 Releases 下载了单文件便携版 `TodoApp-Portable.exe`（64 位 Windows 10/11）：

- 直接**双击即可运行**，内嵌经 `jlink` 裁剪的最小 JDK 21 运行时（`java.base` + `java.desktop`），无需本机安装 Java，无控制台黑窗。
- 首次启动会自动解压运行时缓存到 `%LOCALAPPDATA%\TodoApp-Portable\`，之后启动秒开。
- 数据文件 `todos.txt` 自动保存在 `TodoApp-Portable.exe` 同目录下（若所在目录只读则回退到 `%LOCALAPPDATA%\TodoApp\todos.txt`）。

### 2. 直接运行 JAR（需 JDK 21）

```powershell
# 图形界面版（无控制台黑窗可用 javaw）
javaw -Xmx128m -jar todo-ui.jar

# 图形界面版（带控制台，便于看日志）
java -Xmx128m -jar todo-ui.jar

# 控制台版（复用同一个 jar 中的 todo.app.Main）
java -cp todo-ui.jar todo.app.Main
```

### 3. 从源码编译与打包

在项目根目录执行（**Windows 下必须带 `-encoding UTF-8`**，源码与存盘均为 UTF-8）：

```powershell
# 编译全部四包源码
javac -encoding UTF-8 -d classes src/todo/model/*.java src/todo/store/*.java src/todo/app/*.java src/todo/ui/*.java

# 运行图形界面版
java -cp classes todo.ui.TodoUi

# 运行控制台版
java -cp classes todo.app.Main

# 打成可执行 jar（图形界面入口）
jar --create --file todo-ui.jar --main-class todo.ui.TodoUi -C classes .
```

> 调试开关：PowerShell 下传 `-D` 参数需加引号，例如：
> ```powershell
> java '-Dstdout.encoding=UTF-8' '-Dtodo.ui.debug=true' -cp classes todo.ui.TodoUi
> ```
> `-Dtodo.ui.debug=true` 会输出窗口几何、单帧耗时与模糊计数；正式运行不建议开启。

---

## 二、图形界面操作与特性（`todo.ui`）

### 交互说明

| 操作 | 效果 |
|---|---|
| 单击悬浮球 | 物理弹簧平滑展开/收束列表窗口（动画途中可再次点击无缝反向打断） |
| 拖动悬浮球 / 拖动列表表头 | 自由移动位置，毛玻璃背景实时跟随背后桌面 |
| 点击代办行尾方框 | 调用 `completeTodo`；存在未完成子代办时弹出「先完成子代办」，树结构不变 |
| 点击批注行 | 调用 `toggleCollapsed`；折叠后该行显示「批注已折叠」 |
| 行上右键 | 改名 / 删除 / 加代办 / 加批注 / 加附属 / 新建标题 |
| 球上右键 | 新建标题 / 退出（退出时自动存盘） |
| 列表滚轮 | 超过 12 行时按行滚动 |

### 视觉与启动选项

- **毛玻璃背景**：基于无遮挡全屏底图缓存 + 可分离 1D 高斯模糊，配合亮度自适应白底叠层保证文字对比度；若截屏不可用或超时，自动降级为半透明渐变底。
- **可选 JVM 参数**：
  - `-Dtodo.data=<路径>`：指定 `todos.txt` 存盘文件路径。
  - `-Dtodo.glass=off`：关闭毛玻璃，切换为不透明浅色面板。
  - `-Dtodo.glass.live=on`：开启静止态背景实时刷新（默认关闭，静置 CPU ≈ 0%）。
- **存盘路径优先级**：
  1. 启动参数 `-Dtodo.data=...` 指定的路径；
  2. 以 `.jar` 启动时，默认落在 `todo-ui.jar` 同目录下的 `todos.txt`；
  3. 其余情况落在当前工作目录的 `todos.txt`（与控制台版一致）。
- 启动时若读盘失败（文件不存在或格式损坏），顶部会弹出提示条并以只读模式从空树启动，避免覆盖原文件。

### Windows 桌面快捷方式（JAR 启动）

1. 桌面右键 → 新建 → 快捷方式，目标填：
   ```text
   javaw -Xmx128m -jar <项目路径>\todo-ui.jar
   ```
2. 起始位置填 `<项目路径>`，退出通过「球上右键 → 退出」自动保存。

---

## 三、控制台版菜单（`todo.app.Main`）

控制台版直接读写当前工作目录下的 `todos.txt`（退出选 `13` 自动存盘）：

| 编号 | 功能 | 需要的输入 |
|---|---|---|
| 1 | 建标题 | 标题名称（自动带一个「基础代办」） |
| 2 | 加代办 | 父 Id、名字 |
| 3 | 加子代办 | 父 Id、名字 |
| 4 | 加批注 | 父 Id、名字 |
| 5 | 加附属 | 父 Id、名字 |
| 6 | 改名 | 节点 Id、新名字 |
| 7 | 删除 | 节点 Id |
| 8 | 点框完成 | 节点 Id |
| 9 | 折叠切换 | 节点 Id |
| 10 | 看树 | 无（同时打印未完成代办数） |
| 11 | 存盘 | 无 |
| 12 | 读盘 | 无 |
| 13 | 退出 | 无（自动存盘） |

> **Windows 命令行编码提示**：重定向输出（`> out.txt`）时建议加 `-Dstdout.encoding=UTF-8`；重定向输入文件（`< in.txt`）请保存为 **UTF-8 无 BOM**。

---

## 四、后端接口契约冻结声明（`todo.model`）

以下接口与存盘格式自 **2026-12-08** 起冻结。改动任何方法签名均需重跑全组 22 条用例（[自测记录_Step8.md](自测记录_Step8.md)）并同步更新冻结日期。

### 4.1 `TodoService` 方法签名表（共 13 个方法）

| 签名 | 语义与副作用 | 失败时 |
|---|---|---|
| `int createTitle(String name)` | 建标题 + 自动建一个名为「基础代办」的 TODO 挂其下；返回标题 id | 名字非法抛异常 |
| `int addTodo(int parentId, String name)` | 在该父节点下加代办；父须为 TITLE 或 TODO（深度校验 D6）；返回新 id | 父不存在/矩阵非法/名字非法抛异常 |
| `int addNote(int parentId, String text)` | 挂批注，collapsed 默认 false | 同上 |
| `int addAttachment(int parentId, String text)` | 挂附属 | 同上 |
| `void rename(int nodeId, String newName)` | 改任意节点名字（含「基础代办」） | 节点不存在/名字非法抛异常 |
| `void delete(int nodeId)` | 连带子树移除（D3），同步 index | 节点不存在抛异常 |
| `boolean toggleCollapsed(int noteId)` | 切换折叠，返回切换后的值 | 节点不存在或不是 NOTE 抛异常 |
| `boolean completeTodo(int todoId)` | 有未完成子代办→返回 false 不动树（D2）；否则移除自身 + 其 NOTE/ATTACH 子树（D1），再检查父标题代办数归零则整组移除（D9）；返回 true | 节点不存在或不是 TODO 抛异常 |
| `int countTodos()` | 全树 TODO 节点数（D4），真实值不封顶 | 无 |
| `List<Node> getRoots()` | 返回标题列表的**只读视图或副本** | 无 |
| `Node find(int id)` | 查节点，不存在返回 null | 无 |
| `void save(Path file)` | 按存盘格式 v1 写盘，覆盖同名文件 | IO 失败抛异常 |
| `void load(Path file)` | 读盘**重建整树**（替换当前内存树），恢复 `nextId` | 文件不存在/格式坏抛异常 |

### 4.2 约束与异常约定

- 所有返回的 `Node` / 列表对界面层只读，数据层内部不做打印。
- `load` 成功后 `nextId = 全树最大 id + 1`。
- 业务异常统一抛出 `todo.model.TodoRuleException`（extends `RuntimeException`），IO 异常原样抛出或包装后抛出，不静默吞掉。

### 4.3 存盘格式 v1

- UTF-8 编码、`\n` 换行；每行一个节点，`|` 分隔 5 段：`id|parentId|kind|collapsed|name`
- `kind` 取 `TITLE` / `TODO` / `NOTE` / `ATTACH`，`collapsed` 取 `true` / `false`，根节点 `parentId` 为 `0`。
- 节点名称内禁止包含 `|` 与换行符。
- 写盘按先序递归逐行写出；读盘分两步（先建全部节点入 `index`，再按 `parentId` 挂接），不依赖行顺序；存在坏行时整文件拒载抛异常。

样例：

```text
1|0|TITLE|false|周末英语复习
2|1|NOTE|false|要求：先背单词再看网课
3|1|TODO|false|背必修一单词表
4|3|TODO|false|做完网课第3节习题
5|4|NOTE|true|要求：错题要抄到本子上
6|1|TODO|false|整理本周错题
```

---

## 五、踩坑记录

| 日期 | 现象 | 根因 | 处理 |
|---|---|---|---|
| 2026-12-08 | 父代办有未完成子代办时，数据层返回 false 但控制台仍打印「已完成」 | `Main.java` 未检查 `completeTodo` 返回值 | 接收布尔返回值区分打印「已完成 / 未完成」 |
| 2026-12-08 | 读盘失败提示不清，无法区分文件缺失与格式错误 | `catch` 块未打印 `e.getMessage()` | 输出具体原因（坏行 → `Line Form Error`，缺失 → 文件路径） |
| 2026-12-08 | 同父节点（如 id 2 与 17）读盘后兄弟顺序可能变化 | `TodoTree.load` 按 `HashMap.values()` 桶序挂接 | 已知观察项；契约仅要求读盘不依赖行顺序，界面层按数据层返回顺序原样展示 |
| 2026-12-09 | 展开末帧/收束首帧出现约 24px 瞬移重影 | Windows 分层窗口（`WS_EX_LAYERED`）在可见状态下改 `bounds` 会先按旧像素位图平移 1 帧 | 引入独立 `MorphOverlay` 叠层窗与隐身预绘交接，全程不缩放可见分层窗 |
| 2026-12-09 | 窗口拖动跨越亮白窗口与暗色壁纸后残留上一次停靠位置的白影 | 拖动截屏挖洞后用 `fillHoleQuarter` 外推，把旁边白窗颜色拖入暗背景 | 改为全屏 1/4 分辨率无遮挡原始桌面缓存，洞内保留真实历史像素再统一高斯模糊 |
