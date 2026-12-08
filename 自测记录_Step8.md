# Step 8 自测记录（第 8 节三组用例 22 条）

跑法：复制 `src\todo` 到临时目录编译（`javac exit=0`），每个用例一个独立目录，菜单序列写进 `in.txt`，用重定向 stdin/stdout 跑 `todo.app.Main`；数据层判据用 `Probe`（反射读私有 `index`）。23 次壳运行 + 1 次 Probe，`java exit` 全 0。临时目录跑完已删，没碰 `Desktop\test` 里的存盘文件。

**结论：22 条全过。** N6 与判据 6（存→读→打印一致）一致；Step 8 七条判据这次一起复跑，没退化。

2026-12-08 复跑（他改完壳的偏差 ②④ 之后）：`javac exit=0`，23 次壳运行 + 1 次 Probe 全 `java exit=0`，22 条仍全过；各块输出行数与首轮完全一致，只有 E3 那句从「已完成」变成「未完成」。

2026-12-08 第二次复跑（他改完偏差 ③ 之后）：`javac exit=0`，23 次壳运行 + 1 次 Probe 全 `java exit=0`，22 条仍全过，各块输出行数与首轮一致。启动段现在带原因：坏行文件打 `读取失败 原因：Line Form Error`，文件不存在打 `读取失败 原因：todos.txt`，两种分得开。

| 用例 | 输入（菜单序列） | 实际输出（关键行） | 勾 |
|---|---|---|---|
| N1 建标题自动带基础代办 | 1,标题A → 10 → 13 | `已建标题 id = 1`；树：`标题A` / `  [ ] 基础代办`；`未完成代办数：1` | ✅ |
| N2 层级正确 | 1,标题A → 2,1,代办一 → 2,1,代办二 → 3,3,子代办 → 5,5,附属一 → 4,5,批注一 → 10 → 13 | 缩进 0/2/4/6 层：`标题A` / `  [ ] 基础代办` / `  [ ] 代办一` / `    [ ] 子代办` / `      [附属] 附属一` / `      [批注] 批注一` / `  [ ] 代办二`；`未完成代办数：4` | ✅ |
| N3 完成叶子代办 | N2 建树 → 8,5 → 10 → 13 | `已完成 节点 = 5`；子代办＋附属一＋批注一三行全消失；`未完成代办数：3`（4→3） | ✅ |
| N4 完成标题下最后一个代办 | 1,标题A → 1,标题B → 8,2 → 10 → 13 | 标题A 整组消失，只剩 `标题B` / `  [ ] 基础代办`；`未完成代办数：1` | ✅ |
| N5 折叠切换两次回原状 | N2 建树 → 9,7 → 10 → 9,7 → 10 → 13 | 第一次 `      [批注已折叠]`；第二次回到 `      [批注] 批注一`；count 两次都 4 | ✅ |
| N6 存→读→打印一致 | N2 建树 → 10 → 11 → 12 → 10 → 13 | 两次看树 7 行逐行相同（缩进、折叠态都一样）；count 两次都 4 | ✅ |
| B1 空树 | 10 → 11 → 12 → 10 → 13 | 两次都只有 `未完成代办数：0`，无树行 | ✅ |
| B2 99/100/101 | 1,标题A → 2,1,代办×98 → 10 → 2,1,代办99 → 10 → 2,1,代办100 → 10 → 13 | `未完成代办数：99` → `100` → `101`（真实值，未封顶） | ✅ |
| B3 删根标题 | 1,标题A → 1,标题B → 7,1 → 7,3 → 1,标题C → 10 → 13 | 两次 `已删除`；`已建标题 id = 5`（nextId 不回退）；树只剩标题C 组；index 清空见 E7（`index=0`） | ✅ |
| B4 读盘后新建不撞 id | run1：1,标题A → 2,1,代办一 → 13；run2（同目录）：1,标题B → 10 → 13 | run2 `已建标题 id = 4`（= 旧最大 id 3 + 1）；树 6 行含两个标题 | ✅ |
| B5 名字边界 | 标题侧：1,A → 1,50字 → 1,51字 → 10 → 1,全空白 → 10 → 1,A\|B → 10 → 13；代办侧同名走菜单 2；含换行用 Probe | 1 字、50 字通过；51 字 `Name Length Beyond`；全空白 `Name CouldNot Be Empty`；含 `\|` 与含换行 `Name CouldNot Contain Illegal Byte`；每次拒绝后看树，被拒节点没进树 | ✅ |
| B6 行顺序打乱 | B6a 读原顺序样例文件 → 10；B6b 读打乱顺序的同一文件 → 10；B6c 读 id2/id17 同父文件 → 10 | B6a 与 B6b 打印 7 行逐行一致（`周末英语复习` … `未完成代办数：3`）；B6c 打印 `  [批注] 批注A` 排在 `  [ ] 代办B` 前面（见偏差 ①） | ✅ |
| B7 子代办下再加子代办 | N2 建树 → 3,5,孙代办 → 10 → 13 | `ChildTodo CouldNot Add ChildTodo`；树 7 行不变，count 仍 4 | ✅ |
| B8 批注/附属下加任何子 | N2 建树 → 2,6,X → 2,7,Y → 10 → 13 | 两次 `ParentKind CouldNot Be Note And Attach`；树不变，count 仍 4 | ✅ |
| E1 对不存在的 id 调每个方法 | 2,999,x → 4,999,x → 5,999,x → 6,999,x → 7,999 → 8,999 → 9,999 → 10 → 13；`find` 走 Probe | `parent Not Found`×3、`Node Not Found`（改名/删除/折叠）、`Todo Not Exist`；`find(999) = null`；全程不崩，末次 `未完成代办数：0` | ✅ |
| E2 对批注调 completeTodo | N2 建树 → 8,7 → 10 → 13 | `NodeKind Is Not Todo`；树不变，count 仍 4 | ✅ |
| E3 父有未完成子代办 | N2 建树 → 8,3 → 10 → 13 | 数据层返回 false，壳打印 `未完成 节点 = 3`；树 7 行与 count 4 都没变 | ✅ |
| E4 坏行整文件拒载 | 预置坏文件 → 10 → 1,标题A → 2,1,代办一 → 12 → 10 → 13 | 启动 `读取失败 原因：Line Form Error`；读盘 `Line Form Error`；内存树仍是 标题A＋基础代办＋代办一，count 2（没被污染） | ✅ |
| E5 读盘文件不存在 | 1,标题A → 2,1,代办一 → 12 → 10 → 13 | 启动 `读取失败 原因：todos.txt`；读盘抛 `TodoRuleException / todos.txt`；内存树不变，count 2 | ✅ |
| E6 矩阵 16 格 | Probe：5 种父 × 4 种子 | 12 个可达格：合法全 `OK id=…`，非法全抛（`ChildTodo CouldNot Add ChildTodo` / `ParentKind CouldNot Be Note And Attach`）；4 个「父 + TITLE」无 API 入口（`createTitle` 只建根） | ✅ |
| E7 删中间节点 | Probe：建 6 节点 → 删中间节点 → 删根标题 | `index=6 遍历=6` → `index=3 遍历=3` → `index=0 遍历=0` | ✅ |
| E8 拿返回值越界改 | Probe：`getRoots().clear()` / `getChildren().clear()` | 内部 `roots=1`、`children=2`、`countTodos=2` 全不变（返回的是副本） | ✅ |

## 记录在案的偏差（都不是数据层的错，壳或待收项）

① **兄弟顺序由 HashMap 桶序决定**（`TodoTree.java:333` 用 `for (Node n : index.values())` 挂接）。复现：存盘文件里 id 2（代办B）与 id 17（批注A）同父 1，读盘后打印「批注A 在前、代办B 在后」，与存盘顺序相反（2 落桶 2、17 落桶 1）。契约 5.1 只要求「读盘不许依赖行顺序」，没要求兄弟保序，所以 B6 判据算过；但「存→读→打印一致」这条链在同父 id 跨桶时会翻。验收单上那条待收就是它。

② **壳忽略 `completeTodo` 的 boolean** —— 已修（2026-12-08）。`Main.java:142-147` 现在接返回值：true 打印「已完成 节点 = X」，false 打印「未完成 节点 = X」。复跑 E3 输出 `未完成 节点 = 3`，树与 count 都没变；N3/N4 的 true 分支仍打印 `已完成`。

③ **启动段丢 message** —— 已修（2026-12-08）。`Main.java:57` 现在打印「读取失败 原因：」+ `e.getMessage()`。复跑：坏行文件启动打 `读取失败 原因：Line Form Error`，文件不存在打 `读取失败 原因：todos.txt`，两种分得开。

④ **三个未使用 import** —— 已修（2026-12-08）。`Main.java:8-9` 现在只剩 `java.nio.file.Path` 和 `java.util.*`。

⑤ 观察：E5 的异常 message 就是文件名「todos.txt」（`load` 把 `NoSuchFileException` 包成 `TodoRuleException(e.getMessage())`），提示性弱。契约 4.3 允许「原样抛或包一层」，不算违规。

## 怎么重跑

验证脚本（`Probe.java` + `run.ps1`）放在 `%TEMP%\step8selftest`，跑完已删。要重跑说一声，按同样跑法重建：

1. 复制 `src\todo` 到临时目录，`javac -encoding UTF-8 -d <tmp> <tmp>\todo\**\*.java`。
2. 每个用例一个独立目录，菜单序列写进 `in.txt`（UTF-8 无 BOM），用 `Start-Process -RedirectStandardInput/-RedirectStandardOutput -WorkingDirectory <caseDir>` 跑 `todo.app.Main`。别用 `Get-Content | java`：BOM 会让第一行变成 `\uFEFF1`，`parseInt` 失败、后面输入整体错位。
3. 数据层判据用 `-cp <tmp> Probe`。

`todos.txt` 落在每个用例自己的目录里，不碰 `Desktop\test` 里的存盘文件。
