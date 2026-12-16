package com.moonreader.app.data.net

import java.net.URLDecoder

sealed interface Ao3Link {
    data class Work(val workId: Long) : Ao3Link
    data class Chapter(val workId: Long, val chapterId: Long) : Ao3Link
    data class Series(val seriesId: Long) : Ao3Link
    data class User(val username: String) : Ao3Link
    data class Tag(val tag: String) : Ao3Link
}

object LinkParser {
    private val HOST = Regex("(?i)(archiveofourown\\.org|ao3\\.org)")
    private val CHAPTER = Regex("/works/(\\d+)/chapters/(\\d+)")
    private val WORK = Regex("/works/(\\d+)")
    private val SERIES = Regex("/series/(\\d+)")
    private val USER = Regex("/users/([^/?#]+)")
    private val ACCOUNT_PAGES = setOf("login", "logout", "password", "new", "sign_up", "confirmation", "unlock", "sign_in")
    private val TAG = Regex("/tags/([^/?#]+)/works")

    /** AO3 escapes some characters in tag URLs. */
    private fun unescapeTag(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
        .replace("*s*", "/").replace("*a*", "&").replace("*d*", ".").replace("*q*", "?").replace("*h*", "#")

    fun parse(text: String?): Ao3Link? {
        val t = text?.trim() ?: return null
        if (!HOST.containsMatchIn(t)) return null
        CHAPTER.find(t)?.let { return Ao3Link.Chapter(it.groupValues[1].toLong(), it.groupValues[2].toLong()) }
        WORK.find(t)?.let { return Ao3Link.Work(it.groupValues[1].toLong()) }
        SERIES.find(t)?.let { return Ao3Link.Series(it.groupValues[1].toLong()) }
        TAG.find(t)?.let { return Ao3Link.Tag(unescapeTag(it.groupValues[1])) }
        USER.find(t)?.let {
            val name = runCatching { URLDecoder.decode(it.groupValues[1], "UTF-8") }.getOrDefault(it.groupValues[1])
            // AO3's account pages (log in, password reset…) live under /users/ too – those go to the browser
            if (name.lowercase() !in ACCOUNT_PAGES) return Ao3Link.User(name)
        }
        return null
    }
}
