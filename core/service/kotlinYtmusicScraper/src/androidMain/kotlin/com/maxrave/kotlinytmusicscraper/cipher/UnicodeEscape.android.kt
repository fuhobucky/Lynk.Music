package com.maxrave.kotlinytmusicscraper.cipher

internal fun unicodeEscape(code: Int): String = "\\u%04x".format(code)
