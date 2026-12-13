# NV-CAT — checklist de regressão da interface

Consolidado em 13/12/2026 a partir das correções do Christian nas v0.11–v0.18.
Conferir TODOS os itens antes de entregar qualquer build nova. Não reintroduzir
o que ele mandou remover, mesmo que apareça em imagens de referência.

## Regras que ele definiu (não negociar sem ele pedir)

- **Sem presets**: funcionalidade e botões removidos a pedido dele (v0.14),
  mesmo aparecendo na folha de componentes de referência.
- **Zero emoji na interface**: sempre ícones vetoriais arredondados no estilo
  das referências dele (inclusive disquete em "Onde grava" e calendário em
  "Dias com gravação").
- **Sem barra de navegação na tela da câmera**: Home/Ao Vivo/Gravações/Ajustes
  só nas telas principais. Nenhuma faixa/barra encobrindo botões embaixo.
- **Ocultar oculta tudo**: some toda a interface, ficam só o vídeo, o
  indicador ao vivo e o botão de exibir os controles. Tocar na tela NÃO
  alterna nada — só o botão oculta/exibe.
- **Layout na proporção do Galaxy A06 dele**: nada cortado, sobreposto ou
  vazando nas duas orientações; painel horizontal inteiro com margem segura.
- **Centralização geométrica exata**: setas do pad, −/+ do zoom, voltar,
  Foto, Girar e Diagnóstico centrados em pixels; conjunto do zoom centrado
  no painel; sinal da câmera simétrico; furo da engrenagem no centro.
- **Botão voltar funciona** nas duas orientações (e o Back do sistema):
  nada desenhado por cima dele; na horizontal, círculo + nome + horário
  dentro da mesma pílula, sem corte na esquerda.
- **Nenhum rótulo vazio**: auditar todos os botões (Ligar gravação,
  Diagnóstico, Atualizar lista, Foto, Girar, armazenamento) — ícone+texto
  visíveis, contraste ok no claro e no escuro.
- **Versão dinâmica no Sobre**: nunca mostrar versão velha.
- **Diagnóstico**: pílula azul clara com prancheta e lupa à esquerda do
  texto, em todas as telas onde aparece.

## Comportamentos aprovados (preservar)

- PTZ contínuo enquanto segura, ágil e estável: conexão reaproveitada, só o
  movimento mais recente é enviado, Stop prioritário, latência no log.
- Girar gira a interface inteira (botões inclusive) com um toque, sem
  reconectar o player e sem interromper a gravação.
- Botão pressionado muda de cor e vibra.
- Online/offline = presença da câmera na rede, não imagem exibida.
- Barra principal: casinha, câmera com sinal, gravações empilhadas e
  engrenagem; selecionado preenchido em azul claro, demais em contorno
  cinza, com rótulos Home, Ao Vivo, Gravações e Ajustes.
- Identidade: splash pequeno e centralizado aprovado como perfeito (v0.2);
  cores vindas da arte do gato com câmera; "By @thianmatos" em minúsculas.

## Estado em 13/12/2026 (manhã)

- v0.18 entregue: centralização e funcionalidades aprovadas por ele na
  v0.17 ("funcionando perfeitamente"); v0.18 corrige os rótulos que sumiram.
- Aguardando o veredito dele sobre os rótulos na Home, Ajustes e câmera.
- Versão TV box é trabalho futuro, ainda não aprovada/iniciada.
