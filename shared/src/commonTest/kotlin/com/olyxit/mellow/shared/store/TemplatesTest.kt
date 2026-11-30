package com.olyxit.mellow.shared.store

import com.olyxit.mellow.shared.engine.T0
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.engine.TargetValidator
import com.olyxit.mellow.shared.engine.date
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus

class TemplatesTest {

    private val today = date("2026-11-26")

    @Test
    fun templateIds_areUnique_andEveryCategoryIsListed() {
        assertEquals(Templates.all.size, Templates.all.map { it.id }.toSet().size)
        assertTrue(Templates.all.all { it.category in Templates.categories })
        Templates.all.forEach { assertEquals(it, Templates.byId(it.id)) }
    }

    @Test
    fun everyTemplate_buildsAValidTree_thatEvaluates() {
        for (template in Templates.all) {
            val targets = template.build(today, T0)
            assertTrue(targets.isNotEmpty(), "${template.id} builds nothing")

            val ids = targets.map { it.id }
            assertEquals(ids.size, ids.toSet().size, "${template.id} repeats an id")

            val root = targets.first()
            assertNull(root.parentId, "${template.id}: the first target is the root")
            assertEquals(1, targets.count { it.parentId == null }, "${template.id} has more than one root")
            targets.drop(1).forEach { assertNotNull(it.parentId?.takeIf { p -> p in ids }, "${template.id}: ${it.title} has no parent in the template") }

            val all = targets.associateBy { it.id }
            targets.forEach { t -> assertEquals(emptyList(), TargetValidator.validate(t, all), "${template.id}: ${t.title}") }

            val evaluator = TargetEvaluator(targets, emptyList())
            for (offset in 0..7) {
                val day = today.plus(offset, DateTimeUnit.DAY)
                targets.forEach { evaluator.evaluate(it.id, day, today) }
            }
        }
    }

    @Test
    fun buildingTwice_givesFreshIds() {
        for (template in Templates.all) {
            val first = template.build(today, T0).map { it.id }.toSet()
            val second = template.build(today, T0).map { it.id }.toSet()
            assertTrue(first.intersect(second).isEmpty(), "${template.id} reuses ids between builds")
        }
    }
}
