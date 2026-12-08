package todo.model;

import java.nio.file.Path;
import java.util.List;

public interface TodoService {
    int createTitle(String name);

    int addTodo(int parentId, String name);

    int addNote(int parentId, String name);

    int addAttachment(int parentId, String name);

    Node find(int id);//存在返回节点、不存在返回 null

    void rename(int nodeId, String newName);

    void delete(int nodeId);

    boolean toggleCollapsed(int nodeId);

    int countTodos();

    List<Node> getRoots();

    void save(Path file);

    void load(Path file);

    boolean completeTodo(int id);
}
