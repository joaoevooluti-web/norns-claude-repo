package org.nornsmobile.app;

import org.junit.Test;
import org.luaj.vm2.Globals;
import org.luaj.vm2.LuaValue;
import org.luaj.vm2.lib.jse.JsePlatform;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

/**
 * Primitivas OSC de gerenciamento de nodes do sc_api (boot.lua de producao): /g_new, /n_map, /n_run e /c_set, usadas
 * pela camada de engines em Lua. O que importa aqui é o contrato com o scsynth: inteiros OSC vão como inteiros
 * ({__norns_sc_int}), valores de controle como float, e nada inválido chega ao servidor.
 */
public class ScApiNodePrimitivesTest {
    private static String readBoot() throws Exception {
        File file = new File("app/src/main/assets/lua/boot.lua");
        if (!file.isFile()) file = new File("src/main/assets/lua/boot.lua");
        assertTrue("Missing boot.lua", file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static Globals runtime() throws Exception {
        String boot = readBoot();
        int start = boot.indexOf("local sc_reply_backlog = {}");
        int end = boot.indexOf("\n-- ===================================================================== engine\n", start);
        assertTrue("trecho do sc_api nao encontrado no boot.lua", start >= 0 && end > start);
        Globals g = JsePlatform.standardGlobals();
        g.load(
                "sent = {}; running = true; accept = true\n"
                + "host = {sc_available = function() return running end,\n"
                + "        sc_send = function(path, args) if not accept then return false end; sent[#sent + 1] = {path = path, args = args}; return true end}\n",
                "sc-api-host.lua").call();
        g.load(boot.substring(start, end) + "\nreturn true", "production-sc-api.lua").call();
        return g;
    }

    private static void run(String lua) throws Exception {
        Globals g = runtime();
        LuaValue result = g.load(lua + "\nreturn 'ok'", "sc-api-test.lua").call();
        assertEquals("ok", result.tojstring());
    }

    @Test public void groupNewSendsGNewWithIntegerArgumentsAndOwnsTheNode() throws Exception {
        run("local id = sc.group_new(0, 1)\n"
                + "assert(type(id) == 'number' and id >= 100000)\n"
                + "local m = sent[1]\n"
                + "assert(m.path == '/g_new' and #m.args == 3)\n"
                + "assert(m.args[1].__norns_sc_int == id and m.args[2].__norns_sc_int == 0 and m.args[3].__norns_sc_int == 1)\n"
                + "assert(sc.owns_node(id))\n"
                + "assert(sc.group_new() ~= false and sent[2].args[2].__norns_sc_int == 0 and sent[2].args[3].__norns_sc_int == 0, 'padrao: inicio do grupo raiz')");
    }

    @Test public void synthsAndGroupsShareOneNodeIdSequence() throws Exception {
        run("local a = sc.new('x', {freq = 1}, 0, 1)\n"
                + "local b = sc.group_new(1, 1)\n"
                + "local c = sc.new('x', {}, 0, b)\n"
                + "assert(a and b and c and a < b and b < c and a ~= b and b ~= c)\n"
                + "assert(sc.owns_node(a) and sc.owns_node(b) and sc.owns_node(c))\n"
                + "assert(sc.free(b) and not sc.owns_node(b) and sc.owns_node(c), 'liberar o grupo nao esquece os filhos sozinho')\n"
                + "assert(sc._forget_auto_freed(c) and not sc.owns_node(c))");
    }

    @Test public void groupNewRejectsInvalidArgumentsAndAFailedSendDoesNotLeakOwnership() throws Exception {
        run("assert(sc.group_new(5, 0) == false and sc.group_new(-1, 0) == false and sc.group_new(0, -1) == false)\n"
                + "assert(sc.group_new('x', 0) == false and sc.group_new(0, 0.5) == false and sc.group_new(0, 0/0) == false)\n"
                + "assert(#sent == 0)\n"
                + "accept = false\n"
                + "assert(sc.group_new(0, 0) == false and #sent == 0)\n"
                + "accept = true\n"
                + "local id = sc.group_new(0, 0)\n"
                + "assert(id and sc.owns_node(id))\n"
                + "running = false\n"
                + "assert(sc.group_new(0, 0) == false and #sent == 1)");
    }

    @Test public void mapSendsNMapWithIntegerNodeAndBusAndAcceptsMinusOneToUnmap() throws Exception {
        run("assert(sc.map(1001, 'freq', 2000) == true)\n"
                + "local m = sent[1]\n"
                + "assert(m.path == '/n_map' and #m.args == 3 and m.args[2] == 'freq')\n"
                + "assert(m.args[1].__norns_sc_int == 1001 and m.args[3].__norns_sc_int == 2000)\n"
                + "assert(sc.map(1001, 'freq', -1) == true and sent[2].args[3].__norns_sc_int == -1)\n"
                + "assert(sc.map(1001, 'freq', -2) == false and sc.map(1001, 'freq', 1.5) == false)\n"
                + "assert(sc.map(1001, '', 3) == false and sc.map(1001, 7, 3) == false and sc.map(0, 'freq', 3) == false)\n"
                + "assert(sc.map(1001, 'freq', 0/0) == false and sc.map(1001, 'freq', nil) == false and sc.map(nil, 'freq', 3) == false)\n"
                + "assert(#sent == 2)");
    }

    @Test public void runSendsNRunWithZeroOrOne() throws Exception {
        run("assert(sc.run(1001, true) == true and sc.run(1001, false) == true)\n"
                + "assert(sent[1].path == '/n_run' and sent[1].args[1].__norns_sc_int == 1001 and sent[1].args[2].__norns_sc_int == 1)\n"
                + "assert(sent[2].args[2].__norns_sc_int == 0)\n"
                + "assert(sc.run(0, true) == false and sc.run('x', true) == false and #sent == 2)");
    }

    @Test public void controlSetSendsCSetWithAnIntegerBusAndAFloatValue() throws Exception {
        run("assert(sc.control_set(2000, 0.25) == true)\n"
                + "local m = sent[1]\n"
                + "assert(m.path == '/c_set' and #m.args == 2 and m.args[1].__norns_sc_int == 2000 and m.args[2] == 0.25)\n"
                + "assert(type(m.args[2]) == 'number')\n"
                + "assert(sc.control_set(-1, 1) == false and sc.control_set(1.5, 1) == false and sc.control_set('a', 1) == false)\n"
                + "assert(sc.control_set(2000, 0/0) == false and sc.control_set(2000, math.huge) == false and sc.control_set(2000, -math.huge) == false)\n"
                + "assert(sc.control_set(2000, 'abc') == false and sc.control_set(2000, nil) == false and #sent == 1)\n"
                + "running = false\n"
                + "assert(sc.control_set(2000, 1) == false and sc.map(1, 'a', 1) == false and sc.run(1, true) == false and #sent == 1)");
    }

    @Test public void existingSynthAndSetMessagesKeepTheirShape() throws Exception {
        run("local id = sc.new('molly_voice', {freq = 220}, 0, 7)\n"
                + "local m = sent[1]\n"
                + "assert(m.path == '/s_new' and m.args[1] == 'molly_voice' and m.args[2].__norns_sc_int == id)\n"
                + "assert(m.args[3].__norns_sc_int == 0 and m.args[4].__norns_sc_int == 7 and m.args[5] == 'freq' and m.args[6] == 220)\n"
                + "assert(sc.set(id, {gate = 0}) == true and sent[2].path == '/n_set' and sent[2].args[2] == 'gate')\n"
                + "assert(sc.free(id) and sent[3].path == '/n_free' and not sc.owns_node(id))");
    }
}
