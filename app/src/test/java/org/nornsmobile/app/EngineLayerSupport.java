package org.nornsmobile.app;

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

import static org.junit.Assert.assertTrue;

/**
 * Apoio dos testes da camada de engines (lib/nornsmobile_engines): leitura de arquivos do repositório a partir de
 * qualquer diretório de trabalho (raiz ou app/) e um Globals com o require de produção (lib/ dos assets) e o
 * gravador de OSC dos testes (engine_recorder.lua) já carregados.
 */
final class EngineLayerSupport {
    static final String LIB = "app/src/main/assets/lua/lib/";

    private EngineLayerSupport() {}

    static File find(String path) {
        File file = new File(path);
        if (file.isFile()) return file;
        if (path.startsWith("app/")) {
            file = new File(path.substring(4));
            if (file.isFile()) return file;
        }
        file = new File("../" + path);
        return file;
    }

    static byte[] readBytes(String path) throws IOException {
        File file = find(path);
        assertTrue("arquivo ausente: " + path, file.isFile());
        return Files.readAllBytes(file.toPath());
    }

    static String read(String path) throws IOException {
        return new String(readBytes(path), StandardCharsets.UTF_8);
    }

    /** Globals com o require de produção, o gravador (global {@code recorder}) e {@code engines}/{@code cjson}. */
    static Globals runtime() throws Exception {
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
                    source = read(LIB + rel.replace('.', '/') + ".lua");
                } catch (IOException | AssertionError e) {
                    throw new LuaError("module '" + name + "' not found");
                }
                loaded.set(name, LuaValue.TRUE);
                LuaValue result = g.load(source, "@lua/lib/" + rel + ".lua").call();
                if (!result.isnil()) loaded.set(name, result);
                return loaded.get(name);
            }
        });
        g.set("recorder", g.load(read("app/src/test/resources/lua/engine_recorder.lua"), "engine_recorder.lua").call());
        g.load("engines = require('nornsmobile_engines')\ncjson = require('cjson')\n", "engine-layer-setup.lua").call();
        return g;
    }
}
