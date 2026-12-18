package com.rfm.edubot.dashboard.building

import com.rfm.edubot.building.Outcome
import com.rfm.edubot.building.api.AskRequest
import com.rfm.edubot.building.api.AwardRequest
import com.rfm.edubot.building.api.DeclineRequest
import com.rfm.edubot.building.api.DeliveryRequest
import com.rfm.edubot.building.api.FromContractRequest
import com.rfm.edubot.building.api.InvoiceRequest
import com.rfm.edubot.building.api.OfferRequest
import com.rfm.edubot.building.api.OrderRequest
import com.rfm.edubot.building.api.PackageRequest
import com.rfm.edubot.building.api.ProcurementSettingsRequest
import com.rfm.edubot.building.api.RejectRequest
import com.rfm.edubot.building.api.dto
import com.rfm.edubot.building.api.orderDto
import com.rfm.edubot.building.api.packageDto
import com.rfm.edubot.building.api.purchasing
import com.rfm.edubot.building.api.supplierLinkDto
import com.rfm.edubot.building.model.PriceRequest
import com.rfm.edubot.building.model.PurchaseOrder
import com.rfm.edubot.building.model.PurchasePackage
import com.rfm.edubot.dashboard.DashboardDeps
import com.rfm.edubot.dashboard.DashboardFeature
import com.rfm.edubot.dashboard.DashboardModules
import com.rfm.edubot.dashboard.isAdmin
import com.rfm.edubot.http.ErrorBody
import com.rfm.edubot.http.idParam
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

/**
 * `/building/projects/{id}/purchasing` and `/building/purchasing/...`: a project's purchasing: packages of lines, the
 * suppliers asked for prices and their offers, the award that chooses who supplies what, the orders it issues, and the
 * deliveries and invoices set against them. They are a tab of the project's record and ask suppliers, so they need the
 * Projects and the Suppliers modules. Approving or sending back an award, and the company's rules for buying, are for
 * the company's admins.
 */
internal object ProcurementRoutes : DashboardFeature(DashboardModules.PROJECTS, DashboardModules.SUPPLIERS) {
    override fun Route.routes(deps: DashboardDeps) {
        route("/building") {
            get("/projects/{id}/purchasing") {
                val b = deps.building(call)
                val view = b.records.purchasing(call.idParam("id"), b.stamp.today, b.ctx.isAdmin()) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(view)
            }
            post("/projects/{id}/purchasing/packages") {
                val b = deps.building(call)
                val project = b.records.projects.findById(call.idParam("id")) ?: return@post call.respond(HttpStatusCode.NotFound)
                call.respondPackage(b, b.procurement.create(project.id, call.receive<PackageRequest>().toDraft(), b.stamp), HttpStatusCode.Created)
            }
            post("/projects/{id}/purchasing/packages/from-contract") {
                val b = deps.building(call)
                val project = b.records.projects.findById(call.idParam("id")) ?: return@post call.respond(HttpStatusCode.NotFound)
                call.respondPackage(b, b.procurement.createFromContract(project.id, call.receive<FromContractRequest>().toDraft(), b.stamp), HttpStatusCode.Created)
            }

            get("/purchasing/packages/{packageId}") {
                val b = deps.building(call)
                val pack = b.records.purchasePackages.findById(call.idParam("packageId")) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(b.records.packageDto(pack, b.stamp.today))
            }
            patch("/purchasing/packages/{packageId}") {
                val b = deps.building(call)
                call.respondPackage(b, b.procurement.update(call.idParam("packageId"), call.receive<PackageRequest>().toDraft(), b.stamp))
            }
            delete("/purchasing/packages/{packageId}") {
                val b = deps.building(call)
                call.respondOutcome(b.procurement.delete(call.idParam("packageId"))) { DeletedDto(true) }
            }
            post("/purchasing/packages/{packageId}/requests") {
                val b = deps.building(call)
                val id = call.idParam("packageId")
                when (val outcome = b.procurement.ask(id, call.receive<AskRequest>().toDraft(), b.stamp)) {
                    is Outcome.Done -> call.respond(HttpStatusCode.Created, b.records.packageDto(b.records.purchasePackages.findById(id) ?: return@post call.respond(HttpStatusCode.NotFound), b.stamp.today))
                    is Outcome.Refused -> call.respondRefused(outcome)
                    Outcome.NotFound -> call.respond(HttpStatusCode.NotFound)
                }
            }
            put("/purchasing/requests/{requestId}/offer") {
                val b = deps.building(call)
                call.respondRequest(b, b.procurement.recordOffer(call.idParam("requestId"), call.receive<OfferRequest>().toDraft(), b.stamp))
            }
            post("/purchasing/requests/{requestId}/decline") {
                val b = deps.building(call)
                call.respondRequest(b, b.procurement.decline(call.idParam("requestId"), call.receive<DeclineRequest>().toDraft(), b.stamp))
            }
            // The link the supplier answers from is the one their issues use. It is made from a request so that Purchasing
            // needs no module but its own: a company that buys without tracking site issues can still send it.
            post("/purchasing/requests/{requestId}/link") {
                val b = deps.building(call)
                val request = b.records.priceRequests.findById(call.idParam("requestId")) ?: return@post call.respond(HttpStatusCode.NotFound)
                call.respondOutcome(b.supplierLinks.open(request.supplierId, b.stamp)) { supplierLinkDto(request.supplierId, it) }
            }
            delete("/purchasing/requests/{requestId}") {
                val b = deps.building(call)
                call.respondOutcome(b.procurement.removeRequest(call.idParam("requestId"))) { DeletedDto(true) }
            }

            post("/purchasing/packages/{packageId}/award") {
                val b = deps.building(call)
                call.respondPackage(b, b.procurement.award(call.idParam("packageId"), call.receive<AwardRequest>().toDraft(), b.ctx.isAdmin(), b.stamp))
            }
            post("/purchasing/packages/{packageId}/approve") {
                val b = deps.building(call)
                if (!b.ctx.isAdmin()) return@post call.respond(HttpStatusCode.Forbidden, ErrorBody("not_allowed"))
                call.respondPackage(b, b.procurement.approve(call.idParam("packageId"), b.stamp))
            }
            post("/purchasing/packages/{packageId}/reject") {
                val b = deps.building(call)
                if (!b.ctx.isAdmin()) return@post call.respond(HttpStatusCode.Forbidden, ErrorBody("not_allowed"))
                call.respondPackage(b, b.procurement.reject(call.idParam("packageId"), call.receive<RejectRequest>().toDraft(), b.stamp))
            }

            get("/purchasing/orders/{orderId}") {
                val b = deps.building(call)
                val order = b.records.purchaseOrders.findById(call.idParam("orderId")) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respond(b.records.orderDto(order, b.stamp.today))
            }
            get("/purchasing/orders/{orderId}/pdf") {
                val b = deps.building(call)
                val document = b.documents.purchaseOrder(call.idParam("orderId"), b.template, b.tenant.locale, b.stamp) ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respondPdf(document)
            }
            patch("/purchasing/orders/{orderId}") {
                val b = deps.building(call)
                call.respondOrder(b, b.procurement.updateOrder(call.idParam("orderId"), call.receive<OrderRequest>().toDraft(), b.stamp))
            }
            post("/purchasing/orders/{orderId}/deliveries") {
                val b = deps.building(call)
                call.respondOrder(b, b.procurement.recordDelivery(call.idParam("orderId"), call.receive<DeliveryRequest>().toDraft(), b.stamp), HttpStatusCode.Created)
            }
            delete("/purchasing/orders/{orderId}/deliveries/{deliveryId}") {
                val b = deps.building(call)
                call.respondOrder(b, b.procurement.deleteDelivery(call.idParam("orderId"), call.parameters["deliveryId"].orEmpty(), b.stamp))
            }
            post("/purchasing/orders/{orderId}/invoices") {
                val b = deps.building(call)
                call.respondOrder(b, b.procurement.addInvoice(call.idParam("orderId"), call.receive<InvoiceRequest>().toDraft(), b.stamp), HttpStatusCode.Created)
            }
            delete("/purchasing/orders/{orderId}/invoices/{invoiceId}") {
                val b = deps.building(call)
                call.respondOrder(b, b.procurement.deleteInvoice(call.idParam("orderId"), call.parameters["invoiceId"].orEmpty(), b.stamp))
            }
            post("/purchasing/orders/{orderId}/close") {
                val b = deps.building(call)
                call.respondOrder(b, b.procurement.close(call.idParam("orderId"), b.stamp))
            }
            post("/purchasing/orders/{orderId}/reopen") {
                val b = deps.building(call)
                call.respondOrder(b, b.procurement.reopen(call.idParam("orderId"), b.stamp))
            }
            post("/purchasing/orders/{orderId}/cancel") {
                val b = deps.building(call)
                call.respondOrder(b, b.procurement.cancel(call.idParam("orderId"), b.stamp))
            }

            get("/purchasing/settings") {
                val b = deps.building(call)
                call.respond(b.procurement.settings().dto())
            }
            put("/purchasing/settings") {
                val b = deps.building(call)
                if (!b.ctx.isAdmin()) return@put call.respond(HttpStatusCode.Forbidden, ErrorBody("not_allowed"))
                call.respondOutcome(b.procurement.updateSettings(call.receive<ProcurementSettingsRequest>().toDraft(), b.stamp)) { it.dto() }
            }
        }
    }
}

/** A package as the screen reads it, or why not. */
private suspend fun ApplicationCall.respondPackage(b: TenantBuilding, outcome: Outcome<PurchasePackage>, status: HttpStatusCode = HttpStatusCode.OK) =
    respondOutcome(outcome, status) { b.records.packageDto(it, b.stamp.today) }

/** After a write to one supplier's request: the package it is part of, whole, because the comparison changes with it. */
private suspend fun ApplicationCall.respondRequest(b: TenantBuilding, outcome: Outcome<PriceRequest>) {
    when (outcome) {
        is Outcome.Done -> {
            val pack = b.records.purchasePackages.findById(outcome.value.packageId) ?: return respond(HttpStatusCode.NotFound)
            respond(b.records.packageDto(pack, b.stamp.today))
        }
        is Outcome.Refused -> respondRefused(outcome)
        Outcome.NotFound -> respond(HttpStatusCode.NotFound)
    }
}

private suspend fun ApplicationCall.respondOrder(b: TenantBuilding, outcome: Outcome<PurchaseOrder>, status: HttpStatusCode = HttpStatusCode.OK) =
    respondOutcome(outcome, status) { b.records.orderDto(it, b.stamp.today) }
