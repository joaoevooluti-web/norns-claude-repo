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
 * O que o traço dourado do Passersby (EngineLayerTest) não alcança: o dourado é gravado com o relógio do sclang e
 * esperas curtas, então a pausa da voz 8,01 s depois do último gate 0 (um Routine no original) nunca aparece nele.
 * Aqui ficam a pausa e seu cancelamento, o estado da pilha de notas, a liberação da engine e a conferência dos
 * comandos com os controles dos SynthDefs empacotados.
 */
public class EnginePassersbyTest {
    private static final String START = ""
            + "local rec = recorder.new()\n"
            + "local inst = assert(engines.start(engines.find('Passersby'), rec.backend))\n"
            + "local nodes = inst.built.nodes\n"
            + "local function events(op)\n"
            + "  local out = {}\n"
            + "  for i = 1, #rec.events do if rec.events[i][1] == op then out[#out + 1] = rec.events[i] end end\n"
            + "  return out\n"
            + "end\n"
            + "local function last() return rec.events[#rec.events] end\n"
            + "local function call(name, ...) return assert(inst:call(name, {...}), name) end\n"
            // quantas vezes a voz foi pausada (n_run 0) / religada (n_run 1) desde o inicio
            + "local function runs(flag)\n"
            + "  local count = 0\n"
            + "  for _, e in ipairs(events('n_run')) do if e[2] == nodes.voice and e[3] == flag then count = count + 1 end end\n"
            + "  return count\n"
            + "end\n"
            + "local function stack()\n"
            + "  local ids = {}\n"
            + "  for i, note in ipairs(inst.built.note_stack()) do ids[i] = note.id end\n"
            + "  return table.concat(ids, ',')\n"
            + "end\n";

    private static String lua(String body, String name) throws Exception {
        Globals g = runtime();
        LuaValue result = g.load(START + body, name + ".lua").call();
        return result.tojstring();
    }

    private static final String ORIGINAL_COMMANDS = String.join(",",
            "noteOn:iff", "noteOff:i", "noteOffAll:", "noteKill:i", "noteKillAll:",
            "pitchBend:if", "pitchBendAll:f", "pressure:if", "pressureAll:f", "timbre:if", "timbreAll:f",
            "glide:f", "waveShape:f", "waveFolds:f", "fm1Ratio:f", "fm2Ratio:f", "fm1Amount:f", "fm2Amount:f",
            "envType:i", "attack:f", "peak:f", "decay:f", "amp:f", "reverbMix:f",
            "lfoShape:i", "lfoFreq:f", "lfoToFreqAmount:f", "lfoToWaveShapeAmount:f", "lfoToWaveFoldsAmount:f",
            "lfoToFm1Amount:f", "lfoToFm2Amount:f", "lfoToAttackAmount:f", "lfoToPeakAmount:f",
            "lfoToDecayAmount:f", "lfoToReverbMixAmount:f", "drift:f");

    // ------------------------------------------------------------------------------------ comandos

    @Test public void registersTheThirtySixCommandsOfTheOriginalInItsRegistrationOrder() throws Exception {
        String text = lua("local spec = engines.find('Passersby')\n"
                + "local out = {}\n"
                + "for i = 1, #spec.commands do out[#out + 1] = spec.commands[i][1] .. ':' .. spec.commands[i][2] end\n"
                + "return table.concat(out, ',')", "passersby-commands");
        assertEquals(ORIGINAL_COMMANDS, text);
        assertEquals(36, text.split(",").length);
    }

    @Test public void everyCommandTargetsAControlOfTheSynthDefOfItsNode() throws Exception {
        Map<String, Set<String>> defs = ScSynthDefReader.read(readBytes("app/src/main/assets/scsynth/synthdefs/Passersby.scsyndef"));
        assertEquals(new TreeSet<String>(java.util.Arrays.asList("passersby_lfos", "passersby_reverb", "passersby_synthVoice")),
                new TreeSet<String>(defs.keySet()));
        Set<String> voice = defs.get("passersby_synthVoice");
        Set<String> lfos = defs.get("passersby_lfos");
        Set<String> reverb = defs.get("passersby_reverb");

        // Os comandos de parametro (glide em diante) tem o nome do controle; reverbMix escreve em `mix`.
        String[] commands = ORIGINAL_COMMANDS.split(",");
        for (int i = 11; i < commands.length; i++) {
            String name = commands[i].substring(0, commands[i].indexOf(':'));
            if (name.equals("reverbMix")) assertTrue("reverb.mix", reverb.contains("mix"));
            else if (name.startsWith("lfo") || name.equals("drift")) assertTrue("lfos." + name, lfos.contains(name));
            else assertTrue("synthVoice." + name, voice.contains(name));
        }
        // E as mensagens que o port manda aos nodes usam so controles que existem.
        for (String control : new String[]{"freq", "vel", "t_gate", "gate", "killGate", "pitchBendRatio", "pressure", "timbre"}) {
            assertTrue("synthVoice." + control, voice.contains(control));
        }
        assertTrue(voice.contains("out") && voice.contains("lfosIn") && lfos.contains("out"));
        assertTrue(reverb.contains("in") && reverb.contains("out") && reverb.contains("lfosIn"));
        // O SendReply foi retirado do \lfos (tools/engine-lab/patches/Engine_Passersby.sed): nenhum UGen de resposta.
        assertFalse("os SynthDefs do app nao podem ter SendReply", new String(
                readBytes("app/src/main/assets/scsynth/synthdefs/Passersby.scsyndef"), java.nio.charset.StandardCharsets.ISO_8859_1)
                .contains("SendReply"));
    }

    @Test public void theNodesAreCreatedInTheOriginalOrderAndTheBusesDoNotCollideWithTheHardwareOutput() throws Exception {
        String result = lua("local lfos, voice, reverb = events('s_new')[1], events('s_new')[2], events('s_new')[3]\n"
                + "local buses = inst.built.buses\n"
                + "return table.concat({\n"
                + "  lfos[2], voice[2], reverb[2],                                 -- SynthDefs, na ordem de criacao\n"
                + "  lfos[4], voice[4], reverb[4],                                 -- acoes: inicio, fim, fim\n"
                + "  tostring(lfos[5] == rec.events[1][2] and voice[5] == lfos[5] and reverb[5] == lfos[5]),\n"
                + "  tostring(buses.lfos >= 2000 and buses.fx >= 64 and buses.fx ~= 0),\n"
                + "  tostring(voice[6].out == buses.fx and reverb[6]['in'] == buses.fx and reverb[6].out == 0),\n"
                + "  tostring(lfos[6].out == buses.lfos and voice[6].lfosIn == buses.lfos and reverb[6].lfosIn == buses.lfos),\n"
                + "}, ' ')", "passersby-nodes");
        assertEquals("passersby_lfos passersby_synthVoice passersby_reverb 0 1 1 true true true true", result);
    }

    @Test public void theVoiceIsCreatedPausedAndRightAfterItsSynthNew() throws Exception {
        String result = lua("local e = rec.events\n"
                + "-- grupo raiz, lfos, voz, n_run 0 da voz, reverb\n"
                + "return e[1][1] .. ' ' .. e[2][1] .. ' ' .. e[3][1] .. ' ' .. e[4][1] .. ' ' .. e[5][1] .. ' '\n"
                + "  .. tostring(e[4][2] == e[3][3]) .. ' ' .. e[4][3] .. ' ' .. #e", "passersby-paused");
        assertEquals("g_new s_new s_new n_run s_new true 0 5", result);
    }

    // ------------------------------------------------------------------------------------ pilha de notas

    @Test public void notesStackUpAndReleasingTheSoundingNoteReturnsToThePreviousOne() throws Exception {
        String result = lua("call('noteOn', 1, 220, 0.7)\n"
                + "call('noteOn', 2, 330, 0.9)\n"
                + "call('noteOn', 3, 440, 0.5)\n"
                + "local pile = stack() .. '/' .. tostring(inst.built.active_note())\n"
                + "call('noteOff', 3)\n"
                + "local back = stack() .. '/' .. tostring(inst.built.active_note()) .. '/' .. last()[3].freq\n"
                + "local before = #rec.events\n"
                + "call('noteOff', 1)           -- nao e a que soa: sai da pilha sem tocar no node\n"
                + "local silent = #rec.events - before\n"
                + "local quiet = stack() .. '/' .. tostring(inst.built.active_note())\n"
                + "call('noteOff', 2)\n"
                + "return pile .. ' ' .. back .. ' ' .. silent .. ' ' .. quiet .. ' ' .. stack() .. '/'"
                + " .. tostring(inst.built.active_note()) .. ' ' .. last()[3].gate",
                "passersby-stack");
        assertEquals("1,2,3/3 1,2/2/330 0 2/2 /nil 0", result);
    }

    @Test public void aRepeatedNoteIdReplacesItsStackEntryAndMovesItToTheTop() throws Exception {
        String result = lua("call('noteOn', 1, 220, 0.5)\n"
                + "call('noteOn', 2, 330, 0.5)\n"
                + "call('noteOn', 1, 250, 0.6)\n"
                + "local pile = stack() .. '/' .. inst.built.active_note() .. '/' .. inst.built.note_stack()[2].freq\n"
                + "call('noteOff', 1)          -- a nota 1 era a que soa: a voz volta para a 2\n"
                + "return pile .. ' ' .. stack() .. '/' .. inst.built.active_note() .. '/' .. last()[3].freq", "passersby-repeat");
        assertEquals("2,1/1/250 2/2/330", result);
    }

    @Test public void releasingAnIdThatIsNotInTheStackIsIgnoredEvenWhileANoteSounds() throws Exception {
        String result = lua("call('noteOn', 4, 110, 0.6)\n"
                + "local before = #rec.events\n"
                + "call('noteOff', 99)\n"
                + "call('noteKill', 99)\n"
                + "return (#rec.events - before) .. ':' .. stack() .. ':' .. tostring(inst.built.pause_pending())", "passersby-unknown");
        assertEquals("0:4:false", result);
    }

    @Test public void releasingBeforeAnyNoteWasPlayedDoesNothingAndDoesNotScheduleThePause() throws Exception {
        String result = lua("local before = #rec.events\n"
                + "call('noteOff', 1)\n"
                + "call('noteKill', 1)\n"
                + "return (#rec.events - before) .. ':' .. #rec.timers .. ':' .. tostring(inst.built.active_note())", "passersby-initial");
        assertEquals("0:0:nil", result);
    }

    @Test public void noteKillClosesTheKillGateOnlyWhenTheStackEmpties() throws Exception {
        String result = lua("call('noteOn', 1, 220, 0.7)\n"
                + "call('noteOn', 2, 330, 0.7)\n"
                + "local before = #rec.events\n"
                + "call('noteKill', 2)          -- ainda ha a nota 1: so volta a frequencia\n"
                + "local mid = (#rec.events - before) .. ':' .. last()[3].freq .. ':' .. tostring(last()[3].killGate)\n"
                + "before = #rec.events\n"
                + "call('noteKill', 1)\n"
                + "local e1, e2 = rec.events[before + 1], rec.events[before + 2]\n"
                + "return mid .. ' ' .. (#rec.events - before) .. ':' .. tostring(e1[3].gate) .. ':' .. tostring(e1[3].killGate)"
                + " .. ':' .. tostring(e2[3].killGate) .. ':' .. tostring(e2[3].gate)", "passersby-kill");
        // dois n_set separados, como no sclang: gate 0 e depois killGate 0
        assertEquals("1:220:nil 2:0:nil:0:nil", result);
    }

    // ------------------------------------------------------------------------------------ pausa da voz

    @Test public void theVoiceIsPausedExactlyEightPointZeroOneSecondsAfterTheLastGateOff() throws Exception {
        String result = lua("call('noteOn', 1, 220, 0.7)\n"
                + "call('noteOff', 1)\n"
                + "local pending = tostring(inst.built.pause_pending())\n"
                + "rec:advance(8.0)\n"
                + "local early = runs(0)\n"
                + "rec:advance(0.02)\n"
                + "return pending .. ':' .. early .. ':' .. runs(0) .. ':' .. tostring(inst.built.pause_pending()) .. ':' .. #rec.timers",
                "passersby-pause");
        // o n_run 0 da criacao ja conta uma vez
        assertEquals("true:1:2:false:0", result);
    }

    @Test public void thePauseSendsRunZeroToTheVoiceNodeAtTheInstantItExpires() throws Exception {
        String result = lua("call('noteOn', 1, 220, 0.7)\n"
                + "rec:advance(3)\n"
                + "call('noteOff', 1)\n"
                + "rec:advance(20)\n"
                + "local e = last()\n"
                + "return e[1] .. ':' .. tostring(e[2] == nodes.voice) .. ':' .. e[3] .. ':' .. rec.time", "passersby-pause-event");
        assertEquals("n_run:true:0:23", result);
    }

    @Test public void aNewNoteCancelsThePendingPauseAndTheNextGateOffStartsTheCountAgain() throws Exception {
        String result = lua("call('noteOn', 1, 220, 0.7)\n"
                + "call('noteOff', 1)                      -- t = 0: pausa em 8,01\n"
                + "rec:advance(5)\n"
                + "call('noteOn', 2, 330, 0.7)\n"
                + "local cancelled = #rec.timers\n"
                + "rec:advance(20)                         -- a nota segue soando: nada pausa\n"
                + "local sounding = runs(0)\n"
                + "call('noteOff', 2)                      -- t = 25: pausa em 33,01\n"
                + "rec:advance(8.0)\n"
                + "local early = runs(0)\n"
                + "rec:advance(0.02)\n"
                + "return cancelled .. ':' .. sounding .. ':' .. early .. ':' .. runs(0) .. ':' .. runs(1)", "passersby-restart");
        assertEquals("0:1:1:2:2", result);
    }

    @Test public void everyWayOfEndingTheLastNoteStartsThePauseAndEachRestartReplacesThePreviousCount() throws Exception {
        String result = lua("local out = {}\n"
                + "local function case(finish)\n"
                + "  call('noteOn', 1, 220, 0.7)\n"
                + "  finish()\n"
                + "  local pending = #rec.timers\n"
                + "  rec:advance(9)\n"
                + "  out[#out + 1] = pending .. '/' .. #rec.timers\n"
                + "end\n"
                + "case(function() call('noteOff', 1) end)\n"
                + "case(function() call('noteKill', 1) end)\n"
                + "case(function() call('noteOffAll') end)\n"
                + "case(function() call('noteKillAll') end)\n"
                + "-- dois gates 0 seguidos nunca deixam duas contagens: a segunda substitui a primeira\n"
                + "call('noteOn', 1, 220, 0.7)\n"
                + "call('noteOffAll')\n"
                + "call('noteOffAll')\n"
                + "out[#out + 1] = tostring(#rec.timers)\n"
                + "return table.concat(out, ' ')", "passersby-ways");
        assertEquals("1/0 1/0 1/0 1/0 1", result);
    }

    @Test public void releasingANoteThatIsNotTheSoundingOneNeverStartsThePause() throws Exception {
        String result = lua("call('noteOn', 1, 220, 0.7)\n"
                + "call('noteOn', 2, 330, 0.7)\n"
                + "call('noteOff', 1)\n"
                + "rec:advance(30)\n"
                + "return #rec.timers .. ':' .. runs(0) .. ':' .. tostring(inst.built.active_note())", "passersby-no-pause");
        assertEquals("0:1:2", result);
    }

    @Test public void aPausedVoiceIsWokenByTheNextNoteBeforeItsValuesAreSet() throws Exception {
        String result = lua("call('noteOn', 1, 220, 0.7)\n"
                + "call('noteOff', 1)\n"
                + "rec:advance(9)\n"
                + "local before = #rec.events\n"
                + "call('noteOn', 2, 330, 0.7)\n"
                + "local run, set = rec.events[before + 1], rec.events[before + 2]\n"
                + "return (#rec.events - before) .. ':' .. run[1] .. ':' .. run[3] .. ':' .. set[1] .. ':' .. set[3].freq .. ':' .. set[3].gate",
                "passersby-wake");
        assertEquals("2:n_run:1:n_set:330:1", result);
    }

    @Test public void aCancelledPauseNeverFiresEvenWhenTheBackendAlreadyTookItOutOfItsQueue() throws Exception {
        // O agendador do app tira da fila todos os temporizadores vencidos antes de executar o primeiro: se um deles
        // (ex.: um metro do script) chama noteOn, o cancelamento da pausa nao a encontra mais na fila. O Routine.stop
        // do sclang garante que ela nao roda; aqui isso vale por uma marca no proprio temporizador.
        String result = lua("call('noteOn', 1, 220, 0.7)\n"
                + "call('noteOff', 1)\n"
                + "local fire = rec.timers[1].fn          -- o backend ja retirou a pausa da fila\n"
                + "rec.timers = {}\n"
                + "call('noteOn', 2, 330, 0.7)             -- cancela\n"
                + "local zeroBefore = runs(0)\n"
                + "fire()\n"
                + "return zeroBefore .. ':' .. runs(0) .. ':' .. tostring(inst.built.pause_pending())", "passersby-race");
        assertEquals("1:1:false", result);
    }

    @Test public void withoutASchedulerTheEngineStillPlaysAndSimplyNeverPausesTheVoice() throws Exception {
        String result = lua("local plain = recorder.new()\n"
                + "plain.backend.after, plain.backend.cancel = nil, nil\n"
                + "local other = assert(engines.start(engines.find('Passersby'), plain.backend))\n"
                + "assert(other:call('noteOn', {1, 220, 0.7}) and other:call('noteOff', {1}))\n"
                + "plain:advance(60)\n"
                + "local e = plain.events[#plain.events]\n"
                + "return e[1] .. ':' .. e[3].gate .. ':' .. tostring(other.built.pause_pending()) .. ':' .. #plain.timers",
                "passersby-no-scheduler");
        assertEquals("n_set:0:false:0", result);
    }

    // ------------------------------------------------------------------------------------ liberacao

    @Test public void freeingTheEngineCancelsThePendingPauseAndFreesTheRootGroup() throws Exception {
        String result = lua("call('noteOn', 1, 220, 0.7)\n"
                + "call('noteOff', 1)\n"
                + "local root = rec.events[1][2]\n"
                + "inst:free()\n"
                + "local e = last()\n"
                + "local freed = e[1] .. ':' .. tostring(e[2] == root) .. ':' .. #rec.timers\n"
                + "local count = #rec.events\n"
                + "rec:advance(60)\n"
                + "return freed .. ':' .. (#rec.events - count) .. ':' .. #rec.forgotten", "passersby-free");
        // o grupo raiz sai e nenhuma pausa dispara depois dele; os 4 nodes (raiz, lfos, voz, reverb) sao esquecidos
        assertEquals("n_free:true:0:0:4", result);
    }

    // ------------------------------------------------------------------------------------ polls

    /** Nomes das polls que o Engine_Passersby.sc original registra, na ordem do alloc. */
    private static java.util.List<String> originalPollNames() throws Exception {
        java.util.List<String> names = new java.util.ArrayList<String>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("addPoll\\(name: \"([A-Za-z0-9_]+)\"")
                .matcher(read("tools/engine-lab/sources/passersby/lib/Engine_Passersby.sc"));
        while (m.find()) names.add(m.group(1));
        return names;
    }

    @Test public void declaresTheEightPollsOfTheOriginalEngineWithTheirNeutralValues() throws Exception {
        java.util.List<String> original = originalPollNames();
        assertEquals(8, original.size());
        String text = lua("local out = {}\n"
                + "for _, poll in ipairs(engines.poll_declarations(inst.spec)) do out[#out + 1] = poll.name .. '=' .. poll.value end\n"
                + "return table.concat(out, ',')", "passersby-polls");
        // As oito saidas de modulacao do lfos (a 0, a razao de frequencia, nao tem poll); peakMulMod e um multiplicador.
        assertEquals("waveShapeMod=0,waveFoldsMod=0,fm1AmountMod=0,fm2AmountMod=0,attackMod=0,peakMulMod=1,"
                + "decayMod=0,reverbMixMod=0", text);
        assertEquals("as polls do port devem ser as do original, na ordem", String.join(",", original),
                text.replaceAll("=[0-9.]+", ""));
    }

    @Test public void pollDeclarationsAreCopiesAndInvalidOnesKeepTheEngineFromStarting() throws Exception {
        String result = lua("local list = engines.poll_declarations(inst.spec)\n"
                + "list[1].value = 99\n"
                + "list[#list + 1] = {name = 'extra', value = 1}\n"
                + "local again = engines.poll_declarations(inst.spec)\n"
                + "local function start_with(polls)\n"
                + "  local spec = {}\n"
                + "  for k, v in pairs(engines.find('Passersby')) do spec[k] = v end\n"
                + "  spec.polls = polls\n"
                + "  local started, why = engines.start(spec, recorder.new().backend)\n"
                + "  return started and 'started' or why\n"
                + "end\n"
                + "return table.concat({\n"
                + "  tostring(again[1].value) .. '/' .. #again,\n"
                + "  start_with({{'ok', 0}}),\n"
                + "  start_with({{'', 0}}),\n"
                + "  start_with({{'dup', 0}, {'dup', 1}}),\n"
                + "  start_with({{'nan', 0 / 0}}),\n"
                + "  start_with({{'text', 'x'}}),\n"
                + "  start_with({'solto'}),\n"
                + "  tostring(select('#', engines.poll_declarations({}))) .. '/' .. #engines.poll_declarations({}),\n"
                + "  select(2, engines.poll_declarations({polls = 5})),\n"
                + "}, '|')", "passersby-poll-copy");
        assertEquals("0/8|started|poll invalida na posicao 1|poll invalida na posicao 2|poll invalida na posicao 1"
                + "|poll invalida na posicao 1|poll invalida na posicao 1|1/0|polls invalidas", result);
    }

    // ------------------------------------------------------------------------------------ argumentos

    @Test public void integerCommandsTruncateAndFloatCommandsKeepTheirValue() throws Exception {
        String result = lua("call('envType', 1.9)\n"
                + "local env = last()[3].envType\n"
                + "call('lfoShape', 2.7)\n"
                + "local shape = last()[3].lfoShape\n"
                + "call('lfoToPeakAmount', 0.25)\n"
                + "local amount = last()[3].lfoToPeakAmount\n"
                + "local target = last()[2]\n"
                + "return env .. ':' .. shape .. ':' .. amount .. ':' .. tostring(target == nodes.lfos)", "passersby-args");
        assertEquals("1:2:0.25:true", result);
    }

    @Test public void invalidArgumentsDropTheCommandInsteadOfSendingGarbage() throws Exception {
        String result = lua("local before = #rec.events\n"
                + "local a = inst:call('noteOn', {1, 'abc', 0.5})\n"
                + "local b = inst:call('noteOn', {1, 220})\n"
                + "local c = inst:call('amp', {math.huge})\n"
                + "local d = inst:call('noteOff', {'abc'})\n"
                + "return tostring(a) .. tostring(b) .. tostring(c) .. tostring(d) .. ':' .. (#rec.events - before) .. ':' .. stack()"
                + " .. ':' .. #rec.timers", "passersby-invalid");
        assertEquals("falsefalsefalsefalse:0::0", result);
    }
}
