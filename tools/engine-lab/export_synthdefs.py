#!/usr/bin/env python3
"""Exporta os SynthDefs de uma engine do laboratório como um único .scsyndef com nomes prefixados.

O sclang manda cada SynthDef ao servidor num /d_recv separado e o laboratório grava um arquivo por
nome. Para o app, cada engine vira UM arquivo (um único /d_recv), e os nomes ganham um prefixo
próprio ("voice" -> "molly_voice") para não colidirem com os de outras engines nem com os do Softcut.

Uso:
  export_synthdefs.py <pasta-do-relatorio> <pasta-de-saida> <Engine_Classe>=<prefixo> [...]
      grava <pasta-de-saida>/<Classe>.scsyndef e <Classe>.defs.json e imprime o arquivo em base64
      (o download do artefato é bloqueado no ambiente de desenvolvimento; o log do job é o canal).
  export_synthdefs.py --verify <pasta-commitada> <pasta-do-relatorio> <pasta-de-saida> <Engine_Classe>=<prefixo> [...]
      além do acima, compara com os .scsyndef commitados e avisa quando diferem.
  export_synthdefs.py --decode <log> <pasta-de-saida>
      reconstrói os arquivos a partir das linhas "### SYNTHDEF_B64" de um log de CI.
"""
import base64
import hashlib
import json
import os
import re
import struct
import sys

# SynthDefs do próprio Crone (CroneDefs.sendDefs): o laboratório os grava junto, mas não são da engine.
BASE_DEFS = {"adc", "patch_stereo", "patch_pan", "patch_mono", "patch_mono_fb", "play_fade",
             "rec_smooth", "amp_env", "pitch", "monitor_stereo", "monitor_pan"}
CHUNK = 180  # caracteres base64 por linha de log


def pstr(b, o):
    n = b[o]
    return b[o + 1:o + 1 + n].decode("latin1"), o + 1 + n


def read_def(b, o):
    """Lê um SynthDef (formato SCgf v2) a partir de o; devolve (info, offset do fim)."""
    name, o = pstr(b, o)
    (nc,) = struct.unpack(">i", b[o:o + 4]); o += 4
    o += 4 * nc
    (npar,) = struct.unpack(">i", b[o:o + 4]); o += 4
    defaults = list(struct.unpack(">%df" % npar, b[o:o + 4 * npar])); o += 4 * npar
    (npn,) = struct.unpack(">i", b[o:o + 4]); o += 4
    params = {}
    for _ in range(npn):
        pn, o = pstr(b, o)
        (index,) = struct.unpack(">i", b[o:o + 4]); o += 4
        params[pn] = defaults[index] if index < len(defaults) else None
    (nu,) = struct.unpack(">i", b[o:o + 4]); o += 4
    ugens = []
    for _ in range(nu):
        cn, o = pstr(b, o)
        o += 1  # rate
        ni, no = struct.unpack(">ii", b[o:o + 8]); o += 8
        o += 2 + 8 * ni + no  # special index, entradas, saídas
        ugens.append(cn)
    (nv,) = struct.unpack(">h", b[o:o + 2]); o += 2
    for _ in range(nv):
        _, o = pstr(b, o)
        o += 4 * npar
    return {"name": name, "params": params, "ugens": sorted(set(ugens))}, o


def split_file(b):
    """Divide um .scsyndef em [(info, bytes_do_def)]."""
    if b[:4] != b"SCgf":
        raise ValueError("não é um arquivo SCgf")
    version, ndefs = struct.unpack(">ih", b[4:10])
    if version != 2:
        raise ValueError("versão de SynthDef não suportada: %d" % version)
    o = 10
    out = []
    for _ in range(ndefs):
        info, end = read_def(b, o)
        out.append((info, b[o:end]))
        o = end
    if o != len(b):
        raise ValueError("bytes sobrando depois dos SynthDefs (%d)" % (len(b) - o))
    return out


def renamed(raw, old, new):
    old_p = bytes([len(old)]) + old.encode("latin1")
    if raw[:len(old_p)] != old_p:
        raise ValueError("nome do SynthDef não confere: " + old)
    if len(new) > 255:
        raise ValueError("nome longo demais: " + new)
    return bytes([len(new)]) + new.encode("latin1") + raw[len(old_p):]


def engine_defs(report_dir, engine_class):
    folder = os.path.join(report_dir, engine_class, "synthdefs")
    result = []
    if not os.path.isdir(folder):
        return result
    for fname in sorted(os.listdir(folder)):
        if not fname.endswith(".scsyndef"):
            continue
        with open(os.path.join(folder, fname), "rb") as fh:
            data = fh.read()
        for info, raw in split_file(data):
            if info["name"] in BASE_DEFS or info["name"].startswith("temp__"):
                continue
            result.append((info, raw))
    return result


def merge(defs, prefix):
    """Une os SynthDefs num arquivo só, com os nomes prefixados. Devolve (bytes, resumo)."""
    bodies, summary = [], []
    seen = set()
    for info, raw in sorted(defs, key=lambda item: item[0]["name"]):
        new_name = prefix + "_" + info["name"]
        if new_name in seen:
            raise ValueError("SynthDef repetido: " + new_name)
        seen.add(new_name)
        bodies.append(renamed(raw, info["name"], new_name))
        summary.append({"name": new_name, "source_name": info["name"],
                        "params": info["params"], "ugens": info["ugens"]})
    blob = b"SCgf" + struct.pack(">i", 2) + struct.pack(">h", len(bodies)) + b"".join(bodies)
    return blob, summary


def emit_log(file_name, blob, summary):
    digest = hashlib.sha256(blob).hexdigest()
    names = ",".join(item["name"] for item in summary)
    print("### SYNTHDEF_FILE %s bytes=%d sha256=%s defs=%s" % (file_name, len(blob), digest, names))
    text = base64.b64encode(blob).decode("ascii")
    pieces = [text[i:i + CHUNK] for i in range(0, len(text), CHUNK)]
    for index, piece in enumerate(pieces, 1):
        print("### SYNTHDEF_B64 %s %d/%d %s" % (file_name, index, len(pieces), piece))
    print("### SYNTHDEF_END %s" % file_name)


def export(report_dir, out_dir, pairs, verify_dir=None):
    os.makedirs(out_dir, exist_ok=True)
    status = 0
    for pair in pairs:
        engine_class, _, prefix = pair.partition("=")
        defs = engine_defs(report_dir, engine_class)
        if not defs:
            print("### SYNTHDEF_MISSING %s (nenhum SynthDef da engine no relatório)" % engine_class)
            status = 1
            continue
        blob, summary = merge(defs, prefix)
        # "Port": classe do laboratorio escrita para o app (tools/engine-lab/ports); o arquivo leva o nome da engine.
        file_name = re.sub(r"^Engine_|Port$", "", engine_class) + ".scsyndef"
        with open(os.path.join(out_dir, file_name), "wb") as fh:
            fh.write(blob)
        with open(os.path.join(out_dir, file_name[:-len(".scsyndef")] + ".defs.json"), "w") as fh:
            json.dump(summary, fh, indent=1, sort_keys=True)
        emit_log(file_name, blob, summary)
        if verify_dir:
            committed = os.path.join(verify_dir, file_name)
            if not os.path.exists(committed):
                print("::warning::%s não está commitado em %s" % (file_name, verify_dir))
            elif open(committed, "rb").read() != blob:
                print("::warning::%s difere do arquivo commitado (versão do sclang?)" % file_name)
            else:
                print("### SYNTHDEF_VERIFIED %s" % file_name)
    return status


def decode(log_path, out_dir):
    """Reconstrói os arquivos a partir de um log de CI (aceita o prefixo de colunas do `gh run view --log`)."""
    files, headers = {}, {}
    pattern = re.compile(r"### SYNTHDEF_(FILE|B64) (\S+) (.*)$")
    with open(log_path, errors="replace") as fh:
        for line in fh:
            m = pattern.search(line.rstrip("\n"))
            if not m:
                continue
            kind, name, rest = m.groups()
            if kind == "FILE":
                headers[name] = dict(item.split("=", 1) for item in rest.split() if "=" in item)
                files[name] = {}
            else:
                position, _, chunk = rest.partition(" ")
                index, total = position.split("/")
                files.setdefault(name, {})[int(index)] = (int(total), chunk.strip())
    os.makedirs(out_dir, exist_ok=True)
    status = 0
    for name, chunks in sorted(files.items()):
        if not chunks:
            print("sem dados para", name)
            status = 1
            continue
        total = next(iter(chunks.values()))[0]
        if sorted(chunks) != list(range(1, total + 1)):
            print("%s: faltam pedaços (%d de %d)" % (name, len(chunks), total))
            status = 1
            continue
        blob = base64.b64decode("".join(chunks[i][1] for i in range(1, total + 1)))
        want = headers.get(name, {}).get("sha256")
        got = hashlib.sha256(blob).hexdigest()
        if want and want != got:
            print("%s: sha256 não confere (%s != %s)" % (name, got, want))
            status = 1
            continue
        with open(os.path.join(out_dir, name), "wb") as fh:
            fh.write(blob)
        print("%s: %d bytes, sha256 ok" % (name, len(blob)))
    return status


def main(argv):
    if len(argv) >= 4 and argv[1] == "--decode":
        return decode(argv[2], argv[3])
    if len(argv) >= 5 and argv[1] == "--verify":
        return export(argv[3], argv[4], argv[5:], verify_dir=argv[2]) if len(argv) > 5 else 2
    if len(argv) >= 4:
        return export(argv[1], argv[2], argv[3:])
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
