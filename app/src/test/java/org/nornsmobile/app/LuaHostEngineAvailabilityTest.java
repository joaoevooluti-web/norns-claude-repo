package org.nornsmobile.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class LuaHostEngineAvailabilityTest {
    @Test public void readsEngineName() {
        assertEquals("Ack", LuaHost.scriptEngineName("engine.name = 'Ack'\n"));
        assertEquals("PolyPerc", LuaHost.scriptEngineName("engine.name=\"PolyPerc\""));
        assertNull(LuaHost.scriptEngineName("print('sem engine')"));
        assertNull(LuaHost.scriptEngineName(null));
    }

    private static String unsupportedEngineIn(String source) throws Exception {
        File script = File.createTempFile("engine-availability", ".lua");
        try {
            Files.write(script.toPath(), source.getBytes(StandardCharsets.UTF_8));
            return LuaHost.unsupportedEngine(script);
        } finally {
            script.delete();
        }
    }

    @Test public void enginesPortedToLuaAreSupportedAndUnknownOnesAreStillReported() throws Exception {
        for (String name : LayerEngines.NAMES) {
            assertNull(name, unsupportedEngineIn("engine.name = '" + name + "'\n"));
        }
        assertNull(unsupportedEngineIn("engine.name = 'PolyPerc'\n"));
        assertEquals("NoSuchEngine", unsupportedEngineIn("engine.name = 'NoSuchEngine'\n"));
    }
}
