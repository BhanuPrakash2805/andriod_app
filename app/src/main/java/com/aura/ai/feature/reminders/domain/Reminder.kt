/*
 * Aura AI — local reminder model. Pure data model, no Android imports.
 */
package com.aura.ai.feature.reminders.domain

data class Reminder(val id: Int, val at: Long, val text: String, val daily: Boolean)
