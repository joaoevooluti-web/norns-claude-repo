-- Camada de engines em Lua: traduz os comandos de engines do norns (escritas em SuperCollider) em
-- mensagens OSC para o scsynth nativo do app.
--
-- Uma engine do norns e uma classe do sclang (CroneEngine) que cria grupos, buses e Synths e responde a
-- comandos "engine.<nome>(...)". O app nao roda o sclang, entao cada engine suportada aqui e um modulo Lua
-- (lib/nornsmobile_engines/<engine>.lua) que refaz essa logica sobre as primitivas OSC do app. Os SynthDefs
-- vem compilados do Engine Lab (tools/engine-lab), um arquivo .scsyndef por engine, com os nomes
-- prefixados ("voice" vira "molly_voice") para nao colidirem com os de outras engines.
--
-- O modulo nao conhece o boot.lua: recebe um "backend" com as primitivas OSC, o que permite testar o port
-- gravando as mensagens (ver EngineLayer*Test) e comparar com o traco que o sclang gerou no laboratorio.
--
--   backend.group(action, target)                  -> id do node | false      (/g_new)
--   backend.synth(def, controles, action, target)  -> id do node | false      (/s_new)
--   backend.set(node, controles)                   -> bool                    (/n_set)
--   backend.map(node, controle, bus)               -> bool                    (/n_map; bus -1 desfaz)
--   backend.run(node, ligado)                      -> bool                    (/n_run)
--   backend.free(node)                             -> bool                    (/n_free)
--   backend.forget(node)                           -- esquece um node que terminou sozinho (doneAction)
--   backend.control_set(bus, valor, sincrono)      -> bool                    (/c_set)
--   backend.now()                                  -> segundos
--   backend.after(segundos, funcao)                -> entrada | false         (agenda uma chamada unica)
--   backend.cancel(entrada)                        -> bool                    (desfaz o agendamento)
--   backend.log(texto)
--
-- after/cancel sao opcionais: sem eles Runtime:after devolve false e a engine segue sem o que dependia do tempo
-- (hoje, so a pausa do Passersby).
--
-- Cada modulo devolve {synthdef, prefix, commands, defs, new, max_voices?, polls?}. `polls` lista as polls que a
-- engine original registra com addPoll: {{"nome", valorNeutro}, ...}. O app nao recebe os valores que o sclang
-- empurraria (SendReply), entao as polls existem so para o poll.set do script nao falhar: ficam inertes (nunca
-- disparam) e valem o neutro. Elas aparecem em poll.list_names() desde a selecao da engine (o app chama o init()
-- do script assim que a carga comeca, antes de a instancia subir) ate a engine ser liberada.

local M = {}

local unpack = unpack or table.unpack

-- Nome da engine (como em engine.name) -> modulo. Mantenha uma entrada por linha: um teste confere que
-- os mesmos nomes constam das listas do LuaHost.java.
M.MODULES = {
  MollyThePoly = "nornsmobile_engines/molly",
  PolySub = "nornsmobile_engines/polysub",
  Passersby = "nornsmobile_engines/passersby",
  Pixelbangs = "nornsmobile_engines/pixelbangs",
  Sawed = "nornsmobile_engines/sawed",
  TimeRhythm = "nornsmobile_engines/timerhythm",
}

-- O servidor tem 1024 canais de audio e 16384 de controle. Os buses privados do Softcut ficam em 3..31;
-- as engines daqui usam faixas altas para nunca colidir com eles.
M.FIRST_AUDIO_BUS = 64
M.AUDIO_BUS_LIMIT = 1024
M.FIRST_CONTROL_BUS = 2000
M.CONTROL_BUS_LIMIT = 16384
-- Margem somada ao tempo de release antes de considerar uma voz encerrada (o app nao recebe /n_end).
M.RELEASE_MARGIN = 0.15

local function finite(value)
  return type(value) == "number" and value == value and value ~= math.huge and value ~= -math.huge
end
M.finite = finite

-- ---------------------------------------------------------------------------------------- registro
local specs = {}

function M.names()
  local list = {}
  for name in pairs(M.MODULES) do list[#list + 1] = name end
  table.sort(list)
  return list
end

function M.has(name)
  return type(name) == "string" and M.MODULES[name] ~= nil
end

-- Devolve a especificacao da engine (carrega o modulo na primeira vez) ou nil quando nao existe.
function M.find(name)
  if not M.has(name) then return nil end
  if specs[name] == nil then
    local factory = require(M.MODULES[name])
    local spec = factory(M)
    spec.name = name
    specs[name] = spec
  end
  return specs[name]
end

-- ---------------------------------------------------------------------------------------- runtime
local Runtime = {}
Runtime.__index = Runtime

function M.runtime(backend)
  return setmetatable({
    backend = backend,
    out_bus = 0,
    root = nil,
    nodes = {},
    graveyard = {},
    timers = {},
    audio_next = M.FIRST_AUDIO_BUS,
    control_next = M.FIRST_CONTROL_BUS,
  }, Runtime)
end

function Runtime:now() return self.backend.now() end

function Runtime:log(text) self.backend.log(tostring(text)) end

local function copy_controls(controls)
  local copy = {}
  if controls then
    for name, value in pairs(controls) do
      if type(name) ~= "string" or not finite(value) then return nil, name end
      copy[name] = value
    end
  end
  return copy
end

-- Cria um grupo; action: 0 = inicio do alvo, 1 = fim, 2 = antes, 3 = depois do alvo.
function Runtime:group(action, target)
  local node = self.backend.group(action, target)
  if not node then return false end
  self.nodes[node] = true
  return node
end

function Runtime:synth(def, controls, action, target)
  local copy, bad = copy_controls(controls)
  if not copy then
    self:log("controle invalido em " .. tostring(def) .. ": " .. tostring(bad))
    return false
  end
  local node = self.backend.synth(def, copy, action, target)
  if not node then return false end
  self.nodes[node] = true
  return node
end

function Runtime:set(node, controls)
  local copy, bad = copy_controls(controls)
  if not copy then
    self:log("controle invalido em /n_set: " .. tostring(bad))
    return false
  end
  return self.backend.set(node, copy)
end

function Runtime:map(node, control, bus) return self.backend.map(node, control, bus) end

function Runtime:run(node, on) return self.backend.run(node, on) end

-- Escreve um valor num bus de controle. `sync` marca a escrita que o sclang faz com Bus.setSynchronous
-- (memoria compartilhada, sem OSC): no app e um /c_set como outro qualquer, mas o gravador dos testes a
-- distingue das escritas que o original faz por OSC (Bus.set), as unicas que o traco dourado contem.
function Runtime:control_set(bus, value, sync) return self.backend.control_set(bus, value, sync) end

-- Libera um node agora.
function Runtime:free(node)
  if not node then return false end
  local ok = self.backend.free(node)
  self.nodes[node] = nil
  return ok
end

-- O node vai terminar sozinho (envelope com doneAction ou killGate): esquece-o depois de `seconds`.
function Runtime:retire(node, seconds)
  if not node then return end
  self.graveyard[#self.graveyard + 1] = {node = node, at = self:now() + (seconds or 0)}
end

-- Esquece os nodes aposentados cujo prazo passou. Chamado a cada comando.
function Runtime:sweep()
  local now = self:now()
  local keep = {}
  for i = 1, #self.graveyard do
    local entry = self.graveyard[i]
    if entry.at <= now then
      self.backend.forget(entry.node)
      self.nodes[entry.node] = nil
    else
      keep[#keep + 1] = entry
    end
  end
  self.graveyard = keep
end

-- Agenda `callback` para daqui a `seconds` (relogio do backend), uma unica vez. Devolve um identificador para
-- Runtime:cancel, ou false quando o backend nao agenda. Um temporizador cancelado nunca dispara, nem mesmo
-- quando o backend ja o tinha tirado da fila no mesmo ciclo (como o Routine.stop do sclang); close() cancela
-- todos os que restam.
function Runtime:after(seconds, callback)
  if type(self.backend.after) ~= "function" or not finite(seconds) then return false end
  local timer = {cancelled = false, done = false}
  local entry = self.backend.after(math.max(0, seconds), function()
    if timer.cancelled then return end
    timer.done = true
    self.timers[timer] = nil
    callback()
  end)
  if not entry then return false end
  timer.entry = entry
  self.timers[timer] = true
  return timer
end

-- true quando desfez um temporizador pendente; false para nil, um que ja disparou ou um ja cancelado.
function Runtime:cancel(timer)
  if not timer or timer.cancelled or timer.done then return false end
  timer.cancelled = true
  self.timers[timer] = nil
  if type(self.backend.cancel) == "function" then self.backend.cancel(timer.entry) end
  return true
end

local function allocate(self, field, limit, channels, label)
  channels = channels or 1
  local first = self[field]
  if first + channels > limit then error("sem buses " .. label .. " livres") end
  self[field] = first + channels
  return first
end

function Runtime:audio_bus(channels) return allocate(self, "audio_next", M.AUDIO_BUS_LIMIT, channels, "de audio") end

function Runtime:control_bus(channels) return allocate(self, "control_next", M.CONTROL_BUS_LIMIT, channels, "de controle") end

-- Libera o grupo raiz (e com ele todos os nodes da engine) e esquece o que o app registrou.
function Runtime:close()
  local pending = {}
  for timer in pairs(self.timers) do pending[#pending + 1] = timer end
  for i = 1, #pending do self:cancel(pending[i]) end
  if self.root then self.backend.free(self.root) end
  for node in pairs(self.nodes) do self.backend.forget(node) end
  self.nodes = {}
  self.graveyard = {}
  self.root = nil
end

-- ---------------------------------------------------------------------------------------- vozes
-- Lista de vozes no estilo da List do sclang: a mais nova no inicio, a mais antiga no fim.
local VoiceList = {}
VoiceList.__index = VoiceList

function M.voice_list() return setmetatable({items = {}}, VoiceList) end

function VoiceList:add_first(voice) table.insert(self.items, 1, voice) end

function VoiceList:size() return #self.items end

function VoiceList:last() return self.items[#self.items] end

function VoiceList:detect(test)
  for i = 1, #self.items do
    if test(self.items[i]) then return self.items[i], i end
  end
  return nil
end

function VoiceList:remove(voice)
  for i = 1, #self.items do
    if self.items[i] == voice then
      table.remove(self.items, i)
      return true
    end
  end
  return false
end

function VoiceList:clear() self.items = {} end

function VoiceList:each(visit)
  local snapshot = {}
  for i = 1, #self.items do snapshot[i] = self.items[i] end
  for i = 1, #snapshot do visit(snapshot[i]) end
end

-- O servidor avisa o sclang com /n_end quando uma voz termina; o app nao decodifica essa mensagem. Cada voz
-- guarda o instante estimado do fim (`expires`): sem release ainda, math.huge.
function VoiceList:prune(now, on_expire)
  local kept = {}
  for i = 1, #self.items do
    local voice = self.items[i]
    if voice.expires ~= nil and voice.expires <= now then
      if on_expire then on_expire(voice) end
    else
      kept[#kept + 1] = voice
    end
  end
  self.items = kept
end

-- ---------------------------------------------------------------------------------------- instancia
local Instance = {}
Instance.__index = Instance

-- Normaliza `spec.polls` ({{nome, valorNeutro}, ...}) em {{name =, value =}, ...}, na ordem do modulo. Devolve a
-- lista (vazia se o modulo nao declara polls) ou nil, motivo. M.start valida a declaracao antes de subir a engine; a
-- selecao da engine (M.attach) a usa para registrar as polls sem esperar a instancia.
function M.poll_declarations(spec)
  local polls, seen = {}, {}
  local declared = type(spec) == "table" and spec.polls or nil
  if declared == nil then return polls end
  if type(declared) ~= "table" then return nil, "polls invalidas" end
  for i = 1, #declared do
    local item = declared[i]
    local name = type(item) == "table" and item[1] or nil
    if type(name) ~= "string" or name == "" or seen[name] or not finite(item[2]) then
      return nil, "poll invalida na posicao " .. i
    end
    seen[name] = true
    polls[i] = {name = name, value = item[2]}
  end
  return polls
end

-- Inicia a engine descrita por `spec` sobre o backend. Devolve a instancia ou nil, motivo.
function M.start(spec, backend)
  local rt = M.runtime(backend)
  local root = rt:group(0, 0)
  if not root then return nil, "nao foi possivel criar o grupo da engine" end
  rt.root = root
  local ok, built = pcall(spec.new, rt, M)
  if not ok then
    rt:close()
    return nil, tostring(built)
  end
  local index = {}
  for i = 1, #spec.commands do index[spec.commands[i][1]] = spec.commands[i][2] end
  for name in pairs(index) do
    if type(built.handlers[name]) ~= "function" then
      rt:close()
      return nil, "comando sem implementacao: " .. name
    end
  end
  local polls, why = M.poll_declarations(spec)  -- so valida: quem registra as polls e a selecao (M.attach)
  if not polls then
    rt:close()
    return nil, why
  end
  return setmetatable({spec = spec, rt = rt, built = built, formats = index}, Instance)
end

-- Lista {{name=, format=}, ...} na ordem em que a engine registra os comandos.
function Instance:command_list()
  local list = {}
  for i = 1, #self.spec.commands do
    list[i] = {name = self.spec.commands[i][1], format = self.spec.commands[i][2]}
  end
  return list
end

function Instance:has(name) return self.formats[name] ~= nil end

-- Converte os argumentos pelo formato do comando ("iff", "f", "s", ...) e chama o tratador.
-- Devolve false para comando desconhecido ou argumentos invalidos.
function Instance:call(name, args)
  local format = self.formats[name]
  if format == nil then return false end
  local values = {}
  for i = 1, #format do
    local kind = string.sub(format, i, i)
    local raw = args[i]
    if kind == "s" then
      if raw == nil then return false end
      values[i] = tostring(raw)
    else
      local number = tonumber(raw)
      if not finite(number) then
        self.rt:log("engine." .. name .. ": argumento " .. i .. " invalido (" .. tostring(raw) .. ")")
        return false
      end
      if kind == "i" then
        number = number >= 0 and math.floor(number) or math.ceil(number)
      end
      values[i] = number
    end
  end
  self.rt:sweep()
  self.built.handlers[name](unpack(values, 1, #format))
  return true
end

function Instance:free()
  if self.built.free then pcall(self.built.free) end
  self.rt:close()
end

-- ---------------------------------------------------------------------------------------- boot.lua
-- Backend sobre o sc_api do app (OSC genérico do host) e o relógio do host. `timers` ({add=, remove=}, o agendador
-- do boot.lua) e opcional: sem ele a engine nao agenda nada.
local function app_backend(sc, host, timers)
  local backend = {
    group = function(action, target) return sc.group_new(action, target) end,
    synth = function(def, controls, action, target) return sc.new(def, controls, action, target) end,
    set = function(node, controls) return sc.set(node, controls) end,
    map = function(node, control, bus) return sc.map(node, control, bus) end,
    run = function(node, on) return sc.run(node, on) end,
    free = function(node) return sc.free(node) end,
    forget = function(node) sc._forget_auto_freed(node) end,
    control_set = function(bus, value) return sc.control_set(bus, value) end,  -- o app ignora o marcador `sync`
    now = function() return host.now() end,
    log = function(text) host.log(tostring(text), false) end,
  }
  if timers then
    backend.after = function(seconds, callback) return timers.add(host.now() + seconds, callback) end
    backend.cancel = function(entry) return timers.remove(entry) end
  end
  return backend
end
M.app_backend = app_backend

-- Define no `engine` do boot.lua os ganchos que o ciclo de carga das engines nativas usa:
--   engine._layer_has(nome)   a camada tem a engine?             (engine.load)
--   engine._layer_select()    escolhe a engine de engine.name    (engine_start_native); guarda engine._layer_polls
--   engine._layer_start()     cria a instancia depois do /synced (engine_poll_native)
--   engine._layer_discard()   libera a instancia                 (reset e fallback)
-- As polls valem desde a selecao, nao desde a instancia: norns.script.run chama o init() do script logo depois de
-- iniciar a carga (os comandos esperam na fila), e o init do Passersby ja faz poll.set(...):start(). O boot.lua as
-- le de engine._layer_polls e as zera junto com engine._layer_spec (inicio da carga e engine._reset_native).
-- Sem esta chamada os ganchos ficam nil e o boot.lua se comporta como antes. `timers` e o agendador do boot.lua
-- ({add = sched_add, remove = sched_remove}); veja app_backend.
function M.attach(engine, sc, host, timers)
  function engine._layer_has(name) return M.has(name) end

  function engine._layer_select()
    engine._layer_polls = nil
    if not M.has(engine.name) then
      engine._layer_spec = nil
      return false
    end
    local ok, spec = pcall(M.find, engine.name)
    if not ok or type(spec) ~= "table" then
      host.log("Engine '" .. tostring(engine.name) .. "': modulo da camada de engines com erro: " .. tostring(spec), true)
      engine._layer_spec = nil
      return false
    end
    local polls, why = M.poll_declarations(spec)
    if not polls then
      host.log("Engine '" .. tostring(engine.name) .. "': " .. tostring(why), true)
      engine._layer_spec = nil
      return false
    end
    engine._layer_spec = spec
    engine._layer_polls = polls
    return true
  end

  function engine._layer_start()
    local spec = engine._layer_spec
    if not spec then return false end
    local instance, why = M.start(spec, app_backend(sc, host, timers))
    if not instance then
      host.log("Engine '" .. tostring(engine.name) .. "': " .. tostring(why), true)
      return false
    end
    engine._layer_instance = instance
    engine._registered_commands = instance:command_list()
    return true
  end

  function engine._layer_discard()
    local instance = engine._layer_instance
    engine._layer_instance = nil
    if not instance then return end
    local ok, err = pcall(instance.free, instance)
    if not ok then host.log("Engine '" .. tostring(engine.name) .. "': erro ao liberar: " .. tostring(err), true) end
  end
end

return M
