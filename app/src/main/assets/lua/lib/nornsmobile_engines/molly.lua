-- MollyThePoly (Mark Eats, v1.0.2, GPL-3.0): port Lua de Engine_MollyThePoly.sc para o scsynth nativo.
-- Original: https://github.com/markwheeler/molly_the_poly  (fonte em tools/engine-lab/sources/molly-the-poly)
--
-- Os SynthDefs (voice, lfo, mixer) saem do Engine Lab e ficam em MollyThePoly.scsyndef com o prefixo
-- "molly_". Este modulo refaz o que o alloc/addCommand da classe faz: grupo de vozes, LFO e mixer
-- (com chorus) e os 46 comandos, na mesma ordem de mensagens que o sclang gera.
--
-- Diferenca deliberada: o sclang remove a voz da lista quando o servidor avisa /n_end; o app nao decodifica
-- essa mensagem, entao cada voz guarda o instante estimado em que termina (release + margem).
return function(lib)
  local MAX_VOICES = 10
  local DEFS = {voice = "molly_voice", lfo = "molly_lfo", mixer = "molly_mixer"}

  local commands = {
    {"noteOn", "iff"}, {"noteOff", "i"}, {"noteOffAll", ""}, {"noteKill", "i"}, {"noteKillAll", ""},
    {"pitchBend", "if"}, {"pitchBendAll", "f"}, {"pressure", "if"}, {"pressureAll", "f"},
    {"timbre", "if"}, {"timbreAll", "f"},
    {"oscWaveShape", "i"}, {"pwMod", "f"}, {"pwModSource", "i"}, {"freqModLfo", "f"}, {"freqModEnv", "f"},
    {"glide", "f"}, {"mainOscLevel", "f"}, {"subOscLevel", "f"}, {"subOscDetune", "f"}, {"noiseLevel", "f"},
    {"hpFilterCutoff", "f"}, {"lpFilterType", "i"}, {"lpFilterCutoff", "f"}, {"lpFilterResonance", "f"},
    {"lpFilterCutoffEnvSelect", "i"}, {"lpFilterCutoffModEnv", "f"}, {"lpFilterCutoffModLfo", "f"},
    {"lpFilterTracking", "f"}, {"lfoFade", "f"},
    {"env1Attack", "f"}, {"env1Decay", "f"}, {"env1Sustain", "f"}, {"env1Release", "f"},
    {"env2Attack", "f"}, {"env2Decay", "f"}, {"env2Sustain", "f"}, {"env2Release", "f"},
    {"ampMod", "f"}, {"ringModFade", "f"}, {"ringModMix", "f"},
    {"amp", "f"}, {"chorusMix", "f"}, {"lfoFreq", "f"}, {"lfoWaveShape", "i"}, {"ringModFreq", "f"},
  }

  -- Comandos que guardam o valor e o repassam ao grupo de vozes (o controle tem o nome do comando).
  local GROUP_PARAMS = {
    "oscWaveShape", "pwMod", "pwModSource", "freqModLfo", "freqModEnv", "glide", "mainOscLevel",
    "subOscLevel", "subOscDetune", "noiseLevel", "hpFilterCutoff", "lpFilterType", "lpFilterCutoff",
    "lpFilterResonance", "lpFilterCutoffEnvSelect", "lpFilterCutoffModEnv", "lpFilterCutoffModLfo",
    "lpFilterTracking", "lfoFade", "env1Attack", "env1Decay", "env1Sustain", "env1Release",
    "env2Attack", "env2Decay", "env2Sustain", "env2Release", "ampMod", "ringModFade", "ringModMix",
  }

  -- Controles do SynthDef \voice que acompanham o estado da engine, na ordem em que o sclang os passa.
  local VOICE_STATE_CONTROLS = {
    "oscWaveShape", "pwMod", "pwModSource", "freqModLfo", "freqModEnv", "lastFreq", "glide",
    "mainOscLevel", "subOscLevel", "subOscDetune", "noiseLevel", "hpFilterCutoff", "lpFilterType",
    "lpFilterCutoff", "lpFilterResonance", "lpFilterCutoffEnvSelect", "lpFilterCutoffModEnv",
    "lpFilterCutoffModLfo", "lpFilterTracking", "lfoFade", "env1Attack", "env1Decay", "env1Sustain",
    "env1Release", "env2Attack", "env2Decay", "env2Sustain", "env2Release", "ampMod", "ringModFade",
    "ringModMix",
  }

  local function new(rt)
    local state = {
      pitchBendRatio = 1, oscWaveShape = 0, pwMod = 0, pwModSource = 0, freqModLfo = 0, freqModEnv = 0,
      lastFreq = 0, glide = 0, mainOscLevel = 1, subOscLevel = 0, subOscDetune = 0, noiseLevel = 0,
      hpFilterCutoff = 10, lpFilterType = 0, lpFilterCutoff = 440, lpFilterResonance = 0.2,
      lpFilterCutoffEnvSelect = 0, lpFilterCutoffModEnv = 0, lpFilterCutoffModLfo = 0,
      lpFilterTracking = 1, lfoFade = 0, env1Attack = 0.01, env1Decay = 0.3, env1Sustain = 0.5,
      env1Release = 0.5, env2Attack = 0.01, env2Decay = 0.3, env2Sustain = 0.5, env2Release = 0.5,
      ampMod = 0, channelPressure = 0, timbre = 0, ringModFade = 0, ringModMix = 0,
    }
    local voices = lib.voice_list()
    local handlers = {}

    local voice_group = rt:group(0, rt.root)
    if not voice_group then error("nao foi possivel criar o grupo de vozes") end
    local lfo_bus = rt:control_bus(1)
    local ring_mod_bus = rt:audio_bus(1)
    local mixer_bus = rt:audio_bus(1)
    local lfo = rt:synth(DEFS.lfo, {lfoOut = lfo_bus, ringModOut = ring_mod_bus}, 0, rt.root)
    local mixer = rt:synth(DEFS.mixer, {["in"] = mixer_bus, out = rt.out_bus}, 1, rt.root)
    if not lfo or not mixer then error("nao foi possivel criar o LFO e o mixer") end

    -- O envelope 2 fecha a voz (doneAction): o fim depende do release vigente no noteOff.
    local function release_end(now) return now + math.max(0, state.env2Release) + lib.RELEASE_MARGIN end

    local function find_voice(id)
      return (voices:detect(function(voice) return voice.id == id end))
    end

    local function forget_voice(voice)
      rt:retire(voice.node, 0)
    end

    -- Fecha a voz depressa: gate e killGate (o killEnvelope libera o node em 10 ms).
    local function kill_voice(voice)
      rt:set(voice.node, {gate = 0})
      rt:set(voice.node, {killGate = 0})
      voices:remove(voice)
      rt:retire(voice.node, 0.01 + lib.RELEASE_MARGIN)
    end

    handlers.noteOn = function(id, freq, vel)
      voices:prune(rt:now(), forget_voice)
      -- Remove a voz de mesmo id ou, no limite de vozes, a primeira solta (gate 0) ou a mais antiga.
      local remove = find_voice(id)
      if remove == nil and voices:size() >= MAX_VOICES then
        remove = voices:detect(function(voice) return voice.gate == 0 end)
        if remove == nil then remove = voices:last() end
      end
      if remove ~= nil then kill_voice(remove) end

      if state.lastFreq == 0 then state.lastFreq = freq end

      local controls = {
        out = mixer_bus,
        lfoIn = lfo_bus,
        ringModIn = ring_mod_bus,
        freq = freq,
        pitchBendRatio = state.pitchBendRatio,
        gate = 1,
        vel = 0.3 + 0.7 * math.max(0, math.min(1, vel)),  -- vel.linlin(0, 1, 0.3, 1)
        pressure = state.channelPressure,
        timbre = state.timbre,
      }
      for i = 1, #VOICE_STATE_CONTROLS do
        local name = VOICE_STATE_CONTROLS[i]
        controls[name] = state[name]
      end
      local node = rt:synth(DEFS.voice, controls, 0, voice_group)
      if node then
        voices:add_first({id = id, node = node, gate = nil, expires = math.huge})
      end
      state.lastFreq = freq
    end

    handlers.noteOff = function(id)
      local voice = find_voice(id)
      if voice == nil then return end
      rt:set(voice.node, {gate = 0})
      if voice.gate ~= 0 then voice.expires = release_end(rt:now()) end
      voice.gate = 0
    end

    handlers.noteOffAll = function()
      rt:set(voice_group, {gate = 0})
      local ending = release_end(rt:now())
      voices:each(function(voice)
        if voice.gate ~= 0 then voice.expires = ending end
        voice.gate = 0
      end)
    end

    handlers.noteKill = function(id)
      local voice = find_voice(id)
      if voice == nil then return end
      kill_voice(voice)
    end

    handlers.noteKillAll = function()
      rt:set(voice_group, {gate = 0})
      rt:set(voice_group, {killGate = 0})
      voices:each(forget_voice)
      voices:clear()
    end

    handlers.pitchBend = function(id, ratio)
      local voice = find_voice(id)
      if voice ~= nil then rt:set(voice.node, {pitchBendRatio = ratio}) end
    end

    handlers.pitchBendAll = function(ratio)
      state.pitchBendRatio = ratio
      rt:set(voice_group, {pitchBendRatio = ratio})
    end

    handlers.pressure = function(id, value)
      local voice = find_voice(id)
      if voice ~= nil then rt:set(voice.node, {pressure = value}) end
    end

    handlers.pressureAll = function(value)
      state.channelPressure = value
      rt:set(voice_group, {pressure = value})
    end

    handlers.timbre = function(id, value)
      local voice = find_voice(id)
      if voice ~= nil then rt:set(voice.node, {timbre = value}) end
    end

    handlers.timbreAll = function(value)
      state.timbre = value
      rt:set(voice_group, {timbre = value})
    end

    for i = 1, #GROUP_PARAMS do
      local name = GROUP_PARAMS[i]
      handlers[name] = function(value)
        state[name] = value
        rt:set(voice_group, {[name] = value})
      end
    end

    handlers.amp = function(value) rt:set(mixer, {amp = value}) end
    handlers.chorusMix = function(value) rt:set(mixer, {chorusMix = value}) end
    handlers.lfoFreq = function(value) rt:set(lfo, {lfoFreq = value}) end
    handlers.lfoWaveShape = function(value) rt:set(lfo, {lfoWaveShape = value}) end
    handlers.ringModFreq = function(value) rt:set(lfo, {ringModFreq = value}) end

    return {handlers = handlers, voices = voices, state = state}
  end

  return {
    synthdef = "MollyThePoly.scsyndef",
    prefix = "molly",
    commands = commands,
    defs = DEFS,
    max_voices = MAX_VOICES,
    new = new,
  }
end
