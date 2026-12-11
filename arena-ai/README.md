# Arena AI

Aplicativo Android independente, sem chave Gemini e sem chamadas de IA na nuvem.

## Estado atual
- Esqueleto Android com cadastro local de oito cartas.
- Primeira camada de estratégia determinística em Kotlin: recebe um estado de batalha estruturado e escolhe entre defender, contra-atacar, pressionar ou guardar elixir.
- Modelos de dados para cartas, ameaças, rotas e estado das torres.

## Limitações importantes
O motor tático ainda não reconhece a tela, não estima elixir sozinho e não toca no Clash Royale. Ele só consegue decidir quando recebe dados de batalha corretos. Os pesos atuais são heurísticos iniciais, não um modelo treinado nem prova de desempenho competitivo.

## Próximas etapas técnicas
1. Criar testes automatizados para cenários de defesa, contra-ataque e pressão.
2. Integrar captura de tela autorizada pelo Android.
3. Desenvolver detector visual e validar cobertura das cartas e tropas atuais.
4. Estimar elixir, ciclo e estado das torres a partir de observações ao longo do tempo.
5. Ligar o estado reconhecido ao motor tático e medir decisões em partidas de teste.
6. Avaliar controle de entrada compatível com Android e as regras do jogo, sem contornar proteções.

A automação pode violar os termos da Supercell e causar punição na conta. Não declarar reconhecimento completo nem força competitiva até haver testes medidos.
