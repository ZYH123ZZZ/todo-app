# 代办事项（控制台版）

Java 控制台程序：管理「标题 / 代办 / 子代办 / 批注 / 附属」五类节点组成的一棵树，支持存盘、读盘、点框完成、折叠批注。

- 三包结构：`todo.model`（`Node`、`TodoService` 接口、`TodoTree` 实现、`TodoRuleException`）、`todo.store`（`Store`，目前是空壳占位类；存盘读写实际在 `TodoTree` 的 `save` / `load`）、`todo.app`（`Main`，控制台壳）
- 入口类：`todo.app.Main`
- 运行环境：JDK 21（`javac` / `java` 21.0.12）
- 契约冻结日期：**2026-12-08**

---

## 一、编译与运行

### 1. 编译

在项目根目录执行：

```
javac -encoding UTF-8 -d classes src/todo/model/Node.java src/todo/model/TodoRuleException.java src/todo/model/TodoService.java src/todo/model/TodoTree.java src/todo/store/Store.java src/todo/app/Main.java
```

- `-encoding UTF-8` 必须带：源码和存盘格式都是 UTF-8，Windows 默认是 GBK，不带会乱码或编译报错。
- `-d classes` 是编译输出目录，只放 `.class`。
- 只编译 `src/todo` 下这 6 个文件。`src` 根目录下的 `checkR*.java`、`test1.java` 是复习卷，不属于本项目，不要编译。

### 2. 运行

```
java -cp classes todo.app.Main
```

入口类写全限定名 `todo.app.Main`。

**排错提示（Windows 编码）**

- 直接在命令行跑，中文显示正常。
- 把输出重定向到文件（`> out.txt`）时，Java 按**系统 ANSI 代码页**（中文 Windows 是 936 / GBK）写出；用 UTF-8 读会变乱码。要么按 GBK 读，要么加 `-Dstdout.encoding=UTF-8`。
- 把菜单序列写进文件喂给程序（`< in.txt`）时，Java 按 UTF-8 读，所以 `in.txt` 必须是 **UTF-8 无 BOM**；带 BOM 会让第一行变成 `\uFEFF1`，`parseInt` 失败、后面输入整体错位。

### 3. 存盘路径约定（重要）

`Main.java` 里存盘文件是 `Path.of("todos.txt")`，**相对路径**：

- `todos.txt` 落在**你敲运行命令时所在的目录**（当前工作目录），不是源码目录，也不是 jar 所在目录。
- 换一个目录运行就是另一份存盘，会从空树开始。
- 第一次运行、目录里没有 `todos.txt` 是正常情况：程序打印 `读取失败 原因：todos.txt`，然后照样进菜单。
- 菜单 11 = 存盘，12 = 读盘；选 13 退出时会自动存一次盘。

### 4. 菜单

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

### 5. 打成 jar 运行

```
jar --create --file todo.jar --main-class todo.app.Main -C classes .
java -jar todo.jar
```

- jar 里装的是 `classes` 目录下的 `.class`；清单里的入口类必须是**全限定名** `todo.app.Main`，写成 `Main` 会找不到主类。
- 本程序是控制台程序：请用 `java -jar todo.jar` 启动。**双击或 `javaw -jar` 不显示窗口**，看不到菜单，不作为启动方式。
- 存盘路径约定不变：`todos.txt` 落在你敲 `java -jar` 的那个目录。
- 项目根的 `todo.jar` 是冻结时（2026-12-08）按上面两条命令打出来并入库的产物（10834 字节，清单 `Main-Class: todo.app.Main`）；源码改了要重新打一遍。

---

## 二、契约冻结声明

以下接口与格式自 **2026-12-08** 起冻结。**此后改动任何方法签名＝改合同**：必须重跑第 8 节全组用例（`自测记录_Step8.md` 那 22 条），并更新本节的冻结日期。

### 2.1 方法签名表（`TodoService`，package `todo.model`，共 13 个方法）

| 签名 | 语义与副作用 | 失败时 |
|---|---|---|
| `int createTitle(String name)` | 建标题＋自动建一个名为「基础代办」的 TODO 挂其下；返回标题 id | 名字非法抛异常 |
| `int addTodo(int parentId, String name)` | 在该父节点下加代办；父须为 TITLE 或 TODO（深度校验 D6）；返回新 id | 父不存在/矩阵非法/名字非法抛异常 |
| `int addNote(int parentId, String text)` | 挂批注，collapsed 默认 false | 同上 |
| `int addAttachment(int parentId, String text)` | 挂附属 | 同上 |
| `void rename(int nodeId, String newName)` | 改任意节点名字（含「基础代办」） | 节点不存在/名字非法抛异常 |
| `void delete(int nodeId)` | 连带子树移除（D3），同步 index | 节点不存在抛异常 |
| `boolean toggleCollapsed(int noteId)` | 切换折叠，返回切换后的值 | 节点不存在或不是 NOTE 抛异常 |
| `boolean completeTodo(int todoId)` | 有未完成子代办→返回 false 不动树（D2）；否则移除自身＋其 NOTE/ATTACH 子树（D1），再检查父标题代办数归零则整组移除（D9）；返回 true | 节点不存在或不是 TODO 抛异常 |
| `int countTodos()` | 全树 TODO 节点数（D4），真实值不封顶 | 无 |
| `List<Node> getRoots()` | 返回标题列表的**只读视图或副本** | 无 |
| `Node find(int id)` | 查节点，不存在返回 null | 无 |
| `void save(Path file)` | 按存盘格式 v1 写盘，覆盖同名文件 | IO 失败抛异常 |
| `void load(Path file)` | 读盘**重建整树**（替换当前内存树），恢复 nextId | 文件不存在/格式坏抛异常 |

### 2.2 补充条款

- 所有返回的 Node / 列表，界面**只读**；改了不算数且属越界。
- `load` 成功后 nextId = 全树最大 id + 1。
- 方法内不做任何打印（打印归控制台壳/界面）：数据层只返回事实，报告层自己组织输出，两层错了能分开抓。

### 2.3 异常约定

- 业务异常类：`todo.model.TodoRuleException`（extends RuntimeException），message 写明违反哪条（矩阵/深度/名字/不存在）。
- IO 异常原样抛或包一层，不许吞。

### 2.4 存盘格式 v1（文本行格式）

- UTF-8；每行一个节点，字段用 `|` 分隔，共 5 段：`id|parentId|kind|collapsed|name`
- kind 写常量名（TITLE/TODO/NOTE/ATTACH），collapsed 写 true/false。
- 根节点 parentId 写 0。行顺序＝先序遍历顺序，但**读盘不许依赖行顺序**。
- 名字内禁止 `|` 与换行。
- 换行符是 `\n`（不是 `\r\n`）；记事本能正常打开，按行读的工具要注意。
- 写盘：字符缓冲流＋try-with-resources＋Path/Files，先序递归逐行写，**写之前不排序不重排**，children 顺序即显示顺序。
- 读盘两步走，顺序不能反：① 逐行解析，先全部建 Node 放进 index（不挂接）；② 再遍历 index，按 parentId 挂到父的 children，parentId=0 的进 roots。
- 解析失败的行：整文件拒载抛异常（v1 不做半载）。读盘结束恢复 nextId。

样例：

```
1|0|TITLE|false|周末英语复习
2|1|NOTE|false|要求：先背单词再看网课
3|1|TODO|false|背必修一单词表
4|3|TODO|false|做完网课第3节习题
5|4|NOTE|true|要求：错题要抄到本子上
6|1|TODO|false|整理本周错题
```

---

## 三、踩坑记录

| 日期 | 现象 | 根因 | 改法 |
|---|---|---|---|
| 2026-12-08 | 父有未完成子代办时，数据层返回 false，壳却打印「已完成」 | `Main.java` 只调 `completeTodo`，不看返回值 | 接返回值：true 打印「已完成 节点 = X」，false 打印「未完成 节点 = X」（`Main.java:142-147`） |
| 2026-12-08 | 启动段读盘失败只打「读取失败」，分不清坏行还是文件不存在 | catch 里没带 `e.getMessage()` | 打印「读取失败 原因：」+ message（`Main.java:57`）；坏行 → `Line Form Error`，文件不存在 → `todos.txt` |
| 2026-12-08 | `Main.java` 留着三个没用到的 import | 写壳时顺手 import 多了 | 只留 `java.nio.file.Path` 和 `java.util.*`（`Main.java:8-9`） |
| 2026-12-08 | 存盘文件里同父的两个节点（id 2 与 id 17）读盘后打印顺序反了 | `TodoTree.java:333` 用 `for (Node n : index.values())` 挂接，兄弟顺序跟 HashMap 桶序走（2 落桶 2、17 落桶 1） | **待收**（Step 9 判档后处理）。契约 5.1 只要求「读盘不许依赖行顺序」，没要求兄弟保序，所以第 8 节 B6 判据算过；但「存→读→打印一致」这条链在同父 id 跨桶时会翻 |
| 2026-12-08 | 读盘文件不存在时，异常 message 就是文件名「todos.txt」，提示性弱 | `load` 把 `NoSuchFileException` 包成 `TodoRuleException(e.getMessage())` | 未改。契约 4.3 允许「原样抛或包一层」，不算违规；观察项 |
| 2026-12-08 | 验证时把输出重定向到文件，中文读出来全是乱码 | Windows 下 Java 重定向输出按系统 ANSI 代码页（936 / GBK）写；喂输入时按 UTF-8 读 | 未改（不是程序缺陷）。读输出按 GBK 读或加 `-Dstdout.encoding=UTF-8`；`in.txt` 写 UTF-8 无 BOM（见 一.2 排错提示） |

---

## 四、交付状态（第 12 节清单）

- [x] `todo.model` / `todo.store` / `todo.app` 三包源码，跨包编译通过
- [x] 第 8 节用例全过记录（正常/边界/错误三组）——`自测记录_Step8.md`，22 条全过；偏差 ① 待收
- [ ] 闭卷判档记录进待复习清单（+7/+21 已排）——**Step 9 未做，待补**
- [x] README：编译运行步骤、契约冻结声明、踩坑记录
- [x] 干净目录按 README 跑通（2026-12-08 实测：只拷 `src/todo` + `README.md`，`javac exit=0`；N1 建标题自动带基础代办、`未完成代办数：1` 通过；N6 存→读→打印 7 行逐行一致通过；`todos.txt` 落在运行目录、没落到 `classes` 所在目录）
- [x] `java -jar todo.jar` 跑通（`java exit=0`，清单 `Main-Class: todo.app.Main`；从别的目录跑，`todos.txt` 仍落在运行目录）
- [x] 双击 / `javaw` 不作为启动方式（控制台程序无窗口），已在 1.5 写明
- [ ] （界面阶段后）`todo.ui` 源码＋10.3 验收记录＋桌面快捷方式
