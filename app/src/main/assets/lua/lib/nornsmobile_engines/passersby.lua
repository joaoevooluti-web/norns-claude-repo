-- Passersby (Mark Eats, v1.2.0, GPL-3.0): port Lua de Engine_Passersby.sc para o scsynth nativo.
-- Original: https://github.com/markwheeler/passersby  (fonte em tools/engine-lab/sources/passersby)
--
-- Sintetizador monofonico "west coast": oscilador com dobras de onda, FM basica e um lowpass gate. O Engine Lab
-- compila os tres SynthDefs (lfos, synthVoice e reverb) para Passersby.scsyndef, com o prefixo "passersby_".
-- Este modulo refaz o que o alloc/addCommands da classe faz: um bus de controle de 9 canais (as modulacoes dos
-- LFOs), um bus de audio (a saida da voz, que entra na reverb), os tres nodes e os 36 comandos.
--
-- Como no original:
--   * ha UMA voz (o node synthVoice, criado pausado); as notas formam uma pilha: noteOn empilha e toca a nota
--     nova, soltar a nota que soa devolve a voz para a anterior da pilha, e so quando a pilha esvazia o gate
--     cai (noteKill tambem derruba o killGate, que fecha a voz em 10 ms);
--   * depois do ultimo gate 0 a voz e pausada (n_run 0) 8,01 s depois (o release mais longo possivel, maxDecay
--     8 s) e religada por qualquer noteOn; o original usa um Routine que o noteOn e cada novo gate 0 param.
--
-- Diferencas deliberadas:
--   * o \lfos original envia /replyLfos (SendReply, 15 vezes por segundo) para alimentar as polls de interface
--     (waveShapeMod, waveFoldsMod, fm1AmountMod, fm2AmountMod, attackMod, peakMulMod, decayMod, reverbMixMod).
--     O app so esvazia a fila de respostas do servidor (128 posicoes) durante cargas e nao decodifica
--     /replyLfos, entao o SynthDef do app nao tem o SendReply (tools/engine-lab/patches/Engine_Passersby.sed):
--     o som e identico. O script faz poll.set(...):start() sem checar nil (um poll ausente derruba o init),
--     entao as oito polls existem aqui, mas inertes: nunca disparam e valem o neutro da modulacao (0, e 1 na
--     peakMulMod, um multiplicador). A tela do script nao mostra a modulacao do LFO nem do drift;
--   * o Routine da pausa usa o agendador do app (Runtime:after), com cancelamento garantido: um noteOn que chega
--     no mesmo ciclo em que o prazo vence nunca perde a nota para a pausa;
--   * Synth.newPaused manda o s_new e o n_run 0 num bundle; aqui sao duas mensagens seguidas (a voz nasce com
--     todos os gates em 0, entao um bloco sem pausa e silencioso);
--   * o original testa synthVoice.notNil em cada comando; aqui os nodes existem desde a carga (se algum nao puder
--     ser criado a engine nem inicia).
return function(lib)
  local DEFS = {lfos = "passersby_lfos", voice = "passersby_synthVoice", reverb = "passersby_reverb"}
  local NUM_LFO_DESTS = 9
  local MAX_DECAY = 8  -- teto do parametro decay (o `maxDecay` do SynthDef) e base da pausa

  -- Polls da engine original (this.addPoll, periodic: false), na ordem em que o alloc as registra, com o valor
  -- neutro de cada modulacao (as saidas 1 a 8 do \lfos; a 0, a razao de frequencia, nao tem poll). Veja o cabecalho.
  local POLLS = {
    {"waveShapeMod", 0}, {"waveFoldsMod", 0}, {"fm1AmountMod", 0}, {"fm2AmountMod", 0},
    {"attackMod", 0}, {"peakMulMod", 1}, {"decayMod", 0}, {"reverbMixMod", 0},
  }

  -- Parametros da voz: o comando tem o nome do controle do SynthDef synthVoice.
  local VOICE_PARAMS = {
    {"glide", "f"}, {"waveShape", "f"}, {"waveFolds", "f"}, {"fm1Ratio", "f"}, {"fm2Ratio", "f"},
    {"fm1Amount", "f"}, {"fm2Amount", "f"}, {"envType", "i"}, {"attack", "f"}, {"peak", "f"},
    {"decay", "f"}, {"amp", "f"},
  }
  -- Parametros dos LFOs: o comando tem o nome do controle do SynthDef lfos.
  local LFO_PARAMS = {
    {"lfoShape", "i"}, {"lfoFreq", "f"}, {"lfoToFreqAmount", "f"}, {"lfoToWaveShapeAmount", "f"},
    {"lfoToWaveFoldsAmount", "f"}, {"lfoToFm1Amount", "f"}, {"lfoToFm2Amount", "f"},
    {"lfoToAttackAmount", "f"}, {"lfoToPeakAmount", "f"}, {"lfoToDecayAmount", "f"},
    {"lfoToReverbMixAmount", "f"}, {"drift", "f"},
  }

  -- Mesma ordem em que o addCommands do original registra os comandos.
  local commands = {
    {"noteOn", "iff"}, {"noteOff", "i"}, {"noteOffAll", ""}, {"noteKill", "i"}, {"noteKillAll", ""},
    {"pitchBend", "if"}, {"pitchBendAll", "f"}, {"pressure", "if"}, {"pressureAll", "f"},
    {"timbre", "if"}, {"timbreAll", "f"},
  }
  for i = 1, #VOICE_PARAMS do commands[#commands + 1] = VOICE_PARAMS[i] end
  commands[#commands + 1] = {"reverbMix", "f"}
  for i = 1, #LFO_PARAMS do commands[#commands + 1] = LFO_PARAMS[i] end

  local function new(rt)
    local handlers = {}
    local notes = {}     -- pilha de notas {id =, freq =}: a mais antiga primeiro, a que soa por ultimo
    local active = nil   -- id da nota que a voz toca (activeNoteId; nil = nenhuma)
    local pause = nil    -- temporizador da pausa da voz (false/nil = nenhum)

    local lfos_bus = rt:control_bus(NUM_LFO_DESTS)
    local fx_bus = rt:audio_bus(1)

    -- lfos no inicio do grupo, voz e reverb no fim (a voz escreve no bus que a reverb le).
    local lfos = rt:synth(DEFS.lfos, {out = lfos_bus}, 0, rt.root)
    if not lfos then error("nao foi possivel criar o node lfos") end
    local voice = rt:synth(DEFS.voice, {out = fx_bus, lfosIn = lfos_bus}, 1, rt.root)
    if not voice then error("nao foi possivel criar o node synthVoice") end
    rt:run(voice, false)
    local reverb = rt:synth(DEFS.reverb, {["in"] = fx_bus, out = rt.out_bus, lfosIn = lfos_bus}, 1, rt.root)
    if not reverb then error("nao foi possivel criar o node reverb") end

    local function remove_note(id)
      for i = 1, #notes do
        if notes[i].id == id then
          table.remove(notes, i)
          return
        end
      end
    end

    local function stop_pause()
      if pause then rt:cancel(pause) end
      pause = nil
    end

    local function start_pause()
      pause = rt:after(MAX_DECAY + 0.01, function()
        pause = nil
        rt:run(voice, false)
      end)
    end

    -- A nota `id` acabou: se era a que soa, a voz volta para a anterior da pilha; sem anterior, o gate cai (e,
    -- em noteKill, o killGate tambem) e comeca a contagem da pausa.
    local function release(id, kill)
      remove_note(id)
      if id ~= active then return end
      local previous = notes[#notes]
      if previous then
        rt:set(voice, {freq = previous.freq})
        active = previous.id
      else
        rt:set(voice, {gate = 0})
        if kill then rt:set(voice, {killGate = 0}) end
        active = nil
        stop_pause()
        start_pause()
      end
    end

    local function release_all(kill)
      rt:set(voice, {gate = 0})
      if kill then rt:set(voice, {killGate = 0}) end
      active = nil
      notes = {}
      stop_pause()
      start_pause()
    end

    handlers.noteOn = function(id, freq, vel)
      remove_note(id)
      stop_pause()
      rt:run(voice, true)
      rt:set(voice, {freq = freq, vel = vel, t_gate = 1, gate = 1, killGate = 1})
      notes[#notes + 1] = {id = id, freq = freq}
      active = id
    end

    handlers.noteOff = function(id) release(id, false) end
    handlers.noteOffAll = function() release_all(false) end
    handlers.noteKill = function(id) release(id, true) end
    handlers.noteKillAll = function() release_all(true) end

    -- O id e ignorado: a voz e unica, entao o ajuste vale para a nota que soa.
    handlers.pitchBend = function(_, ratio) rt:set(voice, {pitchBendRatio = ratio}) end
    handlers.pitchBendAll = function(ratio) rt:set(voice, {pitchBendRatio = ratio}) end
    handlers.pressure = function(_, value) rt:set(voice, {pressure = value}) end
    handlers.pressureAll = function(value) rt:set(voice, {pressure = value}) end
    handlers.timbre = function(_, value) rt:set(voice, {timbre = value}) end
    handlers.timbreAll = function(value) rt:set(voice, {timbre = value}) end

    for i = 1, #VOICE_PARAMS do
      local name = VOICE_PARAMS[i][1]
      handlers[name] = function(value) rt:set(voice, {[name] = value}) end
    end
    handlers.reverbMix = function(value) rt:set(reverb, {mix = value}) end
    for i = 1, #LFO_PARAMS do
      local name = LFO_PARAMS[i][1]
      handlers[name] = function(value) rt:set(lfos, {[name] = value}) end
    end

    return {
      handlers = handlers,
      nodes = {lfos = lfos, voice = voice, reverb = reverb},
      buses = {lfos = lfos_bus, fx = fx_bus},
      active_note = function() return active end,
      -- copia da pilha, da mais antiga para a mais nova
      note_stack = function()
        local copy = {}
        for i = 1, #notes do copy[i] = {id = notes[i].id, freq = notes[i].freq} end
        return copy
      end,
      pause_pending = function() return pause ~= nil and pause ~= false end,
    }
  end

  return {
    synthdef = "Passersby.scsyndef",
    prefix = "passersby",
    commands = commands,
    defs = DEFS,
    polls = POLLS,
    new = new,
  }
end
