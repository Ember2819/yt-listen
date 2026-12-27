package dev.ytlisten.core

/** Queue indices strictly after a valid current occurrence. */
internal fun upNextIndices(size: Int, currentIndex: Int): IntRange =
    if (currentIndex in 0 until size) (currentIndex + 1) until size else IntRange.EMPTY
