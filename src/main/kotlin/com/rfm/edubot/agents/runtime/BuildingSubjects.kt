package com.rfm.edubot.agents.runtime

import com.rfm.edubot.building.BuildingRecords
import com.rfm.edubot.building.ProcurementRules
import com.rfm.edubot.building.ProjectProgress
import com.rfm.edubot.building.approvedEffect
import com.rfm.edubot.building.plannedActivities
import com.rfm.edubot.building.model.CheckResult
import com.rfm.edubot.building.model.IssueStatus
import com.rfm.edubot.building.model.Project
import com.rfm.edubot.building.model.RequestStatus
import com.rfm.edubot.crm.model.Client
import com.rfm.edubot.events.SubjectTypes
import com.rfm.edubot.persistence.MongoModule
import com.rfm.edubot.tenant.model.Tenant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.bson.types.ObjectId
import kotlin.math.roundToInt

/**
 * Building's records as a run sees them (`AgentVariables.project`, `diary`, `issue`, `change`, `measurement`):
 * the record, its project's figures as of today, and the project's client, so a step can message that client.
 */
internal class BuildingSubjects(private val mongo: MongoModule) {
    class Found(val variables: Map<String, JsonObject>, val label: String, val client: Client?)

    suspend fun load(tenant: Tenant, type: String, id: ObjectId, today: LocalDate, formatter: ValueFormatter): Found? {
        val records = BuildingRecords(mongo, tenant.id)
        return when (type) {
            SubjectTypes.PROJECT -> records.projects.findById(id)?.let { project -> found(records, project, today, formatter, label(project)) }
            SubjectTypes.SITE_LOG -> records.logs.findById(id)?.let { entry ->
                val project = records.projects.findById(entry.projectId) ?: return null
                found(records, project, today, formatter, "${label(project)} · ${entry.day}", "diary" to buildJsonObject {
                    put("id", entry.id.toHexString())
                    put("day", entry.day.toString())
                    put("workDone", entry.workDone.take(MAX_TEXT))
                    entry.workers?.let { put("workers", it) }
                    entry.weather?.let { put("weather", it.name) }
                    put("shared", entry.shared)
                })
            }
            SubjectTypes.SITE_ISSUE -> records.issues.findById(id)?.let { issue ->
                val project = records.projects.findById(issue.projectId) ?: return null
                val assignee = issue.employeeId?.let { records.employees.findById(it)?.name } ?: issue.supplierId?.let { records.suppliers.findById(it)?.name }
                found(records, project, today, formatter, "${issue.number} · ${issue.title}", "issue" to buildJsonObject {
                    put("id", issue.id.toHexString())
                    put("number", issue.number)
                    put("title", issue.title)
                    put("kind", issue.kind.name)
                    put("priority", issue.priority.name)
                    put("status", issue.status.name)
                    issue.dueDate?.let { put("dueDate", it.toString()) }
                    put("isOverdue", issue.isOverdue(today))
                    issue.location?.let { put("location", it) }
                    assignee?.let { put("assigneeName", it) }
                })
            }
            SubjectTypes.PROJECT_TASK -> records.tasks.findById(id)?.let { task ->
                val project = records.projects.findById(task.projectId) ?: return null
                val owner = task.ownerId?.let { records.employees.findById(it) }
                val meeting = task.meetingId?.let { records.meetings.findById(it) }
                found(records, project, today, formatter, "${task.number} · ${task.title}", "task" to buildJsonObject {
                    put("id", task.id.toHexString())
                    put("number", task.number)
                    put("title", task.title)
                    task.notes?.let { put("notes", it.take(MAX_TEXT)) }
                    put("priority", task.priority.name)
                    put("status", task.status.name)
                    task.dueDate?.let { put("dueDate", it.toString()) }
                    put("isOverdue", task.isOverdue(today))
                    task.dueDate?.takeIf { task.isOverdue(today) }?.let { put("daysLate", it.daysUntil(today)) }
                    owner?.let { put("ownerName", it.name); put("ownerPhone", it.phone) }
                    meeting?.let { put("meetingNumber", it.number) }
                })
            }
            SubjectTypes.QUALITY_CHECK -> records.qualityChecks.findById(id)?.let { check ->
                val project = records.projects.findById(check.projectId) ?: return null
                val inspector = check.inspectorId?.let { records.employees.findById(it) }
                val openIssues = records.issues.byIds(check.items.mapNotNull { it.issueId })
                val followUps = check.items.count { item ->
                    item.result == CheckResult.NON_CONFORM && (item.issueId?.let { openIssues[it] }?.isOpen ?: true)
                }
                found(records, project, today, formatter, "${check.number} · ${check.title}", "check" to buildJsonObject {
                    put("id", check.id.toHexString())
                    put("number", check.number)
                    put("title", check.title)
                    put("kind", check.kind.name)
                    put("status", check.status.name)
                    put("day", check.date.toString())
                    check.location?.let { put("location", it) }
                    inspector?.let { put("inspectorName", it.name); put("inspectorPhone", it.phone) }
                    put("items", check.items.size)
                    put("conform", check.count(CheckResult.CONFORM))
                    put("nonConform", check.count(CheckResult.NON_CONFORM))
                    put("notApplicable", check.count(CheckResult.NOT_APPLICABLE))
                    put("pending", check.count(CheckResult.PENDING))
                    put("openNonConformities", followUps)
                    check.signedOffBy?.let { put("signedOffBy", it) }
                    put("corrections", check.corrections.size)
                })
            }
            SubjectTypes.PURCHASE_PACKAGE -> records.purchasePackages.findById(id)?.let { pack ->
                val project = records.projects.findById(pack.projectId) ?: return null
                val requests = records.priceRequests.forPackage(pack.id)
                val status = ProcurementRules.status(pack, requests, records.purchaseOrders.forPackage(pack.id))
                val activity = pack.activityId?.let { id -> records.plannedActivities(project, today).firstOrNull { it.activity.id == id } }
                val deadline = ProcurementRules.awardDeadline(pack, activity, today)
                found(records, project, today, formatter, "${pack.number} · ${pack.name}", "purchase" to buildJsonObject {
                    put("id", pack.id.toHexString())
                    put("number", pack.number)
                    put("name", pack.name)
                    put("kind", pack.kind.name)
                    put("status", status.name)
                    put("itemCount", pack.items.size)
                    put("budget", formatter.formatCents(pack.budgetCents))
                    put("budgetCents", pack.budgetCents)
                    pack.needBy?.let { put("needBy", it.toString()) }
                    put("asked", requests.size)
                    put("offers", requests.count { it.status == RequestStatus.RECEIVED })
                    activity?.let { put("activity", "${it.activity.code} · ${it.activity.name}") }
                    deadline?.let { d ->
                        put("awardTiming", d.timing.name)
                        d.awardBy?.let { put("awardBy", it.toString()) }
                        d.daysLeft?.let { put("daysToAward", it) }
                    }
                    pack.award?.let { award ->
                        put("award", formatter.formatCents(award.totalCents))
                        put("awardCents", award.totalCents)
                        put("proposedBy", award.proposedBy)
                        award.decidedBy?.let { put("decidedBy", it) }
                    }
                })
            }
            SubjectTypes.PURCHASE_ORDER -> records.purchaseOrders.findById(id)?.let { order ->
                val project = records.projects.findById(order.projectId) ?: return null
                val pack = records.purchasePackages.findById(order.packageId)
                val supplier = records.suppliers.findById(order.supplierId)
                val late = ProcurementRules.isLate(order, today)
                found(records, project, today, formatter, listOfNotNull(order.number, supplier?.name).joinToString(" · "), "order" to buildJsonObject {
                    put("id", order.id.toHexString())
                    put("number", order.number)
                    put("status", ProcurementRules.state(order))
                    put("kind", order.kind.name)
                    pack?.let { put("packageNumber", it.number); put("packageName", it.name) }
                    supplier?.let { put("supplierName", it.name); put("supplierPhone", it.phone) }
                    put("total", formatter.formatCents(order.totalCents))
                    put("totalCents", order.totalCents)
                    put("delivered", formatter.formatCents(order.deliveredCents))
                    put("deliveredCents", order.deliveredCents)
                    put("invoiced", formatter.formatCents(order.invoicedCents))
                    put("invoicedCents", order.invoicedCents)
                    order.expectedOn?.let { put("expectedOn", it.toString()) }
                    put("isLate", late)
                    order.expectedOn?.takeIf { late }?.let { put("daysLate", it.daysUntil(today)) }
                    put("deliveries", order.deliveries.size)
                    put("invoices", order.invoices.size)
                })
            }
            SubjectTypes.CHANGE_ORDER -> records.changes.findById(id)?.let { change ->
                val project = records.projects.findById(change.projectId) ?: return null
                found(records, project, today, formatter, "${change.number} · ${change.title}", "change" to buildJsonObject {
                    put("id", change.id.toHexString())
                    put("number", change.number)
                    put("title", change.title)
                    put("kind", change.kind.name)
                    put("status", change.status.name)
                    put("total", formatter.formatCents(change.signedCents))
                    put("totalCents", change.signedCents)
                    put("daysImpact", change.daysImpact)
                    change.decidedBy?.let { put("decidedBy", it) }
                })
            }
            SubjectTypes.MEASUREMENT -> records.measurements.findById(id)?.let { m ->
                val project = records.projects.findById(m.projectId) ?: return null
                val invoice = m.invoiceId?.let { records.invoices.findById(it) }
                found(records, project, today, formatter, "${label(project)} · ${m.number}", "measurement" to buildJsonObject {
                    put("id", m.id.toHexString())
                    put("number", m.number)
                    put("status", m.status.name)
                    put("periodEnd", m.periodEnd.toString())
                    put("gross", formatter.formatCents(m.grossCents))
                    put("retention", formatter.formatCents(m.retentionCents))
                    put("net", formatter.formatCents(m.netCents))
                    put("netCents", m.netCents)
                    invoice?.let { put("invoiceNumber", it.number) }
                })
            }
            else -> null
        }
    }

    private suspend fun found(records: BuildingRecords, project: Project, today: LocalDate, formatter: ValueFormatter, label: String, own: Pair<String, JsonObject>? = null): Found {
        val client = project.clientId?.let { records.clients.findById(it) }
        return Found(listOfNotNull("project" to projectVariables(records, project, today, formatter), own).toMap(), label, client)
    }

    private suspend fun projectVariables(records: BuildingRecords, project: Project, today: LocalDate, formatter: ValueFormatter): JsonObject {
        val effect = approvedEffect(records.changes.list(project.id))
        val manager = project.managerId?.let { records.employees.findById(it) }
        val openIssues = records.issues.list(project.id, listOf(IssueStatus.OPEN, IssueStatus.IN_PROGRESS))
        val openTasks = records.tasks.forProject(project.id).filter { it.isOpen }
        return buildJsonObject {
            put("id", project.id.toHexString())
            put("number", project.number)
            put("name", project.name)
            put("status", project.status.name)
            put("health", ProjectProgress.health(project, today, effect.days).name)
            project.address?.let { put("address", it) }
            put("progressPct", ProjectProgress.actualPct(project).roundToInt())
            ProjectProgress.plannedPct(project, ProjectProgress.asOf(today))?.let { put("plannedPct", it.roundToInt()) }
            ProjectProgress.scheduleDays(project, today)?.let { put("scheduleDays", it) }
            ProjectProgress.revisedEnd(project, effect.days)?.let { put("revisedEnd", it.toString()); put("daysToEnd", today.daysUntil(it)) }
            manager?.let { put("managerName", it.name); put("managerPhone", it.phone) }
            put("openIssues", openIssues.size)
            put("openIssuesOverdue", openIssues.count { it.isOverdue(today) })
            put("openTasks", openTasks.size)
            put("openTasksOverdue", openTasks.count { it.isOverdue(today) })
            put("contract", formatter.formatCents(project.contractCents + effect.cents))
            put("contractCents", project.contractCents + effect.cents)
        }
    }

    private fun label(project: Project) = "${project.number} · ${project.name}"

    private companion object {
        const val MAX_TEXT = 2_000
    }
}
