package org.nornsmobile.app;

import org.luaj.vm2.Globals;
import org.luaj.vm2.LuaError;
import org.luaj.vm2.LuaString;
import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;
import org.luaj.vm2.Varargs;
import org.luaj.vm2.lib.VarArgFunction;
import org.luaj.vm2.lib.jse.JsePlatform;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Roda um script norns sobre o boot.lua de producao inteiro, sem Android. O ambiente Lua e montado como em
 * LuaHost.boot (standardGlobals, NornsStringFormat, _host e screen com os nomes lidos do proprio LuaHost.java); so as
 * funcoes do host sao trocadas por respostas plausiveis: arquivos vao para uma pasta dust de verdade (pelo Dust do
 * app), o tempo e virtual e o servidor nativo responde na hora. A execucao simula o uso: carrega, deixa o relogio
 * andar, gira encoders, aperta teclas, mexe em todos os parametros, manda MIDI, liga um grid e um arc e encerra,
 * anotando todo erro que o app mostraria no log.
 *
 * Usado pelo ScriptSmokeTest (scripts fixados que a CI baixa) e, pela linha de comando, para varrer scripts da
 * comunidade antes de gastar um APK: java ... org.nornsmobile.app.ScriptRunner &lt;raiz dust&gt; &lt;code/pasta/x.lua&gt;...
 */
public final class ScriptRunner {

    public static final class Report {
        /** "fase: mensagem" (repeticoes contadas), na ordem em que apareceram. */
        public final Map<String, Integer> errors = new LinkedHashMap<String, Integer>();
        /** Linhas de log que nao sao erro mas indicam API ausente ou recurso ignorado. */
        public final Map<String, Integer> warnings = new LinkedHashMap<String, Integer>();
        public boolean loaded;
        public int frames;

        public boolean clean() {
            return loaded && errors.isEmpty();
        }

        @Override public String toString() {
            StringBuilder out = new StringBuilder("loaded=" + loaded + " frames=" + frames + " errors=" + errors.size());
            for (Map.Entry<String, Integer> e : errors.entrySet()) {
                out.append("\n  E ").append(e.getKey()).append(e.getValue() > 1 ? "  (x" + e.getValue() + ")" : "");
            }
            for (Map.Entry<String, Integer> e : warnings.entrySet()) {
                out.append("\n  W ").append(e.getKey()).append(e.getValue() > 1 ? "  (x" + e.getValue() + ")" : "");
            }
            return out.toString();
        }
    }

    private static final Pattern WARNING = Pattern.compile(
            "(?i)n[aã]o (est[aá] dispon[ií]vel|[eé] suportad|suportad|implementad|disponivel)|not (available|supported|implemented)"
                    + "|ignorad|indispon[ií]vel");

    private final File dustRoot;
    private final Dust dust;
    private Globals g;
    private Report report;
    private String phase = "boot";
    private double now = 1.0;
    private double wake = -1;
    private final ArrayDeque<LuaTable> replies = new ArrayDeque<LuaTable>();
    private boolean nativeServer;
    public final TreeSet<String> unhandledHostCalls = new TreeSet<String>();

    /** `dustRoot` e a pasta dust (com code/, data/, audio/ dentro). */
    public ScriptRunner(File dustRoot) {
        this.dustRoot = dustRoot;
        this.dust = new Dust(dustRoot.getParentFile());
        if (!dust.root.equals(dustRoot)) {
            throw new IllegalArgumentException("a pasta precisa se chamar dust: " + dustRoot);
        }
    }

    // ------------------------------------------------------------------ host

    private static String[] names(String luaHost, String array) {
        Matcher block = Pattern.compile(array + " = \\{(.*?)\\};", Pattern.DOTALL).matcher(luaHost);
        if (!block.find()) throw new IllegalStateException(array + " nao encontrado no LuaHost.java");
        Matcher m = Pattern.compile("\"([A-Za-z0-9_]+)\"").matcher(block.group(1));
        List<String> out = new ArrayList<String>();
        while (m.find()) out.add(m.group(1));
        return out.toArray(new String[0]);
    }

    private static LuaValue text(String s) {
        return s == null ? LuaValue.NIL : LuaValue.valueOf(s);
    }

    private static LuaTable reply(String address, String command, Integer syncId) {
        LuaTable t = new LuaTable();
        t.set("address", LuaValue.valueOf(address));
        if (command != null) t.set("command", LuaValue.valueOf(command));
        if (syncId != null) t.set("sync_id", LuaValue.valueOf(syncId.intValue()));
        return t;
    }

    private Varargs wavInfo(String path) {
        File source = dust.resolve(path);
        if (source != null && source.isFile()) {
            try {
                WavReader.Info info = WavReader.inspect(source);
                return LuaValue.varargsOf(new LuaValue[]{LuaValue.valueOf(info.channels),
                        LuaValue.valueOf((double) info.samples), LuaValue.valueOf(info.sampleRate)});
            } catch (IOException ignored) {
                // arquivo invalido: mesmo retorno do app
            }
        }
        return LuaValue.varargsOf(new LuaValue[]{LuaValue.ZERO, LuaValue.ZERO, LuaValue.ZERO});
    }

    private Varargs hostCall(String name, Varargs a) throws IOException {
        if ("log".equals(name)) {
            String line = a.optjstring(1, "");
            if (a.toboolean(2)) count(report.errors, phase + ": " + line);
            else if (WARNING.matcher(line).find() || line.startsWith("PROBE")) count(report.warnings, phase + ": " + line);
            return LuaValue.NONE;
        }
        if ("now".equals(name)) return LuaValue.valueOf(now);
        if ("wake_at".equals(name)) {
            double t = a.checkdouble(1);
            wake = t < 0 ? -1 : t;
            return LuaValue.NONE;
        }
        if ("read_asset".equals(name)) {
            try {
                return text(EngineLayerSupport.read("app/src/main/assets/" + a.checkjstring(1)));
            } catch (IOException | AssertionError missing) {
                return LuaValue.NIL;
            }
        }
        if ("read_file".equals(name)) {
            File f = dust.resolve(a.checkjstring(1));
            return f != null && f.isFile() ? text(Dust.readText(f, 16 * 1024 * 1024)) : LuaValue.NIL;
        }
        if ("write_file".equals(name)) {
            File f = dust.resolve(a.checkjstring(1));
            if (f == null) return LuaValue.FALSE;
            if (f.getParentFile() != null) f.getParentFile().mkdirs();
            LuaString body = a.checkstring(2);
            try (FileOutputStream out = new FileOutputStream(f, a.toboolean(3))) {
                out.write(body.m_bytes, body.m_offset, body.m_length);
            } catch (IOException e) {
                return LuaValue.FALSE;
            }
            return LuaValue.TRUE;
        }
        if ("file_exists".equals(name)) {
            File f = dust.resolve(a.checkjstring(1));
            return LuaValue.valueOf(f != null && f.exists());
        }
        if ("mkdir".equals(name)) {
            File f = dust.resolve(a.checkjstring(1));
            return LuaValue.valueOf(f != null && (f.isDirectory() || f.mkdirs()));
        }
        if ("list_dir".equals(name)) {
            File f = dust.resolve(a.checkjstring(1));
            if (f == null || !f.isDirectory()) return LuaValue.NIL;
            String[] entries = f.list();
            LuaTable t = new LuaTable();
            if (entries != null) {
                java.util.Arrays.sort(entries);
                for (int i = 0; i < entries.length; i++) t.set(i + 1, LuaValue.valueOf(entries[i]));
            }
            return t;
        }
        if ("remove".equals(name)) {
            File f = dust.resolve(a.checkjstring(1));
            return LuaValue.valueOf(f != null && f.exists() && f.delete());
        }
        if ("rename".equals(name)) {
            File from = dust.resolve(a.checkjstring(1));
            File to = dust.resolve(a.checkjstring(2));
            return LuaValue.valueOf(from != null && to != null && from.exists() && from.renameTo(to));
        }
        if ("copy".equals(name)) {
            File from = dust.resolve(a.checkjstring(1));
            File to = dust.resolve(a.checkjstring(2));
            return LuaValue.valueOf(from != null && to != null && dust.copy(from, to, a.toboolean(3)));
        }
        if ("remove_all".equals(name)) {
            File f = dust.resolve(a.checkjstring(1));
            return LuaValue.valueOf(f != null && dust.removeAll(f));
        }
        if ("resolve_sample_path".equals(name)) {
            File f = dust.resolve(a.checkjstring(1));
            return f != null && f.isFile() && f.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".wav")
                    ? text(f.getCanonicalPath()) : LuaValue.NIL;
        }
        if ("audio_file_info".equals(name)) return wavInfo(a.checkjstring(1));
        if ("sc_available".equals(name)) return LuaValue.valueOf(nativeServer);
        if ("sc_send".equals(name)) {
            if (!nativeServer) return LuaValue.FALSE;
            String path = a.checkjstring(1);
            if ("/sync".equals(path)) {
                LuaValue id = a.arg(2).get(1);
                if (id.istable()) id = id.get("__norns_sc_int");
                replies.add(reply("/synced", null, id.toint()));
            } else if (path.startsWith("/d_") || path.startsWith("/b_")) {
                replies.add(reply("/done", path, null));
            }
            return LuaValue.TRUE;
        }
        if ("sc_poll_reply".equals(name)) {
            LuaTable next = replies.poll();
            return next == null ? LuaValue.NIL : next;
        }
        if ("sc_load_synthdef".equals(name) || "sc_plugin_exists".equals(name)) return LuaValue.valueOf(nativeServer);
        if ("sc_softcut_diagnostics".equals(name) || "sc_softcut_phase_sample".equals(name)
                || "sc_softcut_recorder_sample".equals(name)) return LuaValue.NIL;
        if ("tape_state".equals(name)) {
            // fita parada e vazia: a mesma tabela que o app monta em tapeStateValue
            LuaTable tape = new LuaTable();
            for (String field : new String[]{"play_state", "play_pos_s", "play_len_s", "rec_state", "rec_pos_s"}) {
                tape.set(field, LuaValue.ZERO);
            }
            tape.set("loop_enabled", LuaValue.TRUE);
            return tape;
        }
        if ("midi_devices".equals(name) || "usb_serial_devices".equals(name) || "monome_devices".equals(name)) {
            return new LuaTable();
        }
        if ("app_info".equals(name)) {
            LuaTable info = new LuaTable();
            info.set("package", LuaValue.valueOf("org.nornsmobile.app"));
            info.set("version_name", LuaValue.valueOf("teste"));
            info.set("version_code", LuaValue.valueOf(1));
            return info;
        }
        if ("poll_value".equals(name) || "softcut_position".equals(name)) return LuaValue.ZERO;
        if ("disk_free_bytes".equals(name)) return LuaValue.valueOf(4e9);
        if (name.startsWith("softcut") || name.startsWith("audio_") || name.startsWith("tape_")
                || name.startsWith("osc_") || name.startsWith("midi_") || name.startsWith("usb_serial_")
                || name.startsWith("monome_") || name.startsWith("sc_softcut")
                || "engine_cmd".equals(name) || "engine_load".equals(name) || "params_changed".equals(name)) {
            return LuaValue.TRUE;
        }
        unhandledHostCalls.add(name);
        return LuaValue.NIL;
    }

    private void installHost(String luaHost) {
        LuaTable host = new LuaTable();
        host.set("dust", LuaValue.valueOf(dustRoot.getAbsolutePath() + "/"));
        for (final String hostName : names(luaHost, "HOST_NAMES")) {
            // LibFunction tem um campo "name" proprio: a variavel do laco precisa de outro nome.
            host.set(hostName, new VarArgFunction() {
                @Override public Varargs invoke(Varargs args) {
                    try {
                        return hostCall(hostName, args);
                    } catch (LuaError e) {
                        throw e;
                    } catch (Throwable t) {
                        throw new LuaError("host " + hostName + ": " + t);
                    }
                }
            });
        }
        g.set("_host", host);

        LuaTable screen = new LuaTable();
        for (final String screenName : names(luaHost, "SCREEN_NAMES")) {
            screen.set(screenName, new VarArgFunction() {
                @Override public Varargs invoke(Varargs args) {
                    if ("update".equals(screenName)) report.frames++;
                    if ("text_extents".equals(screenName)) return LuaValue.valueOf(5 * args.checkjstring(1).length());
                    if ("current_point".equals(screenName)) return LuaValue.varargsOf(LuaValue.ZERO, LuaValue.ZERO);
                    if ("peek".equals(screenName)) {
                        int w = Math.max(0, Math.min(128, args.checkint(3)));
                        int h = Math.max(0, Math.min(64, args.checkint(4)));
                        return LuaString.valueOf(new byte[w * h]);
                    }
                    if ("create_image".equals(screenName) || "load_png".equals(screenName)) return LuaValue.userdataOf(new Object());
                    return LuaValue.NONE;
                }
            });
        }
        g.set("screen", screen);
    }

    // ------------------------------------------------------------------ execucao

    private static void count(Map<String, Integer> map, String key) {
        String k = key.length() > 400 ? key.substring(0, 400) : key;
        Integer n = map.get(k);
        map.put(k, n == null ? 1 : n + 1);
    }

    private void lua(String chunk) {
        try {
            g.load(chunk, "=runner-" + phase).call();
        } catch (LuaError e) {
            count(report.errors, phase + ": " + e.getMessage());
        } catch (StackOverflowError e) {
            count(report.errors, phase + ": StackOverflowError");
        }
    }

    /** Anda o relogio virtual, chamando _norns.tick como o agendador do app faz. */
    private void advance(double seconds) {
        double end = now + seconds;
        for (int i = 0; i < 4000 && wake >= 0 && wake <= end; i++) {
            now = Math.max(now, wake);
            wake = -1;
            lua("_norns.tick()");
            if (wake >= 0 && wake <= now) now += 0.001;
        }
        now = end;
    }

    private void redraw() {
        lua("if type(redraw) == 'function' then clock.run(redraw) end");
        advance(0.05);
    }

    public Report run(File script) throws IOException {
        report = new Report();
        phase = "boot";
        now = 1.0;
        wake = -1;
        replies.clear();
        String source = EngineLayerSupport.read(script.getAbsolutePath());
        nativeServer = Pattern.compile("engine\\.name\\s*=\\s*[\"'](Stratum|32Harmony|SimpleDelayKolor"
                + LayerEngines.regexAlternatives() + ")[\"']").matcher(source).find();
        String luaHost = EngineLayerSupport.read("app/src/main/java/org/nornsmobile/app/LuaHost.java");

        g = System.getProperty("trace") == null ? JsePlatform.standardGlobals() : JsePlatform.debugGlobals();
        NornsStringFormat.install(g);
        installHost(luaHost);
        g.load(EngineLayerSupport.read("app/src/main/assets/lua/boot.lua"), "boot.lua").call();

        if (System.getProperty("trace") != null) {
            g.load("local s=clock.sleep clock.sleep=function(...) if coroutine.running()==nil or select(2,coroutine.running()) then print('PROBE '..debug.traceback()) end return s(...) end").call();
        }
        phase = "carregar";
        try {
            report.loaded = g.get("_norns").get("load_script")
                    .call(LuaValue.valueOf(script.getAbsolutePath())).toboolean();
        } catch (LuaError e) {
            count(report.errors, phase + ": " + e.getMessage());
        }
        if (!report.loaded) return report;
        advance(4);
        redraw();

        phase = "encoders";
        for (int n = 1; n <= 3; n++) {
            for (int d : new int[]{1, 1, 1, -1, 5, -5}) {
                lua("_norns.enc(" + n + ", " + d + ")");
                advance(0.05);
            }
            redraw();
        }
        phase = "teclas";
        for (int round = 0; round < 3; round++) {
            for (int n : new int[]{2, 3}) {
                lua("_norns.key(" + n + ", 1)");
                advance(0.1);
                lua("_norns.key(" + n + ", 0)");
                advance(0.1);
                redraw();
                for (int e = 1; e <= 3; e++) lua("_norns.enc(" + e + ", " + (round == 1 ? -2 : 2) + ")");
                redraw();
            }
        }
        phase = "K1+teclas";
        lua("_norns.key(1, 1)");
        advance(0.6);
        for (int e = 1; e <= 3; e++) lua("_norns.enc(" + e + ", 1)");
        for (int n : new int[]{2, 3}) {
            lua("_norns.key(" + n + ", 1)");
            lua("_norns.key(" + n + ", 0)");
        }
        redraw();
        lua("_norns.key(1, 0)");
        advance(2);
        redraw();

        phase = "parametros";
        lua("for i = 1, params.count do\n"
                + "  local p = params.params[i]\n"
                + "  local kind = p and p.t\n"
                + "  local ok, err = pcall(function() params:delta(i, 1) params:delta(i, -1) params:delta(i, 3) end)\n"
                + "  if not ok then _host.log('parametro ' .. tostring(p and p.id) .. ': ' .. tostring(err), true) end\n"
                + "end");
        advance(1);
        lua("params:bang()");
        advance(1);
        redraw();

        phase = "midi";
        lua("local messages = {{0x90, 60, 100}, {0x90, 64, 80}, {0xB0, 1, 64}, {0xE0, 0, 80}, {0xD0, 50},\n"
                + "  {0x80, 60, 0}, {0x90, 64, 0}, {0xC0, 5}, {0xFA}, {0xF8}, {0xF8}, {0xFC}}\n"
                + "for port = 1, 16 do\n"
                + "  local v = midi.vports and midi.vports[port]\n"
                + "  if v and type(v.event) == 'function' then\n"
                + "    for _, m in ipairs(messages) do\n"
                + "      local ok, err = pcall(v.event, m)\n"
                + "      if not ok then _host.log('midi porta ' .. port .. ': ' .. tostring(err), true) end\n"
                + "    end\n"
                + "  end\n"
                + "end");
        advance(1);
        redraw();

        phase = "grid";
        lua("if _norns.grid_device_add then _norns.grid_device_add(1, 'm0000001', 'monome 128', 16, 8) end\n"
                + "if _norns.arc_device_add then _norns.arc_device_add(2, 'm0000002', 'monome arc', 4) end");
        advance(1);
        int[][] keys = {{1, 1}, {2, 8}, {16, 1}, {8, 4}, {16, 8}, {1, 8}, {5, 5}, {3, 2}};
        for (int[] k : keys) {
            lua("_norns.grid_key(1, " + k[0] + ", " + k[1] + ", 1)");
            advance(0.05);
            lua("_norns.grid_key(1, " + k[0] + ", " + k[1] + ", 0)");
            advance(0.05);
        }
        for (int ring = 1; ring <= 4; ring++) {
            lua("_norns.arc_delta(2, " + ring + ", 3) _norns.arc_key(2, " + ring + ", 1) _norns.arc_key(2, " + ring + ", 0)");
        }
        advance(1);
        for (int e = 1; e <= 3; e++) lua("_norns.enc(" + e + ", -1)");
        redraw();

        phase = "encerrar";
        lua("_norns.cleanup()");
        advance(1);
        return report;
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("uso: ScriptRunner <pasta dust> <script.lua>...");
            System.exit(2);
        }
        ScriptRunner runner = new ScriptRunner(new File(args[0]).getCanonicalFile());
        for (int i = 1; i < args.length; i++) {
            File script = new File(args[i]).getCanonicalFile();
            Report report = runner.run(script);
            System.out.println("RESULT " + script.getName() + " " + report);
        }
        if (!runner.unhandledHostCalls.isEmpty()) System.out.println("UNHANDLED " + runner.unhandledHostCalls);
        System.exit(0);
    }
}
