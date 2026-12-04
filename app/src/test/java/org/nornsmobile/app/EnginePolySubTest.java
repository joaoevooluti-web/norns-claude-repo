package org.nornsmobile.app;

import org.junit.Test;
import org.luaj.vm2.Globals;
import org.luaj.vm2.LuaValue;

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.Assert.*;
import static org.nornsmobile.app.EngineLayerSupport.*;

/**
 * O que o traço dourado do PolySub (EngineLayerTest) não alcança: o dourado vem do sclang com um release de 10 s, de
 * modo que nenhuma voz termina durante o cenário, e Bus.setSynchronous (comandos de parâmetro) não gera OSC. Aqui
 * ficam o tempo de vida estimado das vozes (o app não recebe /n_end), a ligação de cada comando de parâmetro ao
 * bus que {@code start} mapeia, e a conferência dos comandos com os controles do SynthDef empacotado.
 */
public class EnginePolySubTest {
    private static final String START = ""
            + "local rec = recorder.new()\n"
            + "local inst = assert(engines.start(engines.find('PolySub'), rec.backend))\n"
            + "local function events(op)\n"
            + "  local out = {}\n"
            + "  for i = 1, #rec.events do if rec.events[i][1] == op then out[#out + 1] = rec.events[i] end end\n"
            + "  return out\n"
            + "end\n"
            + "local function last() return rec.events[#rec.events] end\n"
            + "local function call(name, ...) return assert(inst:call(name, {...}), name) end\n";

    private static String lua(String body, String name) throws Exception {
        Globals g = runtime();
        LuaValue result = g.load(START + body, name + ".lua").call();
        return result.tojstring();
    }

    // ------------------------------------------------------------------------------------ comandos

    @Test public void registersTheFourVoiceCommandsAndOneParameterCommandPerSynthDefControl() throws Exception {
        Map<String, Set<String>> defs = ScSynthDefReader.read(readBytes("app/src/main/assets/scsynth/synthdefs/PolySub.scsyndef"));
        assertEquals("o arquivo tem um SynthDef só", 1, defs.size());
        Set<String> expected = new TreeSet<String>(defs.get("polysub_polySub"));
        // O original cria um bus e um comando para cada controle, menos estes três.
        assertTrue(expected.remove("out") && expected.remove("gate") && expected.remove("hz"));
        assertEquals(21, expected.size());

        String text = lua("local spec = engines.find('PolySub')\n"
                + "local out = {}\n"
                + "for i = 1, #spec.commands do out[#out + 1] = spec.commands[i][1] .. ':' .. spec.commands[i][2] end\n"
                + "return table.concat(out, ',')", "polysub-commands");
        String[] commands = text.split(",");
        assertEquals(25, commands.length);
        assertEquals("start:if,solo:if,stop:i,stopAll:", String.join(",", java.util.Arrays.copyOf(commands, 4)));
        Set<String> registered = new TreeSet<String>();
        for (int i = 4; i < commands.length; i++) {
            assertTrue(commands[i], commands[i].endsWith(":f"));
            registered.add(commands[i].substring(0, commands[i].length() - 2));
        }
        assertEquals(expected, registered);
    }

    @Test public void everyParameterCommandWritesTheBusThatStartMapsToItsControl() throws Exception {
        String result = lua("call('start', 1, 220)\n"
                + "local mapped = {}\n"
                + "local seen = {}\n"
                + "for _, e in ipairs(events('n_map')) do\n"
                + "  assert(mapped[e[3]] == nil, 'controle mapeado duas vezes: ' .. e[3])\n"
                + "  assert(seen[e[4]] == nil, 'bus compartilhado por dois controles: ' .. e[4])\n"
                + "  mapped[e[3]], seen[e[4]] = e[4], true\n"
                + "end\n"
                + "local problems, count = {}, 0\n"
                + "local spec = engines.find('PolySub')\n"
                + "for i = 5, #spec.commands do\n"
                + "  local name = spec.commands[i][1]\n"
                + "  count = count + 1\n"
                + "  local before = #rec.events\n"
                + "  call(name, 0.01 * i)\n"
                + "  local e = last()\n"
                + "  if #rec.events ~= before + 1 or e[1] ~= 'c_set' then problems[#problems + 1] = name .. ': esperava um /c_set'\n"
                + "  elseif e[2] ~= mapped[name] then problems[#problems + 1] = name .. ': bus ' .. tostring(e[2]) .. ' != ' .. tostring(mapped[name])\n"
                + "  elseif math.abs(e[3] - 0.01 * i) > 1e-9 then problems[#problems + 1] = name .. ': valor ' .. tostring(e[3])\n"
                + "  elseif e[4] ~= true then problems[#problems + 1] = name .. ': falta o marcador de escrita sincrona' end\n"
                + "end\n"
                + "return count .. ':' .. table.concat(problems, '; ')", "polysub-param-bus");
        assertEquals("21:", result);
    }

    @Test public void aVoiceStartedLaterReceivesTheCurrentBusValuesAndTheDocumentedDefaults() throws Exception {
        String result = lua("call('start', 1, 220)\n"
                + "local first = events('s_new')[1][6]\n"
                + "call('cut', 5.5)\n"
                + "call('sub', 0.25)\n"
                + "call('start', 2, 330)\n"
                + "local second = events('s_new')[2][6]\n"
                + "return first.sub .. ':' .. first.cut .. ':' .. math.floor(first.level * 1000000 + 0.5) .. ':' .. second.sub .. ':' .. second.cut"
                + " .. ':' .. first.out .. ':' .. first.hz", "polysub-values");
        // sub nao tem padrao no original (o /c_set de nil deixa o bus em 0); level padrao = -12 dB = 0.251189
        assertEquals("0:8:251189:0.25:5.5:0:220", result);
    }

    @Test public void startOfAnExistingVoiceRetriggersItWithoutMappingAndSoloNeverMaps() throws Exception {
        String result = lua("call('solo', 1, 220)\n"
                + "local maps = #events('n_map')\n"
                + "call('start', 1, 330)\n"
                + "local node = events('s_new')[1][3]\n"
                + "local gate, hz = rec.events[#rec.events - 1], rec.events[#rec.events]\n"
                + "return maps .. ':' .. #events('n_map') .. ':' .. #events('s_new') .. ':' .. tostring(gate[2] == node and gate[3].gate)"
                + " .. ':' .. tostring(hz[2] == node and hz[3].hz)", "polysub-retrigger");
        assertEquals("0:0:1:1:330", result);
    }

    // ------------------------------------------------------------------------------------ tempo de vida das vozes

    @Test public void aVoiceThatFinishedItsReleaseIsReplacedByANewSynthOnTheNextStart() throws Exception {
        String result = lua("call('ampRel', 0.5)\n"
                + "call('start', 1, 220)\n"
                + "call('stop', 1)\n"
                + "rec:advance(2)\n"
                + "local sets = #events('n_set')\n"
                + "call('start', 1, 330)\n"
                + "return #events('s_new') .. ':' .. (#events('n_set') - sets)", "polysub-expired");
        assertEquals("o node antigo ja acabou: nasce um novo e nenhum n_set vai para o morto", "2:0", result);
    }

    @Test public void aReleasingVoiceIsRetriggeredOnTheSameNodeWhileItIsSurelyAlive() throws Exception {
        String result = lua("call('ampRel', 3)\n"
                + "call('start', 1, 220)\n"
                + "local node = events('s_new')[1][3]\n"
                + "call('stop', 1)\n"
                + "rec:advance(1)\n"
                + "call('start', 1, 330)\n"
                + "local gate = rec.events[#rec.events - 1]\n"
                + "-- a voz voltou a sustentar: bem depois do release original ela continua registrada\n"
                + "rec:advance(10)\n"
                + "call('stop', 1)\n"
                + "local stop = last()\n"
                + "return #events('s_new') .. ':' .. tostring(gate[2] == node and gate[3].gate) .. ':' .. tostring(stop[2] == node and stop[3].gate)",
                "polysub-retrigger-releasing");
        assertEquals("1:1:0", result);
    }

    @Test public void aVoiceIsNotRetriggeredDuringTheFinalMomentsOfItsRelease() throws Exception {
        // Release de 1 s, margem de 0,15 s: ate 0,85 s o node e religado; depois disso nasce uma voz nova (religar o
        // gate de um node que talvez ja tenha acabado perderia a nota).
        String early = lua("call('ampRel', 1)\ncall('start', 1, 220)\ncall('stop', 1)\nrec:advance(0.8)\ncall('start', 1, 330)\n"
                + "return #events('s_new')", "polysub-margin-early");
        String late = lua("call('ampRel', 1)\ncall('start', 1, 220)\ncall('stop', 1)\nrec:advance(0.9)\ncall('start', 1, 330)\n"
                + "return #events('s_new')", "polysub-margin-late");
        assertEquals("1", early);
        assertEquals("2", late);
    }

    @Test public void expiredVoicesFreeTheirSlotsWhenTheLimitIsReached() throws Exception {
        String result = lua("call('ampRel', 0.5)\n"
                + "for id = 1, 16 do call('solo', id, 100 + id) end\n"
                + "call('solo', 17, 117)\n"
                + "local atLimit = #events('s_new')\n"
                + "for id = 1, 16 do call('stop', id) end\n"
                + "call('solo', 17, 117)\n"
                + "local stillReleasing = #events('s_new')\n"
                + "rec:advance(1)\n"
                + "call('solo', 17, 117)\n"
                + "return atLimit .. ':' .. stillReleasing .. ':' .. #events('s_new') .. ':' .. inst.built.voice_count()", "polysub-limit");
        // 16 vozes; a 17a e ignorada; soltas mas ainda no release continuam contando; depois do release a 17a entra
        assertEquals("16:16:17:1", result);
    }

    @Test public void anIdStartedAfterStopAllIsANewVoiceThatTheOldOneCannotErase() throws Exception {
        String result = lua("call('ampRel', 2)\n"
                + "call('start', 1, 220)\n"
                + "call('stopAll')\n"
                + "call('start', 1, 330)\n"
                + "local second = events('s_new')[2][3]\n"
                + "rec:advance(2.5)\n"
                + "call('stop', 1)\n"
                + "local e = last()\n"
                + "return #events('s_new') .. ':' .. tostring(e[1] == 'n_set' and e[2] == second and e[3].gate)", "polysub-stopall-reuse");
        // No sclang o onFree da voz antiga apagaria a nova do dicionario e este stop se perderia.
        assertEquals("2:0", result);
    }

    @Test public void stopOfAnUnknownIdIsIgnoredButStopAllAlwaysSendsTheGroupGate() throws Exception {
        String result = lua("local before = #rec.events\n"
                + "call('stop', 99)\n"
                + "local ignored = #rec.events - before\n"
                + "call('stopAll')\n"
                + "local e = last()\n"
                + "return ignored .. ':' .. e[1] .. ':' .. tostring(e[2] == rec.events[1][2] + 1) .. ':' .. e[3].gate", "polysub-stop-unknown");
        // o grupo de vozes e o segundo node criado (o primeiro e o grupo raiz)
        assertEquals("0:n_set:true:0", result);
    }

    @Test public void theReleaseEstimateFollowsAmpRelAtStopTimeForMappedVoicesAndTheCopyForSoloVoices() throws Exception {
        String result = lua("call('ampRel', 1)\n"
                + "call('start', 1, 220)\n"
                + "call('solo', 2, 220)\n"
                + "call('ampRel', 5)\n"
                + "call('stop', 1)\n"
                + "call('stop', 2)\n"
                + "rec:advance(2)\n"
                + "local sets = #events('n_set')\n"
                + "call('start', 1, 330)\n"
                + "local mapped = #events('n_set') - sets\n"
                + "call('solo', 2, 330)\n"
                + "return #events('s_new') .. ':' .. mapped .. ':' .. (#events('n_set') - sets - mapped)", "polysub-release-estimate");
        // voz mapeada: o ampRel vigente (5 s) vale, ainda soa e e religada (2 n_set); voz solo: a copia (1 s) ja acabou
        assertEquals("3:2:0", result);
    }

    @Test public void aFinishedVoiceIsForgottenByTheAppAfterItsReleaseEnds() throws Exception {
        String result = lua("call('ampRel', 0.5)\n"
                + "call('start', 1, 220)\n"
                + "local node = events('s_new')[1][3]\n"
                + "call('stop', 1)\n"
                + "rec:advance(0.6)\n"
                + "call('solo', 9, 100)          -- varre a lista: a voz 1 sai e e aposentada\n"
                + "local early = #rec.forgotten\n"
                + "rec:advance(0.1)\n"
                + "call('level', 0.3)            -- varre os nodes aposentados\n"
                + "return early .. ':' .. #rec.forgotten .. ':' .. tostring(rec.forgotten[1] == node)", "polysub-forget");
        assertEquals("0:1:true", result);
    }

    @Test public void stopAllRetiresEveryVoiceNodeOnlyAfterItsRelease() throws Exception {
        String result = lua("call('ampRel', 1)\n"
                + "call('start', 1, 220)\n"
                + "call('solo', 2, 330)\n"
                + "call('stopAll')\n"
                + "call('level', 0.2)\n"
                + "local now = #rec.forgotten\n"
                + "rec:advance(0.5)\n"
                + "call('level', 0.2)\n"
                + "local half = #rec.forgotten\n"
                + "rec:advance(1)\n"
                + "call('level', 0.2)\n"
                + "return now .. ':' .. half .. ':' .. #rec.forgotten .. ':' .. inst.built.voice_count()", "polysub-stopall-retire");
        assertEquals("0:0:2:0", result);
    }

    @Test public void freeingTheEngineFreesTheRootGroupAndForgetsEveryNode() throws Exception {
        String result = lua("call('start', 1, 220)\n"
                + "call('solo', 2, 330)\n"
                + "local root = rec.events[1][2]\n"
                + "inst:free()\n"
                + "local e = last()\n"
                + "return e[1] .. ':' .. tostring(e[2] == root) .. ':' .. #rec.forgotten", "polysub-free");
        // grupo raiz + grupo de vozes + 2 vozes
        assertEquals("n_free:true:4", result);
    }

    @Test public void invalidArgumentsDropTheCommandInsteadOfSendingGarbage() throws Exception {
        String result = lua("local before = #rec.events\n"
                + "local a = inst:call('start', {1})\n"
                + "local b = inst:call('start', {1, 0/0})\n"
                + "local c = inst:call('level', {math.huge})\n"
                + "local d = inst:call('stop', {'abc'})\n"
                + "return tostring(a) .. tostring(b) .. tostring(c) .. tostring(d) .. ':' .. (#rec.events - before)", "polysub-invalid");
        assertEquals("falsefalsefalsefalse:0", result);
    }
}
