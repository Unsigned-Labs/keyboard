import in.unsigned.keyboard.Engine;
import java.nio.file.*;
import org.json.*;

/** Real Kotlin external methods into the host JNI library, with hand-plotted independent strokes. */
public class GestureSmoke {
    private static final Engine engine = Engine.INSTANCE;
    public static void main(String[] args) throws Exception {
        engine.reset();
        Path dir=Path.of(args[0]);
        JSONArray packs=new JSONObject(Files.readString(dir.resolve("index.json"))).getJSONArray("packs");
        for(int i=0;i<packs.length();i++){
            JSONObject p=packs.getJSONObject(i);
            engine.addBundled(Files.readAllBytes(dir.resolve(p.getString("file"))),p.getBoolean("removable"));
        }
        engine.rebuild();
        JSONArray keys=new JSONArray();
        String[] rows={"qwertyuiop","asdfghjkl","zxcvbnm"};int[] offsets={0,10,30};
        for(int r=0;r<rows.length;r++)for(int i=0;i<rows[r].length();i++)keys.put(new JSONObject().put("text",rows[r].substring(i,i+1)).put("x",i*40+offsets[r]).put("y",r*50).put("width",40).put("height",50));
        String[] methods={"en","as.phonetic","bn.phonetic","hi.phonetic"};
        String[] expected={"hello","মই","বাংলা","नमस्ते"};
        int[][][] strokes={{{230,75},{100,25},{350,75},{340,25}},{{290,125},{340,25},{300,25}},{{210,125},{30,75},{250,125},{190,75},{350,75},{30,75}},{{250,125},{30,75},{290,125},{30,75},{70,75},{180,25},{100,25}}};
        for(int n=0;n<methods.length;n++){
            JSONArray points=new JSONArray();for(int i=0;i<strokes[n].length;i++)points.put(new JSONObject().put("x",strokes[n][i][0]).put("y",strokes[n][i][1]).put("time_ms",i*80));
            String request=new JSONObject().put("keys",keys).put("points",points).put("limit",5).put("sensitivity",1).put("case","lower").toString();
            JSONObject result=new JSONObject(engine.gesture("in.unsigned.input."+methods[n],request));
            String actual=result.getJSONArray("candidates").getJSONObject(0).getString("text");
            if(!expected[n].equals(actual))throw new AssertionError(methods[n]+": "+actual);
            System.out.println("gesture JNI "+methods[n]+" -> "+actual);
        }
        try {engine.gesture("in.unsigned.input.en","{bad");throw new AssertionError("Malformed JSON accepted");}
        catch(IllegalArgumentException expectedError) {System.out.println("gesture JNI malformed request refused");}
    }
}
