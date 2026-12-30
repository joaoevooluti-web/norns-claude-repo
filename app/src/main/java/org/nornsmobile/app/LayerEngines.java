package org.nornsmobile.app;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Engines do Engine Lab portadas para Lua (lib/nornsmobile_engines.lua, tabela M.MODULES).
 *
 * <p>Elas só existem no servidor scsynth nativo: o SynthCore Java não as conhece, então o LuaHost as trata como
 * Stratum e 32Harmony (engine Java "none", servidor nativo ligado). A lista fica numa classe sem dependência do
 * Android para que {@code EngineLayerTest} confira, na JVM, que ela é igual à tabela do módulo Lua: uma engine
 * só numa das duas listas faria o script abrir sem som ou com o servidor desligado.
 */
final class LayerEngines {
    static final List<String> NAMES = Collections.unmodifiableList(Arrays.asList(
            "MollyThePoly",
            "PolySub",
            "Passersby",
            "Pixelbangs",
            "Sawed",
            "TimeRhythm"));

    private LayerEngines() {}

    static boolean contains(String name) {
        return name != null && NAMES.contains(name);
    }

    /** Alternativas de expressão regular já com o separador inicial ("|A|B"), prontas para anexar a um grupo. */
    static String regexAlternatives() {
        StringBuilder alternatives = new StringBuilder();
        for (String name : NAMES) alternatives.append('|').append(Pattern.quote(name));
        return alternatives.toString();
    }
}
