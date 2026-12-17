package org.nornsmobile.app;

import org.junit.Test;
import org.luaj.vm2.Globals;
import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;
import org.luaj.vm2.lib.OneArgFunction;

import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.*;
import static org.nornsmobile.app.EngineLayerSupport.read;

/**
 * O script REAL do Passersby (markwheeler/passersby, commit fixo baixado pelo CI em app/build/compatibility-scripts)
 * rodando sobre o codigo de producao do app: require/include, carregador de scripts (_norns.load_script e
 * norns.script.run, que chama o init() antes de a engine terminar de carregar), camada de engines com polls,
 * paramset/controlspec/formatters, ui, musicutil, graph e envgraph de lib/, midi.to_msg e o recorder de OSC.
 * So a tela, o metro, o midi/grid fisicos e o sistema de arquivos sao dubles (script_host.lua).
 *
 * Existe porque no S10 o script falhou em duas etapas seguidas (modulo 'graph' ausente; depois poll.set devolvendo nil
 * para as polls de modulacao) e cada tentativa custa um APK novo: o que o dispositivo vai exigir tem de aparecer aqui.
 */
public class PassersbyScriptCompatibilityTest {
    private static final String ROOT = "app/build/compatibility-scripts/passersby/";
    private static final String ASSETS = "app/src/main/assets/";

    private static String between(String text, String from, String until, String what) {
        int start = text.indexOf(from);
        assertTrue("trecho '" + what + "' nao encontrado no boot.lua", start >= 0);
        int end = text.indexOf(until, start + from.length());
        assertTrue("fim do trecho '" + what + "' nao encontrado no boot.lua", end > start);
        return text.substring(start, end);
    }

    /** Os nomes que LuaHost registra em screen (o app so tem estes). */
    private static LuaTable screenNames() throws IOException {
        String host = read("app/src/main/java/org/nornsmobile/app/LuaHost.java");
        String block = between(host, "SCREEN_NAMES = {", "};", "SCREEN_NAMES");
        Matcher m = Pattern.compile("\"([a-z_]+)\"").matcher(block);
        LuaTable names = new LuaTable();
        while (m.find()) names.insert(0, LuaValue.valueOf(m.group(1)));
        assertTrue("LuaHost.SCREEN_NAMES deveria ter dezenas de nomes", names.length() > 40);
        return names;
    }

    /** Globals com o ciclo de engines de producao, o carregador de scripts de producao e o host de teste. */
    private static Globals boot() throws Exception {
        final String bootLua = read(ASSETS + "lua/boot.lua");
        final Globals g = EngineLayerLifecycleTest.runtime();
        NornsStringFormat.install(g);

        g.set("SCREEN_NAMES", screenNames());
        LuaTable files = new LuaTable();
        files.set("/dust/code/passersby/passersby.lua", read(ROOT + "passersby.lua"));
        files.set("/dust/code/passersby/lib/passersby_engine.lua", read(ROOT + "lib/passersby_engine.lua"));
        g.set("FILES", files);
        g.set("ASSETS", new OneArgFunction() {
            @Override public LuaValue call(LuaValue path) {
                try {
                    return LuaValue.valueOf(read(ASSETS + path.checkjstring()));
                } catch (IOException | AssertionError e) {
                    return LuaValue.NIL;
                }
            }
        });

        // Variaveis que o boot.lua cria antes destes trechos.
        g.load("_path = {dust = '/dust/', home = '/dust/', code = '/dust/code/', data = '/dust/data/',\n"
                + "  audio = '/dust/audio/', tape = '/dust/audio/tape/'}\n"
                + "_norns = {}\n"
                + "norns = {state = {name = '', shortname = '', path = '', lib = '', data = ''}, script = {}}\n"
                + "midi = {}\n", "script-prefix.lua").call();

        // safe e noop sao locais do boot.lua: ficam locais neste trecho (que o require/include e o carregador usam) e
        // tambem globais, para as fatias do ciclo de engines (que acham `safe` como global) usarem a de producao.
        String chunk = between(bootLua, "local function safe(f, ...)", "\n-- =====", "safe") + "\n_G.safe = safe\n"
                + "local function noop() end\n_G.noop = noop\n"
                + between(bootLua, "-- ===================================================================== require / include\n",
                        "-- ===================================================================== io / os (sandbox)", "require/include")
                + between(bootLua, "function _norns.load_script(path)", "-- >>> compat-patches", "_norns.load_script")
                + between(bootLua, "-- >>> compat-patches", "-- <<< compat-patches\n", "compat-patches") + "-- <<< compat-patches\n"
                + between(bootLua, "norns.script.run = function()", "norns.script.clear = function()", "norns.script.run")
                + between(bootLua, "function midi.to_msg(data)", "midi.add = function() end", "midi.to_msg");
        g.load(chunk, "production-script-loader.lua").call();
        g.load(read("app/src/test/resources/lua/script_host.lua"), "script_host.lua").call();
        return g;
    }

    private static String lua(Globals g, String body, String name) {
        return g.load(body + "\nreturn 'ok'", name + ".lua").call().tojstring();
    }

    private static void run(String name, String body) throws Exception {
        Globals g = boot();
        assertEquals("ok", lua(g, body, name));
    }

    /** Roda o script como o app (init antes do fim da carga), termina a carga da engine e nomeia os nodes. */
    private static final String START = ""
            + "assert(run_script() == true, table.concat(error_logs, ' // '))\n"
            + "assert(#error_logs == 0, table.concat(error_logs, ' // '))\n"
            + "complete_load()\n"
            + "assert(engine._native_state == 'native', tostring(engine._native_state) .. ' ' .. table.concat(logs, ' // '))\n"
            + "assert(#error_logs == 0, table.concat(error_logs, ' // '))\n"
            + "nodes = engine_nodes()\n";

    // ------------------------------------------------------------------------------------ arranque

    @Test public void theRealScriptStartsThroughTheProductionLoaderAndTheNativeEngineComesUp() throws Exception {
        run("passersby-start", START
                + "assert(engine.name == 'Passersby' and loaded_synthdef == 'Passersby.scsyndef', tostring(loaded_synthdef))\n"
                + "assert(engine._layer_instance ~= nil and selected_engine == 'none', 'a engine Java nao pode ficar com o som')\n"
                + "assert(params.count == 36, 'o script monta 36 parametros: ' .. params.count)\n"
                // as oito polls de modulacao pedidas no init estao iniciadas (inertes)
                + "assert(#poll._instances == 8 and #poll.list_names() == 16)\n"
                + "for _, instance in ipairs(poll._instances) do assert(instance._running and instance.engine, instance.name) end\n"
                // MIDI, grid e as duas rotinas de tela ficam armadas
                + "assert(type(midi_devices[1].event) == 'function' and type(grid_devices[1].key) == 'function')\n"
                + "assert(#metros == 2 and metros[2].is_running and metros[2].time > 0.01 and metros[2].time < 0.2)\n"
                // os comandos do init esperaram a carga e foram aplicados com os valores do script (params:bang)
                + "assert(control_count(nodes.voice, 'glide') >= 1 and control_count(nodes.lfos, 'drift') >= 1)\n"
                + "assert(last_control(nodes.voice, 'fm1Ratio') == 0.66 and last_control(nodes.voice, 'fm2Ratio') == 3.3)\n"
                + "assert(last_control(nodes.voice, 'envType') == 0 and last_control(nodes.reverb, 'mix') == 0)\n"
                + "assert(params_changed >= 1, 'norns.script.run avisa o app de que os parametros mudaram')");
    }

    @Test public void reloadingTheScriptReplacesTheEngineInstanceAndKeepsItsPolls() throws Exception {
        run("passersby-reload", START
                + "local first_voice = nodes.voice\n"
                + "local first_instance = engine._layer_instance\n"
                + "assert(run_script() == true, table.concat(error_logs, ' // '))\n"
                + "assert(#poll.list_names() == 16 and engine._layer_instance == nil, 'a engine antiga sai ao recarregar')\n"
                + "complete_load()\n"
                + "assert(engine._native_state == 'native' and engine._layer_instance ~= nil)\n"
                + "assert(engine._layer_instance ~= first_instance and #error_logs == 0, table.concat(error_logs, ' // '))\n"
                + "assert(#poll.list_names() == 16 and #sent('/s_new') == 6, 'duas instancias de tres nodes: ' .. #sent('/s_new'))\n"
                + "assert(#sent('/n_free') >= 1, 'o grupo raiz da primeira instancia tem de ser liberado')\n"
                + "local second = sent('/s_new')[5].args[2]\n"
                + "assert(second ~= first_voice)\n"
                + "send_midi({0x90, 60, 100})\n"
                + "assert(last_control(second, 'freq') ~= nil and last_control(first_voice, 'freq') == nil, 'a nota vai para a engine nova')");
    }

    // ------------------------------------------------------------------------------------ tela

    @Test public void everyPageAndTabRedrawsFromTheRefreshMetroWithTheirOwnLabelsAndGraphs() throws Exception {
        run("passersby-pages", START
                + "local expected = {'Wave|FM', 'LPG|Reverb', 'LFO|Targets', 'Fate|Drift'}\n"
                + "for page = 1, 4 do\n"
                + "  for tab = 1, 2 do\n"
                + "    frame()\n"
                + "    local label = 'pagina ' .. page .. ' aba ' .. tab\n"
                + "    assert(draw[1] and draw[1].op == 'clear' and draw[#draw].op == 'update', label .. ': um quadro vai de clear a update')\n"
                + "    assert(string.find(drawn_text(), expected[page], 1, true), label .. ': ' .. drawn_text())\n"
                + "    assert(draw_count('line') > 0 or draw_count('curve') > 0, label .. ': sem grafico')\n"
                + "    assert(#error_logs == 0, label .. ': ' .. table.concat(error_logs, ' // '))\n"
                + "    key(3, 1)\n"
                + "  end\n"
                + "  key(2, 1)\n"
                + "end\n"
                // key(2) da a volta: depois de quatro paginas esta de novo na primeira
                + "frame()\n"
                + "assert(string.find(drawn_text(), 'Wave|FM', 1, true), drawn_text())\n"
                // o encoder 1 tambem troca de pagina, e sem nada sujo o metro nao redesenha
                + "enc(1, 1)\n"
                + "frame()\n"
                + "assert(string.find(drawn_text(), 'LPG|Reverb', 1, true), drawn_text())\n"
                + "frame()\n"
                + "assert(#draw == 0, 'sem mudanca nao ha redesenho: ' .. #draw)");
    }

    // ------------------------------------------------------------------------------------ encoders e parametros

    @Test public void theEncodersMoveTheParametersAndEveryChangeReachesTheEngine() throws Exception {
        run("passersby-encoders", START
                + "local voice, lfos, reverb = nodes.voice, nodes.lfos, nodes.reverb\n"
                // pagina 1 (Wave | FM)
                + "nudge(2, 'wave_shape', voice, 'waveShape')\n"
                + "nudge(3, 'wave_folds', voice, 'waveFolds')\n"
                + "key(3, 1)\n"
                + "nudge(2, 'fm_low_amount', voice, 'fm1Amount')\n"
                + "nudge(3, 'fm_high_amount', voice, 'fm2Amount')\n"
                // pagina 2 (LPG | Reverb): com o envelope LPG os encoders mexem em peak e decay
                + "key(2, 1)\n"
                + "assert(params:get('env_type') == 1)\n"
                + "nudge(2, 'peak', voice, 'peak')\n"
                + "nudge(3, 'decay', voice, 'decay')\n"
                + "key(3, 1)\n"
                + "nudge(3, 'reverb_mix', reverb, 'mix')\n"
                // o tipo de envelope e uma opcao 1-2 que o engine recebe como 0-1; no Sustain o encoder 2 mexe no attack
                + "params:set('env_type', 2)\n"
                + "assert(last_control(voice, 'envType') == 1)\n"
                + "key(3, 1)\n"
                + "frame()\n"
                + "nudge(2, 'attack', voice, 'attack')\n"
                // pagina 3 (LFO | Targets)
                + "key(2, 1)\n"
                + "nudge(2, 'lfo_shape', lfos, 'lfoShape', function(value) return value - 1 end)\n"
                + "nudge(3, 'lfo_freq', lfos, 'lfoFreq')\n"
                + "key(3, 1)\n"
                + "enc(2, 1)\n"            // segundo destino da lista: wave shape
                + "nudge(3, 'lfo_to_wave_shape_amount', lfos, 'lfoToWaveShapeAmount')\n"
                // pagina 4 (Fate | Drift)
                + "key(2, 1)\n"
                + "nudge(3, 'drift', lfos, 'drift')\n"
                + "frame()\n"
                + "assert(#error_logs == 0, table.concat(error_logs, ' // '))");
    }

    @Test public void theLfoTargetListScrollsAndEachRowDrivesItsOwnAmount() throws Exception {
        run("passersby-lfo-targets", START
                + "local lfos = nodes.lfos\n"
                + "key(2, 1)\n"
                + "key(2, 1)\n"
                + "key(3, 1)\n"
                + "local rows = {\n"
                + "  {'lfo_to_freq_amount', 'lfoToFreqAmount'}, {'lfo_to_wave_shape_amount', 'lfoToWaveShapeAmount'},\n"
                + "  {'lfo_to_wave_folds_amount', 'lfoToWaveFoldsAmount'}, {'lfo_to_fm_low_amount', 'lfoToFm1Amount'},\n"
                + "  {'lfo_to_fm_high_amount', 'lfoToFm2Amount'}, {'lfo_to_attack_amount', 'lfoToAttackAmount'},\n"
                + "  {'lfo_to_peak_amount', 'lfoToPeakAmount'}, {'lfo_to_decay_amount', 'lfoToDecayAmount'},\n"
                + "  {'lfo_to_reverb_mix_amount', 'lfoToReverbMixAmount'}}\n"
                + "for i, row in ipairs(rows) do\n"
                + "  nudge(3, row[1], lfos, row[2])\n"
                + "  frame()\n"
                + "  assert(#error_logs == 0, row[1] .. ': ' .. table.concat(error_logs, ' // '))\n"
                + "  enc(2, 1)\n"
                + "end");
    }

    // ------------------------------------------------------------------------------------ MIDI e grid

    @Test public void midiNotesBendAndPressureBecomeVoiceControlsAndFilterByChannel() throws Exception {
        run("passersby-midi", START
                + "local voice = nodes.voice\n"
                + "local from = #osc + 1\n"
                + "send_midi({0x90, 60, 100})\n"
                // a voz acorda (n_run 1) e so entao recebe o gate, a frequencia da nota e a velocity 0-1
                + "assert(osc[from].path == '/n_run' and osc[from].args[1] == voice and osc[from].args[2] == 1, osc_dump(from))\n"
                + "assert(osc[from + 1].path == '/n_set' and last_control(voice, 'gate') == 1, osc_dump(from))\n"
                + "assert(math.abs(last_control(voice, 'freq') - 261.6255653) < 1e-4, last_control(voice, 'freq'))\n"
                + "assert(math.abs(last_control(voice, 'vel') - 100 / 127) < 1e-9)\n"
                // a nota acende o indicador de entrada: o proximo quadro redesenha
                + "frame()\n"
                + "assert(#draw > 0 and #error_logs == 0, table.concat(error_logs, ' // '))\n"
                // bend de +1 semitom (14 bits: 0 + 96 * 128 = 12288, com a faixa padrao de 2 semitons)
                + "send_midi({0xE0, 0, 96})\n"
                + "assert(math.abs(last_control(voice, 'pitchBendRatio') - 2 ^ (1 / 12)) < 1e-9, last_control(voice, 'pitchBendRatio'))\n"
                + "send_midi({0xE0, 0, 64})\n"           // centro
                + "assert(math.abs(last_control(voice, 'pitchBendRatio') - 1) < 1e-9)\n"
                + "send_midi({0xD0, 64})\n"
                + "assert(math.abs(last_control(voice, 'pressure') - 64 / 127) < 1e-9)\n"
                + "send_midi({0x80, 60, 0})\n"
                + "assert(last_control(voice, 'gate') == 0)\n"
                // note on com velocity 0 e note off
                + "send_midi({0x90, 62, 90})\n"
                + "assert(last_control(voice, 'gate') == 1)\n"
                + "send_midi({0x90, 62, 0})\n"
                + "assert(last_control(voice, 'gate') == 0)\n"
                // canal 2 so: o canal 1 e ignorado, o 2 toca
                + "params:set('midi_channel', 3)\n"
                + "local count = #osc\n"
                + "send_midi({0x90, 64, 100})\n"
                + "assert(#osc == count, 'canal 1 tem de ser ignorado: ' .. osc_dump(count + 1))\n"
                + "send_midi({0x91, 64, 100})\n"
                + "assert(#osc > count and last_control(voice, 'gate') == 1)\n"
                + "send_midi({0x81, 64, 0})\n"
                // trocar o dispositivo religa o callback na porta nova e solta a antiga
                + "params:set('midi_channel', 1)\n"
                + "params:set('midi_device', 2)\n"
                + "assert(midi_devices[1].event == nil and type(midi_devices[2].event) == 'function')\n"
                + "count = #osc\n"
                + "send_midi({0x90, 67, 100}, 2)\n"
                + "assert(#osc > count and math.abs(last_control(voice, 'freq') - 391.9954359) < 1e-4)");
    }

    @Test public void gridKeysPlayNotesAndLightTheirOwnLed() throws Exception {
        run("passersby-grid", START
                + "local voice = nodes.voice\n"
                + "local from = #osc + 1\n"
                + "press_grid(1, 7, 1)\n"                  // nota (7 - 7) * 5 + 1 + 33 = 34
                + "assert(osc[from].path == '/n_run' and last_control(voice, 'gate') == 1, osc_dump(from))\n"
                + "assert(math.abs(last_control(voice, 'freq') - 58.2704702) < 1e-4, last_control(voice, 'freq'))\n"
                + "assert(math.abs(last_control(voice, 'vel') - 0.8) < 1e-9)\n"
                + "local last = #grid_calls\n"
                + "assert(grid_calls[last - 1][1] == 'led' and grid_calls[last - 1][2] == 1 and grid_calls[last - 1][3] == 7\n"
                + "  and grid_calls[last - 1][4] == 15 and grid_calls[last][1] == 'refresh')\n"
                + "press_grid(1, 7, 0)\n"
                + "assert(last_control(voice, 'gate') == 0)\n"
                + "last = #grid_calls\n"
                + "assert(grid_calls[last - 1][1] == 'led' and grid_calls[last - 1][4] == 0 and grid_calls[last][1] == 'refresh')\n"
                // limites: a tecla mais alta e a mais baixa continuam dentro de 0-127
                + "press_grid(16, 1, 1)\n"
                + "assert(math.abs(last_control(voice, 'freq') - 440 * 2 ^ ((79 - 69) / 12)) < 1e-3, last_control(voice, 'freq'))\n"
                + "press_grid(16, 1, 0)\n"
                + "frame()\n"
                + "assert(#error_logs == 0, table.concat(error_logs, ' // '))");
    }

    // ------------------------------------------------------------------------------------ dados e falhas

    @Test public void throwingTheDiceRandomizesEveryParameterAndTheEngineFollows() throws Exception {
        run("passersby-dice", START
                + "math.randomseed(7)\n"
                + "local voice, lfos, reverb = nodes.voice, nodes.lfos, nodes.reverb\n"
                + "key(2, 1) key(2, 1) key(2, 1)\n"            // pagina 4 (Fate | Drift)
                + "frame()\n"
                + "assert(string.find(drawn_text(), 'Fate', 1, true))\n"
                + "local ids = {'wave_shape', 'wave_folds', 'fm_low_amount', 'fm_high_amount', 'attack', 'peak', 'decay', 'reverb_mix',\n"
                + "  'lfo_freq', 'lfo_to_wave_shape_amount', 'lfo_to_peak_amount'}\n"
                + "local before = {}\n"
                + "for _, id in ipairs(ids) do before[id] = params:get(id) end\n"
                + "local sent_before = control_count(voice, 'waveShape')\n"
                + "enc(2, 20)\n"                                // joga os dados: a velocidade do arremesso vai ao maximo
                + "local frames = 0\n"
                + "while control_count(voice, 'waveShape') == sent_before and frames < 60 do frame(); frames = frames + 1 end\n"
                + "assert(control_count(voice, 'waveShape') > sent_before, 'os dados nunca chegaram a randomizar (' .. frames .. ' quadros)')\n"
                + "assert(#error_logs == 0, table.concat(error_logs, ' // '))\n"
                + "local changed = 0\n"
                + "for _, id in ipairs(ids) do if params:get(id) ~= before[id] then changed = changed + 1 end end\n"
                + "assert(changed >= 5, 'os dados mudaram so ' .. changed .. ' parametros')\n"
                // o que o engine recebeu e exatamente o que os parametros dizem agora
                + "assert(math.abs(last_control(voice, 'waveShape') - params:get('wave_shape')) < 1e-9)\n"
                + "assert(math.abs(last_control(voice, 'peak') - params:get('peak')) < 1e-9)\n"
                + "assert(math.abs(last_control(reverb, 'mix') - params:get('reverb_mix')) < 1e-9)\n"
                + "assert(math.abs(last_control(lfos, 'lfoFreq') - params:get('lfo_freq')) < 1e-9)\n"
                + "assert(last_control(voice, 'envType') == params:get('env_type') - 1)\n"
                + "assert(last_control(lfos, 'lfoShape') == params:get('lfo_shape') - 1)");
    }

    @Test public void withoutTheNativeServerTheScriptStillRunsSilentlyInsteadOfCrashing() throws Exception {
        run("passersby-no-server", ""
                + "server_running = false\n"
                + "assert(run_script() == true, 'o init nao pode quebrar por falta do servidor: ' .. table.concat(error_logs, ' // '))\n"
                + "assert(engine._native_state == 'unavailable' and engine._layer_instance == nil)\n"
                + "assert(#poll.list_names() == 16, 'as polls continuam: o script ja pediu poll.set no init')\n"
                + "assert(selected_engine == 'none' and #java_commands == 0, 'sem PolyPerc no lugar')\n"
                + "frame()\n"
                + "assert(draw[1].op == 'clear' and draw[#draw].op == 'update', 'a tela segue funcionando')\n"
                + "key(2, 1) key(3, 1) enc(2, 3) enc(3, -2)\n"
                + "send_midi({0x90, 60, 100})\n"
                + "press_grid(1, 7, 1)\n"
                + "frame()\n"
                + "assert(#osc == 0, 'sem servidor nada vai ao OSC: ' .. osc_dump())");
    }
}
