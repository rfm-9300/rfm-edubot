package com.rfm.edubot.building

/** A point of a template as typed: [id] is the one the page was given, so editing the text keeps the point. */
data class TemplateItemDraft(val id: String? = null, val text: String? = null, val requirePhoto: Boolean? = null)

data class TemplateDraft(
    val name: String? = null,
    val kind: String? = null,
    val description: String? = null,
    val items: List<TemplateItemDraft>? = null,
)

/** A point of a check as typed. A point sent back with its [id] keeps its issue and its photos; one without a known id is new. */
data class CheckItemDraft(
    val id: String? = null,
    val text: String? = null,
    val requirePhoto: Boolean? = null,
    val result: String? = null,
    val note: String? = null,
)

data class CheckDraft(
    /** Only on creation: the template whose points the check starts with. */
    val templateId: String? = null,
    val title: String? = null,
    val kind: String? = null,
    val location: String? = null,
    val phaseId: String? = null,
    /** `yyyy-MM-dd`; a new check without one is today's. */
    val date: String? = null,
    /** An employee's id; blank leaves nobody named. */
    val inspectorId: String? = null,
    /** With a template, these replace its points; without one, they are the check's points. */
    val items: List<CheckItemDraft>? = null,
    val notes: String? = null,
)

/** What a signed-off check is corrected to, and why: only [CheckItemDraft.result] and [CheckItemDraft.note] count. */
data class CorrectionDraft(val reason: String? = null, val items: List<CheckItemDraft>? = null)
