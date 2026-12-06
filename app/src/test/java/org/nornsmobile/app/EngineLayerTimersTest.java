package org.nornsmobile.app;

import org.junit.Test;
import org.luaj.vm2.Globals;
import org.luaj.vm2.LuaValue;

import static org.junit.Assert.*;
import static org.nornsmobile.app.EngineLayerSupport.*;

/**
 * O agendamento da camada de engines (Runtime:after / Runtime:cancel / close). A primeira parte roda sobre o gravador
 * dos testes, que dispara os temporizadores em ordem ao avançar o relógio; a segunda liga a camada ao agendador REAL
 * do boot.lua (sched_add, sched_remove e _norns.tick fatiados do arquivo de produção), que é quem faz a pausa da voz
 * do Passersby acontecer no app: lá o tempo é absoluto, os temporizadores vencidos saem da fila antes de a primeira
 * chamada rodar, e um metro do script pode chamar noteOn no mesmo ciclo em que a pausa vence.
 */
public class EngineLayerTimersTest {
    private static final String RECORDER = ""
            + "local rec = recorder.new()\n"
            + "local rt = engines.runtime(rec.backend)\n"
            + "local fired = {}\n"
            + "local function mark(name) return function() fired[#fired + 1] = name .. '@' .. rec.time end end\n";

    private static String lua(String body, String name) throws Exception {
        Globals g = runtime();
        LuaValue result = g.load(RECORDER + body, name + ".lua").call();
        return result.tojstring();
    }

    // ------------------------------------------------------------------------------------ gravador

    @Test public void timersFireOnceEachAtTheirOwnInstantInDueOrder() throws Exception {
        String result = lua("rt:after(3, mark('a'))\n"
                + "rt:after(1, mark('b'))\n"
                + "rec:advance(0.5)\n"
                + "local none = #fired\n"
                + "rec:advance(0.6)\n"
                + "local first = table.concat(fired, ',')\n"
                + "rec:advance(10)\n"
                + "return none .. ' ' .. first .. ' ' .. table.concat(fired, ',') .. ' ' .. #rec.timers", "timers-order");
        assertEquals("0 b@1 b@1,a@3 0", result);
    }

    @Test public void cancelUndoesAPendingTimerExactlyOnce() throws Exception {
        String result = lua("local timer = rt:after(2, mark('x'))\n"
                + "local pending = #rec.timers\n"
                + "local first = rt:cancel(timer)\n"
                + "local second = rt:cancel(timer)\n"
                + "rec:advance(5)\n"
                + "return pending .. ' ' .. tostring(first) .. ' ' .. tostring(second) .. ' ' .. #fired .. ' ' .. #rec.timers", "timers-cancel");
        assertEquals("1 true false 0 0", result);
    }

    @Test public void cancelIgnoresNilAndTimersThatAlreadyFired() throws Exception {
        String result = lua("local timer = rt:after(1, mark('x'))\n"
                + "rec:advance(2)\n"
                + "return tostring(rt:cancel(nil)) .. ' ' .. tostring(rt:cancel(false)) .. ' ' .. tostring(rt:cancel(timer)) .. ' ' .. #fired",
                "timers-cancel-nil");
        assertEquals("false false false 1", result);
    }

    @Test public void aMissingOrNonFiniteDelayAndABackendWithoutASchedulerScheduleNothing() throws Exception {
        String result = lua("local results = {}\n"
                + "for _, delay in ipairs({'x', 0/0, math.huge, -math.huge}) do results[#results + 1] = tostring(rt:after(delay, mark('d'))) end\n"
                + "results[#results + 1] = tostring(rt:after(nil, mark('d')))\n"
                + "local plain = recorder.new()\n"
                + "plain.backend.after, plain.backend.cancel = nil, nil\n"
                + "local other = engines.runtime(plain.backend)\n"
                + "results[#results + 1] = tostring(other:after(1, mark('d')))\n"
                + "results[#results + 1] = tostring(other:cancel(false))\n"
                + "rec:advance(5)\n"
                + "return table.concat(results, ',') .. ' ' .. #rec.timers .. ' ' .. #fired", "timers-invalid");
        assertEquals("false,false,false,false,false,false,false 0 0", result);
    }

    @Test public void aNegativeDelayReachesTheBackendAsZeroAndFiresAtTheNextAdvance() throws Exception {
        String result = lua("rec:advance(4)\n"
                + "rt:after(-3, mark('late'))\n"
                + "local asked = rec.timers[1].delay\n"
                + "local before = #fired\n"
                + "rec:advance(0)\n"
                + "return asked .. ' ' .. before .. ' ' .. table.concat(fired, ',')", "timers-negative");
        assertEquals("0 0 late@4", result);
    }

    @Test public void aTimerThatFiresCanCancelAnotherDueAtTheSameInstantAndScheduleANewOne() throws Exception {
        String result = lua("local victim\n"
                + "rt:after(1, function()\n"
                + "  fired[#fired + 1] = 'killer'\n"
                + "  rt:cancel(victim)\n"
                + "  rt:after(1, mark('child'))\n"
                + "end)\n"
                + "victim = rt:after(1, mark('victim'))\n"
                + "rec:advance(1)\n"
                + "local first = table.concat(fired, ',')\n"
                + "rec:advance(1)\n"
                + "return first .. ' ' .. table.concat(fired, ',')", "timers-chain");
        assertEquals("killer killer,child@2", result);
    }

    @Test public void closeCancelsEveryPendingTimerWithoutFiringThemAndIsSafeToRepeat() throws Exception {
        String result = lua("rt:after(1, mark('a'))\n"
                + "rt:after(2, mark('b'))\n"
                + "local gone = rt:after(3, mark('c'))\n"
                + "rt:cancel(gone)\n"
                + "rt:close()\n"
                + "local left = #rec.timers\n"
                + "rt:close()\n"
                + "rec:advance(10)\n"
                + "return left .. ' ' .. #fired .. ' ' .. #rec.timers", "timers-close");
        assertEquals("0 0 0", result);
    }

    // ------------------------------------------------------------------------------------ agendador real do boot.lua

    private static Globals scheduler() throws Exception {
        final String boot = read("app/src/main/assets/lua/boot.lua");
        int schedStart = boot.indexOf("local timers = {}");
        int schedEnd = boot.indexOf("-- ===================================================================== SuperCollider", schedStart);
        int tickStart = boot.indexOf("function _norns.tick()");
        int tickEnd = boot.indexOf("\nend", tickStart);
        int attachStart = boot.indexOf("-- Camada de engines em Lua (lib/nornsmobile_engines)");
        int attachEnd = boot.indexOf("\nlocal function null_object(", attachStart);
        assertTrue("agendador de producao nao encontrado no boot.lua", schedStart >= 0 && schedEnd > schedStart);
        assertTrue("_norns.tick de producao nao encontrado no boot.lua", tickStart >= 0 && tickEnd > tickStart);
        assertTrue("trecho que liga a camada de engines nao encontrado", attachStart > schedEnd && attachEnd > attachStart);
        String tick = boot.substring(tickStart, tickEnd + 4).replace("function _norns.tick()", "function __tick()");

        Globals g = runtime();
        g.load("now = 0\n"
                + "last_wake = -1\n"
                + "logs = {}\n"
                + "host = {\n"
                + "  now = function() return now end,\n"
                + "  wake_at = function(value) last_wake = value end,\n"
                + "  log = function(message, is_error) logs[#logs + 1] = (is_error and 'ERRO ' or '') .. tostring(message) end,\n"
                + "}\n"
                + "util = {clamp = function(value, low, high) return math.max(low, math.min(high, value)) end}\n"
                + "safe = function(fn, ...) local ok, result = pcall(fn, ...); return ok, result end\n"
                + "noop = function() end\n"
                + "midi = nil\n"
                // o servidor falso e o gravador; o sc_api do app tem estes nomes
                + "rec = recorder.new()\n"
                + "sc_api = {group_new = rec.backend.group, new = rec.backend.synth, set = rec.backend.set, map = rec.backend.map,\n"
                + "  run = rec.backend.run, free = rec.backend.free, _forget_auto_freed = rec.backend.forget,\n"
                + "  control_set = rec.backend.control_set}\n"
                + "engine = {name = 'Passersby'}\n", "layer-scheduler-fixture.lua").call();
        LuaValue api = g.load(boot.substring(schedStart, schedEnd) + "\n" + tick + "\n" + boot.substring(attachStart, attachEnd)
                + "\nreturn {tick = __tick, pending = function() return #timers end, add = sched_add, remove = sched_remove}",
                "layer-scheduler-under-test.lua").call();
        g.set("Sched", api);
        return g;
    }

    private static final String PLAY = ""
            + "assert(engine._layer_select() and engine._layer_start(), table.concat(logs, ';'))\n"
            + "local inst = engine._layer_instance\n"
            + "local voice = inst.built.nodes.voice\n"
            + "local function call(name, ...) return assert(inst:call(name, {...}), name) end\n"
            + "local function runs(flag)\n"
            + "  local count = 0\n"
            + "  for _, e in ipairs(rec.events) do if e[1] == 'n_run' and e[2] == voice and e[3] == flag then count = count + 1 end end\n"
            + "  return count\n"
            + "end\n";

    private static String onScheduler(String body, String name) throws Exception {
        Globals g = scheduler();
        return g.load(PLAY + body, name + ".lua").call().tojstring();
    }

    @Test public void theAttachBlockPassesTheProductionSchedulerSoThePauseFiresThroughNornsTick() throws Exception {
        String result = onScheduler("now = 10\n"
                + "call('noteOn', 1, 220, 0.7)\n"
                + "call('noteOff', 1)\n"
                + "local scheduled = Sched.pending() .. ':' .. last_wake\n"
                + "now = 18.0\n"
                + "Sched.tick()\n"
                + "local early = runs(0)\n"
                + "now = 18.02\n"
                + "Sched.tick()\n"
                + "return scheduled .. ' ' .. early .. ' ' .. runs(0) .. ' ' .. Sched.pending() .. ' ' .. last_wake", "sched-pause");
        // o prazo e absoluto (10 + 8,01); o n_run 0 da criacao conta uma vez; depois do disparo a fila fica vazia
        assertEquals("1:18.01 1 2 0 -1", result);
    }

    @Test public void aNoteOnCancelsThePauseInTheProductionSchedulerAndClearsItsWakeUp() throws Exception {
        String result = onScheduler("now = 1\n"
                + "call('noteOn', 1, 220, 0.7)\n"
                + "call('noteOff', 1)\n"
                + "local pending = Sched.pending()\n"
                + "now = 5\n"
                + "call('noteOn', 2, 330, 0.7)\n"
                + "local after = Sched.pending() .. ':' .. last_wake\n"
                + "now = 60\n"
                + "Sched.tick()\n"
                + "return pending .. ' ' .. after .. ' ' .. runs(0)", "sched-cancel");
        assertEquals("1 0:-1 1", result);
    }

    @Test public void aMetroThatPlaysANoteInTheTickWhereThePauseExpiresStillWinsOverThePause() throws Exception {
        // Os dois vencem no mesmo ciclo: o agendador retira ambos da fila e roda o metro (t = 8,0) antes da pausa
        // (t = 8,01). O noteOn do metro cancela uma pausa que ja nao esta na fila; ela nao pode pausar a voz depois.
        String result = onScheduler("now = 0\n"
                + "call('noteOn', 1, 220, 0.7)\n"
                + "call('noteOff', 1)\n"
                + "Sched.add(8.0, function() call('noteOn', 2, 330, 0.7) end)\n"
                + "now = 8.5\n"
                + "Sched.tick()\n"
                + "local last = rec.events[#rec.events]\n"
                + "return runs(0) .. ' ' .. runs(1) .. ' ' .. last[1] .. ':' .. tostring(last[3].gate) .. ' ' .. Sched.pending()", "sched-race");
        assertEquals("1 2 n_set:1 0", result);
    }

    @Test public void discardingTheEngineRemovesItsPauseFromTheProductionScheduler() throws Exception {
        String result = onScheduler("now = 3\n"
                + "call('noteOn', 1, 220, 0.7)\n"
                + "call('noteOff', 1)\n"
                + "local pending = Sched.pending()\n"
                + "engine._layer_discard()\n"
                + "local count = #rec.events\n"
                + "now = 60\n"
                + "Sched.tick()\n"
                + "local last = rec.events[count]\n"
                + "return pending .. ' ' .. Sched.pending() .. ' ' .. (#rec.events - count) .. ' ' .. last[1] .. ' ' .. last_wake",
                "sched-discard");
        assertEquals("1 0 0 n_free -1", result);
    }

    @Test public void theLayerLogsNothingWhileThePauseAndTheCancelRunThroughTheProductionScheduler() throws Exception {
        String result = onScheduler("now = 0\n"
                + "call('noteOn', 1, 220, 0.7)\n"
                + "call('noteOff', 1)\n"
                + "now = 9\n"
                + "Sched.tick()\n"
                + "call('noteOn', 3, 440, 0.7)\n"
                + "call('noteOff', 3)\n"
                + "engine._layer_discard()\n"
                + "return #logs", "sched-quiet");
        assertEquals("0", result);
    }
}
