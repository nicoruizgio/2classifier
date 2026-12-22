package com.screen.classifier.domain

/**
 * Manual or CSV-imported ground-truth annotation for a captured Content Unit.
 *
 * Stored independently from model probability scores so re-running classification
 * never overwrites manual annotations. An empty [labels] list represents an explicit
 * negative ("not political" / no positive labels) annotation, distinct from an
 * unlabeled unit (which has no [ContentUnitGroundTruth] row).
 */
data class ContentUnitGroundTruth(
    val contentUnitId: Long,
    val sessionId: Long,
    val labels: List<String>,
    val labeledAtMillis: Long,
)
