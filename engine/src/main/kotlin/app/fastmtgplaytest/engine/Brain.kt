package app.fastmtgplaytest.engine

/** One decision for the opponent. The answer is a list of option numbers, or one number between [min] and [max] if [options] is empty. */
data class Question(
    /** Never changes during a game: the opponent's own deck. */
    val deck: String,
    val situation: String,
    val text: String,
    val options: List<String>,
    val min: Int,
    val max: Int,
) {
    val isNumber get() = options.isEmpty()

    /** What is wrong with an answer, or null. */
    fun problem(choices: List<Int>): String? = when {
        isNumber -> if (choices.size == 1 && choices[0] in min..max) null else "Answer with exactly one number from $min to $max."
        choices.any { it !in options.indices } -> "There are only options 0 to ${options.lastIndex}."
        choices.distinct().size != choices.size -> "Don't repeat an option."
        choices.size !in min..max -> if (min == max) "Choose exactly $min." else "Choose $min to $max options."
        else -> null
    }
}

data class Decision(val choices: List<Int>, val plan: String = "", val say: String = "")

/** Whoever makes the opponent's decisions. May block; throws [BrainException] if it can't answer. */
fun interface Brain {
    /** Advice on the deck, written before the first decision. Empty if there is none. */
    val strategy: String get() = ""
    fun decide(question: Question): Decision
}

/** [message] is shown to the user. */
class BrainException(message: String, cause: Throwable? = null) : Exception(message, cause)
