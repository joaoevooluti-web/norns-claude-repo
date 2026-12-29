package org.nornsmobile.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/** APIs do norns que scripts reais usam ao abrir, exercitadas sobre o boot.lua de producao (ScriptRunner). */
public class ScriptApiCompatibilityTest {

    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    private ScriptRunner.Report run(String body) throws IOException {
        File dust = new File(folder.newFolder(), "dust");
        File dir = new File(dust, "code/probe/lib");
        assertTrue(dir.mkdirs());
        write(new File(dir, "helper.lua"), "local here = debug.getinfo(1).source\nreturn {source = here}\n");
        File script = new File(dust, "code/probe/probe.lua");
        write(script, body);
        return new ScriptRunner(dust.getCanonicalFile()).run(script.getCanonicalFile());
    }

    private static void write(File file, String text) throws IOException {
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes("UTF-8"));
        }
    }

    private void passes(String body) throws IOException {
        ScriptRunner.Report report = run(body);
        assertEquals(report.toString(), 0, report.errors.size());
        assertTrue(report.toString(), report.loaded);
    }

    @Test public void coreModulesAreAvailableThroughRequire() throws IOException {
        passes("function init()\n"
                + "  assert(require('audio') == audio)\n"
                + "  assert(require('core/keyboard') == keyboard)\n"
                + "  for _, name in ipairs{'listselect', 'textentry', 'er', 'filtergraph', 'intonation', 'reflection',\n"
                + "      'timeline', 'container/deque', 'container/observable', 'container/watchtable',\n"
                + "      'container/defaulttable', 'container/weaktable'} do\n"
                + "    assert(require(name), name)\n"
                + "  end\n"
                + "end\n");
    }

    @Test public void requireDoesNotHandOutTheUnsandboxedLibraries() throws IOException {
        passes("function init()\n"
                + "  assert(not pcall(require, 'luajava'), 'luajava')\n"
                + "  assert(require('os') == os, 'os')\n"
                + "  assert(require('io') == io, 'io')\n"
                + "  assert(not pcall(require, 'package'), 'package')\n"
                + "end\n");
    }

    @Test public void textentryAndListselectTakeOverTheControls() throws IOException {
        passes("function init()\n"
                + "  local typed, chosen\n"
                + "  require('textentry').enter(function(t) typed = t end, 'ab', 'nome')\n"
                + "  _norns.enc(3, 1) _norns.enc(2, 1) _norns.key(3, 1) _norns.key(3, 0)\n"
                + "  assert(typed == 'ab', tostring(typed))\n"
                + "  require('listselect').enter({'a', 'b'}, function(t) chosen = t end)\n"
                + "  _norns.enc(2, 1) _norns.key(3, 1) _norns.key(3, 0)\n"
                + "  assert(chosen == 'b', tostring(chosen))\n"
                + "end\n");
    }

    @Test public void tabSaveKeepsCyclesAndSharedTables() throws IOException {
        passes("function init()\n"
                + "  local shared = {n = 1}\n"
                + "  local t = {a = shared, b = shared, list = {10, 20}, [shared] = 'key'}\n"
                + "  for i = 1, 12 do t['self' .. i] = t end\n"
                + "  local file = _path.data .. 'probe.data'\n"
                + "  assert(tab.save(t, file))\n"
                + "  local r = tab.load(file)\n"
                + "  assert(r.self1 == r and r.self12 == r)\n"
                + "  assert(r.a == r.b and r.a.n == 1 and r[r.a] == 'key' and r.list[2] == 20)\n"
                + "  local old = io.open(file, 'w') old:write('return {[\"x\"]={[1]=5,},}') old:close()\n"
                + "  assert(tab.load(file).x[1] == 5)\n"
                + "end\n");
    }

    @Test public void groupsAndSeparatorsAreAddressedByName() throws IOException {
        passes("function init()\n"
                + "  params:add_group('Meu Grupo', 1)\n"
                + "  params:add_number('dentro', 'dentro', 0, 1, 0)\n"
                + "  params:add_separator('Titulo')\n"
                + "  params:hide('Meu Grupo') params:show('Meu Grupo') params:hide('Titulo')\n"
                + "  params:add_separator('dentro')\n"
                + "  assert(params:get('dentro') == 0)\n"
                + "end\n");
    }

    @Test public void clockHasTheNornsParametersAndState() throws IOException {
        passes("function init()\n"
                + "  params:set('clock_crow_out', 2) params:set('clock_midi_out_16', 2) params:set('link_quantum', 8)\n"
                + "  params:set_action('clock_tempo', function(bpm) norns.state.clock.tempo = bpm end)\n"
                + "  params:set('clock_tempo', 90)\n"
                + "  assert(norns.state.clock.tempo == 90)\n"
                + "  clock.link.set_tempo(100)\n"
                + "  assert(clock.get_tempo() == 100)\n"
                + "  assert(type(_norns.screen_export_png) == 'function')\n"
                + "end\n");
    }

    @Test public void metroExposesPropsAndScriptsFindTheirOwnFolder() throws IOException {
        passes("function init()\n"
                + "  local m = metro.init(function() end, 1, -1)\n"
                + "  assert(m.props.id == m.id)\n"
                + "  metro.free(m.props.id)\n"
                + "  local helper = include('lib/helper')\n"
                + "  assert(string.find(helper.source, 'probe/lib/helper.lua', 1, true), helper.source)\n"
                + "  assert(require(_path.code .. 'probe/lib/helper').source)\n"
                + "end\n");
    }

    @Test public void parameterActionsRunOnlyWhenTheScriptAsks() throws IOException {
        passes("local calls = 0\n"
                + "function init()\n"
                + "  params:add_number('n', 'n', 0, 10, 3)\n"
                + "  params:set_action('n', function() calls = calls + 1 end)\n"
                + "  clock.run(function() clock.sleep(0.5) assert(calls == 0, 'aplicada sem bang: ' .. calls) end)\n"
                + "end\n");
    }

    @Test public void theOpeningRedrawMaySleep() throws IOException {
        passes("local first = true\n"
                + "function init() end\n"
                + "function redraw()\n"
                + "  if first then first = false clock.sleep(0.1) end\n"
                + "  screen.clear() screen.update()\n"
                + "end\n");
    }
}
