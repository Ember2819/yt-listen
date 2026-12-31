package dev.ytlisten.ui.shapes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpressiveTest {
    @Test fun everyShapeStaysInTheUnitSquare() {
        for (shape in Shapes.Loading + Shapes.Assorted + Shapes.Marks + Shapes.Tile + Shapes.Triangle) {
            for (c in shape.cubics) {
                assertTrue(c.anchor0X in -0.01f..1.01f)
                assertTrue(c.anchor0Y in -0.01f..1.01f)
            }
        }
    }

    @Test fun theTriangleStandsOnALevelBase() {
        val points = Shapes.Triangle.cubics.map { it.anchor0X to it.anchor0Y }
        val top = points.filter { (_, y) -> y < points.minOf { it.second } + 0.01f }
        val base = points.filter { (_, y) -> y > points.maxOf { it.second } - 0.01f }
        assertEquals(0.5f, top.map { it.first }.average().toFloat(), 0.02f)
        assertTrue(base.maxOf { it.first } - base.minOf { it.first } > 0.4f)
    }
}
