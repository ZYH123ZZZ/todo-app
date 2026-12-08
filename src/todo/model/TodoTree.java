package todo.model;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public class TodoTree implements TodoService{
    private ArrayList<Node> roots = new ArrayList<>();//装所有“标题”的列表
    private HashMap<Integer, Node> index = new HashMap<>();//方便查id的Map
    private static int nextId = 1;//赋予每个id的物品

    int idToNext() {
        return nextId++;
    }//往下推进编号

    void hangUp(int parentId, Node node) {
        int id = idToNext();
        node.setId(id);
        node.setParentId(parentId);
        if (parentId == 0) {
            roots.add(node);
        }
        if (parentId != 0) {
            Node parent = index.get(parentId);
            parent.addChild(node);
        }
        index.put(id, node);
    }//设置id和父节点id以及 添加到父节点 并加入到速查表Map里面

    public Node find(int id) {
        return index.get(id);
    }//寻找id对应

    public Node find1(Node from,int id) {
        if (from == null) {
            return null;
        }
        if (from.getId() == id) {
            return from;
        }

        for (Node n : from.getChildren()) {
            Node r = find1(n, id);
            if (r == null) {
                continue;
            } else {
                return r;
            }
        }
        return null;
    }//寻找id对应 递归版本

    void fillTodo(Node node, ArrayList<Node> out) {
        if (node == null) {
            return;
        }
        out.add(node);
        for (Node x : node.getChildren()) {
            fillTodo(x, out);
        }
    }//填充列表

    ArrayList<Node> collectAll() {
        ArrayList<Node> all = new ArrayList<>();
        for (Node x : roots) {
            fillTodo(x, all);
        }
        return all;
    }//收集所有东西

    // 标题能挂：代办、批注、附属
// 代办能挂：子代办，附属，批注
// 子代办能挂：附属，批注
// 批注/附属能挂：没有
    void checkCanAdd(Node parent, int childKind, String name) {
        if (childKind == Node.TITLE) {
            throw new TodoRuleException("ChildKind CouldNot Be Title");
        }

        if (parent.getKind() == Node.NOTE || parent.getKind() == Node.ATTACH) {
            throw new TodoRuleException("ParentKind CouldNot Be Note And Attach");
        }

        if (parent.getKind() == Node.TITLE) {
            return;
        }

        if (parent.getKind() == Node.TODO) {
            if (index.get(parent.getParentId()).getKind() == Node.TITLE) {
                return;
            }
            if (index.get(parent.getParentId()).getKind() == Node.TODO) {
                if (childKind == Node.TODO) {
                    throw new TodoRuleException("ChildTodo CouldNot Add ChildTodo");
                }
            }
        }
    }//检查添加是否合规

    void checkNameLegal(String name) {
        String t = name.trim();
        if (t.isEmpty()) {
            throw new TodoRuleException("Name CouldNot Be Empty");
        } else if (t.length() > 50) {
            throw new TodoRuleException("Name Length Beyond");
        } else if (t.contains("|") || t.contains("\n")) {
            throw new TodoRuleException("Name CouldNot Contain Illegal Byte");
        }
    }//检查名字是否合规

    private int addNode(int parentId, int kind, String name) {
        Node n1 = find(parentId);
        if (n1 == null) {
            throw new TodoRuleException("parent Not Found");
        }
        if (name == null) {
            throw new TodoRuleException("Name CouldNot Be Null");
        }
        String t = name.trim();
        checkNameLegal(t);
        checkCanAdd(n1,kind,t);
        Node n2 = new Node(t, kind);
        hangUp(parentId, n2);
        return n2.getId();
    }//添加Node并加到hangUp（加id并挂到父节点里以及加入速查）

    public int addTodo(int parentId, String name) {
        return addNode(parentId, Node.TODO, name);
    }
    public int addNote(int parentId, String name) {
        return addNode(parentId, Node.NOTE, name);
    }
    public int addAttachment(int parentId, String name) {
        return addNode(parentId, Node.ATTACH, name);
    }

    public int createTitle(String name) {
        if (name == null) {
            throw new TodoRuleException("Name CouldNot Be Null");
        }
        String t = name.trim();
        checkNameLegal(t);
        Node nn1 = new Node(t, Node.TITLE);
        hangUp(nn1.getParentId(), nn1);
        addTodo(nn1.getId(), "基础代办");
        return nn1.getId();
    }

    public void rename(int nodeId, String newName) {
        if (find(nodeId) == null) {
            throw new TodoRuleException("Node Not Found");
        }

        if (newName == null) {
            throw new TodoRuleException("Name CouldNot Be Null");
        }

        String t = newName.trim();
        checkNameLegal(t);

        Node n = index.get(nodeId);
        n.setName(t);
    }//改名的

    public void delete(int nodeId) {
        Node n1 = index.get(nodeId);
        if (n1 == null) {
            throw new TodoRuleException("Node Not Found");
        }

        if (n1.getKind() == Node.TITLE) {
            roots.remove(n1);
            ArrayList<Node> arr = new ArrayList<>();
            fillTodo(n1, arr);
            for (Node x : arr) {
                n1.removeChild(x);
                index.remove(x.getId());
            }
            return;
        }

        Node n1Parent = index.get(n1.getParentId());

        ArrayList<Node> n1r = new ArrayList<>();
        fillTodo(n1, n1r);
            for (Node x : n1r) {
                n1Parent.removeChild(x);
                index.remove(x.getId());
            }
    }//自定义删除

    public boolean toggleCollapsed(int noteId) {
        Node n1 = index.get(noteId);
        if (n1 == null) {
            throw new TodoRuleException("Node Not Found");
        }

        if (n1.getKind() != Node.NOTE) {
            throw new TodoRuleException("Node Not Note");
        }

        return n1.toggleCollapsed();
    }//Note折叠

    private boolean hasTodoInside(Node node) {
        ArrayList<Node> arr = new ArrayList<>();
        fillTodo(node, arr);
        arr.remove(node);
        for (Node x : arr) {
            if (x.getKind() == Node.TODO) {
                return true;
            }
        }
        return false;
    }//检查是否有TODO

    public boolean completeTodo(int id) {

        Node n1 = find(id);
        if (n1 == null) {
            throw new TodoRuleException("Todo Not Exist");
        }
        Node n1Parent = find(n1.getParentId());


        if (n1.getKind() != Node.TODO) {
            throw new TodoRuleException("NodeKind Is Not Todo");
        }

        if (hasTodoInside(n1)) {
            return false;
        }

        delete(id);

        if (n1Parent.getKind() == Node.TITLE) {
            ArrayList<Node> arr = n1Parent.getChildren();
            ArrayList<Integer> arrKinds = new ArrayList<>();
            for (Node x : arr) {
                arrKinds.add(x.getKind());
            }
            if (!arrKinds.contains(Node.TODO)) {
                delete(n1Parent.getId());
            }
        }

        return true;
    }//完成代办的逻辑

    public int countTodos() {
        int count = 0;
        ArrayList<Node> arr = collectAll();
        for (Node n : arr) {
            if (n.getKind() == Node.TODO) {
                count++;
            }
        }
        return count;
    }//数出来整个树里面有几个Todo

    public List<Node> getRoots() {
        List<Node> list = new ArrayList<>(roots);
        return list;
    }//得到所有Title

    String kindName(int kind) {
        if (kind == Node.TITLE) {
            return "TITLE";
        } else if (kind == Node.TODO) {
            return "TODO";
        } else if (kind == Node.NOTE) {
            return "NOTE";
        } else if (kind == Node.ATTACH) {
            return "ATTACH";
        } else {
            throw new TodoRuleException("Node Kind Not Found");
        }
    }//识别kind种类并给予String

    int kindInt(String kind) {
        if (kind.equals("TITLE")) {
            return Node.TITLE;
        } else if (kind.equals("TODO")) {
            return Node.TODO;
        } else if (kind.equals("NOTE")) {
            return Node.NOTE;
        } else if (kind.equals("ATTACH")) {
            return Node.ATTACH;
        } else {
            throw new TodoRuleException("Node Kind Not Found");
        }
    }//识别String类型Kind转换为int

    public void save(Path file) {
        try (BufferedWriter bw =Files.newBufferedWriter(file,StandardCharsets.UTF_8)){
            ArrayList<Node> arrN = collectAll();
            for (Node n : arrN) {
                String line = n.getId() + "|" + n.getParentId() + "|" + kindName(n.getKind()) + "|" + n.isCollapsed() + "|" + n.getName();
                bw.write(line);
                bw.write("\n");
            }

        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }//存

    public void load(Path file) {
        ArrayList<Node> roots = new ArrayList<>();
        HashMap<Integer, Node> index = new HashMap<>();
        try (BufferedReader br = Files.newBufferedReader(file,StandardCharsets.UTF_8)) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.split("\\|").length != 5) {
                    throw new TodoRuleException("Line Form Error");
                }
                String[] st1 = line.split("\\|");
                Node n = new Node(st1[4], kindInt(st1[2]));
                n.setCollapsed(st1[3]);
                n.setId(Integer.parseInt(st1[0]));
                n.setParentId(Integer.parseInt(st1[1]));
                index.put(n.getId(), n);
            }

        } catch (IOException e) {
            throw new TodoRuleException(e.getMessage());
        }
        for (Node n : index.values()) {
            if (n.getParentId() == 0) {
                roots.add(n);
                continue;
            }
            Node nPrt = index.get(n.getParentId());
            if (nPrt == null) {
                throw new TodoRuleException("Illegal ParentId");
            }
            nPrt.addChild(n);
        }
        this.roots = roots;
        this.index = index;

        int length1 = index.size();
        if (length1 != 0) {
            int[] indexId = new int[length1];
            int i1 = 0;
            for (int x : index.keySet()) {
                indexId[i1] = x;
                i1++;
            }
            int max = indexId[0];
            for (int i = 0; i < length1; i++) {
                if (max < indexId[i]) {
                    max = indexId[i];
                }
            }
            nextId = max + 1;
        }
    }//读

    public static void main(String[] args) {
    }
}
