package org.nornsmobile.app;

import org.junit.Test;
import org.luaj.vm2.Globals;
import org.luaj.vm2.LuaError;
import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;
import org.luaj.vm2.lib.OneArgFunction;
import org.luaj.vm2.lib.jse.JsePlatform;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

/**
 * Ciclo de vida das engines da camada Lua dentro do boot.lua de producao: engine.load escolhe o SynthDef, espera a
 * barreira /sync, so entao cria a instancia (grupos, LFO, mixer), reaplica os comandos que chegaram durante a carga
 * e, quando algo falha, deixa a engine desativada em vez de trocar por PolyPerc. As fatias do boot.lua sao as
 * mesmas que EngineNativeLifecycleTest usa, mais o bloco real do sc_api e o trecho que liga a camada.
 */
public class EngineLayerLifecycleTest {
    private static File find(String path) {
        File file = new File(path);
        if (file.isFile()) return file;
        if (path.startsWith("app/") && new File(path.substring(4)).isFile()) return new File(path.substring(4));
        return new File("../" + path);
    }

    private static String read(String path) throws IOException {
        File file = find(path);
        assertTrue("arquivo ausente: " + path, file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static String slice(String text, int start, int end, String what) {
        assertTrue("fatia '" + what + "' nao encontrada no boot.lua", start >= 0 && end > start);
        return text.substring(start, end);
    }

    static Globals runtime() throws Exception {
        final String boot = read("app/src/main/assets/lua/boot.lua");
        int scStart = boot.indexOf("local sc_reply_backlog = {}");
        int scEnd = boot.indexOf("\n-- ===================================================================== engine\n", scStart);
        int finishStart = boot.indexOf("local function engine_finish_load(ok, generation)");
        int finishEnd = boot.indexOf("\nlocal kolor_control_names", finishStart);
        int fallbackStart = boot.indexOf("local function engine_fallback()");
        int fallbackEnd = boot.indexOf("\nlocal function engine_polyperc_note", fallbackStart);
        int pollStart = boot.indexOf("local engine_dispatch_command\n\nlocal function engine_poll_kolor_native(generation, deadline)");
        int pollEnd = boot.indexOf("\nlocal function engine_start_native(callback)", pollStart);
        int resetStart = boot.indexOf("\nfunction engine._reset_native()", pollEnd);
        int resetEnd = boot.indexOf("\nfunction engine._start_native(callback)", resetStart);
        int loadStart = boot.indexOf("\nfunction engine.load(name, cb)", resetEnd);
        int loadEnd = boot.indexOf("\nlocal function engine_registration_count", loadStart);
        int listStart = boot.indexOf("\nfunction engine.list_commands()", loadEnd);
        int listEnd = boot.indexOf("\n-- ===================================================================== stubs", listStart);
        int attachStart = boot.indexOf("-- Camada de engines em Lua (lib/nornsmobile_engines)", listEnd);
        int attachEnd = boot.indexOf("\nlocal function null_object(", attachStart);
        // O modulo poll do boot.lua (polls do sistema e as que a engine carregada declara).
        int pollModuleStart = boot.indexOf("poll = {available = true, _instances = {}}");
        int pollModuleEnd = boot.indexOf("-- Physical Android keyboard mapped to the norns keyboard module.", pollModuleStart);

        final Globals g = JsePlatform.standardGlobals();
        final LuaTable loaded = g.get("package").get("loaded").checktable();
        g.set("require", new OneArgFunction() {
            @Override public LuaValue call(LuaValue requested) {
                String name = requested.checkjstring();
                LuaValue cached = loaded.get(name);
                if (!cached.isnil()) return cached;
                String rel = name.startsWith("lib/") ? name.substring(4) : name;
                String source;
                try {
                    source = read("app/src/main/assets/lua/lib/" + rel.replace('.', '/') + ".lua");
                } catch (IOException | AssertionError e) {
                    throw new LuaError("module '" + name + "' not found");
                }
                loaded.set(name, LuaValue.TRUE);
                LuaValue result = g.load(source, "@lua/lib/" + rel + ".lua").call();
                if (!result.isnil()) loaded.set(name, result);
                return loaded.get(name);
            }
        });
        g.load(read("app/src/test/resources/lua/engine_lifecycle_host.lua"), "engine_lifecycle_host.lua").call();
        assertTrue("o ambiente de teste nao pode definir unpack: o LuaJ do app so tem table.unpack",
                g.get("unpack").isnil());

        String chunk = slice(boot, scStart, scEnd, "sc_api")
                + slice(boot, finishStart, finishEnd, "engine_finish_load")
                + slice(boot, fallbackStart, fallbackEnd, "engine_fallback")
                + slice(boot, pollStart, resetStart, "poll/start/dispatch")
                + slice(boot, resetStart + 1, resetEnd, "engine._reset_native")
                + slice(boot, resetEnd + 1, loadEnd, "engine.load")
                + slice(boot, listStart + 1, listEnd, "engine.list_commands")
                + slice(boot, attachStart, attachEnd, "attach")
                + slice(boot, pollModuleStart, pollModuleEnd, "poll module");
        g.load(chunk, "production-engine-layer-lifecycle.lua").call();
        return g;
    }

    private static void run(String name, String lua) throws Exception {
        Globals g = runtime();
        LuaValue result = g.load(lua + "\nreturn 'ok'", name + ".lua").call();
        assertEquals("ok", result.tojstring());
    }

    // ------------------------------------------------------------------------------------ carga e comandos

    @Test public void theAttachBlockWiresTheLayerHooksIntoTheEngine() throws Exception {
        run("attach",
                "assert(type(engine._layer_has) == 'function' and type(engine._layer_select) == 'function')\n"
                + "assert(type(engine._layer_start) == 'function' and type(engine._layer_discard) == 'function')\n"
                + "assert(engine._layer_has('MollyThePoly') == true and engine._layer_has('PolyPerc') == false)\n"
                + "for _, line in ipairs(logs) do assert(not string.find(line, 'indisponivel'), line) end");
    }

    @Test public void loadSelectsTheSynthDefWaitsForTheSyncFenceAndOnlyThenStartsTheEngine() throws Exception {
        run("load-fence",
                "local commands\n"
                + "assert(engine.load('MollyThePoly', function(list) commands = list end) == true)\n"
                + "assert(engine._native_state == 'loading' and engine.loaded == true)\n"
                + "assert(loaded_synthdef == 'MollyThePoly.scsyndef', tostring(loaded_synthdef))\n"
                + "assert(osc_paths() == '/sync', osc_paths())\n"
                + "assert(commands == nil, 'o callback so roda depois da barreira')\n"
                + "-- sem a resposta do servidor nada acontece\n"
                + "tick(); tick()\n"
                + "assert(engine._native_state == 'loading' and #sent('/g_new') == 0)\n"
                + "complete_load()\n"
                + "assert(engine._native_state == 'native', engine._native_state)\n"
                + "assert(selected_engine == 'none', 'o SynthCore Java fica em none: o som vem do servidor')\n"
                + "assert(osc_paths() == '/sync /g_new /g_new /s_new /s_new', osc_paths())\n"
                + "local defs = sent('/s_new')\n"
                + "assert(defs[1].args[1] == 'molly_lfo' and defs[2].args[1] == 'molly_mixer')\n"
                + "assert(commands ~= nil and #commands == 46 and commands[1] == 'noteOn' and commands[46] == 'ringModFreq')\n"
                + "assert(engine._layer_instance ~= nil and engine._layer_spec.name == 'MollyThePoly')");
    }

    @Test public void polySubLoadsThroughTheProductionLifecycleAndPlaysAVoiceWithMappedControls() throws Exception {
        run("polysub-lifecycle",
                "local commands\n"
                + "assert(engine.load('PolySub', function(list) commands = list end) == true)\n"
                + "assert(loaded_synthdef == 'PolySub.scsyndef', tostring(loaded_synthdef))\n"
                + "complete_load()\n"
                + "assert(engine._native_state == 'native' and selected_engine == 'none')\n"
                + "assert(osc_paths() == '/sync /g_new /g_new' .. string.rep(' /c_set', 21), osc_paths())\n"
                + "assert(commands ~= nil and #commands == 25 and commands[1] == 'start' and commands[4] == 'stopAll')\n"
                + "assert(engine.start(1, 220) == true)\n"
                + "local voice = sent('/s_new')[1]\n"
                + "assert(voice.args[1] == 'polysub_polySub' and control(voice, 'hz') == 220 and control(voice, 'out') == 0)\n"
                + "assert(#sent('/n_map') == 21, #sent('/n_map'))\n"
                + "local before = #osc\n"
                + "assert(engine.cut(5.5) == true)\n"
                + "assert(#osc == before + 1 and osc[#osc].path == '/c_set' and osc[#osc].args[2] == 5.5, osc_paths())\n"
                + "assert(engine.stop(1) == true and osc[#osc].path == '/n_set')\n"
                + "assert(engine.stopAll() == true and osc[#osc].path == '/n_set' and osc[#osc].args[2] == 'gate')");
    }

    @Test public void passersbyPollsExistFromTheSelectionOfTheEngineSoInitCanAskForThemWhileItLoads() throws Exception {
        run("passersby-polls",
                "assert(#poll.list_names() == 8)\n"
                + "assert(poll.set('waveShapeMod') == nil, 'sem a engine nao ha poll da engine')\n"
                + "assert(engine.load('Passersby', function() end) == true)\n"
                // norns.script.run chama o init() do script logo depois de iniciar a carga: a instancia ainda nao existe
                + "assert(engine._native_state == 'loading' and engine._layer_instance == nil)\n"
                + "local names = poll.list_names()\n"
                + "assert(#names == 16 and names[1] == 'amp_in_l' and names[9] == 'waveShapeMod' and names[16] == 'reverbMixMod',\n"
                + "  table.concat(names, ','))\n"
                + "local seen = {}\n"
                + "local wave = poll.set('waveShapeMod', function(v) seen[#seen + 1] = v end)\n"
                + "local peak = poll.set('peakMulMod', function(v) seen[#seen + 1] = 'peak=' .. v end)\n"
                + "assert(wave ~= nil and peak ~= nil and wave:start() == true and peak:start() == true,\n"
                + "  'poll.set durante a carga tem de devolver a poll')\n"
                + "complete_load()\n"
                + "assert(engine._native_state == 'native' and #poll.list_names() == 16, 'a instancia nascer nao muda o conjunto')\n"
                + "advance(30)\n"
                + "assert(#seen == 0, 'poll de evento: so a engine empurra valores, e o app nao recebe nenhum')\n"
                + "assert(wave:update() == 0 and peak:update() == 1 and seen[1] == 0 and seen[2] == 'peak=1')\n"
                + "assert(wave:stop() == true and peak:stop() == true)\n"
                + "assert(poll.set('amp_in_l') ~= nil, 'as polls do sistema continuam')\n"
                + "assert(poll.set('lfoToFreqMod') == nil, 'a engine original tambem nao tem essa')\n"
                + "poll.clear_all()\n"
                + "assert(#poll.list_names() == 16 and poll.set('decayMod') ~= nil, 'clear_all para as instancias, nao tira a engine')\n"
                + "engine._reset_native()\n"
                + "assert(#poll.list_names() == 8 and poll.set('waveShapeMod') == nil, 'liberar a engine tira as polls')\n"
                + "assert(engine.load('MollyThePoly', function() end) == true)\n"
                + "complete_load()\n"
                + "assert(#poll.list_names() == 8, 'a MollyThePoly nao declara polls')");
    }

    @Test public void passersbyPollsFollowTheSelectionOfTheEngineNotTheOutcomeOfItsLoad() throws Exception {
        run("passersby-polls-selection",
                // o script e trocado antes do /synced (_norns.cleanup chama engine._reset_native): o reset tira as polls,
                // e uma resposta atrasada da carga abandonada nao as traz de volta
                "assert(engine.load('Passersby', function() end) == true and #poll.list_names() == 16)\n"
                + "local stale_sync = sync_ids[#sync_ids]\n"
                + "engine._reset_native()\n"
                + "assert(#poll.list_names() == 8 and poll.set('waveShapeMod') == nil)\n"
                + "replies[#replies + 1] = {address = '/done', command = '/d_recv'}\n"
                + "replies[#replies + 1] = {address = '/synced', sync_id = stale_sync}\n"
                + "tick()\n"
                + "assert(#poll.list_names() == 8 and engine._layer_instance == nil, 'resposta velha nao ressuscita a engine')\n"
                // o servidor nao responde ao /sync: a engine fica desativada, mas continua selecionada. O script ja esta
                // rodando (o init vem antes), entao um poll.set tardio nao pode passar a devolver nil
                + "assert(engine.load('Passersby', function() end) == true and #poll.list_names() == 16)\n"
                + "tick()\n"
                + "clock = clock + 6\n"
                + "tick()\n"
                + "assert(engine._native_state == 'unavailable' and engine._layer_instance == nil, engine._native_state)\n"
                + "assert(#poll.list_names() == 16 and poll.set('peakMulMod') ~= nil)\n"
                + "engine._reset_native()\n"
                + "assert(#poll.list_names() == 8)\n"
                // o SynthDef nao carrega: a engine nao sobe, e o init() do script tambem nao pode quebrar por falta de polls
                + "synthdef_ok = false\n"
                + "assert(engine.load('Passersby', function() end) == true)\n"
                + "assert(engine._native_state == 'unavailable' and engine._layer_instance == nil)\n"
                + "assert(#poll.list_names() == 16 and poll.set('decayMod') ~= nil)\n"
                // trocar de engine troca o conjunto: as polls do Passersby nao vazam para a engine seguinte
                + "synthdef_ok = true\n"
                + "assert(engine.load('MollyThePoly', function() end) == true)\n"
                + "assert(#poll.list_names() == 8 and poll.set('decayMod') == nil)");
    }

    @Test public void passersbyLoadsThroughTheProductionLifecycleAndItsPauseRunsOnTheHostScheduler() throws Exception {
        run("passersby-lifecycle",
                "local commands\n"
                + "assert(engine.load('Passersby', function(list) commands = list end) == true)\n"
                + "assert(loaded_synthdef == 'Passersby.scsyndef', tostring(loaded_synthdef))\n"
                + "complete_load()\n"
                + "assert(engine._native_state == 'native' and selected_engine == 'none')\n"
                + "assert(osc_paths() == '/sync /g_new /s_new /s_new /n_run /s_new', osc_paths())\n"
                + "assert(commands ~= nil and #commands == 36 and commands[1] == 'noteOn' and commands[36] == 'drift')\n"
                + "local voice = sent('/s_new')[2]\n"
                + "assert(voice.args[1] == 'passersby_synthVoice')\n"
                + "local before = #osc\n"
                + "assert(engine.noteOn(1, 220, 0.7) == true)\n"
                + "assert(#osc == before + 2 and osc[before + 1].path == '/n_run' and osc[before + 1].args[2] == 1\n"
                + "  and osc[before + 2].path == '/n_set', osc_paths())\n"
                + "assert(engine.noteOff(1) == true)\n"
                + "assert(osc[#osc].path == '/n_set' and osc[#osc].args[2] == 'gate' and osc[#osc].args[3] == 0, osc_paths())\n"
                + "-- a pausa e um temporizador do agendador do host: so vence 8,01 s depois do gate 0\n"
                + "local waiting = #osc\n"
                + "advance(8.0)\n"
                + "assert(#osc == waiting, 'a pausa nao pode vencer antes dos 8,01 s')\n"
                + "advance(0.02)\n"
                + "assert(#osc == waiting + 1 and osc[#osc].path == '/n_run' and osc[#osc].args[1] == voice.args[2]\n"
                + "  and osc[#osc].args[2] == 0, osc_paths())\n"
                + "-- uma nota nova acorda a voz e cancela a contagem seguinte\n"
                + "assert(engine.noteOn(2, 330, 0.5) == true and osc[#osc - 1].path == '/n_run' and osc[#osc - 1].args[2] == 1)\n"
                + "assert(engine.noteOff(2) == true)\n"
                + "assert(engine.noteOn(3, 440, 0.5) == true)\n"
                + "local playing = #osc\n"
                + "advance(30)\n"
                + "assert(#osc == playing, 'o noteOn cancelou a pausa: nada mais vai ao servidor')\n"
                + "for _, line in ipairs(logs) do assert(not string.find(line, 'rro'), line) end");
    }

    @Test public void resettingTheEngineDropsItsPendingPauseSoNothingTouchesTheFreedNodes() throws Exception {
        run("passersby-reset",
                "assert(engine.load('Passersby', function() end) == true)\n"
                + "complete_load()\n"
                + "assert(engine.noteOn(1, 220, 0.7) == true and engine.noteOff(1) == true)\n"
                + "engine._reset_native()\n"
                + "assert(osc[#osc].path == '/n_free', osc_paths())\n"
                + "local after_reset = #osc\n"
                + "advance(60)\n"
                + "assert(#osc == after_reset, 'a pausa do node liberado nao pode disparar')\n"
                + "assert(#tasks == 0, 'nenhum temporizador da camada sobra no agendador')");
    }

    @Test public void commandsQueuedDuringTheLoadAreReplayedInOrderWithAllTheirArguments() throws Exception {
        run("load-pending",
                "assert(engine.load('MollyThePoly', function() end) == true)\n"
                + "assert(engine.noteOn(7, 330, 0.25) == true)\n"
                + "assert(engine.amp(0.4) == true)\n"
                + "assert(engine.noteOff(7) == true)\n"
                + "assert(#engine._native_pending == 3 and engine._native_pending[1].args[3] == 0.25)\n"
                + "assert(#sent('/g_new') == 0 and #java_commands == 0)\n"
                + "complete_load()\n"
                + "assert(engine._native_state == 'native' and #engine._native_pending == 0)\n"
                + "assert(osc_paths() == '/sync /g_new /g_new /s_new /s_new /s_new /n_set /n_set', osc_paths())\n"
                + "local voice = sent('/s_new')[3]\n"
                + "assert(voice.args[1] == 'molly_voice')\n"
                + "assert(math.abs(control(voice, 'freq') - 330) < 1e-9 and math.abs(control(voice, 'vel') - 0.475) < 1e-9)\n"
                + "local sets = sent('/n_set')\n"
                + "assert(math.abs(control(sets[1], 'amp') - 0.4) < 1e-9)\n"
                + "assert(sets[2].args[1] == voice.args[2] and control(sets[2], 'gate') == 0, 'o noteOff chega na voz criada pelo noteOn')");
    }

    @Test public void commandsReachTheServerAfterTheLoadAndNeverTheJavaSynthCore() throws Exception {
        run("commands-native",
                "assert(engine.load('MollyThePoly', function() end) == true)\n"
                + "complete_load()\n"
                + "local before = #osc\n"
                + "assert(engine.noteOn(1, 220, 1) == true)\n"
                + "assert(engine.lpFilterCutoff(900) == true)\n"
                + "assert(engine.noteOff(1) == true)\n"
                + "assert(#osc == before + 3, 'noteOn, lpFilterCutoff (grupo) e noteOff')\n"
                + "assert(engine.naoExiste(1) == false, 'comando desconhecido')\n"
                + "assert(engine.amp('abc') == false, 'argumento invalido')\n"
                + "assert(#osc == before + 3 and #java_commands == 0)");
    }

    @Test public void aCommandThatFailsInsideTheModuleIsLoggedAndDoesNotBreakTheScript() throws Exception {
        run("command-error",
                "assert(engine.load('MollyThePoly', function() end) == true)\n"
                + "complete_load()\n"
                + "engine._layer_instance.built.handlers.amp = function() error('boom') end\n"
                + "assert(engine.amp(0.5) == false)\n"
                + "local last = logs[#logs]\n"
                + "assert(string.find(last, 'engine.amp', 1, true) and string.find(last, 'boom', 1, true), last)");
    }

    // ------------------------------------------------------------------------------------ falhas

    @Test public void withoutTheServerTheEngineStaysUnavailableInsteadOfFallingBackToPolyPerc() throws Exception {
        run("no-server",
                "server_running = false\n"
                + "local calls, commands = 0, nil\n"
                + "assert(engine.load('MollyThePoly', function(list) calls = calls + 1; commands = list end) == true)\n"
                + "assert(engine._native_state == 'unavailable' and engine.loaded == false)\n"
                + "assert(selected_engine == 'none' and calls == 1 and #commands == 0 and #osc == 0)\n"
                + "assert(not engine.noteOn(1, 220, 0.5) and #java_commands == 0)\n"
                + "assert(engine._layer_instance == nil)");
    }

    @Test public void aSynthDefThatCannotBeLoadedLeavesTheEngineUnavailable() throws Exception {
        run("no-synthdef",
                "synthdef_ok = false\n"
                + "local calls = 0\n"
                + "assert(engine.load('MollyThePoly', function() calls = calls + 1 end) == true)\n"
                + "assert(engine._native_state == 'unavailable' and engine.loaded == false and calls == 1)\n"
                + "assert(selected_engine == 'none' and #osc == 0 and #java_commands == 0)");
    }

    @Test public void aFailedSynthDefReceiveDisablesTheEngineAndDropsQueuedCommands() throws Exception {
        run("load-failed",
                "local calls = 0\n"
                + "assert(engine.load('MollyThePoly', function() calls = calls + 1 end) == true)\n"
                + "assert(engine.noteOn(1, 220, 0.5) == true)\n"
                + "replies[#replies + 1] = {address = '/fail', command = '/d_recv', message = 'corrupto'}\n"
                + "replies[#replies + 1] = {address = '/synced', sync_id = sync_ids[#sync_ids]}\n"
                + "tick()\n"
                + "assert(engine._native_state == 'unavailable' and engine.loaded == false and calls == 1)\n"
                + "assert(#sent('/g_new') == 0 and #sent('/s_new') == 0 and #engine._native_pending == 0)\n"
                + "assert(selected_engine == 'none' and #java_commands == 0)");
    }

    @Test public void aServerThatNeverAnswersTheSyncTimesOutAndDisablesTheEngine() throws Exception {
        run("timeout",
                "local calls = 0\n"
                + "assert(engine.load('MollyThePoly', function() calls = calls + 1 end) == true)\n"
                + "tick()           -- primeira consulta: o prazo de 5 s comeca aqui\n"
                + "assert(engine._native_state == 'loading')\n"
                + "clock = clock + 6\n"
                + "tick()\n"
                + "assert(engine._native_state == 'unavailable' and engine.loaded == false and calls == 1)\n"
                + "assert(#sent('/g_new') == 0 and #java_commands == 0)\n"
                + "local last = logs[#logs]\n"
                + "assert(string.find(last, 'timeout', 1, true) or string.find(last, 'indispon', 1, true), last)");
    }

    @Test public void aModuleThatCannotCreateItsNodesDisablesTheEngine() throws Exception {
        run("start-fails",
                "fail_paths['/g_new'] = true\n"
                + "local calls = 0\n"
                + "assert(engine.load('MollyThePoly', function() calls = calls + 1 end) == true)\n"
                + "complete_load()\n"
                + "assert(engine._native_state == 'unavailable' and engine.loaded == false and calls == 1)\n"
                + "assert(engine._layer_instance == nil and #engine._native_pending == 0)\n"
                + "assert(selected_engine == 'none' and #java_commands == 0)");
    }

    @Test public void aBrokenModuleDisablesOnlyThatEngine() throws Exception {
        run("broken-module",
                "package.loaded['nornsmobile_engines/molly'] = function() error('modulo quebrado') end\n"
                + "local calls = 0\n"
                + "assert(engine.load('MollyThePoly', function() calls = calls + 1 end) == true)\n"
                + "assert(engine._native_state == 'unavailable' and engine.loaded == false and calls == 1)\n"
                + "local reported = false\n"
                + "for _, line in ipairs(logs) do if string.find(line, 'modulo quebrado', 1, true) then reported = true end end\n"
                + "assert(reported, 'o erro do modulo tem de aparecer no log')\n"
                + "-- as demais engines nativas continuam funcionando\n"
                + "assert(engine.load('TestSine', function() end) == true and engine._native_state == 'loading')");
    }

    @Test public void enginesTheAppDoesNotHaveStillStayUnavailableWithoutPolyPerc() throws Exception {
        run("unknown-engine",
                "local commands\n"
                + "assert(engine.load('NoSuchEngine', function(list) commands = list end) == false)\n"
                + "assert(engine._native_state == 'unavailable' and engine.loaded == false and selected_engine == 'none')\n"
                + "assert(engine._layer_spec == nil and #osc == 0 and #java_commands == 0)");
    }

    // ------------------------------------------------------------------------------------ troca de engine / reset

    @Test public void resetFreesTheEngineGroupAndForgetsEveryNode() throws Exception {
        run("reset",
                "assert(engine.load('MollyThePoly', function() end) == true)\n"
                + "complete_load()\n"
                + "assert(engine.noteOn(1, 220, 0.5) == true)\n"
                + "local root = sent('/g_new')[1].args[1]\n"
                + "assert(sc.owns_node(root) and sc.owns_node(sent('/s_new')[3].args[2]))\n"
                + "engine._reset_native()\n"
                + "local frees = sent('/n_free')\n"
                + "assert(#frees == 1 and frees[1].args[1] == root, 'so o grupo raiz e liberado: o servidor leva os filhos')\n"
                + "assert(not sc.owns_node(root) and not sc.owns_node(sent('/s_new')[3].args[2]))\n"
                + "assert(engine._layer_instance == nil and engine._layer_spec == nil and engine._registered_commands == nil)\n"
                + "assert(engine._native_state == 'java' and #engine.list_commands() == 0)");
    }

    @Test public void loadingAnotherEngineReleasesTheLayerEngineFirst() throws Exception {
        run("switch",
                "assert(engine.load('MollyThePoly', function() end) == true)\n"
                + "complete_load()\n"
                + "local root = sent('/g_new')[1].args[1]\n"
                + "assert(engine.load('PolyPerc', function() end) == true)\n"
                + "assert(#sent('/n_free') == 1 and sent('/n_free')[1].args[1] == root)\n"
                + "assert(engine._layer_instance == nil and engine._layer_spec == nil)\n"
                + "assert(loaded_synthdef == 'PolyPerc.scsyndef' and engine._native_state == 'loading')");
    }

    @Test public void loadingTheSameEngineAgainReplacesTheInstance() throws Exception {
        run("reload",
                "assert(engine.load('MollyThePoly', function() end) == true)\n"
                + "complete_load()\n"
                + "local first_root = sent('/g_new')[1].args[1]\n"
                + "assert(engine.load('MollyThePoly', function() end) == true)\n"
                + "complete_load()\n"
                + "assert(#sent('/n_free') == 1 and sent('/n_free')[1].args[1] == first_root)\n"
                + "local second_root = sent('/g_new')[3].args[1]\n"
                + "assert(second_root ~= first_root and sc.owns_node(second_root) and not sc.owns_node(first_root))\n"
                + "assert(engine._native_state == 'native' and engine.noteOn(1, 220, 0.5) == true)");
    }

    @Test public void staleReplyFromAResetLoadCannotStartTheEngine() throws Exception {
        run("stale",
                "assert(engine.load('MollyThePoly', function() end) == true)\n"
                + "local stale_sync = sync_ids[#sync_ids]\n"
                + "engine._reset_native()\n"
                + "replies[#replies + 1] = {address = '/done', command = '/d_recv'}\n"
                + "replies[#replies + 1] = {address = '/synced', sync_id = stale_sync}\n"
                + "tick()\n"
                + "assert(#sent('/g_new') == 0 and engine._layer_instance == nil and engine._native_state == 'java')");
    }
}
