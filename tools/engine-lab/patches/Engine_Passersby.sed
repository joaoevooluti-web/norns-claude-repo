# Passersby: tira o SendReply do SynthDef \lfos.
#
# O SendReply manda /replyLfos 15 vezes por segundo, so para alimentar as polls de interface do script
# (waveShapeMod, ..., reverbMixMod). O servidor nativo do app guarda as respostas numa fila de 128 posicoes que
# so e esvaziada durante cargas (/synced, /done): com o SendReply a fila enche em ~8 s e passa a descartar as
# respostas que importam, alem de cada /replyLfos gerar uma linha de erro (resposta OSC nao suportada).
# O som nao muda; so as polls de modulacao deixam de existir no app.
/SendReply\.kr(/d
