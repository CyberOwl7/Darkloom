package app.darkloom.core

/**
 * How many degrees clockwise a picture opened from a RAW file still has to turn. Android leaves RAW photos
 * lying the way the sensor sat, but a small picture stored inside the file may already be upright, which
 * shows in its shape. [stored] is the size before turning and [opened] is the size Android gave.
 */
fun missingTurn(orientation: Int, stored: Pair<Int, Int>, opened: Pair<Int, Int>): Int {
    val turn = Math.floorMod(orientation, 360)
    if (turn % 180 == 0) return turn
    val storedIsWide = stored.first > stored.second
    val openedIsWide = opened.first > opened.second
    return if (storedIsWide == openedIsWide) turn else 0
}
