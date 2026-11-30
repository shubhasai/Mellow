package com.olyxit.mellow.shared.ai

/**
 * Tells a request to look back ("how am I doing?", "what do you notice?", "any suggestions?")
 * from everything else. Such a turn gets findings from the insight engine; a plain question
 * about today, a log or a change does not.
 */
object ReviewQuestion {

    /** Phrases that ask for a review whatever else the message says. */
    private val STRONG = listOf(
        "how am i doing", "how i'm doing", "how im doing", "how i am doing", "how have i been", "how did i do",
        "how is it going", "how's it going", "hows it going", "how are things", "how is everything",
        "how was my", "how is my", "how's my", "hows my", "how are my", "how did my",
        "what do you notice", "what have you noticed", "what did you notice", "notice anything", "noticed anything",
        "any pattern", "see a pattern", "see any pattern", "spot any", "what stands out",
        "how can i improve", "how do i improve", "how could i improve", "how to improve", "suggest an improvement",
        "any suggestion", "any advice", "any tips", "any ideas", "what would you suggest", "what do you suggest",
        "what do you recommend", "what would you recommend",
        "why do i keep", "why do i always", "why do i miss", "why am i missing", "why do i skip", "why can't i", "why cant i",
        "keep missing", "keep skipping", "keep forgetting",
        "review my", "review how", "recap", "summary of my", "summarize my", "summarise my",
        "am i on track", "am i behind", "am i ahead",
        "what should i change", "what should i focus", "what can i do better", "where can i do better",
        "give me feedback"
    )

    /** Words that ask for a review only when the message is not itself an instruction. */
    private val WEAK = listOf(
        "suggest", "advice", "advise", "improve", "tips", "pattern", "progress", "struggling", "better at",
        "insight", "findings", "feedback", "look back", "on track", "my week", "my month", "review"
    )

    /** A message that opens with one of these is a log or a change, not a review. */
    private val INSTRUCTION_STARTS = listOf(
        "log", "add", "create", "make", "build", "set", "change", "delete", "remove", "move", "skip", "pause", "resume",
        "archive", "rename", "mark", "tick", "update", "edit", "write", "note", "spent", "paid", "did", "done", "took",
        "had", "finished", "completed", "plan", "start", "stop", "remind", "schedule"
    )

    fun matches(message: String): Boolean {
        val text = normalise(message)
        if (text.isEmpty()) return false
        if (STRONG.any { it in text }) return true
        val firstWord = text.substringBefore(' ')
        if (firstWord in INSTRUCTION_STARTS) return false
        return WEAK.any { Regex("\\b${Regex.escape(it)}").containsMatchIn(text) }
    }

    private fun normalise(message: String): String =
        message.lowercase().replace('’', '\'').replace('‘', '\'').replace(Regex("\\s+"), " ").trim()
}
