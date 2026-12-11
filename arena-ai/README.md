# Arena AI

Aplicativo Android para desenvolver um piloto automático local para Clash Royale, sem chave Gemini e sem chamadas pagas de IA na nuvem.

## Requisito central
O usuário não deve digitar nem cadastrar as oito cartas. O baralho e o estado da partida precisam ser reconhecidos automaticamente pela captura visual autorizada do Android.

## Estado atual
- Estrutura Android inicial, sem cadastro manual de deck.
- Primeira camada heurística de estratégia em Kotlin, que recebe um estado de batalha já estruturado e sugere defender, contra-atacar, pressionar ou guardar elixir.
- Primeira integração com MediaProjection: solicita autorização explícita do Android e mantém uma captura de tela em primeiro plano; os quadros são recebidos e descartados após contagem, sem salvá-los.

## O que ainda não funciona
- Não interpreta imagens nem reconhece cartas, tropas, elixir ou torres.
- Não identifica automaticamente o baralho.
- Não controla toques nem joga partidas.
- A lógica tática é inicial e não foi validada em partidas reais.

## Próximas etapas
1. Validar em aparelho real a autorização e a estabilidade da captura.
2. Integrar detector visual local e avaliar a cobertura de cartas/tropas.
3. Rastrear elixir, ciclo, tropas e torres ao longo do tempo.
4. Ligar observações visuais ao motor tático e medir decisões em cenários de teste.
5. Avaliar controle de entrada por recursos padrão do Android, sem contornar proteções do jogo.

A captura só começa após autorização explícita do Android. A automação pode violar os termos da Supercell e causar punição na conta. Não declarar que o bot está pronto ou é competitivo sem testes reais.
