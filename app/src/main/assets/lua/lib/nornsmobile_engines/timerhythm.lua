-- TimeRhythm (emanuelep/time-rhythm): port Lua de Engine_TimeRhythm.sc. Duas ondas de pulso fixas, uma por canal
-- (hz2 na esquerda, hz1 na direita). O original toca uma funcao anonima; o SynthDef do app vem de
-- tools/engine-lab/ports/timerhythm, com o mesmo grafo.
return function(lib)
  local DEF = "timerhythm_synth"
  local CONTROLS = {"hz1", "hz2", "width1", "width2", "amp"}

  local commands = {}
  for i = 1, #CONTROLS do commands[i] = {CONTROLS[i], "f"} end

  local function new(rt)
    local synth = rt:synth(DEF, {out = rt.out_bus}, 0, rt.root)
    if not synth then error("nao foi possivel criar o synth") end
    local handlers = {}
    for _, name in ipairs(CONTROLS) do
      handlers[name] = function(value) rt:set(synth, {[name] = value}) end
    end
    return {handlers = handlers}
  end

  return {synthdef = "TimeRhythm.scsyndef", prefix = "timerhythm", commands = commands, defs = {voice = DEF},
    no_golden = true,
    new = new}
end
