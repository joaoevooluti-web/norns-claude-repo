-- Sawed (melocoi, script _awed; MIT): port Lua de Engine_Sawed.sc (fonte em tools/engine-lab/sources/awed).
-- Serra em ruido passada por um ressonador. Os comandos de parametro so guardam o valor; cada "hz" cria um synth
-- que se libera sozinho no fim do envelope (atk + sus + rel).
--
-- Como no original, a frequencia do synth e a do parametro "freq": o sclang monta [freq, hz] ++ parametros, e o
-- "freq" dos parametros vem depois. Diferenca deliberada: no maximo 24 vozes ao mesmo tempo (a mais antiga e
-- liberada), para o celular aguentar envelopes longos.
return function(lib)
  local DEF = "sawed_Sawed"
  local MAX_VOICES = 24
  local DEFAULTS = {
    atk = 5, sus = 0, rel = 8, c1 = 3, c2 = -3, freq = 200, fMult = 1, detune = 0.02, detRte = 0.25, pan = 0,
    driftSpeed = 0.125, driftSpread = 0.3, driftStart = 0, wrap = 0, cfmin = 100, cfmax = 101, rqmin = 0.005,
    rqmax = 0.009, c3 = 3, deviate = 100, amp = 1,
  }

  local names = {}
  for name in pairs(DEFAULTS) do names[#names + 1] = name end
  table.sort(names)
  local commands = {}
  for i = 1, #names do commands[i] = {names[i], "f"} end
  commands[#commands + 1] = {"hz", "f"}

  local function new(rt)
    local params, handlers = {}, {}
    for name, value in pairs(DEFAULTS) do
      params[name] = value
      handlers[name] = function(v) params[name] = v end
    end
    local voices = lib.voice_list()

    function handlers.hz(hz)
      voices:prune(rt:now(), function(voice) rt.backend.forget(voice.node) rt.nodes[voice.node] = nil end)
      if voices:size() >= MAX_VOICES then
        local oldest = voices:last()
        rt:free(oldest.node)
        voices:remove(oldest)
      end
      local controls = {}
      for name, value in pairs(params) do controls[name] = value end
      local node = rt:synth(DEF, controls, 0, rt.root)
      if not node then return end
      local length = math.max(0, controls.atk) + math.max(0, controls.sus) + math.max(0, controls.rel)
      voices:add_first({node = node, expires = rt:now() + length + lib.RELEASE_MARGIN})
    end

    return {handlers = handlers}
  end

  return {synthdef = "Sawed.scsyndef", prefix = "sawed", commands = commands, defs = {voice = DEF}, new = new}
end
