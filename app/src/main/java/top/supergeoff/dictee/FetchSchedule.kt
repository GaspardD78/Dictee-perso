package top.supergeoff.dictee

/** Quand le travail périodique de récupération des fichiers de l'assistant doit exister. */
object FetchSchedule {
    /** Le minimum de WorkManager pour un travail périodique. */
    const val INTERVAL_MINUTES = 15L
    const val WINDOW_MILLIS = 2 * 3_600_000L

    /** Vrai s'il reste une attente ouverte et que la dernière a moins de 2 h ; sinon le travail est arrêté. */
    fun active(requests: List<AssistantRequest>, nowMillis: Long): Boolean =
        requests.maxOfOrNull { it.requestedAtMillis }?.let { nowMillis - it < WINDOW_MILLIS } == true
}
