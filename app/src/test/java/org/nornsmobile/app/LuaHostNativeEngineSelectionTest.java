package org.nornsmobile.app;

import org.junit.Test;

import static org.junit.Assert.*;

public class LuaHostNativeEngineSelectionTest {
    @Test public void nativeOnlyEnginesStartTheNativeServer() {
        assertTrue(LuaHost.scriptNeedsNativeEngine("engine.name = \"Stratum\"\n"));
        assertTrue(LuaHost.scriptNeedsNativeEngine("engine.name='32Harmony'"));
        assertTrue(LuaHost.scriptNeedsNativeEngine("engine.name  =  \"SimpleDelayKolor\""));
    }

    @Test public void javaEnginesKeepTheJavaMixerAvailable() {
        assertFalse(LuaHost.scriptNeedsNativeEngine("engine.name = \"PolyPerc\""));
        assertFalse(LuaHost.scriptNeedsNativeEngine("engine.name = \"TestSine\""));
        assertFalse(LuaHost.scriptNeedsNativeEngine("print('no engine')"));
        assertFalse(LuaHost.scriptNeedsNativeEngine(null));
    }

    @Test public void enginesPortedToLuaStartTheNativeServerAndStaySilentInTheJavaSynthCore() {
        for (String name : LayerEngines.NAMES) {
            assertTrue(name, LuaHost.scriptNeedsNativeEngine("engine.name = \"" + name + "\"\n"));
            assertTrue(name, LuaHost.scriptNeedsNativeEngine("engine.name='" + name + "'"));
            assertFalse(name + " seguido de outro texto nao e a mesma engine",
                    LuaHost.scriptNeedsNativeEngine("engine.name = \"" + name + "X\""));
            assertEquals(name, "none", LuaHost.javaEngineSelection(name));
        }
        assertTrue(LayerEngines.NAMES.contains("MollyThePoly"));
    }
}
