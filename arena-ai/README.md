# Arena AI

Aplicativo Android para desenvolver um piloto automático local para Clash Royale, sem chave Gemini e sem chamadas pagas de IA na nuvem.

## Requisito central
O usuário não deve digitar nem cadastrar as oito cartas. O baralho e o estado da partida precisam ser reconhecidos automaticamente pela captura visual autorizada do Android.

## Estado atual
- Estrutura Android inicial.
- Primeira camada heurística de estratégia em Kotlin: recebe um estado de batalha já estruturado e sugere defender, contra-atacar, pressionar ou guardar elixir.
- Interface revisada para não pedir cadastro manual do baralho.

## O que ainda não funciona
- Não captura nem interpreta a tela do Clash Royale.
- Não reconhece automaticamente as cartas, tropas, elixir ou torres.
- Não controla toques nem joga partidas.
- A lógica tática é inicial e não foi validada em partidas reais.

## Próximas etapas
1. Testes automatizados do motor tático com estados de batalha simulados.
2. Captura de tela por MediaProjection, com consentimento explícito do Android.
3. Detector visual local e avaliação de cobertura das cartas/tropas.
4. Rastreamento temporal de elixir, ciclo, tropas e torres.
5. Testes de decisões com dados reconhecidos e medição de desempenho.
6. Avaliação de entrada por recursos normais de acessibilidade do Android, sem contornar proteções do jogo.

A automação pode violar os termos da Supercell e causar punição na conta. Não afirmar que o bot está pronto ou é competitivo sem testes reais.
