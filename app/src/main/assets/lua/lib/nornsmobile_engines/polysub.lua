-- PolySub (monome/norns, sc/engines/Engine_PolySub.sc, GPL-3.0): port Lua para o scsynth nativo.
-- Original: https://github.com/monome/norns, revisao 227aa0442181e3eab3fc189ee6b5342648ce7300
-- (fonte e licenca em tools/engine-lab/sources/norns)
--
-- O SynthDef (polySub) sai do Engine Lab e fica em PolySub.scsyndef com o prefixo "polysub_". Este modulo refaz
-- o que o alloc/addCommand da classe faz: um grupo de vozes, 21 buses de controle (um por parametro do
-- SynthDef) e os comandos start/solo/stop/stopAll mais um comando por parametro.
--
-- Como no original:
--   * start cria a voz com os valores atuais dos buses e MAPEIA todos os controles aos buses (mudar um
--     parametro depois afeta as vozes ja soando); solo cria a voz so com a copia dos valores (sem mapa);
--   * start/solo de um id que ja existe nao cria outra voz: religa o gate e troca o hz (retrigger);
--   * ha no maximo 16 vozes; com 16 vivas um id novo e ignorado (nao existe roubo de voz).
--
-- Diferencas deliberadas:
--   * o grupo de vozes e um grupo comum (g_new) e nao um ParGroup (p_new): so muda o escalonamento entre nucleos;
--   * Bus.setSynchronous (comandos de parametro) escreve na memoria compartilhada do servidor; o app so tem
--     OSC, entao a escrita vira um /c_set, na mesma ordem das demais mensagens. O valor que as vozes novas
--     recebem vem de uma copia em Lua (o app nao le a memoria do servidor);
--   * o original ainda faz ctlBus[\level].setSynchronous(0.2) ao carregar, mas o /c_set do valor padrao
--     (-12 dB) chega depois e vence: o port nao reproduz essa escrita;
--   * `sub` nao tem valor padrao no original (paramDefaults[\sub] e nil): o /c_set de nil deixa o bus em 0.0, e e
--     esse o valor que as vozes recebem (o default 0.4 do SynthDef nunca vale). O port grava 0.0;
--   * o sclang tira a voz do dicionario quando o servidor avisa /n_end (o app nao decodifica essa mensagem), e o
--     onFree de uma voz antiga apaga a voz nova de mesmo id criada depois de um stopAll. Aqui cada voz guarda o
--     instante estimado em que termina e uma voz nova nunca e apagada por uma antiga;
--   * stop de um id desconhecido e ignorado (o original falha com nil.set e nao faz nada).
return function(lib)
  local MAX_VOICES = 16
  local DEFS = {voice = "polysub_polySub"}

  -- Parametros do SynthDef que ganham bus, na ordem de allControlNames (a ordem em que o sclang aloca os buses e
  -- grava os padroes), com os valores de paramDefaults.
  local PARAMS = {
    {"level", 10 ^ (-12 / 20)},  -- -12.dbamp
    {"shape", 0.0},
    {"timbre", 0.5},
    {"sub", 0.0},                -- sem padrao no original (nil -> 0.0)
    {"noise", 0.0},
    {"cut", 8.0},
    {"ampAtk", 0.05}, {"ampDec", 0.1}, {"ampSus", 1.0}, {"ampRel", 1.0}, {"ampCurve", -1.0},
    {"cutAtk", 0.0}, {"cutDec", 0.0}, {"cutSus", 1.0}, {"cutRel", 1.0}, {"cutCurve", -1.0}, {"cutEnvAmt", 0.0},
    {"fgain", 0.0},
    {"detune", 0},
    {"width", 0.5},
    {"hzLag", 0.1},
  }

  local commands = {{"start", "if"}, {"solo", "if"}, {"stop", "i"}, {"stopAll", ""}}
  for i = 1, #PARAMS do commands[#commands + 1] = {PARAMS[i][1], "f"} end

  local function new(rt)
    local handlers = {}
    local values = {}  -- parametro -> valor atual do bus (o que o original le com getSynchronous)
    local buses = {}   -- parametro -> bus de controle
    local voices = {}  -- id -> {node, mapped, amp_rel, ends}
    local count = 0

    local group = rt:group(0, rt.root)
    if not group then error("nao foi possivel criar o grupo de vozes") end
    for i = 1, #PARAMS do
      local name, default = PARAMS[i][1], PARAMS[i][2]
      buses[name] = rt:control_bus(1)
      values[name] = default
      rt:control_set(buses[name], default)
    end

    -- Duracao do release da voz: o ampRel vigente (voz mapeada) ou o que ela recebeu ao nascer (solo).
    local function release_time(voice)
      return math.max(0, voice.mapped and values.ampRel or voice.amp_rel)
    end

    -- A voz termina sozinha (doneAction 2 do envelope de amplitude) `release` segundos depois do gate 0. Uma voz
    -- sai da lista uma margem ANTES do fim estimado: religar o gate de um node que ja acabou perderia a nota,
    -- enquanto criar uma voz nova com a antiga ainda no fim do release e inofensivo. O node so e esquecido
    -- pelo app uma margem DEPOIS do fim.
    local function prune()
      local now = rt:now()
      for id, voice in pairs(voices) do
        if voice.ends - lib.RELEASE_MARGIN <= now then
          voices[id] = nil
          count = count - 1
          rt:retire(voice.node, math.max(0, voice.ends + lib.RELEASE_MARGIN - now))
        end
      end
    end

    local function add_voice(id, hz, map)
      prune()
      local voice = voices[id]
      if voice ~= nil then
        rt:set(voice.node, {gate = 1})
        rt:set(voice.node, {hz = hz})
        voice.ends = math.huge  -- o envelope recomeca: a voz volta a sustentar
        return
      end
      if count >= MAX_VOICES then return end
      local controls = {out = rt.out_bus, hz = hz}
      for i = 1, #PARAMS do
        local name = PARAMS[i][1]
        controls[name] = values[name]
      end
      local node = rt:synth(DEFS.voice, controls, 0, group)
      if not node then return end
      voices[id] = {node = node, mapped = map, amp_rel = values.ampRel, ends = math.huge}
      count = count + 1
      if map then
        for i = 1, #PARAMS do
          local name = PARAMS[i][1]
          rt:map(node, name, buses[name])
        end
      end
    end

    handlers.start = function(id, hz) add_voice(id, hz, true) end

    handlers.solo = function(id, hz) add_voice(id, hz, false) end

    handlers.stop = function(id)
      prune()
      local voice = voices[id]
      if voice == nil then return end
      rt:set(voice.node, {gate = 0})
      if voice.ends == math.huge then voice.ends = rt:now() + release_time(voice) end
    end

    handlers.stopAll = function()
      prune()
      rt:set(group, {gate = 0})
      local now = rt:now()
      for _, voice in pairs(voices) do
        local ends = voice.ends
        if ends == math.huge then ends = now + release_time(voice) end
        rt:retire(voice.node, math.max(0, ends + lib.RELEASE_MARGIN - now))
      end
      voices, count = {}, 0
    end

    for i = 1, #PARAMS do
      local name = PARAMS[i][1]
      handlers[name] = function(value)
        values[name] = value
        rt:control_set(buses[name], value, true)
      end
    end

    return {
      handlers = handlers,
      state = values,
      buses = buses,
      voice_count = function()
        prune()
        return count
      end,
    }
  end

  return {
    synthdef = "PolySub.scsyndef",
    prefix = "polysub",
    commands = commands,
    defs = DEFS,
    max_voices = MAX_VOICES,
    new = new,
  }
end
