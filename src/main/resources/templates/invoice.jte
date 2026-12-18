@import erp.fw.auth.SessionInfoWorkflow.SessionView
@import erp.fw.web.I18n
@import erp.pilot.music.model.CatalogModels.InvoiceView
@import erp.pilot.music.model.CatalogModels.OrderLineView

@param SessionView session
@param InvoiceView invoice
@param String flashMessage = null

@template.layout(
    pageTitle = I18n.t(session.locale(), "music.invoice.title") + " " + invoice.orderId(),
    locale = session.locale(),
    session = session,
    flashMessage = flashMessage,
    content = @`
        <article class="card" id="invoice-document">
            <div class="invoice-header">
                <div>
                    <h1>${I18n.t(session.locale(), "music.invoice.title")}</h1>
                    <p><strong>${I18n.t(session.locale(), "music.invoice.order_id")}:</strong> ${invoice.orderId().toString()}</p>
                    <p><strong>${I18n.t(session.locale(), "music.invoice.date")}:</strong> ${invoice.createdAt().toString()}</p>
                </div>
                <div>
                    <p><strong>${invoice.customerName()}</strong></p>
                    <p>${invoice.billingAddress()}</p>
                </div>
            </div>

            <div class="table-wrap">
                <table class="data-table">
                    <thead>
                    <tr>
                        <th>${I18n.t(session.locale(), "music.col.title")}</th>
                        <th>${I18n.t(session.locale(), "music.col.artist")}</th>
                        <th>Format</th>
                        <th>Qty</th>
                        <th>Unit Price</th>
                        <th>${I18n.t(session.locale(), "music.cart.total")}</th>
                    </tr>
                    </thead>
                    <tbody>
                    @for(OrderLineView line : invoice.lines())
                        <tr>
                            <td>${line.songTitle()}</td>
                            <td>${line.artist()}</td>
                            <td>${line.format()}</td>
                            <td>${line.quantity()}</td>
                            <td>${line.unitListPrice()} €</td>
                            <td>${line.lineTotal()} €</td>
                        </tr>
                    @endfor
                    </tbody>
                </table>
            </div>

            <p class="invoice-total">${I18n.t(session.locale(), "music.cart.total")}: ${invoice.totalAmount()} €</p>

            <div class="inline-form" style="margin-top:1.25rem;">
                <a href="/music/orders/${invoice.orderId().toString()}/invoice.txt" class="btn btn-secondary btn-sm">${I18n.t(session.locale(), "music.invoice.download_txt")}</a>
                <a href="/music/catalog" class="btn btn-primary btn-sm">${I18n.t(session.locale(), "music.invoice.back_catalog")}</a>
            </div>
        </article>
    `
)
