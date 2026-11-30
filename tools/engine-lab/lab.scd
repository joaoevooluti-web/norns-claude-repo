// Laboratório de engines: carrega uma engine do norns num scsynth local, dispara cada
// comando com argumentos de teste e registra as mensagens OSC resultantes.
(
var engineName = "LAB_ENGINE".getenv;
var outDir = "LAB_OUT".getenv;
var scenarioPath = "LAB_SCENARIO".getenv;
var srv;
Server.default = Server.local;
srv = Server.default;
srv.options.numOutputBusChannels = 2;
srv.options.numInputBusChannels = 2;
srv.options.memSize = 65536;
srv.latency = 0.05;
LabNetAddr.open(outDir);
srv.waitForBoot({
	var ctx, engine, cls, done = false;
	srv.addr = LabNetAddr(srv.addr.hostname ? "127.0.0.1", srv.addr.port);
	CroneDefs.sendDefs(srv);
	srv.sync;
	ctx = CroneAudioContext.new(srv);
	srv.sync;
	cls = engineName.asSymbol.asClass;
	if(cls.isNil, {
		LabNetAddr.mark("ERROR classe não encontrada: " ++ engineName);
		0.exit;
	});
	LabNetAddr.mark("ENGINE_LOAD_BEGIN " ++ engineName);
	engine = cls.new(ctx, { arg e; done = true; });
	40.do({ if(done.not, { 0.5.wait }) });
	LabNetAddr.mark("ENGINE_LOAD_" ++ if(done, "OK", "TIMEOUT"));
	srv.sync;
	LabNetAddr.mark("POLLS " ++ engine.pollNames.asArray.collect(_.asString).join(","));
	// Cenarios (tools/engine-lab/scenarios/<Classe>.scn): sequencias de comandos com argumentos reais,
	// executadas na engine recem-carregada. Linhas: "scenario <nome>", "wait <s>" ou "<comando> <args>".
	if(scenarioPath.notNil and: { File.exists(scenarioPath) }, {
		try {
			File.readAllString(scenarioPath).split($\n).do({ arg raw;
				var line = raw.stripWhiteSpace;
				var parts, word, cmd, fmt, args;
				if((line.size > 0) and: { line[0] != $# }, {
					parts = line.split($ ).select({ arg p; p.size > 0 });
					word = parts[0];
					case
					{ word == "scenario" } { LabNetAddr.mark("SCENARIO " ++ parts[1]) }
					{ word == "wait" } {
						LabNetAddr.mark("STEP wait " ++ parts[1]);
						parts[1].asFloat.wait;
					}
					{ true } {
						cmd = engine.commands.detect({ arg c; c.name.asString == word });
						if(cmd.isNil, {
							LabNetAddr.mark("CMD_ERROR " ++ word ++ " comando desconhecido");
						}, {
							fmt = cmd.format.asString;
							args = fmt.asList.collect({ arg c, i;
								var text = parts[i + 1];
								switch(c, $f, { text.asFloat }, $i, { text.asInteger }, { text });
							});
							LabNetAddr.mark("STEP " ++ line);
							NetAddr.localAddr.sendMsg(*(["/command/" ++ word] ++ args));
							0.05.wait;
						});
					};
				});
			});
		} { arg err;
			LabNetAddr.mark("LAB_ERROR cenario " ++ err.errorString);
		};
		srv.sync;
		LabNetAddr.mark("SCENARIOS_DONE");
	});
	try {
	engine.commands.do({ arg cmd;
		var fmt = cmd.format.asString;
		var args = fmt.asList.collect({ arg c;
			switch(c, $f, { 0.5 }, $i, { 1 }, $s, { "test" }, { 0 });
		});
		LabNetAddr.mark("CMD " ++ cmd.name ++ " " ++ fmt ++ " args=" ++ args.asString);
		try {
			NetAddr.localAddr.sendMsg(*(["/command/" ++ cmd.name] ++ args));
		} { arg err;
			LabNetAddr.mark("CMD_ERROR " ++ cmd.name ++ " " ++ err.errorString);
		};
		0.2.wait;
	});
	} { arg err;
		LabNetAddr.mark("LAB_ERROR " ++ err.errorString);
	};
	srv.sync;
	LabNetAddr.mark("DONE");
	0.exit;
});
)
