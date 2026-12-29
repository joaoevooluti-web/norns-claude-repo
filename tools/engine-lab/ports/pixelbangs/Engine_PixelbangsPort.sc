// SynthDefs do app para o Pixelbangs (distropolis/pixels, derivado do `thebangs` de catfact).
// O original compila um SynthDef anonimo a cada nota, com os valores gravados como constantes; o app precisa de
// SynthDefs fixos, com os mesmos grafos e os valores como controles. A logica de vozes fica no modulo Lua.
// Diferencas: saida no controle `out`; nos sons estereo o pan vira Balance2; os dois "klang" tem sempre 16
// parciais, e os acima de hz2 ficam mudos.
Engine_PixelbangsPort : CroneEngine {
	*new { arg context, doneCallback; ^super.new(context, doneCallback) }

	alloc {
		var add = { arg name, sound;
			SynthDef(name, {
				arg out=0, gate=1, hz1=330, mod1=0.5, hz2=10000, mod2=0.0, amp=0.1, pan=0.0, attack=0.01, release=2;
				var snd, perc, ender;
				perc = EnvGen.ar(Env.perc(attack, release), doneAction:Done.freeSelf);
				ender = EnvGen.ar(Env.asr(0, 1, 0.01), gate:gate, doneAction:Done.freeSelf);
				snd = sound.value(hz1, mod1, hz2, mod2, perc) * perc * amp * ender;
				Out.ar(out, if(snd.isArray, { Balance2.ar(snd[0], snd[1], pan) }, { Pan2.ar(snd, pan) }));
			}).add;
		};
		var klang = { arg freqs, mod2, hz2;
			var decay = 1 - (0.5 ** mod2);
			var on = freqs.collect({ arg f, i; if(i == 0, { DC.kr(1) }, { f <= hz2 }) });
			var sz = on.sum;
			var amps = Array.fill(16, { arg i; (decay ** i) * on[i] });
			var norm = 0.25 / amps.sum;
			Mix.new(freqs.collect({ arg f, i;
				var pos = ((i / (sz - 1).max(1)) - 0.5).clip(-0.5, 0.5);
				Pan2.ar(SinOsc.ar(f.min(20000), i * (pi / sz)) * amps[i], pos)
			})) * norm;
		};
		add.value("square", { arg freq, pw, cutoff, gain, env;
			MoogFF.ar(Pulse.ar(freq, pw), cutoff.min(16000).max(10), gain) });
		add.value("square_mod1", { arg freq, pw, cutoff, gain, env;
			MoogFF.ar(Pulse.ar(freq, pw * env), cutoff.min(16000).max(10), gain * env) });
		add.value("square_mod2", { arg freq, pw, cutoff, gain, env;
			MoogFF.ar(Pulse.ar(freq, pw * env), (cutoff * env).min(16000).max(10), gain) });
		add.value("sinfmlp", { arg hz1, mod1, hz2, mod2, env;
			LPF.ar(PMOsc.ar(hz1, hz1 * mod2, mod1) * 0.666, hz2) });
		add.value("sinfb", { arg hz1, mod1, hz2, mod2, env;
			MoogFF.ar(SinOscFB.ar(hz1, mod1 * 4), hz2, mod2) });
		add.value("reznoise", { arg hz1, mod1, hz2, mod2, env;
			var hh = [hz1, hz2];
			MoogFF.ar(LFNoise2.ar((hh * (2 ** mod1)).min(SampleRate.ir * 0.5)), hh, mod2) });
		add.value("klanglin", { arg hz1, mod1, hz2, mod2, env;
			klang.value(Array.fill(16, { arg i; hz1 + (i * (hz1 * mod1 * 2)) }), mod2, hz2) });
		add.value("klangexp", { arg hz1, mod1, hz2, mod2, env;
			klang.value(Array.fill(16, { arg i; hz1 * ((2 ** mod1) ** i) }), mod2, hz2) });
		context.server.sync;
	}
}
