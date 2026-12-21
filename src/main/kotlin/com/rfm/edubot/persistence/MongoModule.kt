package com.rfm.edubot.persistence

import com.mongodb.client.model.IndexOptions
import com.rfm.edubot.config.AppConfig
import com.mongodb.kotlin.client.coroutine.MongoClient
import com.mongodb.kotlin.client.coroutine.MongoCollection
import kotlinx.coroutines.runBlocking
import org.bson.Document
import org.slf4j.LoggerFactory
import java.util.concurrent.TimeUnit

/**
 * The MongoDB client and its three databases; every collection lives in exactly one of them:
 * - [database]: the companies' data. Each document carries its company's `tenantId` (the per-company
 *   settings collections use it as `_id`), which is what lets one company be restored on its own.
 * - [platform]: the platform's own records: the ones the split moved ([PLATFORM_COLLECTIONS]) and the backoffice's
 *   boards and password vault.
 * - [runtime]: state the app can lose without harm ([RUNTIME_COLLECTIONS]), never backed up.
 */
class MongoModule(config: AppConfig.MongoConfig) {
    val client: MongoClient = MongoClient.create(config.uri)
    val database = client.getDatabase(config.database)
    val platform = client.getDatabase(config.platformDatabase)
    val runtime = client.getDatabase(config.runtimeDatabase)
    private val log = LoggerFactory.getLogger("MongoModule")

    fun initialize() {
        log.info("Initializing MongoDB indexes")
        runBlocking {
            DatabaseSplit(this@MongoModule).run()
            initializePlatform()
            initializeRuntime()

            val db = database

            listOf(
                "users",
                "conversations",
                "messages",
                "tenant_persona",
                "persona_sources",
                "persona_versions",
                "chat_flows",
                "chat_flow_sessions",
                "dashboard_assistant_threads",
                "dashboard_assistant_messages",
                "crm.clients",
                "crm.quotes",
                "crm.invoices",
                "crm.sequences",
                "crm.standard_items",
            ).forEach { name -> try { db.createCollection(name) } catch (_: Exception) {} }

            val tenantPersona = db.getCollection<Document>("tenant_persona")
            tenantPersona.createIndex(Document("tenantId", 1), IndexOptions().unique(true))

            val personaSources = db.getCollection<Document>("persona_sources")
            personaSources.createIndex(Document("tenantId", 1).append("createdAt", -1))
            personaSources.createIndex(Document("tenantId", 1).append("compiledIntoVersion", 1))
            db.getCollection<Document>("persona_versions")
                .createIndex(Document("tenantId", 1).append("version", -1), IndexOptions().unique(true))
            db.getCollection<Document>("chat_flows").createIndex(Document("tenantId", 1), IndexOptions().unique(true))
            val flowSessions = db.getCollection<Document>("chat_flow_sessions")
            flowSessions.createIndex(Document("tenantId", 1).append("conversationId", 1), IndexOptions().unique(true))
            flowSessions.createIndex(Document("expiresAt", 1), IndexOptions().expireAfter(0, TimeUnit.SECONDS))

            val assistantThreads = db.getCollection<Document>("dashboard_assistant_threads")
            assistantThreads.createIndex(Document("tenantId", 1).append("ownerKey", 1).append("updatedAt", -1))

            val assistantMessages = db.getCollection<Document>("dashboard_assistant_messages")
            assistantMessages.createIndex(Document("tenantId", 1).append("ownerKey", 1).append("threadId", 1).append("createdAt", 1))
            assistantMessages.createIndex(Document("action.id", 1), IndexOptions().unique(true).sparse(true))

            val users = db.getCollection<Document>("users")
            users.dropIndexIfExists("waId_1")
            users.dropIndexIfExists("tenantId_1_waId_1")
            users.createIndex(Document("tenantId", 1).append("channel", 1).append("waId", 1), IndexOptions().unique(true))
            users.createIndex(Document("tenantId", 1).append("lastSeenAt", -1))

            val conversations = db.getCollection<Document>("conversations")
            conversations.dropIndexIfExists("userId_1")
            conversations.dropIndexIfExists("waId_1")
            conversations.dropIndexIfExists("tenantId_1_waId_1")
            conversations.createIndex(Document("tenantId", 1).append("userId", 1), IndexOptions().unique(true))
            conversations.createIndex(Document("tenantId", 1).append("channel", 1).append("waId", 1), IndexOptions().unique(true))
            conversations.createIndex(Document("tenantId", 1).append("lastMessageAt", -1))

            val messages = db.getCollection<Document>("messages")
            messages.createIndex(Document("tenantId", 1).append("conversationId", 1).append("createdAt", -1))
            messages.dropIndexIfExists("waMessageId_1")
            messages.createIndex(
                Document("tenantId", 1).append("waMessageId", 1),
                IndexOptions().unique(true).partialFilterExpression(
                    Document("waMessageId", Document("\$type", "string"))
                )
            )
            messages.createIndex(Document("tenantId", 1).append("channel", 1).append("waId", 1).append("createdAt", -1))
            messages.createIndex(Document("tenantId", 1).append("createdAt", -1))

            val crmClients = db.getCollection<Document>("crm.clients")
            crmClients.dropIndexIfExists("phone_1")
            // Clients may share a phone (a family, a company's sites), so the old unique index goes; the lookup one keeps a new name
            // so later startups don't drop and rebuild it.
            crmClients.dropIndexIfExists("tenantId_1_phone_1")
            crmClients.createIndex(Document("tenantId", 1).append("phone", 1), IndexOptions().name("tenantId_1_phone_lookup"))
            crmClients.createIndex(Document("name", "text"))
            crmClients.createIndex(
                Document("tenantId", 1).append("email", 1),
                IndexOptions().partialFilterExpression(Document("email", Document("\$type", "string"))),
            )

            val crmQuotes = db.getCollection<Document>("crm.quotes")
            crmQuotes.dropIndexIfExists("number_1")
            crmQuotes.createIndex(Document("tenantId", 1).append("clientId", 1))
            crmQuotes.createIndex(Document("tenantId", 1).append("status", 1))
            crmQuotes.createIndex(Document("tenantId", 1).append("number", 1), IndexOptions().unique(true))
            crmQuotes.createIndex(Document("tenantId", 1).append("status", 1).append("validUntil", 1))

            val domainEvents = db.getCollection<Document>("domain_events")
            domainEvents.createIndex(Document("dispatch.status", 1).append("occurredAt", 1))
            domainEvents.createIndex(Document("tenantId", 1).append("subject.type", 1).append("subject.id", 1).append("occurredAt", -1))
            domainEvents.createIndex(Document("tenantId", 1).append("related.type", 1).append("related.id", 1).append("occurredAt", -1))
            domainEvents.createIndex(Document("tenantId", 1).append("actor.type", 1).append("occurredAt", -1))
            // The Activity page: a company's events newest first, and one person's.
            domainEvents.createIndex(Document("tenantId", 1).append("occurredAt", -1).append("_id", -1))
            domainEvents.createIndex(Document("tenantId", 1).append("actor.id", 1).append("occurredAt", -1))
            domainEvents.createIndex(Document("occurredAt", 1), IndexOptions().expireAfter(365, TimeUnit.DAYS))

            val agents = db.getCollection<Document>("agents")
            agents.createIndex(Document("tenantId", 1).append("status", 1).append("updatedAt", -1))
            agents.createIndex(Document("tenantId", 1).append("eventTypes", 1))
            agents.createIndex(Document("status", 1).append("triggerTypes", 1))
            agents.createIndex(Document("status", 1).append("nextFireAt", 1))

            val agentRuns = db.getCollection<Document>("agent_runs")
            agentRuns.createIndex(Document("tenantId", 1).append("agentId", 1).append("dedupeKey", 1), IndexOptions().unique(true))
            agentRuns.createIndex(Document("status", 1).append("resumeAt", 1))
            agentRuns.createIndex(Document("status", 1).append("claimedAt", 1))
            agentRuns.createIndex(Document("tenantId", 1).append("agentId", 1).append("createdAt", -1))
            agentRuns.createIndex(Document("tenantId", 1).append("status", 1).append("createdAt", -1))
            agentRuns.createIndex(Document("tenantId", 1).append("subject.type", 1).append("subject.id", 1).append("status", 1))
            agentRuns.createIndex(Document("tenantId", 1).append("clientId", 1).append("createdAt", -1))
            agentRuns.createIndex(Document("finishedAt", 1), IndexOptions().expireAfter(180, TimeUnit.DAYS))

            val agentApprovals = db.getCollection<Document>("agent_approvals")
            agentApprovals.createIndex(Document("tenantId", 1).append("status", 1).append("createdAt", -1))
            agentApprovals.createIndex(Document("runId", 1).append("stepId", 1).append("seq", 1), IndexOptions().unique(true))
            agentApprovals.createIndex(Document("status", 1).append("expiresAt", 1))
            agentApprovals.createIndex(Document("tenantId", 1).append("subject.type", 1).append("subject.id", 1))

            val agentTasks = db.getCollection<Document>("agent_tasks")
            agentTasks.createIndex(Document("tenantId", 1).append("status", 1).append("dueAt", 1))
            agentTasks.createIndex(Document("tenantId", 1).append("assigneeUserId", 1).append("status", 1))
            agentTasks.createIndex(Document("tenantId", 1).append("subject.type", 1).append("subject.id", 1))
            agentTasks.createIndex(Document("tenantId", 1).append("clientId", 1).append("status", 1))

            val notifications = db.getCollection<Document>("notifications")
            notifications.createIndex(Document("tenantId", 1).append("audience", 1).append("userId", 1).append("createdAt", -1))
            notifications.createIndex(Document("createdAt", 1), IndexOptions().expireAfter(90, TimeUnit.DAYS))

            val outboundLog = db.getCollection<Document>("outbound_log")
            outboundLog.createIndex(Document("idempotencyKey", 1), IndexOptions().unique(true))
            outboundLog.createIndex(Document("tenantId", 1).append("recipient", 1).append("at", -1))
            outboundLog.createIndex(Document("tenantId", 1).append("channel", 1).append("at", -1))
            outboundLog.createIndex(Document("at", 1), IndexOptions().expireAfter(30, TimeUnit.DAYS))

            val integrationConnections = db.getCollection<Document>("integration_connections")
            integrationConnections.createIndex(Document("tenantId", 1).append("provider", 1).append("accountEmail", 1), IndexOptions().unique(true))
            integrationConnections.createIndex(Document("provider", 1).append("status", 1))
            // A company address belongs to one company, and a company has one: mail is routed by the address alone.
            integrationConnections.createIndex(
                Document("accountEmail", 1),
                IndexOptions().unique(true).partialFilterExpression(Document("provider", "mailbox")).name("mailbox_address"),
            )
            integrationConnections.createIndex(
                Document("tenantId", 1),
                IndexOptions().unique(true).partialFilterExpression(Document("provider", "mailbox")).name("mailbox_per_company"),
            )

            val emailMessages = db.getCollection<Document>("email_messages")
            emailMessages.createIndex(Document("tenantId", 1).append("connectionId", 1).append("providerMessageId", 1), IndexOptions().unique(true))
            // Threading a reply to a company address: the email whose Message-ID it names.
            emailMessages.createIndex(Document("tenantId", 1).append("connectionId", 1).append("messageIdHeader", 1))
            emailMessages.createIndex(Document("tenantId", 1).append("clientId", 1).append("date", -1))
            emailMessages.createIndex(Document("tenantId", 1).append("threadId", 1))
            emailMessages.createIndex(Document("bodyPurgedAt", 1).append("date", 1))
            emailMessages.createIndex(Document("tenantId", 1).append("date", -1))

            val crmInvoices = db.getCollection<Document>("crm.invoices")
            crmInvoices.dropIndexIfExists("number_1")
            crmInvoices.createIndex(Document("tenantId", 1).append("clientId", 1))
            crmInvoices.createIndex(Document("tenantId", 1).append("status", 1))
            crmInvoices.createIndex(Document("tenantId", 1).append("dueDate", 1))
            crmInvoices.createIndex(Document("tenantId", 1).append("projectId", 1))
            crmInvoices.createIndex(Document("tenantId", 1).append("number", 1), IndexOptions().unique(true))

            val crmSequences = db.getCollection<Document>("crm.sequences")
            crmSequences.dropIndexIfExists("name_1")
            crmSequences.createIndex(Document("tenantId", 1).append("name", 1), IndexOptions().unique(true))

            val crmClientServices = db.getCollection<Document>("crm.client_services")
            crmClientServices.createIndex(Document("tenantId", 1).append("clientId", 1).append("status", 1))
            crmClientServices.createIndex(Document("tenantId", 1).append("status", 1).append("createdAt", -1))
            crmClientServices.createIndex(Document("tenantId", 1).append("invoiceId", 1))
            crmClientServices.createIndex(Document("tenantId", 1).append("quoteId", 1))
            crmClientServices.createIndex(
                Document("tenantId", 1).append("bookingId", 1),
                IndexOptions().partialFilterExpression(Document("bookingId", Document("\$type", "objectId"))),
            )
            crmClientServices.createIndex(
                Document("tenantId", 1).append("employeeId", 1),
                IndexOptions().partialFilterExpression(Document("employeeId", Document("\$type", "objectId"))),
            )

            val crmSuppliers = db.getCollection<Document>("crm.suppliers")
            crmSuppliers.createIndex(Document("tenantId", 1).append("phone", 1), IndexOptions().unique(true))
            crmSuppliers.createIndex(Document("tenantId", 1).append("name", 1))
            crmSuppliers.createIndex(Document("tenantId", 1).append("number", 1), IndexOptions().unique(true))

            val crmEmployees = db.getCollection<Document>("crm.employees")
            crmEmployees.createIndex(Document("tenantId", 1).append("phone", 1), IndexOptions().unique(true))
            crmEmployees.createIndex(Document("tenantId", 1).append("name", 1))
            crmEmployees.createIndex(Document("tenantId", 1).append("number", 1), IndexOptions().unique(true))

            val serviceSubmissions = db.getCollection<Document>("crm.service_submissions")
            serviceSubmissions.createIndex(Document("tenantId", 1).append("employeeId", 1).append("createdAt", -1))
            serviceSubmissions.createIndex(Document("tenantId", 1).append("status", 1).append("createdAt", -1))

            val shifts = db.getCollection<Document>("timesheets.shifts")
            // One open shift per employee: two clock-ins at once leave one shift.
            shifts.createIndex(
                Document("tenantId", 1).append("employeeId", 1),
                IndexOptions().unique(true).name("one_open_shift").partialFilterExpression(Document("status", "OPEN")),
            )
            shifts.createIndex(Document("tenantId", 1).append("day", -1))
            shifts.createIndex(Document("tenantId", 1).append("siteId", 1))
            shifts.createIndex(Document("tenantId", 1).append("employeeId", 1).append("day", -1))
            shifts.createIndex(Document("tenantId", 1).append("status", 1).append("review.status", 1))
            shifts.createIndex(Document("punches.at", 1))
            // Phase 2: shifts linked to a planned one, and time on a client or project (all time, for job costing).
            shifts.createIndex(Document("tenantId", 1).append("planned.id", 1), IndexOptions().sparse(true))
            shifts.createIndex(Document("tenantId", 1).append("segments.job.clientId", 1), IndexOptions().sparse(true))
            shifts.createIndex(Document("tenantId", 1).append("segments.job.projectId", 1), IndexOptions().sparse(true))
            db.getCollection<Document>("timesheets.sites").createIndex(Document("tenantId", 1).append("name", 1))
            db.getCollection<Document>("timesheets.activities").createIndex(Document("tenantId", 1).append("name", 1))
            val planned = db.getCollection<Document>("timesheets.planned")
            planned.createIndex(Document("tenantId", 1).append("day", 1))
            planned.createIndex(Document("tenantId", 1).append("employeeId", 1).append("startAt", 1))
            // The no-show watch: started plans nobody matched or was alerted about, across companies.
            planned.createIndex(Document("startAt", 1).append("matchedShiftId", 1).append("alertedAt", 1))
            val timeDevices = db.getCollection<Document>("timesheets.devices")
            timeDevices.createIndex(Document("tenantId", 1).append("employeeId", 1).append("keyId", 1), IndexOptions().unique(true))
            timeDevices.createIndex(Document("tenantId", 1).append("employeeId", 1).append("active", 1))

            val projects = db.getCollection<Document>("building.projects")
            projects.createIndex(Document("tenantId", 1).append("number", 1), IndexOptions().unique(true))
            projects.createIndex(Document("tenantId", 1).append("status", 1).append("updatedAt", -1))
            projects.createIndex(Document("tenantId", 1).append("clientId", 1))
            projects.createIndex(Document("tenantId", 1).append("quoteId", 1))
            projects.createIndex(
                Document("share.token", 1),
                IndexOptions().unique(true).partialFilterExpression(Document("share.token", Document("\$type", "string"))),
            )
            val siteLogs = db.getCollection<Document>("building.site_logs")
            // One diary entry per project per day: two people writing it at once leave one.
            siteLogs.createIndex(Document("tenantId", 1).append("projectId", 1).append("day", 1), IndexOptions().unique(true))
            siteLogs.createIndex(Document("tenantId", 1).append("day", -1))
            val sitePhotos = db.getCollection<Document>("building.photos")
            sitePhotos.createIndex(Document("tenantId", 1).append("projectId", 1).append("day", -1))
            sitePhotos.createIndex(Document("tenantId", 1).append("logId", 1))
            sitePhotos.createIndex(Document("tenantId", 1).append("issueId", 1))
            val siteIssues = db.getCollection<Document>("building.issues")
            siteIssues.createIndex(Document("tenantId", 1).append("number", 1), IndexOptions().unique(true))
            siteIssues.createIndex(Document("tenantId", 1).append("projectId", 1).append("status", 1))
            siteIssues.createIndex(Document("tenantId", 1).append("status", 1).append("dueDate", 1))
            siteIssues.createIndex(Document("tenantId", 1).append("walkthroughId", 1), IndexOptions().sparse(true))
            val changeOrders = db.getCollection<Document>("building.change_orders")
            changeOrders.createIndex(Document("tenantId", 1).append("number", 1), IndexOptions().unique(true))
            changeOrders.createIndex(Document("tenantId", 1).append("projectId", 1).append("status", 1))
            changeOrders.createIndex(
                Document("approval.token", 1),
                IndexOptions().unique(true).partialFilterExpression(Document("approval.token", Document("\$type", "string"))),
            )
            db.getCollection<Document>("building.reports").createIndex(Document("tenantId", 1).append("projectId", 1).append("postedAt", -1))
            val measurements = db.getCollection<Document>("building.measurements")
            measurements.createIndex(Document("tenantId", 1).append("projectId", 1).append("number", 1), IndexOptions().unique(true))
            measurements.createIndex(Document("tenantId", 1).append("status", 1))
            measurements.createIndex(Document("tenantId", 1).append("invoiceId", 1))
            measurements.createIndex(
                Document("approval.token", 1),
                IndexOptions().unique(true).partialFilterExpression(Document("approval.token", Document("\$type", "string"))),
            )
            // One plan per project: two people creating it at once leave one.
            db.getCollection<Document>("building.schedules").createIndex(Document("tenantId", 1).append("projectId", 1), IndexOptions().unique(true))
            // A project's tasks by who owes them and when, and the open ones the hourly watch looks at; its meetings by day.
            val tasks = db.getCollection<Document>("building.tasks")
            tasks.createIndex(Document("tenantId", 1).append("projectId", 1).append("status", 1))
            tasks.createIndex(Document("tenantId", 1).append("status", 1).append("dueDate", 1))
            tasks.createIndex(Document("tenantId", 1).append("meetingId", 1), IndexOptions().sparse(true))
            db.getCollection<Document>("building.meetings").createIndex(Document("tenantId", 1).append("projectId", 1).append("date", -1))
            // A company's quality templates by name; a project's checks by day, and the photos that are evidence for a check.
            db.getCollection<Document>("building.quality_templates").createIndex(Document("tenantId", 1).append("name", 1))
            db.getCollection<Document>("building.quality_checks").createIndex(Document("tenantId", 1).append("projectId", 1).append("date", -1))
            // A project's walkthroughs by day, and the address of a joint list's page for the client (one list per address).
            val walkthroughs = db.getCollection<Document>("building.walkthroughs")
            walkthroughs.createIndex(Document("tenantId", 1).append("projectId", 1).append("date", -1))
            walkthroughs.createIndex(
                Document("clientToken", 1),
                IndexOptions().unique(true).partialFilterExpression(Document("clientToken", Document("\$type", "string"))),
            )
            // A project's handovers by day, and the papers of its final dossier in the order they were added.
            db.getCollection<Document>("building.handovers").createIndex(Document("tenantId", 1).append("projectId", 1).append("date", -1))
            db.getCollection<Document>("building.dossier_items").createIndex(Document("tenantId", 1).append("projectId", 1).append("createdAt", 1))
            // A project's drawings, each with its revisions inside it.
            db.getCollection<Document>("building.drawings").createIndex(Document("tenantId", 1).append("projectId", 1).append("createdAt", 1))
            sitePhotos.createIndex(Document("tenantId", 1).append("checkId", 1), IndexOptions().sparse(true))
            // A project's purchase packages; the requests made to suppliers (one per supplier and package, which keeps two people
            // from asking the same supplier twice); the orders by project, by package and by supplier's invoice number (the duplicate check);
            // and the company's one set of rules for buying.
            db.getCollection<Document>("building.purchase_packages").createIndex(Document("tenantId", 1).append("projectId", 1).append("createdAt", 1))
            val priceRequests = db.getCollection<Document>("building.price_requests")
            priceRequests.createIndex(Document("tenantId", 1).append("packageId", 1).append("supplierId", 1), IndexOptions().unique(true))
            priceRequests.createIndex(Document("tenantId", 1).append("supplierId", 1))
            val purchaseOrders = db.getCollection<Document>("building.purchase_orders")
            purchaseOrders.createIndex(Document("tenantId", 1).append("projectId", 1).append("issuedAt", -1))
            purchaseOrders.createIndex(Document("tenantId", 1).append("packageId", 1))
            purchaseOrders.createIndex(Document("tenantId", 1).append("supplierId", 1).append("invoices.key", 1))
            purchaseOrders.createIndex(Document("tenantId", 1).append("status", 1).append("expectedOn", 1)) // the hourly watch of late orders
            db.getCollection<Document>("building.procurement_settings").createIndex(Document("tenantId", 1), IndexOptions().unique(true))
            // A supplier's documents, and the ones that end soonest, which the daily expiry watch looks at.
            val supplierDocuments = db.getCollection<Document>("building.supplier_documents")
            supplierDocuments.createIndex(Document("tenantId", 1).append("supplierId", 1))
            supplierDocuments.createIndex(Document("tenantId", 1).append("expiresOn", 1))
            val supplierLinks = db.getCollection<Document>("building.supplier_links")
            supplierLinks.createIndex(Document("tenantId", 1).append("supplierId", 1), IndexOptions().unique(true))
            supplierLinks.createIndex(Document("token", 1), IndexOptions().unique(true))

            val crmPayments = db.getCollection<Document>("crm.payments")
            crmPayments.createIndex(Document("tenantId", 1).append("supplierId", 1))
            crmPayments.createIndex(Document("tenantId", 1).append("employeeId", 1))
            crmPayments.createIndex(Document("tenantId", 1).append("clientId", 1))
            crmPayments.createIndex(Document("tenantId", 1).append("projectId", 1))
            crmPayments.createIndex(Document("tenantId", 1).append("status", 1).append("dueDate", 1))
            crmPayments.createIndex(Document("tenantId", 1).append("number", 1), IndexOptions().unique(true))

            val crmStandardItems = db.getCollection<Document>("crm.standard_items")
            crmStandardItems.dropIndexIfExists("id_1")
            crmStandardItems.createIndex(Document("tenantId", 1).append("id", 1), IndexOptions().unique(true))
            crmStandardItems.createIndex(
                Document("tenantId", 1).append("code", 1),
                IndexOptions().unique(true).partialFilterExpression(Document("code", Document("\$type", "string"))),
            )
            crmStandardItems.createIndex(Document("tenantId", 1).append("type", 1).append("category", 1))

            // One document per tagged record (RecordTagRepository).
            db.getCollection<Document>("record_tags")
                .createIndex(Document("tenantId", 1).append("kind", 1).append("recordId", 1), IndexOptions().unique(true))

            db.getCollection<Document>("crm.catalog_categories")
                .createIndex(Document("tenantId", 1).append("key", 1), IndexOptions().unique(true))

            val bookingServices = db.getCollection<Document>("bookings.services")
            bookingServices.createIndex(Document("tenantId", 1).append("active", 1))
            bookingServices.createIndex(Document("tenantId", 1).append("name", 1))

            val bookingAvailability = db.getCollection<Document>("bookings.availability")
            bookingAvailability.createIndex(Document("tenantId", 1).append("dayOfWeek", 1))

            val bookingAppointments = db.getCollection<Document>("bookings.appointments")
            bookingAppointments.createIndex(Document("tenantId", 1).append("startAt", 1))
            bookingAppointments.createIndex(Document("tenantId", 1).append("status", 1).append("startAt", 1))
            bookingAppointments.createIndex(Document("tenantId", 1).append("clientId", 1))

            val instagramMedia = db.getCollection<Document>("instagram.media")
            instagramMedia.createIndex(Document("tenantId", 1).append("mediaId", 1), IndexOptions().unique(true))
            instagramMedia.createIndex(Document("tenantId", 1).append("publishedAt", -1))

            val instagramComments = db.getCollection<Document>("instagram.comments")
            instagramComments.createIndex(Document("tenantId", 1).append("commentId", 1), IndexOptions().unique(true))
            instagramComments.createIndex(Document("tenantId", 1).append("mediaId", 1).append("createdAt", 1))
            instagramComments.createIndex(
                Document("tenantId", 1).append("fromAccount", 1).append("hidden", 1).append("parentCommentId", 1).append("repliedAt", 1).append("createdAt", -1),
            )
        }
        log.info("MongoDB indexes initialized")
    }

    private suspend fun initializePlatform() {
        listOf("tenants", "dashboard_users", "admin_emails", "tenant_usage")
            .forEach { name -> try { platform.createCollection(name) } catch (_: Exception) {} }

        val tenants = platform.getCollection<Document>("tenants")
        tenants.createIndex(Document("phoneNumberId", 1), IndexOptions().unique(true).sparse(true))
        tenants.createIndex(Document("slug", 1), IndexOptions().unique(true))
        tenants.createIndex(Document("channels.platform", 1).append("channels.externalId", 1))
        tenants.createIndex(
            Document("parentTenantId", 1),
            IndexOptions().partialFilterExpression(Document("parentTenantId", Document("\$type", "objectId"))),
        )

        val dashboardUsers = platform.getCollection<Document>("dashboard_users")
        dashboardUsers.createIndex(Document("email", 1), IndexOptions().unique(true))
        dashboardUsers.createIndex(
            Document("googleUid", 1),
            IndexOptions().unique(true).partialFilterExpression(Document("googleUid", Document("\$type", "string"))),
        )
        dashboardUsers.createIndex(Document("tenantId", 1))
        dashboardUsers.createIndex(
            Document("employeeId", 1),
            IndexOptions().unique(true).partialFilterExpression(Document("employeeId", Document("\$type", "objectId"))),
        )

        platform.getCollection<Document>("admin_emails").createIndex(Document("email", 1), IndexOptions().unique(true))

        platform.getCollection<Document>("tenant_usage")
            .createIndex(Document("tenantId", 1).append("period", 1), IndexOptions().unique(true))

        platform.getCollection<Document>("board.boards").createIndex(Document("key", 1), IndexOptions().unique(true))
        val boardCards = platform.getCollection<Document>("board.cards")
        boardCards.createIndex(Document("boardId", 1).append("number", 1), IndexOptions().unique(true))
        boardCards.createIndex(Document("boardId", 1).append("columnId", 1).append("position", 1))
        boardCards.createIndex(
            Document("tenantId", 1),
            IndexOptions().partialFilterExpression(Document("tenantId", Document("\$type", "objectId"))),
        )
        platform.getCollection<Document>("board.comments").createIndex(Document("cardId", 1).append("createdAt", 1))
        platform.getCollection<Document>("board.comments").createIndex(Document("boardId", 1))
    }

    private suspend fun initializeRuntime() {
        try { runtime.createCollection("webhook_events") } catch (_: Exception) {}

        val webhookEvents = runtime.getCollection<Document>("webhook_events")
        webhookEvents.createIndex(Document("eventId", 1), IndexOptions().unique(true))
        webhookEvents.createIndex(Document("tenantId", 1))
        webhookEvents.createIndex(
            Document("receivedAt", 1),
            IndexOptions().expireAfter(7, TimeUnit.DAYS)
        )

        runtime.getCollection<Document>("timesheets.challenges")
            .createIndex(Document("createdAt", 1), IndexOptions().expireAfter(5, TimeUnit.MINUTES))
    }

    fun shutdown() {
        log.info("Closing MongoDB connection")
        client.close()
    }

    private suspend fun MongoCollection<Document>.dropIndexIfExists(name: String) {
        try { dropIndex(name) } catch (_: Exception) {}
    }

    companion object {
        /**
         * The collections the split moved into [platform]; scripts/mongo-databases.sh keeps the same list for backups
         * and restores. Collections born in [platform] (the boards, the vault) stay off it: the backup dumps that
         * database whole, and they have no original in the data database to copy or skip.
         */
        val PLATFORM_COLLECTIONS = listOf("tenants", "dashboard_users", "admin_emails", "platform_settings", "tenant_usage")

        /** In [runtime]. scripts/mongo-databases.sh keeps the same list. */
        val RUNTIME_COLLECTIONS = listOf("webhook_events", "scheduler_leases", "timesheets.challenges")
    }
}
