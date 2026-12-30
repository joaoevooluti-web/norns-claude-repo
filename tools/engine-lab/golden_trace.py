#!/usr/bin/env python3
"""Converte o traço OSC que o laboratório grava (osc.log) no "traço dourado" de uma engine.

O dourado é a referência dos testes do port em Lua: a mesma sequência de comandos (o arquivo de cenário
tools/engine-lab/scenarios/<Classe>.scn) tem de gerar, na engine Lua, as mesmas mensagens que o sclang
gerou na engine original. O formato é canônico para poder comparar as duas execuções:

  - nodes viram "n1", "n2", ... pela ordem de criação; n1 é o grupo raiz da engine (o `context.xg` do
    sclang) e o grupo de saída do Crone não aparece;
  - valores de controles que são buses (--bus-controls) viram "b1", "b2", ... pela ordem em que aparecem;
  - os nomes dos SynthDefs perdem o prefixo da engine ("molly_voice" -> "voice");
  - /d_recv, /status e /sync somem; a mensagem de conclusão do /d_recv (Synth criado por SynthDef.play)
    vira um s_new comum;
  - /p_new (ParGroup) vira g_new: o grupo paralelo só muda o escalonamento, não o som;
  - /n_mapn de um canal vira n_map; /c_set com `nil` vira 0.0 (o scsynth lê o argumento ausente como zero);
  - n_map seguidos do mesmo node saem em ordem alfabética do controle: o sclang os emite na ordem de hash do
    Dictionary (ctlBus.keys.do) e a engine Lua escolhe a sua;
  - Bus.setSynchronous não gera OSC (escreve na memória compartilhada) e por isso não aparece no traço;
  - os eventos ficam agrupados pela linha do cenário que os provocou.

Uso:
  golden_trace.py <osc.log> <cenario.scn> <Engine> <prefixo> <controles-de-bus,separados,por,virgula> <saida.json>
"""
import hashlib
import json
import re
import sys

# Números de comando que o sclang usa no lugar dos endereços (scsynth/SC_Commands).
S_NEW, N_FREE, N_RUN, N_MAP, N_SET, G_NEW, C_SET, N_MAPN, P_NEW = 9, 11, 12, 14, 15, 21, 25, 48, 63
# Mensagens que o sclang envia com o endereço por extenso (Bus.set, Node.map com Bus).
STRING_COMMANDS = {"/c_set": C_SET, "/n_mapn": N_MAPN}
NUMBER = re.compile(r"^-?\d+(\.\d+)?(e[-+]?\d+)?$", re.IGNORECASE)


def number_or_text(token):
    if NUMBER.match(token):
        value = float(token)
        return int(value) if re.match(r"^-?\d+$", token) else value
    return token


def parse_message(line):
    """Devolve (comando, [argumentos]) ou None quando a linha não é uma mensagem de interesse."""
    line = line.strip()
    if not line or line.startswith("###") or line.startswith("/status") or line.startswith("/sync") \
            or line.startswith("/quit") or line.startswith("d_free"):
        return None
    if line.startswith("/d_recv"):
        match = re.search(r"\[(.*)\]\s*$", line)
        if not match:
            return None  # sem mensagem de conclusão: só o envio do SynthDef
        parts = [number_or_text(p.strip()) for p in match.group(1).split(",")]
        return parts[0], parts[1:]
    tokens = line.split(" ")
    head = number_or_text(tokens[0])
    if isinstance(head, str):
        head = STRING_COMMANDS.get(head)
    if not isinstance(head, int):
        return None
    return head, [number_or_text(t) for t in tokens[1:]]


class Normalizer:
    def __init__(self, prefix, bus_controls):
        self.prefix = prefix + "_"
        self.bus_controls = set(bus_controls)
        self.nodes = {}
        self.buses = {}

    def node(self, raw):
        if raw not in self.nodes:
            self.nodes[raw] = "n%d" % (len(self.nodes) + 1)
        return self.nodes[raw]

    def bus(self, raw):
        if raw not in self.buses:
            self.buses[raw] = "b%d" % (len(self.buses) + 1)
        return self.buses[raw]

    def controls(self, flat):
        pairs = {flat[i]: flat[i + 1] for i in range(0, len(flat) - 1, 2)}
        result = {}
        # Em ordem alfabética: a engine Lua não tem a ordem dos argumentos, e os buses ganham o
        # número pela ordem em que aparecem.
        for name in sorted(pairs):
            value = pairs[name]
            result[name] = self.bus(value) if name in self.bus_controls else value
        return result

    def event(self, command, args):
        """Devolve a lista de eventos canônicos da mensagem (vazia quando ela não interessa)."""
        if command == S_NEW:
            name, node, action, target = args[0], args[1], args[2], args[3]
            if name.startswith(self.prefix):
                name = name[len(self.prefix):]
            new_node = self.node(node)
            target_node = self.node(target)
            return [["s_new", name, new_node, action, target_node, self.controls(args[4:])]]
        if command in (G_NEW, P_NEW):
            new_node = self.node(args[0])
            return [["g_new", new_node, args[1], self.node(args[2])]]
        if command == N_SET:
            return [["n_set", self.node(args[0]), self.controls(args[1:])]]
        if command == N_MAP:
            return [["n_map", self.node(args[0]), args[1], self.bus(args[2])]]
        if command == N_MAPN:
            node, rest = self.node(args[0]), args[1:]
            events = []
            for i in range(0, len(rest) - 2, 3):
                if rest[i + 2] != 1:
                    raise SystemExit("/n_mapn com mais de um canal não é suportado: %s" % (args,))
                events.append(["n_map", node, rest[i], self.bus(rest[i + 1])])
            return events
        if command == N_RUN:
            return [["n_run", self.node(args[0]), args[1]]]
        if command == N_FREE:
            return [["n_free", self.node(args[0])]]
        if command == C_SET:
            events = []
            for i in range(0, len(args) - 1, 2):
                value = 0.0 if args[i + 1] == "nil" else args[i + 1]
                events.append(["c_set", self.bus(args[i]), value])
            return events
        return []


def sort_map_runs(events):
    """Põe em ordem alfabética os n_map consecutivos do mesmo node (ver o docstring do módulo)."""
    out, run = [], []

    def flush():
        out.extend(sorted(run, key=lambda e: (e[1], e[2], e[3])))
        del run[:]

    for event in events:
        if event[0] == "n_map" and (not run or run[0][1] == event[1]):
            run.append(event)
            continue
        flush()
        if event[0] == "n_map":
            run.append(event)
        else:
            out.append(event)
    flush()
    return out


def convert(osc_lines, scenario_lines, engine, prefix, bus_controls):
    norm = Normalizer(prefix, bus_controls)
    load, steps = [], []
    section, current = None, None
    root_seen = False
    for raw in osc_lines:
        line = raw.rstrip("\n")
        if line.startswith("### ENGINE_LOAD_BEGIN"):
            section = "load"
            continue
        if line.startswith("### ENGINE_LOAD_OK"):
            section = None
            continue
        if line.startswith("### SCENARIO "):
            section, current = "scenario", None
            if not root_seen:
                # A engine nao cria nada na carga: os synths vao para o grupo padrao (1), o "grupo raiz" dela.
                norm.node(1)
                root_seen = True
            continue
        if line.startswith("### SCENARIOS_DONE"):
            break
        if line.startswith("### STEP "):
            text = line[len("### STEP "):].strip()
            current = None
            if not text.startswith("wait "):
                current = {"line": text, "events": []}
                steps.append(current)
            continue
        collecting = section == "load" or (section == "scenario" and current is not None)
        if not collecting:
            continue  # nada fora da carga e dos passos entra no mapa de nodes/buses
        message = parse_message(line)
        if message is None:
            continue
        command, args = message
        if section == "load" and not root_seen and command in (G_NEW, P_NEW, S_NEW):
            # O alvo do primeiro node criado na carga é o grupo da engine (xg): vira n1.
            norm.node(args[3] if command == S_NEW else args[2])
            root_seen = True
        events = norm.event(command, args)
        if section == "load":
            load.extend(events)
        else:
            current["events"].extend(events)
    load = sort_map_runs(load)
    for step in steps:
        step["events"] = sort_map_runs(step["events"])
    expected = [l for l in scenario_lines if l and not l.startswith("#") and not l.startswith("wait ")
                and not l.startswith("scenario ")]
    got = [s["line"] for s in steps]
    if got != expected:
        raise SystemExit("os passos do traço não conferem com o cenário:\n  cenário: %s\n  traço:   %s" % (expected[:5], got[:5]))
    return load, steps


def compact(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False)


def dump_golden(golden):
    """JSON com um evento ou passo por linha: o diff do dourado fica legível."""
    lines = ["{"]
    for key in ("engine", "prefix", "scenario", "scenario_sha256", "bus_controls"):
        lines.append(" %s: %s," % (compact(key), compact(golden[key])))
    lines.append(' "load": [')
    lines.append(",\n".join("  " + compact(event) for event in golden["load"]))
    lines.append(" ],")
    lines.append(' "steps": [')
    lines.append(",\n".join("  " + compact(step) for step in golden["steps"]))
    lines.append(" ]")
    lines.append("}")
    return "\n".join(lines) + "\n"


def scenario_digest(text):
    return hashlib.sha256(text.replace("\r\n", "\n").encode("utf-8")).hexdigest()


def main(argv):
    if len(argv) != 7:
        print(__doc__)
        return 2
    osc_path, scn_path, engine, prefix, bus_names, out_path = argv[1:]
    with open(scn_path, encoding="utf-8") as fh:
        scn_text = fh.read()
    scenario_lines = [l.strip() for l in scn_text.replace("\r\n", "\n").split("\n")]
    scenario_lines = [l for l in scenario_lines if l]
    with open(osc_path, errors="replace") as fh:
        load, steps = convert(fh.readlines(), scenario_lines, engine, prefix,
                              [b for b in bus_names.split(",") if b])
    golden = {
        "engine": engine,
        "prefix": prefix,
        "scenario": scn_path.replace("\\", "/").split("/")[-1],
        "scenario_sha256": scenario_digest(scn_text),
        "bus_controls": [b for b in bus_names.split(",") if b],
        "load": load,
        "steps": steps,
    }
    with open(out_path, "w", encoding="utf-8") as fh:
        fh.write(dump_golden(golden))
    print("%s: %d eventos de carga, %d passos, %d eventos nos passos" % (
        engine, len(load), len(steps), sum(len(s["events"]) for s in steps)))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
