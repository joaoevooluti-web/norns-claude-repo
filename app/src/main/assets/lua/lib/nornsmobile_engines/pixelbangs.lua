-- Pixelbangs (distropolis/pixels, derivado do `thebangs` de catfact, dominio publico): port Lua de Engine_Pixelbangs.sc,
-- Thebgs e OneshVoicer (fontes em tools/engine-lab/sources/pixels; licenca MIT do repositorio pixels). Percussivo: cada "hz"/"hz1" toca um synth
-- novo, que se libera no fim de attack + release.
--
-- Os SynthDefs vem de tools/engine-lab/ports/pixelbangs (um por algoritmo, com os valores como controles). O app
-- nao recebe o fim dos synths, entao uma voz conta como tocando por attack + release segundos.
return function(lib)
  local ALGOS = {"square", "square_mod1", "square_mod2", "sinfmlp", "sinfb", "reznoise", "klanglin", "klangexp"}
  local MAX_VOICES = 32

  local commands = {{"hz1", "f"}}
  for _, name in ipairs({"hz2", "mod1", "mod2", "amp", "pan", "attack", "release"}) do
    commands[#commands + 1] = {name, "f"}
  end
  for _, c in ipairs({{"algoName", "s"}, {"algoIndex", "i"}, {"stealMode", "i"}, {"stealIndex", "i"},
      {"stopAllVoices", ""}, {"maxVoices", "i"}, {"hz", "f"}, {"pw", "f"}, {"cutoff", "f"}, {"gain", "f"}}) do
    commands[#commands + 1] = c
  end

  local known = {}
  local defs = {}
  for _, algo in ipairs(ALGOS) do
    known[algo] = true
    defs[algo] = "pixelbangs_" .. algo
  end

  local function new(rt)
    local params = {hz1 = 330, hz2 = 10000, mod1 = 0.5, mod2 = 0, amp = 0.1, pan = 0, attack = 0.01, release = 2}
    local algo = ALGOS[1]
    local steal_mode, steal_index, max_voices = 1, 0, MAX_VOICES
    local voices = {}  -- a mais antiga primeiro
    local handlers = {}

    local function prune()
      local now, kept = rt:now(), {}
      for i = 1, #voices do
        local v = voices[i]
        if v.expires > now then
          kept[#kept + 1] = v
        else
          rt.backend.forget(v.node)
          rt.nodes[v.node] = nil
        end
      end
      voices = kept
    end

    local function stop(v) rt:set(v.node, {gate = 0}) rt:retire(v.node, 0.1) end

    -- stealMode: 0 = a de indice stealIndex, 1 = a mais antiga, 2 = a mais nova, 3 = ignora a nota nova
    local function steal()
      if steal_mode == 3 or #voices == 0 then return end
      local index = 1
      if steal_mode == 0 then index = math.max(1, math.min(#voices, steal_index + 1)) end
      if steal_mode == 2 then index = #voices end
      stop(table.remove(voices, index))
    end

    local function bang()
      prune()
      if #voices >= max_voices then
        steal()
        if steal_mode == 3 then return end
      end
      local controls = {out = rt.out_bus}
      for name, value in pairs(params) do controls[name] = value end
      local node = rt:synth(defs[algo], controls, 0, rt.root)
      if not node then return end
      local length = math.max(0, params.attack) + math.max(0, params.release)
      voices[#voices + 1] = {node = node, expires = rt:now() + length}
    end

    for name in pairs(params) do
      handlers[name] = function(v) params[name] = v end
    end
    local function note(hz) params.hz1 = hz bang() end
    handlers.hz1 = note
    handlers.hz = note
    handlers.pw = function(v) params.mod1 = v end
    handlers.cutoff = function(v) params.hz2 = v end
    handlers.gain = function(v) params.mod2 = v end
    handlers.algoName = function(name)
      if known[name] then algo = name else rt:log("Pixelbangs: algoritmo desconhecido " .. tostring(name)) end
    end
    handlers.algoIndex = function(i) if ALGOS[i] then algo = ALGOS[i] end end
    handlers.stealMode = function(v) steal_mode = v end
    handlers.stealIndex = function(v) steal_index = v end
    handlers.maxVoices = function(v)
      prune()
      max_voices = math.max(1, math.min(MAX_VOICES, v))
      while #voices > max_voices and steal_mode ~= 3 do steal() end
    end
    handlers.stopAllVoices = function()
      prune()
      for i = 1, #voices do stop(voices[i]) end
      voices = {}
    end

    return {handlers = handlers}
  end

  return {synthdef = "Pixelbangs.scsyndef", prefix = "pixelbangs", commands = commands, defs = defs,
    max_voices = MAX_VOICES, no_golden = true, new = new}
end
