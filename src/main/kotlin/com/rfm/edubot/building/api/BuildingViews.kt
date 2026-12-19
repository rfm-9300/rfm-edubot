package com.rfm.edubot.building.api

import com.rfm.edubot.building.BuildingRecords
import com.rfm.edubot.building.MeasurementMath
import com.rfm.edubot.building.PhaseState
import com.rfm.edubot.building.ProjectCosts
import com.rfm.edubot.building.ProjectCostsService
import com.rfm.edubot.building.ProjectProgress
import com.rfm.edubot.building.ChangeBudget
import com.rfm.edubot.building.approvedEffect
import com.rfm.edubot.building.changeBudget
import com.rfm.edubot.building.measuredLines
import com.rfm.edubot.building.model.ChangeOrder
import com.rfm.edubot.building.model.ChangeOrderStatus
import com.rfm.edubot.building.model.DecidedVia
import com.rfm.edubot.building.model.IssueStatus
import com.rfm.edubot.building.model.Measurement
import com.rfm.edubot.building.model.MeasurementStatus
import com.rfm.edubot.building.model.Project
import com.rfm.edubot.building.model.ProjectReport
import com.rfm.edubot.building.model.SiteIssue
import com.rfm.edubot.building.model.SiteLogEntry
import com.rfm.edubot.building.model.SitePhoto
import com.rfm.edubot.building.model.SupplierLink
import com.rfm.edubot.crm.api.LineItemDto
import com.rfm.edubot.crm.model.Supplier
import com.rfm.edubot.tenant.model.Tenant
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import org.bson.types.ObjectId
import kotlin.math.roundToInt

// These records as the dashboard shows them. A list reads the names and figures it shows with one query per kind.

private fun eur(cents: Long): Double = cents / 100.0

private fun pct(value: Double?): Int? = value?.roundToInt()?.coerceIn(0, 100)

/** [detail] adds the contract and the client's link, which only a project's own record shows. */
internal suspend fun BuildingRecords.projectDtos(list: List<Project>, today: LocalDate, detail: Boolean = false): List<ProjectDto> {
    if (list.isEmpty()) return emptyList()
    val ids = list.map { it.id }
    val clientsById = clients.findByIds(list.mapNotNull { it.clientId })
    val quoteNumbers = quotes.findByIds(list.mapNotNull { it.quoteId }).mapValues { it.value.number }
    val managers = employees.findByIds(list.mapNotNull { it.managerId }).mapValues { it.value.name }
    val changesByProject = changes.forProjects(ids).groupBy { it.projectId }
    val openIssues = issues.forProjects(ids, listOf(IssueStatus.OPEN, IssueStatus.IN_PROGRESS)).groupBy { it.projectId }
    val measurementsByProject = measurements.forProjects(ids).groupBy { it.projectId }
    val lastDays = logs.lastDays(ids)
    val photoCounts = photos.counts(ids)
    val activityCounts = schedules.activityCounts(ids)
    val openTaskCounts = tasks.openCounts(ids)
    val meetingCounts = meetings.counts(ids)
    val openCheckCounts = qualityChecks.openCounts(ids)
    val releaseInvoices = if (detail) invoices.findByIds(list.flatMap { p -> p.retentionReleases.mapNotNull { it.invoiceId } }) else emptyMap()
    return list.map { project ->
        val projectChanges = changesByProject[project.id].orEmpty()
        val effect = approvedEffect(projectChanges)
        val projectMeasurements = measurementsByProject[project.id].orEmpty()
        val billed = projectMeasurements.filter { it.status != MeasurementStatus.DRAFT }
        val latestBilled = billed.maxByOrNull { it.number }
        val issuesOpen = openIssues[project.id].orEmpty()
        val client = project.clientId?.let { clientsById[it] }
        val phaseStates = project.phases.map { it to ProjectProgress.phaseState(it, today) }
        ProjectDto(
            id = project.id.toHexString(),
            number = project.number,
            name = project.name,
            status = project.status.name,
            health = ProjectProgress.health(project, today, effect.days).name,
            clientId = project.clientId?.toHexString(),
            clientName = client?.name,
            clientPhone = client?.phone,
            quoteId = project.quoteId?.toHexString(),
            quoteNumber = project.quoteId?.let { quoteNumbers[it] },
            managerId = project.managerId?.toHexString(),
            managerName = project.managerId?.let { managers[it] },
            address = project.address,
            description = project.description,
            projectStart = project.plannedStart?.toString(),
            projectEnd = project.plannedEnd?.toString(),
            plannedStart = (project.plannedStart ?: ProjectProgress.plannedWindow(project)?.first)?.toString(),
            plannedEnd = ProjectProgress.plannedEnd(project)?.toString(),
            revisedEnd = ProjectProgress.revisedEnd(project, effect.days)?.toString(),
            actualStart = project.actualStart?.toString(),
            actualEnd = project.actualEnd?.toString(),
            progressPct = pct(ProjectProgress.actualPct(project)) ?: 0,
            plannedPct = pct(ProjectProgress.plannedPct(project, ProjectProgress.asOf(today))),
            scheduleDays = ProjectProgress.scheduleDays(project, today),
            manualProgressPct = project.manualProgressPct,
            retentionPct = project.retentionPct,
            contractEur = eur(project.contractCents),
            changesEur = eur(effect.cents),
            changeDays = effect.days,
            currentContractEur = eur(project.contractCents + effect.cents),
            measuredEur = eur(latestBilled?.toDateCents ?: 0),
            toInvoiceEur = eur(projectMeasurements.filter { it.status == MeasurementStatus.APPROVED }.sumOf { it.netCents }),
            retainedEur = eur(billed.sumOf { it.retentionCents }),
            retentionHeldEur = eur(MeasurementMath.retentionHeldCents(project, projectMeasurements)),
            retentionReleasedEur = eur(project.retentionReleases.sumOf { it.amountCents }),
            retentionReleases = if (!detail) emptyList() else project.retentionReleases.map {
                RetentionReleaseDto(it.invoiceId?.toHexString(), it.invoiceId?.let { id -> releaseInvoices[id]?.number }, eur(it.amountCents), it.releasedBy, it.releasedAt.toString())
            },
            costBudgetEur = project.costBudgetCents?.let(::eur),
            laborRateEur = project.laborRateCents?.let(::eur),
            siteIds = project.siteIds.map { it.toHexString() },
            phaseCount = project.phases.size,
            activityCount = activityCounts[project.id] ?: 0,
            openTaskCount = openTaskCounts[project.id] ?: 0,
            meetingCount = meetingCounts[project.id] ?: 0,
            openCheckCount = openCheckCounts[project.id] ?: 0,
            latePhases = phaseStates.count { it.second == PhaseState.LATE },
            openIssues = issuesOpen.size,
            overdueIssues = issuesOpen.count { it.isOverdue(today) },
            pendingChanges = projectChanges.count { it.status == ChangeOrderStatus.SENT },
            photoCount = photoCounts[project.id] ?: 0,
            lastDiaryDay = lastDays[project.id]?.toString(),
            contractLocked = projectMeasurements.isNotEmpty(),
            shareEnabled = project.share?.enabled == true,
            shareBudget = project.share?.showBudget == true,
            shareToken = if (detail) project.share?.takeIf { it.enabled }?.token else null,
            phases = phaseStates.map { (phase, state) ->
                PhaseDto(
                    id = phase.id,
                    name = phase.name,
                    plannedStart = phase.plannedStart?.toString(),
                    plannedEnd = phase.plannedEnd?.toString(),
                    actualStart = phase.actualStart?.toString(),
                    actualEnd = phase.actualEnd?.toString(),
                    progressPct = phase.progressPct,
                    weight = phase.weight,
                    plannedPct = pct(ProjectProgress.plannedPct(phase, ProjectProgress.asOf(today))),
                    state = state.name,
                )
            },
            contract = if (!detail) emptyList() else project.contract.map { line ->
                val measured = latestBilled?.lines?.firstOrNull { it.key == line.id }?.toDateQty ?: 0.0
                ContractLineDto(
                    id = line.id,
                    description = line.description,
                    quantity = line.quantity,
                    unit = line.unit,
                    unitPriceEur = eur(line.unitPriceCents),
                    totalEur = eur(line.totalCents),
                    measuredQty = measured,
                    measuredPct = if (line.quantity > 0) (measured / line.quantity * 100).roundToInt().coerceIn(0, 100) else 0,
                )
            },
            createdAt = project.createdAt.toString(),
            updatedAt = project.updatedAt.toString(),
        )
    }
}

internal fun SitePhoto.dto() = PhotoDto(
    id = id.toHexString(),
    projectId = projectId.toHexString(),
    logId = logId?.toHexString(),
    issueId = issueId?.toHexString(),
    checkId = checkId?.toHexString(),
    checkItemId = checkItemId,
    phaseId = phaseId,
    caption = caption,
    day = day.toString(),
    takenAt = takenAt?.toString(),
    shared = shared,
    uploadedBy = uploadedBy,
    createdAt = createdAt.toString(),
)

internal suspend fun BuildingRecords.logDtos(entries: List<SiteLogEntry>): List<SiteLogDto> {
    if (entries.isEmpty()) return emptyList()
    val projectsById = projects.byIds(entries.map { it.projectId }).associateBy { it.id }
    val photosByLog = photos.forLogs(entries.map { it.id }).groupBy { it.logId }
    return entries.map { entry ->
        val project = projectsById[entry.projectId]
        SiteLogDto(
            id = entry.id.toHexString(),
            projectId = entry.projectId.toHexString(),
            projectNumber = project?.number.orEmpty(),
            projectName = project?.name.orEmpty(),
            day = entry.day.toString(),
            weather = entry.weather?.name,
            temperatureC = entry.temperatureC,
            workers = entry.workers,
            workDone = entry.workDone,
            equipment = entry.equipment,
            materials = entry.materials,
            visitors = entry.visitors,
            incidents = entry.incidents,
            lostHours = entry.lostHours,
            shared = entry.shared,
            progress = entry.progress.map { PhaseProgressChangeDto(it.phaseId, it.phaseName, it.fromPct, it.toPct) },
            photos = photosByLog[entry.id].orEmpty().map { it.dto() },
            createdBy = entry.createdBy,
            updatedBy = entry.updatedBy,
            createdAt = entry.createdAt.toString(),
            updatedAt = entry.updatedAt.toString(),
        )
    }
}

/** [withPhotos] adds the issue's photos, which only its own record shows. */
internal suspend fun BuildingRecords.issueDtos(list: List<SiteIssue>, today: LocalDate, withPhotos: Boolean = false): List<IssueDto> {
    if (list.isEmpty()) return emptyList()
    val projectsById = projects.byIds(list.map { it.projectId }).associateBy { it.id }
    val staff = employees.findByIds(list.mapNotNull { it.employeeId }).mapValues { it.value.name }
    val vendorsById = suppliers.findByIds(list.mapNotNull { it.supplierId })
    val vendors = vendorsById.mapValues { it.value.name }
    val links = if (withPhotos) supplierLinks.forSuppliers(list.mapNotNull { it.supplierId }) else emptyMap()
    val origins = qualityChecks.byIds(list.mapNotNull { it.checkId })
    val lists = walkthroughs.byIds(list.mapNotNull { it.walkthroughId })
    return list.map { issue ->
        val project = projectsById[issue.projectId]
        val origin = issue.checkId?.let { origins[it] }
        val walkthrough = issue.walkthroughId?.let { lists[it] }
        IssueDto(
            id = issue.id.toHexString(),
            number = issue.number,
            projectId = issue.projectId.toHexString(),
            projectNumber = project?.number.orEmpty(),
            projectName = project?.name.orEmpty(),
            title = issue.title,
            description = issue.description,
            location = issue.location,
            kind = issue.kind.name,
            priority = issue.priority.name,
            status = issue.status.name,
            overdue = issue.isOverdue(today),
            phaseId = issue.phaseId,
            phaseName = issue.phaseId?.let { id -> project?.phases?.firstOrNull { it.id == id }?.name },
            employeeId = issue.employeeId?.toHexString(),
            supplierId = issue.supplierId?.toHexString(),
            assigneeName = issue.employeeId?.let { staff[it] } ?: issue.supplierId?.let { vendors[it] },
            supplierPhone = issue.supplierId?.takeIf { withPhotos }?.let { vendorsById[it]?.phone },
            supplierLinkToken = issue.supplierId?.let { links[it]?.token },
            dueDate = issue.dueDate?.toString(),
            checkId = origin?.id?.toHexString(),
            checkNumber = origin?.number,
            checkTitle = origin?.title,
            walkthroughId = walkthrough?.id?.toHexString(),
            walkthroughNumber = walkthrough?.number,
            walkthroughKind = walkthrough?.kind?.name,
            walkthroughShared = walkthrough?.isShared == true,
            critical = issue.critical,
            resolvedAt = issue.resolvedAt?.toString(),
            closedAt = issue.closedAt?.toString(),
            history = issue.history.map { IssueEventDto(it.at.toString(), it.by, it.from?.name, it.to.name, it.note, it.via?.name, it.proof?.ip, it.proof?.userAgent) },
            photos = if (withPhotos) photos.forIssue(issue.id).map { it.dto() } else emptyList(),
            createdBy = issue.createdBy,
            createdAt = issue.createdAt.toString(),
            updatedAt = issue.updatedAt.toString(),
        )
    }
}

internal suspend fun BuildingRecords.changeDtos(list: List<ChangeOrder>): List<ChangeOrderDto> {
    if (list.isEmpty()) return emptyList()
    val projectsById = projects.byIds(list.map { it.projectId }).associateBy { it.id }
    val clientsById = clients.findByIds(projectsById.values.mapNotNull { it.clientId })
    val measured = measurements.forProjects(projectsById.keys).groupBy { it.projectId }
    val projectChanges = changes.forProjects(projectsById.keys).groupBy { it.projectId }
    return list.map { change ->
        val project = projectsById[change.projectId]
        val client = project?.clientId?.let { clientsById[it] }
        val budget = project?.let { changeBudget(change, it, projectChanges[it.id].orEmpty()) }
        ChangeOrderDto(
            id = change.id.toHexString(),
            number = change.number,
            projectId = change.projectId.toHexString(),
            projectNumber = project?.number.orEmpty(),
            projectName = project?.name.orEmpty(),
            clientName = client?.name,
            clientPhone = client?.phone,
            title = change.title,
            description = change.description,
            kind = change.kind.name,
            items = change.items.map { LineItemDto(it.description, it.quantity, it.unit, it.unitPriceCents / 100.0) },
            totalEur = eur(change.totalCents),
            signedEur = eur(change.signedCents),
            daysImpact = change.daysImpact,
            status = change.status.name,
            sentAt = change.sentAt?.toString(),
            decidedAt = change.decidedAt?.toString(),
            decidedBy = change.decidedBy,
            decisionNote = change.decisionNote,
            decidedVia = change.decidedVia?.name,
            decisionIp = change.decisionProof?.ip,
            decisionDevice = change.decisionProof?.userAgent,
            approvalToken = change.approval?.token,
            contractBeforeEur = eur(budget?.beforeCents ?: 0),
            contractAfterEur = eur(budget?.afterCents ?: 0),
            endBefore = budget?.endBefore?.toString(),
            endAfter = budget?.endAfter?.toString(),
            measured = measuredLines(change, measured[change.projectId].orEmpty()),
            createdBy = change.createdBy,
            createdAt = change.createdAt.toString(),
            updatedAt = change.updatedAt.toString(),
        )
    }
}

internal suspend fun BuildingRecords.measurementDtos(list: List<Measurement>): List<MeasurementDto> {
    if (list.isEmpty()) return emptyList()
    val projectsById = projects.byIds(list.map { it.projectId }).associateBy { it.id }
    val clientsById = clients.findByIds(projectsById.values.mapNotNull { it.clientId })
    val latestNumber = measurements.latestNumbers(list.map { it.projectId })
    val invoicesById = invoices.findByIds(list.mapNotNull { it.invoiceId })
    return list.map { m ->
        val project = projectsById[m.projectId]
        val totals = MeasurementMath.totals(m.lines, m.retentionPct)
        val invoice = m.invoiceId?.let { invoicesById[it] }
        MeasurementDto(
            id = m.id.toHexString(),
            number = m.number,
            projectId = m.projectId.toHexString(),
            projectNumber = project?.number.orEmpty(),
            projectName = project?.name.orEmpty(),
            clientId = project?.clientId?.toHexString(),
            clientName = project?.clientId?.let { clientsById[it]?.name },
            clientPhone = project?.clientId?.let { clientsById[it]?.phone },
            periodEnd = m.periodEnd.toString(),
            status = m.status.name,
            retentionPct = m.retentionPct,
            contractEur = eur(totals.contractCents),
            previousEur = eur(totals.previousCents),
            toDateEur = eur(totals.toDateCents),
            grossEur = eur(totals.grossCents),
            retentionEur = eur(totals.retentionCents),
            netEur = eur(totals.netCents),
            pctToDate = if (totals.contractCents != 0L) (totals.toDateCents.toDouble() / totals.contractCents * 100).coerceIn(0.0, 100.0) else 0.0,
            lines = m.lines.map { line ->
                MeasurementLineDto(
                    key = line.key,
                    description = line.description,
                    unit = line.unit,
                    quantity = line.quantity,
                    unitPriceEur = eur(line.unitPriceCents),
                    totalEur = eur(line.totalCents),
                    previousQty = line.previousQty,
                    toDateQty = line.toDateQty,
                    periodQty = MeasurementMath.periodQty(line),
                    previousEur = eur(MeasurementMath.previousCents(line)),
                    toDateEur = eur(MeasurementMath.toDateCents(line)),
                    periodEur = eur(MeasurementMath.periodCents(line)),
                    pctToDate = MeasurementMath.pctToDate(line),
                )
            },
            notes = m.notes,
            invoiceId = m.invoiceId?.toHexString(),
            invoiceNumber = invoice?.number,
            invoiceStatus = invoice?.status?.name,
            approvedAt = m.approvedAt?.toString(),
            approvedBy = m.approvedBy,
            approvedVia = m.approvedVia?.name,
            approvalIp = m.approvalProof?.ip,
            approvalDevice = m.approvalProof?.userAgent,
            invoicedAt = m.invoicedAt?.toString(),
            approvalToken = m.approval?.token,
            sentAt = m.approval?.createdAt?.toString(),
            awaitingClient = m.awaitingClient,
            dispute = m.dispute?.let { MeasurementDisputeDto(it.name, it.note, it.at.toString(), it.proof?.ip, it.proof?.userAgent) },
            latest = latestNumber[m.projectId] == m.number,
            createdBy = m.createdBy,
            createdAt = m.createdAt.toString(),
            updatedAt = m.updatedAt.toString(),
        )
    }
}

/**
 * The project as its client's page shows it: progress, the plan (moved by approved changes), the updates the team
 * posted, and the diary days and photos the team shared. No money, issues, notes or people. A phase is late only
 * on the team's side.
 */
internal suspend fun BuildingRecords.sharedProjectDto(project: Project, tenant: Tenant, today: LocalDate, hasLogo: Boolean): SharedProjectDto {
    val shared = photos.list(project.id, sharedOnly = true, limit = SHARED_PHOTOS)
    val updates = logs.list(project.id, null, null, limit = SHARED_UPDATES * 3).filter { it.shared }.take(SHARED_UPDATES)
    val posted = reports.list(project.id, limit = SHARED_REPORTS)
    val byLog = shared.filter { it.logId != null }.groupBy { it.logId }
    val projectChanges = changes.list(project.id)
    val effect = approvedEffect(projectChanges)
    val days = effect.days
    val money = project.share?.showBudget == true
    val sentChanges = projectChanges.filter { it.status == ChangeOrderStatus.SENT && it.approval != null }
    val sentMeasurements = measurements.list(project.id).filter { it.awaitingClient }
    val decisions = sentChanges.sortedBy { it.sentAt }.map {
        SharedDecisionDto("change", it.number, it.title, it.sentAt?.toString(), "/app/share/change/${it.approval!!.token}", eur(it.signedCents).takeIf { money }, it.daysImpact)
    } + sentMeasurements.sortedBy { it.number }.map {
        SharedDecisionDto(
            "measurement", it.number.toString(), "", it.approval?.createdAt?.toString(), "/app/share/measurement/${it.approval!!.token}",
            eur(it.netCents).takeIf { money }, null,
        )
    }
    val decided = projectChanges.filter { it.status == ChangeOrderStatus.APPROVED || it.status == ChangeOrderStatus.REJECTED }
        .sortedByDescending { it.decidedAt }
        .map {
            SharedDecidedChangeDto(
                it.number, it.title, it.kind.name, it.status.name, it.decidedAt?.toString(), it.decidedBy, it.daysImpact,
                eur(it.signedCents).takeIf { money }, it.approval?.let { link -> "/app/share/change/${link.token}" },
            )
        }
    val budget = if (money) {
        val costs = ProjectCostsService(this).costs(project.id, withBills = false, withHours = false)
        val current = project.contractCents + effect.cents
        SharedBudgetDto(
            contractEur = eur(project.contractCents),
            changesEur = eur(effect.cents),
            currentEur = eur(current),
            pendingEur = eur(sentChanges.sumOf { it.signedCents }),
            measuredEur = eur(costs?.measuredCents ?: 0),
            measuredPct = if (current > 0) ((costs?.measuredCents ?: 0) * 100 / current).toInt().coerceIn(0, 100) else 0,
            invoicedEur = eur(costs?.invoicedCents ?: 0),
            paidEur = eur(costs?.receivedCents ?: 0),
        )
    } else {
        null
    }
    fun SitePhoto.shown() = SharedPhotoDto(id.toHexString(), caption, day.toString())
    return SharedProjectDto(
        company = tenant.documentTemplate.companyName.ifBlank { tenant.name },
        hasLogo = hasLogo,
        locale = tenant.locale,
        number = project.number,
        name = project.name,
        status = project.status.name,
        address = project.address,
        progressPct = ProjectProgress.actualPct(project).roundToInt().coerceIn(0, 100),
        plannedStart = (project.plannedStart ?: ProjectProgress.plannedWindow(project)?.first)?.toString(),
        plannedEnd = ProjectProgress.revisedEnd(project, days)?.toString(),
        actualStart = project.actualStart?.toString(),
        actualEnd = project.actualEnd?.toString(),
        phases = project.phases.map { phase ->
            val state = when (ProjectProgress.phaseState(phase, today)) {
                PhaseState.DONE -> PhaseState.DONE
                PhaseState.NOT_STARTED -> PhaseState.NOT_STARTED
                else -> if (phase.progressPct > 0) PhaseState.IN_PROGRESS else PhaseState.NOT_STARTED
            }
            SharedPhaseDto(phase.name, phase.plannedStart?.toString(), phase.plannedEnd?.toString(), phase.progressPct.coerceIn(0, 100), state.name)
        },
        reports = posted.map { SharedReportDto(it.from.toString(), it.to.toString(), it.text, it.postedAt.toString()) },
        updates = updates.map { entry -> SharedUpdateDto(entry.day.toString(), entry.weather?.name, entry.workDone, byLog[entry.id].orEmpty().map { it.shown() }) },
        photos = shared.map { it.shown() },
        decisions = decisions,
        changes = decided,
        budget = budget,
        updatedAt = (listOf(project.updatedAt) + updates.map { it.updatedAt } + shared.map { it.createdAt } + posted.map { it.updatedAt }).max().toString(),
    )
}

/** The project as its site manager's My sites page lists it. */
internal fun Project.mySiteDto(todayEntryId: ObjectId?, openIssues: Int) = MySiteDto(
    id = id.toHexString(),
    number = number,
    name = name,
    address = address,
    status = status.name,
    progressPct = ProjectProgress.actualPct(this).roundToInt().coerceIn(0, 100),
    plannedEnd = ProjectProgress.plannedEnd(this)?.toString(),
    todayEntryId = todayEntryId?.toHexString(),
    openIssues = openIssues,
)

internal fun ProjectReport.dto() = ReportDto(
    id = id.toHexString(),
    projectId = projectId.toHexString(),
    from = from.toString(),
    to = to.toString(),
    text = text,
    postedBy = postedBy,
    postedAt = postedAt.toString(),
    updatedAt = updatedAt.toString(),
)

/** A project's costs as its Costs tab shows them, with the payees' and employees' names. */
internal suspend fun BuildingRecords.costsDto(costs: ProjectCosts): ProjectCostsDto {
    val bills = costs.bills
    val labour = costs.labour
    val supplierNames = suppliers.findByIds(bills?.payments.orEmpty().mapNotNull { it.supplierId }).mapValues { it.value.name }
    val employeeNames = employees.findByIds(bills?.payments.orEmpty().mapNotNull { it.employeeId } + labour?.byEmployee.orEmpty().map { it.employeeId })
        .mapValues { it.value.name }
    fun payeeName(supplierId: ObjectId?, employeeId: ObjectId?) = supplierId?.let { supplierNames[it] } ?: employeeId?.let { employeeNames[it] }.orEmpty()
    fun share(part: Long, whole: Long?) = whole?.takeIf { it > 0 }?.let { (part * 1000 / it) / 10.0 }
    return ProjectCostsDto(
        currentContractEur = eur(costs.currentContractCents),
        measuredEur = eur(costs.measuredCents),
        invoicedEur = eur(costs.invoicedCents),
        receivedEur = eur(costs.receivedCents),
        bills = bills?.let { b ->
            CostBillsDto(
                totalEur = eur(b.totalCents),
                paidEur = eur(b.paidCents),
                toPayEur = eur(b.totalCents - b.paidCents),
                byPayee = b.byPayee.map {
                    CostPayeeDto(
                        kind = if (it.supplierId != null) "supplier" else "employee",
                        id = (it.supplierId ?: it.employeeId)?.toHexString(),
                        name = payeeName(it.supplierId, it.employeeId),
                        totalEur = eur(it.totalCents),
                        paidEur = eur(it.paidCents),
                        count = it.count,
                    )
                },
                payments = b.payments.sortedByDescending { it.dueDate }.take(COST_PAYMENTS).map {
                    CostPaymentDto(it.id.toHexString(), it.number, payeeName(it.supplierId, it.employeeId), it.dueDate.toString(), it.status.name, eur(it.totalCents))
                },
            )
        },
        labour = labour?.let { l ->
            CostLabourDto(
                hours = hours(l.minutes),
                rateEur = l.rateCents?.let(::eur),
                costEur = l.costCents?.let(::eur),
                byEmployee = l.byEmployee.map { CostHoursDto(it.employeeId.toHexString(), employeeNames[it.employeeId].orEmpty(), hours(it.minutes), it.costCents?.let(::eur)) },
                sites = l.sites.map { CostSiteDto(it.id.toHexString(), it.name) },
            )
        },
        costBudgetEur = costs.costBudgetCents?.let(::eur),
        totalCostEur = eur(costs.totalCostCents),
        budgetUsedPct = share(costs.totalCostCents, costs.costBudgetCents),
        expectedMarginEur = eur(costs.expectedMarginCents),
        expectedMarginPct = share(costs.expectedMarginCents, costs.currentContractCents),
        marginToDateEur = eur(costs.marginToDateCents),
        marginToDatePct = share(costs.marginToDateCents, costs.measuredCents),
        forecast = costs.forecast?.let { f ->
            val names = suppliers.findByIds(f.committed.map { it.supplierId }).mapValues { it.value.name }
            CostForecastDto(
                spentEur = eur(f.spentCents),
                committedEur = eur(f.committedCents),
                committed = f.committed.map { CommitmentDto(it.supplierId.toHexString(), names[it.supplierId].orEmpty(), eur(it.orderedCents), eur(it.billedCents), eur(it.toComeCents)) },
                budgetEur = f.budgetCents?.let(::eur),
                suggestedRemainingEur = eur(f.suggestedRemainingCents),
                remainingEur = eur(f.remainingCents),
                remainingTyped = f.typedRemainingCents != null,
                finalCostEur = eur(f.finalCostCents),
                finalMarginEur = eur(f.finalMarginCents),
                finalMarginPct = share(f.finalMarginCents, f.currentContractCents),
                deviationEur = f.deviationCents?.let(::eur),
            )
        },
    )
}

private fun hours(minutes: Int): Double = (minutes * 100 / 60) / 100.0

/**
 * What [supplier]'s link shows: their open issues, and those fixed or closed since [since], with each project's name
 * and address and the issue's photos; of the history, only what was said from the link.
 */
internal suspend fun BuildingRecords.supplierIssuesDto(supplier: Supplier, tenant: Tenant, today: LocalDate, hasLogo: Boolean, since: Instant): SupplierIssuesDto {
    val open = issues.forSupplier(supplier.id, listOf(IssueStatus.OPEN, IssueStatus.IN_PROGRESS))
    val done = issues.forSupplier(supplier.id, listOf(IssueStatus.RESOLVED, IssueStatus.CLOSED)).filter { (it.closedAt ?: it.resolvedAt ?: it.updatedAt) >= since }
    val list = open + done
    val projectsById = projects.byIds(list.map { it.projectId }).associateBy { it.id }
    val photosByIssue = photos.forIssues(list.map { it.id }).groupBy { it.issueId }
    return SupplierIssuesDto(
        company = tenant.documentTemplate.companyName.ifBlank { tenant.name },
        hasLogo = hasLogo,
        locale = tenant.locale,
        supplier = supplier.name,
        today = today.toString(),
        requests = supplierRequestsDto(supplier, today, since),
        issues = list.mapNotNull { issue ->
            val project = projectsById[issue.projectId] ?: return@mapNotNull null
            SupplierIssueDto(
                id = issue.id.toHexString(),
                number = issue.number,
                title = issue.title,
                description = issue.description,
                location = issue.location,
                kind = issue.kind.name,
                priority = issue.priority.name,
                status = issue.status.name,
                dueDate = issue.dueDate?.toString(),
                overdue = issue.isOverdue(today),
                projectNumber = project.number,
                projectName = project.name,
                address = project.address,
                phaseName = issue.phaseId?.let { id -> project.phases.firstOrNull { it.id == id }?.name },
                photos = photosByIssue[issue.id].orEmpty().map { SharedPhotoDto(it.id.toHexString(), it.caption, it.day.toString()) },
                answers = issue.history.filter { it.via == DecidedVia.SUPPLIER_LINK }.map { SupplierAnswerDto(it.at.toString(), it.by, it.to.name, it.note) },
            )
        },
    )
}

/** [supplierId]'s issues link, or none. */
internal fun supplierLinkDto(supplierId: ObjectId, link: SupplierLink?) = SupplierLinkDto(supplierId.toHexString(), link?.token, link?.createdAt?.toString())

/** The measurement as its client's approval page shows it. */
internal fun Measurement.sharedDto(project: Project, tenant: Tenant, hasLogo: Boolean): SharedMeasurementDto {
    val totals = MeasurementMath.totals(lines, retentionPct)
    val started = lines.filter { it.toDateQty > 0 || MeasurementMath.periodQty(it) != 0.0 }
    return SharedMeasurementDto(
        company = tenant.documentTemplate.companyName.ifBlank { tenant.name },
        hasLogo = hasLogo,
        locale = tenant.locale,
        projectNumber = project.number,
        projectName = project.name,
        address = project.address,
        number = number,
        periodEnd = periodEnd.toString(),
        status = status.name,
        awaiting = awaitingClient,
        sentAt = approval?.createdAt?.toString(),
        retentionPct = retentionPct,
        contractEur = eur(totals.contractCents),
        previousEur = eur(totals.previousCents),
        toDateEur = eur(totals.toDateCents),
        grossEur = eur(totals.grossCents),
        retentionEur = eur(totals.retentionCents),
        netEur = eur(totals.netCents),
        pctToDate = if (totals.contractCents != 0L) (totals.toDateCents.toDouble() / totals.contractCents * 100).coerceIn(0.0, 100.0) else 0.0,
        lines = started.map { line ->
            SharedMeasurementLineDto(
                description = line.description,
                unit = line.unit,
                quantity = line.quantity,
                unitPriceEur = eur(line.unitPriceCents),
                previousQty = line.previousQty,
                periodQty = MeasurementMath.periodQty(line),
                toDateQty = line.toDateQty,
                periodEur = eur(MeasurementMath.periodCents(line)),
                toDateEur = eur(MeasurementMath.toDateCents(line)),
                pctToDate = MeasurementMath.pctToDate(line),
            )
        },
        notStarted = lines.size - started.size,
        notes = notes,
        approvedAt = approvedAt?.toString(),
        approvedBy = approvedBy,
        approvedVia = approvedVia?.name,
        dispute = dispute?.let { SharedDisputeDto(it.name, it.note, it.at.toString()) },
    )
}

/** The change as its client's approval page shows it, with what it does to the project's [budget]. */
internal fun ChangeOrder.sharedDto(project: Project, tenant: Tenant, hasLogo: Boolean, budget: ChangeBudget) = SharedChangeDto(
    company = tenant.documentTemplate.companyName.ifBlank { tenant.name },
    hasLogo = hasLogo,
    locale = tenant.locale,
    projectNumber = project.number,
    projectName = project.name,
    address = project.address,
    number = number,
    title = title,
    description = description,
    kind = kind.name,
    items = items.map { LineItemDto(it.description, it.quantity, it.unit, it.unitPriceCents / 100.0) },
    totalEur = eur(signedCents),
    daysImpact = daysImpact,
    status = status.name,
    sentAt = sentAt?.toString(),
    decidedAt = decidedAt?.toString(),
    decidedBy = decidedBy,
    decidedVia = decidedVia?.name,
    decisionNote = decisionNote,
    contractBeforeEur = eur(budget.beforeCents),
    contractAfterEur = eur(budget.afterCents),
    endBefore = budget.endBefore?.toString(),
    endAfter = budget.endAfter?.toString(),
)

private const val SHARED_PHOTOS = 60
private const val SHARED_UPDATES = 30
private const val SHARED_REPORTS = 20
private const val COST_PAYMENTS = 200
