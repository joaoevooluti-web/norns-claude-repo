package org.nornsmobile.app;

import org.junit.Test;
import org.luaj.vm2.Globals;
import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;
import static org.nornsmobile.app.EngineLayerSupport.*;

/**
 * A camada de engines em Lua (lib/nornsmobile_engines): o port da MollyThePoly roda sobre um backend que grava as
 * mensagens OSC e é comparado, passo a passo, com o traço que o sclang gerou no Engine Lab para o mesmo cenário
 * (tools/engine-lab/scenarios + app/src/test/resources/engine-golden). Os SynthDefs empacotados são lidos de
 * verdade: todo controle que o Lua manda tem de existir neles.
 */
public class EngineLayerTest {
    private static String sha256(String text) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(text.replace("\r\n", "\n").getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    private static LuaValue defsTable(String synthdefPath) throws Exception {
        Map<String, Set<String>> defs = ScSynthDefReader.read(readBytes(synthdefPath));
        LuaTable table = new LuaTable();
        for (Map.Entry<String, Set<String>> def : defs.entrySet()) {
            LuaTable params = new LuaTable();
            for (String name : def.getValue()) params.set(name, LuaValue.TRUE);
            table.set(def.getKey(), params);
        }
        return table;
    }

    private static String scenarioPath(String engine) { return "tools/engine-lab/scenarios/Engine_" + engine + ".scn"; }

    private static String goldenPath(String engine) { return "app/src/test/resources/engine-golden/" + engine + ".golden.json"; }

    /** Nomes registrados na camada (lidos do módulo Lua de produção, não de uma lista do teste). */
    private static String[] engineNames() throws Exception {
        LuaTable names = runtime().load("return engines.names()", "engine-names.lua").call().checktable();
        String[] out = new String[names.length()];
        for (int i = 0; i < out.length; i++) out[i] = names.get(i + 1).tojstring();
        return out;
    }

    private static String specField(Globals g, String engine, String field) {
        g.set("engine_name", engine);
        return g.load("return engines.find(engine_name)." + field, "spec-field.lua").call().tojstring();
    }

    /** Engines sem traço dourado (o original não se deixa comparar passo a passo): testadas por comportamento. */
    private static boolean hasGolden(String engine) throws Exception {
        return !"true".equals(specField(runtime(), engine, "no_golden"));
    }

    private static String defsPath(Globals g, String engine) {
        return "app/src/main/assets/scsynth/synthdefs/" + specField(g, engine, "synthdef");
    }

    // ------------------------------------------------------------------------------------ registro × Java

    @Test public void theLayerRegistersAtLeastMollyThePoly() throws Exception {
        assertTrue(java.util.Arrays.asList(engineNames()).contains("MollyThePoly"));
    }

    @Test public void luaHostKnowsExactlyTheEnginesTheLuaRegistryImplements() throws Exception {
        java.util.List<String> luaNames = new java.util.ArrayList<String>(java.util.Arrays.asList(engineNames()));
        java.util.List<String> hostNames = new java.util.ArrayList<String>(LayerEngines.NAMES);
        java.util.Collections.sort(luaNames);
        java.util.Collections.sort(hostNames);
        assertEquals("LayerEngines.NAMES (Java) e M.MODULES (nornsmobile_engines.lua) têm de listar as mesmas engines",
                luaNames, hostNames);
    }

    @Test public void registeredNamesAreSortedAndEveryOneResolvesToASpec() throws Exception {
        Globals g = runtime();
        LuaValue result = g.load(
                "local names = engines.names()\n"
                + "local problems = {}\n"
                + "for i = 1, #names do\n"
                + "  local spec = engines.find(names[i])\n"
                + "  if not engines.has(names[i]) then problems[#problems + 1] = names[i] .. ' nao esta em has()' end\n"
                + "  if i > 1 and names[i - 1] >= names[i] then problems[#problems + 1] = 'fora de ordem: ' .. names[i] end\n"
                + "  if type(spec) ~= 'table' or spec.name ~= names[i] then problems[#problems + 1] = names[i] .. ' sem especificacao' end\n"
                + "  if spec and (type(spec.synthdef) ~= 'string' or not string.find(spec.synthdef, '%.scsyndef$')) then problems[#problems + 1] = names[i] .. ' sem synthdef' end\n"
                + "  if spec and (type(spec.prefix) ~= 'string' or spec.prefix == '') then problems[#problems + 1] = names[i] .. ' sem prefixo' end\n"
                + "  if spec and type(spec.new) ~= 'function' then problems[#problems + 1] = names[i] .. ' sem new()' end\n"
                + "end\n"
                + "if engines.has('PolyPerc') or engines.find('PolyPerc') ~= nil then problems[#problems + 1] = 'PolyPerc nao e da camada' end\n"
                + "if engines.has(nil) or engines.has(42) then problems[#problems + 1] = 'has() aceitou nome invalido' end\n"
                + "return table.concat(problems, '; ')",
                "registry.lua").call();
        assertEquals("", result.tojstring());
    }

    // ------------------------------------------------------------------------------------ engines × sclang

    @Test public void everyEngineProducesTheSameOscAsItsSclangOriginal() throws Exception {
        for (String engine : engineNames()) {
            if (!hasGolden(engine)) continue;
            Globals g = runtime();
            g.set("engine_name", engine);
            g.set("scenario", read(scenarioPath(engine)));
            g.set("golden_text", read(goldenPath(engine)));
            LuaValue result = g.load(
                    "local golden = cjson.decode(golden_text)\n"
                    + "local spec = engines.find(engine_name)\n"
                    + "local ok, message = recorder.run_golden(engines, spec, golden, scenario)\n"
                    + "return message",
                    "golden-" + engine + ".lua").call();
            assertEquals("o port Lua de " + engine + " diverge do traço do sclang: " + result.tojstring(), "ok", result.tojstring());
        }
    }

    @Test public void everyGoldenTraceWasRecordedFromTheCurrentScenarioFile() throws Exception {
        for (String engine : engineNames()) {
            if (!hasGolden(engine)) continue;
            Globals g = runtime();
            g.set("golden_text", read(goldenPath(engine)));
            String digest = g.load("return cjson.decode(golden_text).scenario_sha256", "digest.lua").call().tojstring();
            assertEquals(engine + ": o cenário mudou; regrave o dourado (tools/engine-lab/golden_trace.py) a partir de uma rodada do Engine Lab",
                    sha256(read(scenarioPath(engine))), digest);
        }
    }

    @Test public void everyEngineOnlyUsesControlsThatItsBundledSynthDefsHave() throws Exception {
        for (String engine : engineNames()) {
            if (!hasGolden(engine)) continue;
            Globals g = runtime();
            g.set("engine_name", engine);
            g.set("scenario", read(scenarioPath(engine)));
            g.set("golden_text", read(goldenPath(engine)));
            g.set("defs", defsTable(defsPath(g, engine)));
            LuaValue result = g.load(
                    "local golden = cjson.decode(golden_text)\n"
                    + "local ok, message, rec = recorder.run_golden(engines, engines.find(engine_name), golden, scenario)\n"
                    + "assert(ok, message)\n"
                    + "local problems = recorder.check_controls(rec, defs)\n"
                    + "return table.concat(problems, '; ')",
                    "controls-" + engine + ".lua").call();
            assertEquals(engine, "", result.tojstring());
        }
    }

    @Test public void bundledSynthDefNamesMatchEachSpecAndCarryTheEnginePrefix() throws Exception {
        for (String engine : engineNames()) {
            Globals g = runtime();
            g.set("engine_name", engine);
            g.set("defs", defsTable(defsPath(g, engine)));
            LuaValue result = g.load(
                    "local spec = engines.find(engine_name)\n"
                    + "local missing = {}\n"
                    + "local expected = {}\n"
                    + "for _, name in pairs(spec.defs) do expected[name] = true; if not defs[name] then missing[#missing + 1] = name end end\n"
                    + "for name in pairs(defs) do if not expected[name] then missing[#missing + 1] = 'a mais: ' .. name end end\n"
                    + "for name in pairs(defs) do if string.sub(name, 1, #spec.prefix + 1) ~= spec.prefix .. '_' then missing[#missing + 1] = 'sem prefixo: ' .. name end end\n"
                    + "table.sort(missing)\n"
                    + "return table.concat(missing, '; ')",
                    "defs-" + engine + ".lua").call();
            assertEquals(engine, "", result.tojstring());
        }
    }

    @Test public void synthDefNamesAreUniqueAcrossEverythingTheAppBundles() throws Exception {
        // O scsynth guarda os SynthDefs por nome num espaço único: dois arquivos com o mesmo nome se sobrescrevem.
        File dir = find("app/src/main/assets/scsynth/synthdefs/TestSine.scsyndef").getParentFile();
        File[] files = dir.listFiles();
        assertNotNull(files);
        java.util.Arrays.sort(files);
        java.util.Map<String, String> owner = new java.util.HashMap<String, String>();
        for (File file : files) {
            if (!file.getName().endsWith(".scsyndef")) continue;
            for (String def : ScSynthDefReader.read(Files.readAllBytes(file.toPath())).keySet()) {
                String previous = owner.put(def, file.getName());
                assertNull("SynthDef '" + def + "' está em " + previous + " e em " + file.getName(), previous);
            }
        }
        assertTrue(owner.containsKey("molly_voice"));
    }

    @Test public void mollyRegistersTheSameCommandsAsTheOriginalEngine() throws Exception {
        Globals g = runtime();
        LuaValue result = g.load(
                "local spec = engines.find('MollyThePoly')\n"
                + "local out = {}\n"
                + "for i = 1, #spec.commands do out[#out + 1] = spec.commands[i][1] .. ':' .. spec.commands[i][2] end\n"
                + "return #spec.commands .. ' ' .. table.concat(out, ',')",
                "molly-commands.lua").call();
        String text = result.tojstring();
        assertTrue(text, text.startsWith("46 noteOn:iff,noteOff:i,noteOffAll:,noteKill:i,noteKillAll:,pitchBend:if,"));
        assertTrue(text, text.endsWith(",amp:f,chorusMix:f,lfoFreq:f,lfoWaveShape:i,ringModFreq:f"));
    }

    // ------------------------------------------------------------------------------------ tempo de vida das vozes

    private static final String START_MOLLY = ""
            + "local rec = recorder.new()\n"
            + "local inst = assert(engines.start(engines.find('MollyThePoly'), rec.backend))\n"
            + "local function events_of(op) local n = 0; for i = 1, #rec.events do if rec.events[i][1] == op then n = n + 1 end end; return n end\n";

    @Test public void aVoiceThatEndedItsReleaseNoLongerCountsTowardTheVoiceLimit() throws Exception {
        Globals g = runtime();
        LuaValue result = g.load(START_MOLLY
                + "inst:call('env2Release', {0.5})\n"
                + "for id = 1, 10 do inst:call('noteOn', {id, 100 + id, 0.5}); inst:call('noteOff', {id}) end\n"
                + "local before = #rec.events\n"
                + "-- 2 s depois todas as vozes soltas ja terminaram (release 0.5 s): nenhuma precisa ser roubada\n"
                + "rec:advance(2)\n"
                + "inst:call('noteOn', {11, 111, 0.5})\n"
                + "local stolen = 0\n"
                + "for i = before + 1, #rec.events do if rec.events[i][1] == 'n_set' then stolen = stolen + 1 end end\n"
                + "return stolen",
                "voices-expire.lua").call();
        assertEquals("nenhuma voz solta há 2 s deve ser roubada", 0, result.toint());
    }

    @Test public void aReleasingVoiceStillCountsUntilItsReleaseEnds() throws Exception {
        Globals g = runtime();
        LuaValue result = g.load(START_MOLLY
                + "inst:call('env2Release', {3})\n"
                + "for id = 1, 10 do inst:call('noteOn', {id, 100 + id, 0.5}); inst:call('noteOff', {id}) end\n"
                + "local before = #rec.events\n"
                + "rec:advance(1)\n"
                + "inst:call('noteOn', {11, 111, 0.5})\n"
                + "local sets = {}\n"
                + "for i = before + 1, #rec.events do if rec.events[i][1] == 'n_set' then sets[#sets + 1] = rec.events[i] end end\n"
                + "return #sets .. ':' .. tostring(sets[1] and sets[1][3].gate) .. ':' .. tostring(sets[2] and sets[2][3].killGate)",
                "voices-release.lua").call();
        assertEquals("com release de 3 s as 10 vozes ainda soam depois de 1 s: a 11ª rouba uma (gate 0 e killGate 0)",
                "2:0:0", result.tojstring());
    }

    @Test public void aKilledVoiceIsForgottenAfterItsKillEnvelopeEnds() throws Exception {
        Globals g = runtime();
        LuaValue result = g.load(START_MOLLY
                + "inst:call('noteOn', {1, 220, 0.5})\n"
                + "local node = rec.events[#rec.events][3]\n"
                + "inst:call('noteKill', {1})\n"
                + "local early = #rec.forgotten\n"
                + "rec:advance(1)\n"
                + "inst:call('amp', {0.5})  -- qualquer comando varre os nodes aposentados\n"
                + "return early .. ':' .. #rec.forgotten .. ':' .. tostring(rec.forgotten[1] == node)",
                "voices-forget.lua").call();
        assertEquals("o app só esquece o node depois do prazo (10 ms de killEnvelope + margem)", "0:1:true", result.tojstring());
    }

    @Test public void freeingTheEngineFreesTheRootGroupAndForgetsEveryNode() throws Exception {
        Globals g = runtime();
        LuaValue result = g.load(START_MOLLY
                + "inst:call('noteOn', {1, 220, 0.5})\n"
                + "inst:call('noteOn', {2, 330, 0.5})\n"
                + "local created = 0\n"
                + "for i = 1, #rec.events do local op = rec.events[i][1]; if op == 'g_new' or op == 's_new' then created = created + 1 end end\n"
                + "local root = rec.events[1][2]\n"
                + "inst:free()\n"
                + "local last = rec.events[#rec.events]\n"
                + "return created .. ':' .. last[1] .. ':' .. tostring(last[2] == root) .. ':' .. #rec.forgotten",
                "engine-free.lua").call();
        // grupo raiz + grupo de vozes + lfo + mixer + 2 vozes = 6 nodes; /n_free do raiz; todos esquecidos
        assertEquals("6:n_free:true:6", result.tojstring());
    }

    // ------------------------------------------------------------------------------------ argumentos

    @Test public void integerArgumentsAreTruncatedAndFloatsKept() throws Exception {
        Globals g = runtime();
        LuaValue result = g.load(START_MOLLY
                + "inst:call('lfoWaveShape', {2.9})\n"
                + "inst:call('amp', {0.25})\n"
                + "local a, b = rec.events[#rec.events - 1], rec.events[#rec.events]\n"
                + "return a[3].lfoWaveShape .. ':' .. b[3].amp",
                "args-coercion.lua").call();
        assertEquals("2:0.25", result.tojstring());
    }

    @Test public void invalidArgumentsDropTheCommandInsteadOfSendingGarbage() throws Exception {
        Globals g = runtime();
        LuaValue result = g.load(START_MOLLY
                + "local before = #rec.events\n"
                + "local a = inst:call('amp', {0/0})\n"
                + "local b = inst:call('amp', {math.huge})\n"
                + "local c = inst:call('amp', {})\n"
                + "local d = inst:call('amp', {'abc'})\n"
                + "local e = inst:call('noteOn', {1, 220})\n"
                + "local f = inst:call('naoExiste', {1})\n"
                + "return tostring(a) .. tostring(b) .. tostring(c) .. tostring(d) .. tostring(e) .. tostring(f) .. ':' .. (#rec.events - before)",
                "args-invalid.lua").call();
        assertEquals("falsefalsefalsefalsefalsefalse:0", result.tojstring());
    }

    @Test public void startFailsCleanlyWhenTheBackendCannotCreateTheRootGroup() throws Exception {
        Globals g = runtime();
        LuaValue result = g.load(
                "local rec = recorder.new()\n"
                + "rec.backend.group = function() return false end\n"
                + "local inst, why = engines.start(engines.find('MollyThePoly'), rec.backend)\n"
                + "return tostring(inst) .. ':' .. tostring(why ~= nil)",
                "start-fails.lua").call();
        assertEquals("nil:true", result.tojstring());
    }

    // ------------------------------------------------------------------------------------ engines sem dourado

    @Test public void onlyPixelbangsAndTimeRhythmGoWithoutAGoldenTrace() throws Exception {
        java.util.List<String> without = new java.util.ArrayList<String>();
        for (String engine : engineNames()) if (!hasGolden(engine)) without.add(engine);
        assertEquals(java.util.Arrays.asList("Pixelbangs", "TimeRhythm"), without);
    }

    @Test public void enginesWithoutAGoldenTraceOnlyUseControlsTheirSynthDefsHave() throws Exception {
        for (String engine : engineNames()) {
            if (hasGolden(engine)) continue;
            Globals g = runtime();
            g.set("engine_name", engine);
            g.set("defs", defsTable(defsPath(g, engine)));
            LuaValue result = g.load(
                    "local rec = recorder.new()\n"
                    + "local spec = engines.find(engine_name)\n"
                    + "local inst = assert(engines.start(spec, rec.backend))\n"
                    + "local function play()\n"
                    + "  for i = 1, #spec.commands do\n"
                    + "    local name, format = spec.commands[i][1], spec.commands[i][2]\n"
                    + "    local args = {}\n"
                    + "    for k = 1, #format do args[k] = (string.sub(format, k, k) == 's') and 'sinfb' or 1 end\n"
                    + "    assert(inst:call(name, args), name)\n"
                    + "  end\n"
                    + "end\n"
                    + "play()\n"
                    + "if spec.defs.klangexp then\n"
                    + "  for i = 1, 8 do inst:call('algoIndex', {i}); inst:call('hz', {220}) end\n"
                    + "end\n"
                    + "return table.concat(recorder.check_controls(rec, defs), '; ')",
                    "controls-" + engine + ".lua").call();
            assertEquals(engine, "", result.tojstring());
        }
    }

    private static final String START_PIXELBANGS = ""
            + "local rec = recorder.new()\n"
            + "local inst = assert(engines.start(engines.find('Pixelbangs'), rec.backend))\n"
            + "local function last() return rec.events[#rec.events] end\n";

    @Test public void pixelbangsPlaysANewSynthPerNoteWithTheChosenAlgorithm() throws Exception {
        LuaValue result = runtime().load(START_PIXELBANGS
                + "inst:call('algoName', {'sinfb'}); inst:call('amp', {0.3}); inst:call('hz', {440})\n"
                + "local e = last()\n"
                + "return e[1] .. ' ' .. e[2] .. ' ' .. e[6].hz1 .. ' ' .. e[6].amp",
                "pixelbangs-note.lua").call();
        assertEquals("s_new pixelbangs_sinfb 440.0 0.3", result.tojstring().replace("440 ", "440.0 "));
    }

    @Test public void pixelbangsStealsTheOldestVoiceAtTheLimitAndCanIgnoreInstead() throws Exception {
        LuaValue result = runtime().load(START_PIXELBANGS
                + "inst:call('maxVoices', {2})\n"
                + "inst:call('hz', {100}); local first = last()[3]\n"
                + "inst:call('hz', {200}); inst:call('hz', {300})\n"
                + "local stolen\n"
                + "for i = 1, #rec.events do local e = rec.events[i]; if e[1] == 'n_set' and e[3].gate == 0 then stolen = e[2] end end\n"
                + "inst:call('stealMode', {3})\n"
                + "local before = #rec.events\n"
                + "inst:call('hz', {400})\n"
                + "return tostring(stolen == first) .. ':' .. (#rec.events - before)",
                "pixelbangs-steal.lua").call();
        assertEquals("true:0", result.tojstring());
    }

    @Test public void timeRhythmStartsOneSynthAndOnlySetsIt() throws Exception {
        LuaValue result = runtime().load(
                "local rec = recorder.new()\n"
                + "local inst = assert(engines.start(engines.find('TimeRhythm'), rec.backend))\n"
                + "local synth = rec.events[#rec.events]\n"
                + "inst:call('hz1', {3}); inst:call('amp', {0.5})\n"
                + "local a, b = rec.events[#rec.events - 1], rec.events[#rec.events]\n"
                + "return synth[2] .. ' ' .. tostring(a[2] == synth[3]) .. ' ' .. a[3].hz1 .. ' ' .. b[3].amp",
                "timerhythm.lua").call();
        assertEquals("timerhythm_synth true 3 0.5", result.tojstring().replace("3.0 ", "3 "));
    }
}
