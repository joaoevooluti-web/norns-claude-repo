// O TimeRhythm (emanuelep/time-rhythm) toca uma funcao anonima com .play. Aqui o mesmo grafo vira um SynthDef
// nomeado, para o app carregar; os comandos ficam no modulo Lua.
Engine_TimeRhythmPort : CroneEngine {
	*new { arg context, doneCallback; ^super.new(context, doneCallback) }

	alloc {
		SynthDef("synth", {
			// define arguments to the function
			arg out=0, hz1=220, hz2=440, width1=0.5, width2=0.5, widthlag=0.01, amp=0.5, amplag=0.02, hzlag=0.01;
			// initialize two local vars for Lag'd amp and hz
			var amp_, hz1_, hz2_, width1_, width2_;
			// Allow Lag (Slew in modular jargon) for amplitude and frequency
			amp_ = Lag.ar(K2A.ar(amp), amplag);
			hz1_ = Lag.ar(K2A.ar(hz1), hzlag);
			hz2_ = Lag.ar(K2A.ar(hz2), hzlag);
			width1_ = Lag.ar(K2A.ar(width1), widthlag);
			width2_ = Lag.ar(K2A.ar(width2), widthlag);
			// Create an output object with two copies of a SineOsc,
			// passing the Lag'd amp and frequency as args
			// no need to use Pan2 if doing it like this (without .dup at the end, seems to use R and L as sequence of array
			Out.ar(out, [ Pulse.ar(hz2_, width2_)*amp_, Pulse.ar(hz1_, width1_)*amp_ ]);
		// Send the synth function to the engine as a UGen graph.
		// It seems like when an Engine is loaded it is passed an AudioContext
		// that is used to define audio routing stuff (Busses and Groups in SC parlance)
		// These methods are defined in 
		// https://github.com/monome/norns/blob/master/sc/core/CroneAudioContext.sc
		// pass the CroneAudioContext method "out_b" as the value to the \out argument
		// pass the CroneAudioContext method "xg" as the value to the target.
		}).add;
		context.server.sync;
	}
}
