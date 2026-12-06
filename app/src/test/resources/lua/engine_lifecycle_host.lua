-- Dublês de host para executar, sem Android, o ciclo de carga de engines do boot.lua de producao
-- (EngineLayerLifecycleTest). Tudo aqui e global de proposito: o teste Java carrega este arquivo e depois as
-- fatias do boot.lua no mesmo ambiente.
--
-- Nao define `unpack`: o LuaJ do app (Lua 5.2) so tem table.unpack, e o boot.lua tem de funcionar assim.

tasks = {}           -- entradas {t =, fn =} agendadas por sched_add (o polling do /synced e os temporizadores)
replies = {}         -- respostas OSC que o "servidor" entrega a host.sc_poll_reply
osc = {}             -- mensagens enviadas ao servidor: {path = , args = {...}} (inteiros OSC viram numeros)
sync_ids = {}        -- ids dos /sync enviados
logs = {}            -- linhas de host.log
java_commands = {}   -- comandos que vazariam para o SynthCore Java
selected_engine = nil
loaded_synthdef = nil
clock = 1
server_running = true
synthdef_ok = true
fail_paths = {}      -- fail_paths["/g_new"] = true faz host.sc_send recusar essa mensagem

-- Um agendamento ate 0,5 s adiante (o polling do /synced pede "agora + 0,01 s") e "ansioso": qualquer tick() o
-- executa, como o stub antigo que rodava tudo. Os mais longos (a pausa de 8,01 s do Passersby) so vencem quando
-- `clock` os alcanca.
sched_add = function(t, fn)
  local entry = {t = t, fn = fn, eager = (t - clock) <= 0.5}
  tasks[#tasks + 1] = entry
  return entry
end
sched_remove = function(entry)
  for i = #tasks, 1, -1 do
    if tasks[i] == entry then
      table.remove(tasks, i)
      return true
    end
  end
  return false
end
engine_kolor_cleanup = function() end
softcut = {_engine_cut_level = 0}
audio = {level_eng_cut = function() return true end}
engine = {name = "none", loaded = false, _native_generation = 0, _native_state = "java",
          _native_params = {}, _native_pending = {}}
safe = function(fn, ...) return pcall(fn, ...) end

host = {
  now = function() return clock end,
  log = function(text, is_error) logs[#logs + 1] = tostring(text) end,
  engine_load = function(name) selected_engine = name end,
  engine_cmd = function(name) java_commands[#java_commands + 1] = tostring(name); return true end,
  sc_available = function() return server_running end,
  sc_load_synthdef = function(name) loaded_synthdef = name; return synthdef_ok end,
  sc_poll_reply = function()
    if #replies == 0 then return nil end
    return table.remove(replies, 1)
  end,
  sc_send = function(path, args)
    if fail_paths[path] then return false end
    local plain = {}
    for i = 1, #args do
      local value = args[i]
      if type(value) == "table" and value.__norns_sc_int ~= nil then value = value.__norns_sc_int end
      plain[i] = value
    end
    osc[#osc + 1] = {path = path, args = plain}
    if path == "/sync" then sync_ids[#sync_ids + 1] = plain[1] end
    return true
  end,
}

-- Executa uma vez cada tarefa vencida (o polling se reagenda sozinho); veja sched_add.
function tick()
  local batch, later = {}, {}
  for i = 1, #tasks do
    local entry = tasks[i]
    if entry.eager or entry.t <= clock then batch[#batch + 1] = entry else later[#later + 1] = entry end
  end
  tasks = later
  for i = 1, #batch do batch[i].fn() end
  return #batch
end

-- Avanca o relogio do host e roda o que venceu.
function advance(seconds)
  clock = clock + seconds
  return tick()
end

-- O servidor confirma o SynthDef (/done) e o ultimo /sync; roda o polling.
function complete_load()
  replies[#replies + 1] = {address = "/done", command = "/d_recv"}
  replies[#replies + 1] = {address = "/synced", sync_id = sync_ids[#sync_ids]}
  return tick()
end

-- Mensagens enviadas com esse caminho.
function sent(path)
  local list = {}
  for i = 1, #osc do
    if osc[i].path == path then list[#list + 1] = osc[i] end
  end
  return list
end

-- Caminhos de todas as mensagens, na ordem, separados por espaco.
function osc_paths()
  local paths = {}
  for i = 1, #osc do paths[#paths + 1] = osc[i].path end
  return table.concat(paths, " ")
end

-- Valor do controle `name` numa mensagem /s_new ou /n_set (pares nome/valor depois dos argumentos fixos).
function control(message, name)
  local first = message.path == "/s_new" and 5 or 2
  for i = first, #message.args - 1, 2 do
    if message.args[i] == name then return message.args[i + 1] end
  end
  return nil
end
