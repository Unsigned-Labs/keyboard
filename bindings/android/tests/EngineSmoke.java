import in.unsigned.keyboard.Engine;
import in.unsigned.keyboard.layout.KeyboardLayout;
import in.unsigned.keyboard.layout.Key;
import in.unsigned.keyboard.layout.KeyRow;
import in.unsigned.keyboard.layout.LayoutPage;
import in.unsigned.keyboard.theme.KeyboardColorScheme;
import org.json.*;
import java.nio.file.*;
import java.util.*;
import java.io.*;
import java.util.zip.*;
import java.util.function.Consumer;

/** Real compiled Kotlin -> JNI -> core -> standard pack files, without Android OS mocks. */
public final class EngineSmoke {
    private static final Engine engine = Engine.INSTANCE;
    private static int checks;
    private static void equal(Object want, Object got) {
        if (!Objects.equals(want, got)) throw new AssertionError("expected " + want + ", got " + got);
        checks++;
    }
    private static void refused(Runnable action, String message) {
        try { action.run(); } catch (IllegalArgumentException e) {
            if (!e.getMessage().contains(message)) throw new AssertionError(e);
            checks++; return;
        }
        throw new AssertionError("expected refusal: " + message);
    }
    private static byte[] editManifest(byte[] bytes, Consumer<JSONObject> edit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipInputStream input = new ZipInputStream(new ByteArrayInputStream(bytes)); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (ZipEntry entry; (entry = input.getNextEntry()) != null;) {
                byte[] data = input.readAllBytes();
                if (entry.getName().equals("pack.json")) {
                    JSONObject manifest = new JSONObject(new String(data, java.nio.charset.StandardCharsets.UTF_8));
                    edit.accept(manifest); data = manifest.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                }
                zip.putNextEntry(new ZipEntry(entry.getName())); zip.write(data); zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
    public static void main(String[] args) throws Exception {
        Path packs = Path.of(args[0]);
        JSONObject index = new JSONObject(Files.readString(packs.resolve("index.json")));
        JSONArray entries = index.getJSONArray("packs");
        engine.reset();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.getJSONObject(i);
            engine.addBundled(Files.readAllBytes(packs.resolve(entry.getString("file"))), entry.getBoolean("removable"));
        }
        engine.rebuild();
        equal(entries.length(), new JSONArray(engine.listPacks()).length());
        for (Object value : new JSONArray(engine.listPacks())) equal(true, ((JSONObject)value).getBoolean("active"));
        equal("মই", new JSONArray(engine.candidates("in.unsigned.input.as.phonetic", "moi", 1)).getJSONObject(0).getString("text"));
        equal("বাংলা", new JSONArray(engine.candidates("in.unsigned.input.bn.phonetic", "bangla", 1)).getJSONObject(0).getString("text"));
        equal("नमस्ते", new JSONArray(engine.candidates("in.unsigned.input.hi.phonetic", "namaste", 1)).getJSONObject(0).getString("text"));
        equal("HEL", new JSONArray(engine.latinCompose("in.unsigned.input.en", "HEL", 8)).getString(0));
        equal("in_dictionary", new JSONObject(engine.spell("en-US", "hello", 8)).getString("status"));
        equal("typo", new JSONObject(engine.spell("en-US", "teh", 8)).getString("status"));
        equal("neutral", new JSONObject(engine.spell("ja", "teh", 8)).getString("status"));
        equal(true, engine.acceptsLatinComposition("h", false));
        equal(false, engine.acceptsLatinComposition("'", false));
        equal(4, engine.backspaceLength("x👍🏽", true));
        equal(true, engine.autospaceAfterPunctuation("in.unsigned.input.en", "a,", "b"));
        equal(true, engine.isBlockedWord("in.unsigned.input.en", "shit", true));
        equal(false, engine.isBlockedWord("in.unsigned.input.en", "shit", false));
        for (String role : List.of("symbols", "numeric", "numeric_signed", "decimal", "decimal_signed", "tel", "email", "url", "password")) {
            String id = engine.layoutForRole(role);
            KeyboardLayout layout = KeyboardLayout.Companion.fromLayoutJson(id, new JSONObject(engine.layout(id)));
            equal(role, layout.getRole().getId());
            for (LayoutPage page : layout.getPages()) for (KeyRow row : page.getRows()) for (Key key : row.getKeys()) {
                if (key.getTarget() != null && key.getAction().name().equals("PAGE")) equal(key.getTarget(), layout.page(key.getTarget()).getId());
            }
        }
        JSONObject colors = new JSONObject(engine.theme("light")).getJSONObject("colors");
        Map<String,Integer> tokens = new HashMap<>();
        for (String key : colors.keySet()) tokens.put(key, (int) colors.getLong(key));
        KeyboardColorScheme scheme = KeyboardColorScheme.Companion.fromTokens(tokens);
        equal(0xfff2f4f7, scheme.getKeyboardBackground());
        equal(0xff2196f3, scheme.getKeyAction());
        refused(() -> engine.setDisabled("in.unsigned.layout.qwerty", true), "can't be switched off");
        refused(() -> engine.removePack("in.unsigned.layout.qwerty"), "can't be removed");
        engine.setDisabled("in.unsigned.transliteration.bn", true);
        equal(null, engine.inputMethodJson("in.unsigned.input.bn.phonetic"));
        String saved = engine.state();
        engine.setDisabled("in.unsigned.transliteration.bn", false);
        engine.setState(saved); engine.rebuild();
        equal(null, engine.inputMethodJson("in.unsigned.input.bn.phonetic"));
        engine.setDisabled("in.unsigned.transliteration.bn", false);
        equal("bundled", engine.removePack("in.unsigned.input.bn.phonetic"));
        equal(null, engine.inputMethodJson("in.unsigned.input.bn.phonetic"));
        engine.restorePack("in.unsigned.input.bn.phonetic");
        equal("বাংলা", new JSONArray(engine.candidates("in.unsigned.input.bn.phonetic", "bangla", 1)).getJSONObject(0).getString("text"));
        refused(() -> engine.removePack("in.unsigned.transliteration.as"), "required");
        if (args.length > 1) {
            Path fixtures = Path.of(args[1]);
            byte[] initial = Files.readAllBytes(fixtures.resolve("initial.zip"));
            byte[] updated = Files.readAllBytes(fixtures.resolve("updated.zip"));
            byte[] badHash = Files.readAllBytes(fixtures.resolve("bad-hash.zip"));
            byte[] missing = Files.readAllBytes(fixtures.resolve("missing-dependency.zip"));
            equal(false, new JSONObject(engine.planImport(initial)).getBoolean("needs_confirmation"));
            equal(4, new JSONArray(engine.importPacks(initial, false)).length());
            String method = null;
            for (Object value : new JSONArray(engine.listPacks())) {
                JSONObject info = (JSONObject)value;
                if (info.getString("origin").equals("imported") && info.getString("kind").equals("input_method")) method = info.getString("id");
            }
            if (method == null) throw new AssertionError("Imported style is missing");
            equal("খ", new JSONArray(engine.candidates(method, "k", 1)).getJSONObject(0).getString("text"));
            equal(true, new JSONObject(engine.planImport(updated)).getBoolean("needs_confirmation"));
            refused(() -> engine.importPacks(updated, false), "confirm replacing installed packs");
            equal("1.0.0", new JSONObject(engine.packJson(method)).getString("version"));
            engine.importPacks(updated, true);
            equal("1.0.1", new JSONObject(engine.packJson(method)).getString("version"));
            equal("খ", new JSONArray(engine.candidates(method, "zk", 1)).getJSONObject(0).getString("text"));
            String beforeRefusal = engine.listPacks();
            refused(() -> engine.planImport(badHash), "content doesn't match");
            refused(() -> engine.planImport(missing), "needs");
            equal(beforeRefusal, engine.listPacks());
        }
        String beforeBackupValidation = engine.listPacks();
        String backupState = engine.state();
        byte[] backupTheme = editManifest(Files.readAllBytes(packs.resolve("in.unsigned.theme.dark.zip")), m -> m.put("id", "org.example.theme.backup"));
        JSONArray backupInfos = new JSONArray(engine.validateRestore(new byte[][]{backupTheme}, backupState));
        equal(1, backupInfos.length());
        equal("org.example.theme.backup", backupInfos.getJSONObject(0).getString("id"));
        equal(beforeBackupValidation, engine.listPacks());
        equal(backupState, engine.state());
        refused(() -> engine.validateRestore(new byte[][]{backupTheme, backupTheme}, backupState), "duplicate imported pack id");
        byte[] missingBackupDependency = editManifest(Files.readAllBytes(packs.resolve("in.unsigned.input.en.zip")), m -> {
            m.put("id", "org.example.input.backup");
            m.getJSONArray("requires").put(new JSONObject().put("id", "org.example.missing").put("version", "^1.0.0"));
        });
        refused(() -> engine.validateRestore(new byte[][]{missingBackupDependency}, backupState), "org.example.missing");
        byte[] unknownBackupKind = editManifest(backupTheme, m -> m.put("kind", "executable"));
        refused(() -> engine.validateRestore(new byte[][]{unknownBackupKind}, backupState), "unknown variant");
        equal(beforeBackupValidation, engine.listPacks());
        equal(backupState, engine.state());
        System.out.println(checks + " JNI/Kotlin bridge and renderer assertions passed");
    }
}
