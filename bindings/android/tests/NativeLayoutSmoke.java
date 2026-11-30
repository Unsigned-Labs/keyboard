import in.unsigned.keyboard.Engine;
import in.unsigned.keyboard.layout.KeyboardLayout;
import org.json.*;
import java.nio.file.*;
import java.util.*;

/** Exact native sequences through compiled Kotlin/JNI, not Android or core mocks. */
public final class NativeLayoutSmoke {
    static final Engine engine = Engine.INSTANCE;
    static final String BASE = "`1234567890-=qwertyuiop[]\\asdfghjkl;'zxcvbnm,./";
    static final String SHIFT = "~!@#$%^&*()_+QWERTYUIOP{}|ASDFGHJKL:\"ZXCVBNM<>?";
    static final String[] ROWS = {"1234567890-=", "qwertyuiop[]\\", "asdfghjkl;'", "zxcvbnm,./"};
    static void equal(Object want, Object actual, String name) {
        if (!Objects.equals(want, actual)) throw new AssertionError(name + ": expected " + want + ", got " + actual);
    }
    static String positional(JSONObject layout, String input) {
        boolean alt = input.startsWith("ALT:");
        char ch = input.charAt(alt ? 4 : 0);
        boolean shifted = !alt && SHIFT.indexOf(ch) >= 0;
        if (shifted) ch = BASE.charAt(SHIFT.indexOf(ch));
        JSONObject page = null;
        for (Object value : layout.getJSONArray("pages")) {
            JSONObject p = (JSONObject)value;
            if (p.getString("id").equals(alt ? "altgr" : "base")) page = p;
        }
        if (page == null) throw new AssertionError("page is missing");
        JSONArray rows = page.getJSONArray("rows");
        for (int r = 0; r < ROWS.length; r++) {
            int c = ROWS[r].indexOf(ch);
            if (c < 0) continue;
            JSONObject key = rows.getJSONObject(r).getJSONArray("keys").getJSONObject(c);
            return shifted ? (key.isNull("shift") ? key.getString("output").toUpperCase(Locale.ROOT) : key.getJSONObject("shift").getString("output")) : key.getString("output");
        }
        JSONArray keys = rows.getJSONObject(4).getJSONArray("keys");
        return keys.getJSONObject(keys.length() - (ch == '`' ? 4 : 3)).getString("output");
    }
    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]), casesFile = Path.of(args[1]), bundles = Path.of(args[2]);
        engine.reset();
        for (Object value : new JSONObject(Files.readString(bundles.resolve("index.json"))).getJSONArray("packs")) {
            JSONObject p = (JSONObject)value;
            engine.addBundled(Files.readAllBytes(bundles.resolve(p.getString("file"))), p.getBoolean("removable"));
        }
        engine.rebuild();
        JSONArray cases = new JSONObject(Files.readString(casesFile)).getJSONArray("cases");
        int checked = 0;
        for (String style : List.of("jatiyo", "unijoy")) {
            String id = "in.unsigned.layout.bn." + style;
            equal(null, engine.layout(id), "not bundled " + style);
            byte[] pair = Files.readAllBytes(fixtures.resolve("qa-bangla-" + style + ".zip"));
            equal(false, new JSONObject(engine.planImport(pair)).getBoolean("needs_confirmation"), "new import");
            equal(2, new JSONArray(engine.importPacks(pair, false)).length(), "both pair packs imported");
            JSONObject layout = new JSONObject(engine.layout(id));
            equal(true, KeyboardLayout.Companion.fromLayoutJson(id, layout).getHasTransforms(), "Kotlin renderer retains transform flag");
            equal("্\\m{dead}", layout.getJSONArray("pages").getJSONObject(0).getJSONArray("rows").getJSONObject(2).getJSONArray("keys").getJSONObject(4).getString("output"), "pending key output");
            for (Object value : cases) {
                JSONObject test = (JSONObject)value;
                if (!test.getJSONArray("layouts").toList().contains(style)) continue;
                String text = "", context = "";
                for (Object op : test.getJSONArray("steps")) {
                    JSONObject step = (JSONObject)op;
                    if (step.optBoolean("reset")) { context = ""; continue; }
                    if (step.has("before")) { text = step.getString("before"); continue; }
                    String input = step.has("key") ? positional(layout, step.getString("key")) : "";
                    JSONObject edit = new JSONObject(engine.directEdit(id, text, context, input, step.optBoolean("delete")));
                    int remove = edit.getInt("delete_utf16");
                    if (remove < 0 || remove > text.length()) throw new AssertionError("invalid suffix edit");
                    text = text.substring(0, text.length() - remove) + edit.getString("text");
                    context = edit.getString("context");
                }
                equal(test.getString("expected"), text, style + ": " + test.getString("name"));
                checked++;
            }
        }
        equal(87, checked, "exact native sequence count");
        System.out.println("JNI native layouts: " + checked + " exact sequences; two real pair imports, default absence and Kotlin transform projection passed");
    }
}
