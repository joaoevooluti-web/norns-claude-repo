package org.nornsmobile.app;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Leitor mínimo de arquivos .scsyndef (formato SCgf versão 2): devolve, por SynthDef, o conjunto de nomes de
 * controles. Serve para conferir que o que a camada de engines em Lua manda ao servidor existe nos SynthDefs
 * empacotados no app.
 */
final class ScSynthDefReader {
    private ScSynthDefReader() {}

    static Map<String, Set<String>> read(byte[] data) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(data); // big-endian, como o formato
        byte[] magic = new byte[4];
        b.get(magic);
        if (!"SCgf".equals(new String(magic, StandardCharsets.ISO_8859_1))) throw new IOException("não é SCgf");
        int version = b.getInt();
        if (version != 2) throw new IOException("versão de SynthDef não suportada: " + version);
        int count = b.getShort();
        Map<String, Set<String>> defs = new LinkedHashMap<String, Set<String>>();
        for (int d = 0; d < count; d++) {
            String name = pstring(b);
            int constants = b.getInt();
            b.position(b.position() + 4 * constants);
            int params = b.getInt();
            b.position(b.position() + 4 * params);
            int names = b.getInt();
            Set<String> controls = new LinkedHashSet<String>();
            for (int i = 0; i < names; i++) {
                controls.add(pstring(b));
                b.getInt();
            }
            int ugens = b.getInt();
            for (int i = 0; i < ugens; i++) {
                pstring(b);
                b.get(); // rate
                int inputs = b.getInt();
                int outputs = b.getInt();
                b.getShort(); // special index
                b.position(b.position() + 8 * inputs + outputs);
            }
            int variants = b.getShort();
            for (int i = 0; i < variants; i++) {
                pstring(b);
                b.position(b.position() + 4 * params);
            }
            defs.put(name, controls);
        }
        if (b.hasRemaining()) throw new IOException("bytes sobrando: " + b.remaining());
        return defs;
    }

    private static String pstring(ByteBuffer b) {
        int length = b.get() & 0xff;
        byte[] raw = new byte[length];
        b.get(raw);
        return new String(raw, StandardCharsets.ISO_8859_1);
    }
}
