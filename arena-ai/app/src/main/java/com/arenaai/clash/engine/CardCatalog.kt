package com.arenaai.clash.engine

/**
 * Conservative metadata for cards the local vision model can recognize.
 * Unknown cards are intentionally ignored rather than guessed.
 */
object CardCatalog {
    private val cards = listOf(
        DeckCard("knight", "Cavaleiro", 3, CardRole.TANK),
        DeckCard("witch", "Bruxa", 5, CardRole.SPLASH),
        DeckCard("archers", "Arqueiras", 3, CardRole.DAMAGE),
        DeckCard("arrows", "Flechas", 3, CardRole.SPELL),
        DeckCard("baby-dragon", "Dragão Bebê", 4, CardRole.SPLASH),
        DeckCard("balloon", "Balão", 5, CardRole.WIN_CONDITION),
        DeckCard("barbarians", "Bárbaros", 5, CardRole.DAMAGE),
        DeckCard("bats", "Morcegos", 2, CardRole.DAMAGE),
        DeckCard("battle-ram", "Aríete de Batalha", 4, CardRole.WIN_CONDITION),
        DeckCard("bomb-tower", "Torre de Bombas", 4, CardRole.BUILDING),
        DeckCard("bomber", "Bombardeiro", 2, CardRole.SPLASH),
        DeckCard("bowler", "Executor", 5, CardRole.SPLASH),
        DeckCard("cannon", "Canhão", 3, CardRole.BUILDING),
        DeckCard("dark-prince", "Príncipe das Trevas", 4, CardRole.SPLASH),
        DeckCard("dart-goblin", "Goblin com Dardo", 3, CardRole.DAMAGE),
        DeckCard("electro-wizard", "Mago Elétrico", 4, CardRole.SUPPORT),
        DeckCard("fireball", "Bola de Fogo", 4, CardRole.SPELL),
        DeckCard("firecracker", "Fogueteira", 3, CardRole.SPLASH),
        DeckCard("giant", "Gigante", 5, CardRole.WIN_CONDITION),
        DeckCard("goblin-barrel", "Barril de Goblins", 3, CardRole.WIN_CONDITION),
        DeckCard("goblins", "Goblins", 2, CardRole.DAMAGE),
        DeckCard("golem", "Golem", 8, CardRole.WIN_CONDITION),
        DeckCard("hog-rider", "Corredor", 4, CardRole.WIN_CONDITION),
        DeckCard("ice-golem", "Golem de Gelo", 2, CardRole.TANK),
        DeckCard("inferno-dragon", "Dragão Infernal", 4, CardRole.DAMAGE),
        DeckCard("inferno-tower", "Torre Inferno", 5, CardRole.BUILDING),
        DeckCard("mega-knight", "Mega Cavaleiro", 7, CardRole.TANK),
        DeckCard("mega-minion", "Megasservo", 3, CardRole.DAMAGE),
        DeckCard("miner", "Mineiro", 3, CardRole.WIN_CONDITION),
        DeckCard("mini-pekka", "Mini P.E.K.K.A", 4, CardRole.DAMAGE),
        DeckCard("musketeer", "Mosqueteira", 4, CardRole.DAMAGE),
        DeckCard("pekka", "P.E.K.K.A", 7, CardRole.TANK),
        DeckCard("poison", "Veneno", 4, CardRole.SPELL),
        DeckCard("prince", "Príncipe", 5, CardRole.DAMAGE),
        DeckCard("royal-giant", "Gigante Real", 6, CardRole.WIN_CONDITION),
        DeckCard("royal-hogs", "Porcos Reais", 5, CardRole.WIN_CONDITION),
        DeckCard("skeleton-army", "Exército de Esqueletos", 3, CardRole.DAMAGE),
        DeckCard("skeletons", "Esqueletos", 1, CardRole.DAMAGE),
        DeckCard("tesla", "Tesla", 4, CardRole.BUILDING),
        DeckCard("valkyrie", "Valquíria", 4, CardRole.SPLASH),
        DeckCard("wall-breakers", "Quebra-Muros", 2, CardRole.WIN_CONDITION),
        DeckCard("wizard", "Mago", 5, CardRole.SPLASH),
        DeckCard("zap", "Zap", 2, CardRole.SPELL)
    ).associateBy { it.id }

    fun find(modelName: String): DeckCard? = cards[modelName.lowercase()]
}
