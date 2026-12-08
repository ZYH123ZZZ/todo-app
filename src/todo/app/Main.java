package todo.app;

import todo.model.Node;
import todo.model.TodoRuleException;
import todo.model.TodoService;
import todo.model.TodoTree;

import java.nio.file.Path;
import java.util.*;

public class Main {
    public static void printSelf(Node node, int depth) {
    for (int i = 0; i < depth; i++) {
        System.out.print("  ");
    }
    if (node.getKind() == Node.TITLE) {
        System.out.println(node.getName());
    }

    if (node.getKind() == Node.TODO) {
        System.out.println("[ ] " + node.getName());
    }

    if (node.getKind() == Node.NOTE) {
        if (node.isCollapsed()) {
            System.out.println("[批注已折叠]");
        } else {
            System.out.println("[批注] " + node.getName());
        }
    }

    if (node.getKind() == Node.ATTACH) {
        System.out.println("[附属] " + node.getName());
    }
}
    public static void printTree(Node node, int depth) {
        List<Node> l1 = node.getChildren();
        printSelf(node, depth);
        if (!l1.isEmpty()) {
            for (Node n : l1) {
                printTree(n, depth + 1);
            }
        }
    }

    public static void main(String[] args) {
        Scanner sc = new Scanner(System.in);

        TodoService service = new TodoTree();//建TodoTree
        Path file = Path.of("todos.txt");

        try {
            try {
                service.load(file);//load存盘文件

            } catch (RuntimeException e) {
                System.out.println("读取失败" + " 原因：" + e.getMessage());
            }
            while (true) {
                System.out.println(1 + ": " + "建标题");
                System.out.println(2 + ": " + "加代办");
                System.out.println(3 + ": " + "加子代办");
                System.out.println(4 + ": " + "加批注");
                System.out.println(5 + ": " + "加附属");
                System.out.println(6 + ": " + "改名");
                System.out.println(7 + ": " + "删除");
                System.out.println(8 + ": " + "点框完成");
                System.out.println(9 + ": " + "折叠切换");
                System.out.println(10 + ": " + "看树");
                System.out.println(11 + ": " + "存盘");
                System.out.println(12 + ": " + "读盘");
                System.out.println(13 + ": " + "退出");

                int i1 = 0;
                try {
                    try {
                        i1 = Integer.parseInt(sc.nextLine());
                        if (i1 <= 0 || i1 > 13) {
                            throw new TodoRuleException("没有这个编号");
                        }
                    } catch (NumberFormatException e) {
                        System.out.println("请输入数字");
                        continue;
                    } catch (TodoRuleException e) {
                        System.out.println(e.getMessage());
                    }

                    if (i1 == 1) {
                        System.out.println("请输入标题名称");
                        String nameTitle = sc.nextLine();
                        int id = service.createTitle(nameTitle);
                        System.out.println("已建标题 " + "id = " + id + " name = " + nameTitle);
                    }

                    if (i1 == 2 || i1 == 3) {
                        System.out.println("请输入父Id");
                        int ParentId = Integer.parseInt(sc.nextLine());
                        System.out.println("请输入名字");
                        String nameTodo = sc.nextLine();
                        int id = service.addTodo(ParentId, nameTodo);
                        System.out.println("已建代办 " + "id = " + id + " name = " + nameTodo);
                    }

                    if (i1 == 4) {
                        System.out.println("请输入父Id");
                        int ParentId = Integer.parseInt(sc.nextLine());
                        System.out.println("请输入名字");
                        String nameNote = sc.nextLine();
                        int id = service.addNote(ParentId, nameNote);
                        System.out.println("已建批注 " + "id = " + id + " name = " + nameNote);
                    }

                    if (i1 == 5) {
                        System.out.println("请输入父Id");
                        int ParentId = Integer.parseInt(sc.nextLine());
                        System.out.println("请输入名字");
                        String nameAttach = sc.nextLine();
                        int id = service.addAttachment(ParentId, nameAttach);
                        System.out.println("已建注意 " + "id = " + id + " name = " + nameAttach);

                    }

                    if (i1 == 6) {
                        System.out.println("请输入原节点Id");
                        int NodeId = Integer.parseInt(sc.nextLine());
                        System.out.println("请输入新名字");
                        String newName = sc.nextLine();
                        service.rename(NodeId, newName);
                        System.out.println("已改名 " + "原节点 = " + NodeId + " 新名 = " + newName);
                    }

                    if (i1 == 7) {
                        System.out.println("请输入节点Id");
                        int NodeId = Integer.parseInt(sc.nextLine());
                        service.delete(NodeId);
                        System.out.println("已删除");
                    }

                    if (i1 == 8) {
                        System.out.println("请输入节点Id");
                        int NodeId = Integer.parseInt(sc.nextLine());
                        boolean b = service.completeTodo(NodeId);
                        if (b) {
                            System.out.println("已完成 " + "节点 = " + NodeId);
                        } else {
                            System.out.println("未完成 " + "节点 = " + NodeId);
                        }

                    }

                    if (i1 == 9) {
                        System.out.println("请输入节点Id");
                        int NodeId = Integer.parseInt(sc.nextLine());
                        service.toggleCollapsed(NodeId);
                        System.out.println("已改变折叠方式 " + "节点 = " + NodeId);
                    }

                    if (i1 == 10) {
                        List<Node> roots = service.getRoots();
                        for (Node r : roots) {
                            printTree(r, 0);
                        }
                        System.out.println("未完成代办数：" + service.countTodos());
                    }

                    if (i1 == 11) {
                        service.save(file);
                    }

                    if (i1 == 12) {
                        service.load(file);
                    }

                    if (i1 == 13) {
                        service.save(file);
                        break;
                    }
                } catch (NumberFormatException e) {
                    System.out.println("请输入数字");
                } catch (TodoRuleException e) {
                    System.out.println(e.getMessage());
                    continue;
                } catch (Exception e) {
                    System.out.println("发生错误 退出");
                    break;
                }
            }

            try {
                service.save(file);//load存盘文件
            } catch (RuntimeException e) {
                System.out.println("存盘失败" + e.getMessage());
            }
        } catch (TodoRuleException e) {
            System.out.println(e.getMessage());
        }
    }
}
