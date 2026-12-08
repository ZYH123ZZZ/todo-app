package todo.model;

import java.util.ArrayList;

public class Node {
    public static final int TITLE = 1;//标题分类编号
    public static final int TODO = 2;//代办分类编号
    public static final int NOTE = 3;//批注分类编号
    public static final int ATTACH = 4;//附属分类编号

    private int id;//id
    private int parentId;//父节点id
    private int kind;//种类
    private String name;//名字
    private boolean collapsed;//折叠状态
    private ArrayList<Node> children = new ArrayList<>();//子节点

    public int getId() {
        return id;
    }

    public int getParentId() {
        return parentId;
    }

    public int getKind() {
        return kind;
    }

    public String getName() {
        return name;
    }

    public boolean isCollapsed() {
        return collapsed;
    }

    public ArrayList<Node> getChildren() {
        return new ArrayList<>(children);
    }

    void setParentId(int parentId) {
        this.parentId = parentId;
    }

    void setCollapsed(String collapsed) {
        if (collapsed.equals("true")) {
            this.collapsed = true;
        } else if (collapsed.equals("false")) {
            this.collapsed = false;
        } else {
            throw new TodoRuleException("Collapsed Is Not /true/ Or /false/");
        }
    }

    void addChild(Node node) {
        children.add(node);
    }

    void setId(int id) {
        this.id = id;
    }

//    void setKind(int kind) {
//        this.kind = kind;
//    }


    void setName(String name) {
        this.name = name;
    }

    void removeChild(Node node) {
        children.remove(node);
    }

    boolean toggleCollapsed() {
        collapsed = !collapsed;
        return collapsed;
    }

    Node(String name, int kind) {
        this.name = name;
        this.kind = kind;
    }
}
