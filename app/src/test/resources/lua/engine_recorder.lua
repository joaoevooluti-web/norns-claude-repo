-- Apoio dos testes da camada de engines (nornsmobile_engines): um backend que grava as mensagens OSC em vez de
-- falar com o scsynth, o normalizador que as põe no formato do traço dourado (ver tools/engine-lab/golden_trace.py)
-- e a comparação com tolerância de float32.

local M = {}

local unpack = table.unpack or unpack

-- ---------------------------------------------------------------------------------------- gravador
-- Eventos brutos: {"g_new", node, action, target}, {"s_new", def, node, action, target, controles},
-- {"n_set", node, controles}, {"n_map", node, controle, bus}, {"n_run", node, 1|0}, {"n_free", node},
-- {"c_set", bus, valor, sincrono}. O quarto campo do c_set marca a escrita que, no sclang, e um
-- Bus.setSynchronous (memoria compartilhada, sem OSC): o dourado nao a contem, entao o normalizador a pula.
function M.new()
  local rec = {time = 0, events = {}, forgotten = {}, logs = {}, defs_of = {}, live = {}, timers = {}, next_node = 100000}
  local backend = {}

  local function add(event) rec.events[#rec.events + 1] = event end

  local function allocate()
    local node = rec.next_node
    rec.next_node = node + 1
    rec.live[node] = true
    return node
  end

  function backend.group(action, target)
    local node = allocate()
    rec.defs_of[node] = "<group>"
    add({"g_new", node, action, target})
    return node
  end

  function backend.synth(def, controls, action, target)
    local node = allocate()
    rec.defs_of[node] = def
    add({"s_new", def, node, action, target, controls})
    return node
  end

  function backend.set(node, controls)
    add({"n_set", node, controls})
    return true
  end

  function backend.map(node, control, bus)
    add({"n_map", node, control, bus})
    return true
  end

  -- Como o sc_api.run do app: o argumento e booleano (0 seria "verdadeiro" em Lua) e o fio leva 1 ou 0.
  function backend.run(node, on)
    add({"n_run", node, on and 1 or 0})
    return true
  end

  function backend.free(node)
    add({"n_free", node})
    rec.live[node] = nil
    return true
  end

  function backend.forget(node) rec.forgotten[#rec.forgotten + 1] = node end

  function backend.control_set(bus, value, sync)
    add({"c_set", bus, value, sync and true or false})
    return true
  end

  function backend.now() return rec.time end

  -- Agendador: rec.timers guarda as entradas pendentes {at =, delay =, fn =}; rec:advance as dispara em ordem.
  function backend.after(seconds, fn)
    local entry = {at = rec.time + seconds, delay = seconds, fn = fn}
    rec.timers[#rec.timers + 1] = entry
    return entry
  end

  function backend.cancel(entry)
    for i = #rec.timers, 1, -1 do
      if rec.timers[i] == entry then
        table.remove(rec.timers, i)
        return true
      end
    end
    return false
  end

  function backend.log(text) rec.logs[#rec.logs + 1] = text end

  rec.backend = backend
  -- Avanca o relogio: os temporizadores que vencem no caminho disparam em ordem, com o relogio no instante deles.
  function rec:advance(seconds)
    local target = self.time + seconds
    while true do
      local first, index
      for i = 1, #self.timers do
        local entry = self.timers[i]
        if entry.at <= target and (first == nil or entry.at < first.at) then first, index = entry, i end
      end
      if first == nil then break end
      table.remove(self.timers, index)
      if first.at > self.time then self.time = first.at end
      first.fn()
    end
    self.time = target
  end
  return rec
end

-- ---------------------------------------------------------------------------------------- normalizador
-- opts: prefix (da engine), bus_controls (lista de nomes), root (id bruto do grupo raiz = "n1").
function M.normalizer(opts)
  local n = {nodes = {}, node_count = 0, buses = {}, bus_count = 0, prefix = opts.prefix .. "_", bus_controls = {}}
  for _, name in ipairs(opts.bus_controls or {}) do n.bus_controls[name] = true end

  local function node(raw)
    if n.nodes[raw] == nil then
      n.node_count = n.node_count + 1
      n.nodes[raw] = "n" .. n.node_count
    end
    return n.nodes[raw]
  end

  local function bus(raw)
    if n.buses[raw] == nil then
      n.bus_count = n.bus_count + 1
      n.buses[raw] = "b" .. n.bus_count
    end
    return n.buses[raw]
  end

  local function controls(raw)
    local names = {}
    for name in pairs(raw) do names[#names + 1] = name end
    table.sort(names)  -- mesma ordem do golden_trace.py: os buses ganham o número pela ordem alfabética
    local out = {}
    for i = 1, #names do
      local name = names[i]
      out[name] = n.bus_controls[name] and bus(raw[name]) or raw[name]
    end
    return out
  end

  if opts.root ~= nil then node(opts.root) end

  function n:convert(event)
    local op = event[1]
    if op == "g_new" then
      local created = node(event[2])
      return {"g_new", created, event[3], node(event[4])}
    elseif op == "s_new" then
      local def = event[2]
      if string.sub(def, 1, #n.prefix) == n.prefix then def = string.sub(def, #n.prefix + 1) end
      local created = node(event[3])
      local target = node(event[5])
      return {"s_new", def, created, event[4], target, controls(event[6])}
    elseif op == "n_set" then
      return {"n_set", node(event[2]), controls(event[3])}
    elseif op == "n_map" then
      return {"n_map", node(event[2]), event[3], bus(event[4])}
    elseif op == "n_run" then
      return {"n_run", node(event[2]), event[3]}
    elseif op == "n_free" then
      return {"n_free", node(event[2])}
    elseif op == "c_set" then
      return {"c_set", bus(event[2]), event[3]}
    end
    error("evento desconhecido: " .. tostring(op))
  end

  -- Mesma regra do golden_trace.py: n_map seguidos do mesmo node em ordem alfabetica do controle (o sclang os
  -- emite na ordem de hash do Dictionary; a engine Lua escolhe a sua).
  local function sort_map_runs(events)
    local out, run = {}, {}
    local function flush()
      table.sort(run, function(a, b)
        if a[2] ~= b[2] then return a[2] < b[2] end
        if a[3] ~= b[3] then return a[3] < b[3] end
        return a[4] < b[4]
      end)
      for i = 1, #run do out[#out + 1] = run[i] end
      run = {}
    end
    for i = 1, #events do
      local event = events[i]
      if event[1] == "n_map" and (#run == 0 or run[1][2] == event[2]) then
        run[#run + 1] = event
      else
        flush()
        if event[1] == "n_map" then run[1] = event else out[#out + 1] = event end
      end
    end
    flush()
    return out
  end

  function n:convert_all(events, first, last)
    local out = {}
    for i = first or 1, last or #events do
      local event = events[i]
      if not (event[1] == "c_set" and event[4]) then out[#out + 1] = n:convert(event) end
    end
    return sort_map_runs(out)
  end

  return n
end

-- ---------------------------------------------------------------------------------------- comparação
local function show(value)
  if type(value) == "table" then
    local keys = {}
    for k in pairs(value) do keys[#keys + 1] = k end
    table.sort(keys, function(a, b) return tostring(a) < tostring(b) end)
    local parts = {}
    for i = 1, #keys do parts[#parts + 1] = tostring(keys[i]) .. "=" .. show(value[keys[i]]) end
    return "{" .. table.concat(parts, ", ") .. "}"
  end
  return tostring(value)
end
M.show = show

-- Os valores que chegam ao sclang passam por float32 (OSC), então a tolerância é relativa.
local function close(a, b)
  local scale = math.max(1, math.abs(a), math.abs(b))
  return math.abs(a - b) <= 1e-6 * scale
end

-- Devolve nil quando iguais; senão uma mensagem dizendo onde diferem.
function M.compare(expected, actual, path)
  path = path or "$"
  if type(expected) == "number" and type(actual) == "number" then
    if close(expected, actual) then return nil end
    return path .. ": esperado " .. tostring(expected) .. ", obtido " .. tostring(actual)
  end
  if type(expected) ~= type(actual) then
    return path .. ": esperado " .. show(expected) .. ", obtido " .. show(actual)
  end
  if type(expected) ~= "table" then
    if expected == actual then return nil end
    return path .. ": esperado " .. tostring(expected) .. ", obtido " .. tostring(actual)
  end
  for key, value in pairs(expected) do
    if actual[key] == nil then return path .. "." .. tostring(key) .. ": faltando (esperado " .. show(value) .. ")" end
    local diff = M.compare(value, actual[key], path .. "." .. tostring(key))
    if diff then return diff end
  end
  for key, value in pairs(actual) do
    if expected[key] == nil then return path .. "." .. tostring(key) .. ": a mais (" .. show(value) .. ")" end
  end
  return nil
end

-- ---------------------------------------------------------------------------------------- cenário
-- Linhas do .scn: "scenario <nome>", "wait <s>" ou "<comando> <args>"; "#" abre comentário.
function M.parse_scenario(text)
  local steps = {}
  for raw in string.gmatch(text .. "\n", "([^\n]*)\n") do
    local line = string.gsub(string.gsub(raw, "\r", ""), "^%s*(.-)%s*$", "%1")
    if line ~= "" and string.sub(line, 1, 1) ~= "#" then
      local words = {}
      for word in string.gmatch(line, "%S+") do words[#words + 1] = word end
      local head = words[1]
      if head == "scenario" then
        steps[#steps + 1] = {kind = "scenario", name = words[2], line = line}
      elseif head == "wait" then
        steps[#steps + 1] = {kind = "wait", seconds = tonumber(words[2]), line = line}
      else
        local args = {}
        for i = 2, #words do args[#args + 1] = tonumber(words[i]) or words[i] end
        steps[#steps + 1] = {kind = "command", name = head, args = args, line = line}
      end
    end
  end
  return steps
end

-- Executa o cenário na instância e compara a carga e cada passo com o dourado.
-- Devolve true ou false, mensagem.
function M.run_golden(engines, spec, golden, scenario_text)
  local rec = M.new()
  local inst, why = engines.start(spec, rec.backend)
  if not inst then return false, "a engine nao iniciou: " .. tostring(why) end
  local root = rec.events[1][2]
  local norm = M.normalizer({prefix = spec.prefix, bus_controls = golden.bus_controls, root = root})

  local load = norm:convert_all(rec.events, 2)
  local diff = M.compare(golden.load, load, "carga")
  if diff then return false, diff end

  local index = 0
  local steps = M.parse_scenario(scenario_text)
  for i = 1, #steps do
    local step = steps[i]
    if step.kind == "wait" then
      rec:advance(step.seconds)
    elseif step.kind == "command" then
      index = index + 1
      local want = golden.steps[index]
      if want == nil then return false, "o dourado nao tem o passo " .. index .. " (" .. step.line .. ")" end
      if want.line ~= step.line then
        return false, "passo " .. index .. ": cenario '" .. step.line .. "' != dourado '" .. want.line .. "'"
      end
      local before = #rec.events
      local handled = inst:call(step.name, step.args)
      if not handled then return false, "passo " .. index .. " (" .. step.line .. "): comando nao tratado" end
      local got = norm:convert_all(rec.events, before + 1)
      diff = M.compare(want.events, got, "passo " .. index .. " (" .. step.line .. ")")
      if diff then return false, diff end
    end
  end
  if index ~= #golden.steps then
    return false, "o cenario tem " .. index .. " comandos e o dourado " .. #golden.steps
  end
  return true, "ok", rec, inst
end

-- ---------------------------------------------------------------------------------------- SynthDefs
-- defs: {nome_completo = {controle = true, ...}} lido do .scsyndef. Devolve a lista de problemas dos eventos
-- gravados: SynthDef inexistente ou controle que o SynthDef nao tem.
function M.check_controls(rec, defs)
  local problems = {}
  local any = {}
  for _, params in pairs(defs) do
    for name in pairs(params) do any[name] = true end
  end
  for i = 1, #rec.events do
    local event = rec.events[i]
    local op = event[1]
    if op == "s_new" then
      local params = defs[event[2]]
      if params == nil then
        problems[#problems + 1] = "SynthDef inexistente: " .. event[2]
      else
        for name in pairs(event[6]) do
          if not params[name] then problems[#problems + 1] = event[2] .. " nao tem o controle " .. name end
        end
      end
    elseif op == "n_set" then
      local def = rec.defs_of[event[2]]
      if def == "<group>" then
        for name in pairs(event[3]) do
          if not any[name] then problems[#problems + 1] = "grupo: nenhum SynthDef tem o controle " .. name end
        end
      elseif def ~= nil then
        local params = defs[def]
        for name in pairs(event[3]) do
          if not (params and params[name]) then problems[#problems + 1] = def .. " nao tem o controle " .. name end
        end
      end
    end
  end
  return problems
end

return M
