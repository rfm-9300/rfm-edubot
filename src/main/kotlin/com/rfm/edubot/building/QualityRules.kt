package com.rfm.edubot.building

import com.rfm.edubot.building.model.CheckResult
import com.rfm.edubot.building.model.CheckStatus
import com.rfm.edubot.building.model.QualityCheck
import com.rfm.edubot.building.model.QualityKind
import org.bson.types.ObjectId

/**
 * What stands between a quality check and its signature, as stable codes the dashboard translates. The rules are the
 * company's quality promise made mechanical: nothing is signed with a point unanswered, every non-conformity has an
 * issue to follow it up, a photo the template asked for is there, and work that is about to be covered is signed only
 * when it is conform and photographed.
 */
internal object QualityRules {
    const val NO_ITEMS = "no_items"
    const val PENDING_ITEMS = "pending_items"
    const val NON_CONFORMITY_MISSING = "non_conformity_missing"
    const val PHOTO_MISSING = "photo_missing"
    const val HIDDEN_WORK_NOT_CONFORM = "hidden_work_not_conform"

    /**
     * Why [check] can't be signed (or, with [corrected], stay signed after a correction) with the evidence gathered for
     * it: [photoItems] are the points that have a photo, [photos] is how many photos the whole check has and
     * [liveIssues] are the issues raised from it that still exist. Empty when nothing stands in the way.
     *
     * A correction can't leave a point pending (the correction never allows it) and can turn a point non-conform
     * before its issue is raised, so it is held only to the photo rule and to the covered-work rule.
     */
    fun blockers(check: QualityCheck, photoItems: Set<String>, photos: Int, liveIssues: Set<ObjectId>, corrected: Boolean = false): List<String> {
        val found = LinkedHashSet<String>()
        if (check.items.isEmpty()) found += NO_ITEMS
        if (!corrected && check.items.any { it.result == CheckResult.PENDING }) found += PENDING_ITEMS
        if (!corrected && check.items.any { it.result == CheckResult.NON_CONFORM && it.issueId !in liveIssues }) found += NON_CONFORMITY_MISSING
        val needsPhoto = check.items.any { it.requirePhoto && it.result != CheckResult.NOT_APPLICABLE && it.result != CheckResult.PENDING && it.id !in photoItems }
        if (needsPhoto || (check.kind == QualityKind.HIDDEN_WORK && photos == 0)) found += PHOTO_MISSING
        if (check.kind == QualityKind.HIDDEN_WORK && check.items.any { it.result == CheckResult.NON_CONFORM }) found += HIDDEN_WORK_NOT_CONFORM
        return found.toList()
    }

    /** A check can be signed off only while it is open. */
    fun canSign(check: QualityCheck): Boolean = check.status == CheckStatus.OPEN
}
