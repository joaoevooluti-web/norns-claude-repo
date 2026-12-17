-- Host de teste para rodar um script norns REAL (o Passersby, em PassersbyScriptCompatibilityTest) sobre o codigo de
-- producao do boot.lua, sem Android.
--
-- Vem depois de engine_lifecycle_host.lua + as fatias de producao do ciclo de engines (EngineLayerLifecycleTest.runtime)
-- e das fatias do carregador de scripts (require/include, _norns.load_script, norns.script.run, safe, noop,
-- midi.to_msg), que o teste Java monta nesta ordem. O Java injeta antes deste arquivo:
--   SCREEN_NAMES  lista dos nomes que LuaHost registra em screen (so existem estes, como no app)
--   FILES         caminho absoluto -> fonte do script/da lib do script (o "dust" do teste)
--   ASSETS(path)  conteudo de app/src/main/assets/<path> ou nil (o host.read_asset do app)
-- O que e do app de verdade (require, include, carregador, polls, camada de engines, paramset, ui, musicutil,
-- graph...) nao e dublado aqui; so o que o Android fornece: tela, metro, midi/grid fisicos e o sistema de arquivos.

params_changed = 0
host.read_asset = function(path) return ASSETS(path) end
host.read_file = function(path) return FILES[path] end
host.mkdir = function() return true end
host.params_changed = function() params_changed = params_changed + 1 end

-- host.log do fixture guarda so o texto; aqui tambem as linhas marcadas como erro.
error_logs = {}
do
  local plain_log = host.log
  host.log = function(text, is_error)
    plain_log(text, is_error)
    if is_error then error_logs[#error_logs + 1] = tostring(text) end
  end
end

-- Bibliotecas globais, como no boot.lua (que as cria depois de definir require).
util = require 'util'
tab = require 'tabutil'
controlspec = require 'controlspec'
paramset = require 'paramset'
formatters = require 'formatters'
params = paramset.new()
audio.add_params = function() end
add_system_params = function() end
_norns._script_generation = 0
_norns.cleanup = function() cleanup_calls = (cleanup_calls or 0) + 1 end

-- ----------------------------------------------------------------------------------------------- tela
-- screen tem exatamente as funcoes que LuaHost registra: chamar outra falha como no app ("attempt to call a nil value").
-- Cada chamada fica em `draw` como {op = nome, n = quantidade, ...argumentos}.
draw = {}
screen = {}
for _, name in ipairs(SCREEN_NAMES) do
  screen[name] = function(...)
    draw[#draw + 1] = {op = name, n = select('#', ...), ...}
    if name == "text_extents" then return #tostring((...) or "") * 5 end
    if name == "current_point" then return 0, 0 end
    return nil
  end
end

function clear_draw() draw = {} end

function draw_count(op)
  local count = 0
  for i = 1, #draw do if draw[i].op == op then count = count + 1 end end
  return count
end

-- texto desenhado com screen.text*, na ordem
function drawn_text()
  local out = {}
  for i = 1, #draw do
    local item = draw[i]
    if item.op == "text" or item.op == "text_right" or item.op == "text_center" then out[#out + 1] = tostring(item[1]) end
  end
  return table.concat(out, "|")
end

-- ----------------------------------------------------------------------------------------------- metro
metros = {}
metro = {
  init = function()
    local m = {is_running = false, time = 1, started = 0}
    function m:start(time)
      if type(time) == "number" then self.time = time end
      self.is_running = true
      self.started = self.started + 1
      return true
    end
    function m:stop() self.is_running = false; return true end
    metros[#metros + 1] = m
    return m
  end,
}

-- ----------------------------------------------------------------------------------------------- midi e grid
-- midi.to_msg e o de producao; connect devolve um dispositivo por porta, onde o script pendura `event`.
midi_devices = {}
function midi.connect(n)
  n = n or 1
  if not midi_devices[n] then midi_devices[n] = {id = n, name = "teste", event = nil} end
  return midi_devices[n]
end

function send_midi(bytes, port)
  local device = assert(midi_devices[port or 1], "o script nao chamou midi.connect")
  assert(type(device.event) == "function", "o script nao pendurou midi_in_device.event")
  device.event(bytes)
end

grid_devices = {}
grid_calls = {}
grid = {
  connect = function(n)
    n = n or 1
    if not grid_devices[n] then
      local device = {id = n, name = "teste", cols = 16, rows = 8, key = nil}
      function device:led(x, y, z) grid_calls[#grid_calls + 1] = {"led", x, y, z} end
      function device:all(z) grid_calls[#grid_calls + 1] = {"all", z} end
      function device:refresh() grid_calls[#grid_calls + 1] = {"refresh"} end
      grid_devices[n] = device
    end
    return grid_devices[n]
  end,
}

function press_grid(x, y, z, port)
  local device = assert(grid_devices[port or 1], "o script nao chamou grid.connect")
  assert(type(device.key) == "function", "o script nao pendurou grid_device.key")
  device.key(x, y, z)
end

-- ----------------------------------------------------------------------------------------------- script
SCRIPT_PATH = "/dust/code/passersby/passersby.lua"

-- O fluxo do app: _norns.load_script le o arquivo, roda o chunk, chama norns.script.run (engine.load assincrono,
-- init() logo em seguida com os comandos na fila, bang dos params novos, redraw). A carga so termina em complete_load().
function run_script(path)
  return _norns.load_script(path or SCRIPT_PATH)
end

-- Ultimo valor que um /n_set mandou para o controle `name` do node `node` (nil se nunca).
function last_control(node, name)
  for i = #osc, 1, -1 do
    local message = osc[i]
    if message.path == "/n_set" and message.args[1] == node then
      for j = 2, #message.args - 1, 2 do
        if message.args[j] == name then return message.args[j + 1] end
      end
    end
  end
  return nil
end

-- Quantos /n_set mandaram o controle `name` ao node `node`.
function control_count(node, name)
  local count = 0
  for i = 1, #osc do
    local message = osc[i]
    if message.path == "/n_set" and message.args[1] == node then
      for j = 2, #message.args - 1, 2 do
        if message.args[j] == name then count = count + 1 end
      end
    end
  end
  return count
end

-- Um quadro do metro de tela do script (15 Hz no norns): update() e, se algo mudou, redraw().
-- As chamadas de tela do quadro ficam em `draw`.
function frame()
  clear_draw()
  local refresh = assert(metros[2], "o script nao criou o metro de tela")
  assert(refresh.is_running and type(refresh.event) == "function", "o metro de tela nao esta rodando")
  refresh.event()
end

-- Ids dos nodes da engine, na ordem de criacao: LFOs, voz e reverb.
function engine_nodes()
  local created = sent("/s_new")
  assert(#created >= 3, "a engine nao criou os tres nodes")
  return {lfos = created[1].args[2], voice = created[2].args[2], reverb = created[3].args[2]}
end

function osc_dump(from)
  local lines = {}
  for i = from or 1, #osc do
    local args = {}
    for j = 1, #osc[i].args do args[j] = tostring(osc[i].args[j]) end
    lines[#lines + 1] = osc[i].path .. " " .. table.concat(args, ",")
  end
  return table.concat(lines, " ; ")
end

-- Gira o encoder `n` (delta -5 e, se o parametro nao mudar por estar no limite, +5) e confere que o parametro `id`
-- mudou e que o controle `control` do node recebeu, por /n_set, o valor do parametro (ou map(valor)).
function nudge(n, id, node, control, map)
  local before = params:get(id)
  local sent_before = control_count(node, control)
  enc(n, -5)
  if params:get(id) == before then enc(n, 5) end
  local after = params:get(id)
  assert(after ~= before, id .. " nao mudou com o encoder " .. n)
  assert(control_count(node, control) > sent_before, control .. " nao chegou ao servidor: " .. osc_dump())
  local expected = map and map(after) or after
  local got = last_control(node, control)
  assert(got ~= nil and math.abs(got - expected) < 1e-9, control .. " = " .. tostring(got) .. ", esperado " .. tostring(expected))
  return after
end
