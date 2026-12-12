package android.content;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
/** A preferences-only Android context for the desktop planner test. */
public class Context {
    public final Map<String,Object> values = new LinkedHashMap<>();
    public boolean failNextCommit;
    private final SharedPreferences prefs = (SharedPreferences) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{SharedPreferences.class}, (proxy, method, args) -> {
        if (method.getName().equals("edit")) return Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{SharedPreferences.Editor.class}, (editor, op, action) -> {
            if (op.getName().startsWith("put")) {
                if (action[1] == null) values.remove(action[0]);
                else values.put((String)action[0],action[1]);
            }
            if (op.getName().equals("remove")) values.remove(action[0]);
            if (op.getName().equals("commit")) {
                boolean success = !failNextCommit;
                failNextCommit = false;
                return success;
            }
            return editor;
        });
        if (method.getName().equals("getAll")) return new LinkedHashMap<>(values);
        if (method.getName().equals("contains")) return values.containsKey(args[0]);
        if (method.getName().startsWith("get")) return values.getOrDefault(args[0],args[1]);
        throw new IllegalStateException(method.getName());
    });
    public Context getApplicationContext(){return this;}
    public android.content.res.AssetManager getAssets(){throw new UnsupportedOperationException();}
    public String getString(int id,Object... args) {return "Generated drive";}
    public SharedPreferences getSharedPreferences(String name, int mode) {return prefs;}
}
